package main

import (
	"context"
	"database/sql"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"
)

const maxSyncFields = 10000
const maxSyncBytes = 8 << 20

func syncFields(ctx context.Context, db sqlRunner, user string) (SyncResponse, error) {
	out := SyncResponse{UserID: user, Fields: map[string]SyncField{}, ServerTime: time.Now().UnixMilli()}
	err := db.QueryRowContext(ctx, "SELECT revision FROM polya_sync_revisions WHERE user_id=$1", user).Scan(&out.Revision)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return out, err
	}
	rows, err := db.QueryContext(ctx, "SELECT key,value,clock,device,updated FROM polya_sync_fields WHERE user_id=$1", user)
	if err != nil {
		return out, err
	}
	defer rows.Close()
	for rows.Next() {
		var key string
		var f SyncField
		if err = rows.Scan(&key, &f.Value, &f.Clock, &f.Device, &f.Updated); err != nil {
			return out, err
		}
		out.Fields[key] = f
	}
	if err = rows.Err(); err != nil {
		return out, err
	}
	rows.Close()
	approved, err := db.QueryContext(ctx, "SELECT book_id,rating,updated FROM polya_reviews WHERE user_id=$1 AND status='approved'", user)
	if err != nil {
		return out, err
	}
	defer approved.Close()
	for approved.Next() {
		var book string
		var value int
		var updated int64
		if err = approved.Scan(&book, &value, &updated); err != nil {
			return out, err
		}
		key := "rating." + book
		clock := out.Fields[key].Clock
		if updated > clock {
			clock = updated
		}
		out.Fields[key] = SyncField{Value: strconv.Itoa(value), Clock: clock, Device: "server", Updated: updated}
	}
	return out, approved.Err()
}

func putSyncField(ctx context.Context, tx *sql.Tx, user, key string, field SyncField) (bool, error) {
	result, err := tx.ExecContext(ctx, `INSERT INTO polya_sync_fields(user_id,key,value,clock,device,updated) VALUES($1,$2,$3,$4,$5,$6)
      ON CONFLICT(user_id,key) DO UPDATE SET value=excluded.value,clock=excluded.clock,device=excluded.device,updated=excluded.updated
      WHERE (excluded.clock,excluded.device COLLATE "C",excluded.value COLLATE "C") >
            (polya_sync_fields.clock,polya_sync_fields.device COLLATE "C",polya_sync_fields.value COLLATE "C")`, user, key, field.Value, field.Clock, field.Device, time.Now().UnixMilli())
	if err != nil {
		return false, err
	}
	n, err := result.RowsAffected()
	return n != 0, err
}
func bumpSyncRevision(ctx context.Context, tx *sql.Tx, user string) error {
	_, err := tx.ExecContext(ctx, `INSERT INTO polya_sync_revisions(user_id,revision) VALUES($1,1)
      ON CONFLICT(user_id) DO UPDATE SET revision=polya_sync_revisions.revision+1`, user)
	return err
}
func checkSyncQuota(ctx context.Context, tx *sql.Tx, user string) error {
	var count, bytes int
	if err := tx.QueryRowContext(ctx, "SELECT count(*),coalesce(sum(octet_length(key)+octet_length(value)+octet_length(device)),0) FROM polya_sync_fields WHERE user_id=$1", user).Scan(&count, &bytes); err != nil {
		return err
	}
	if count > maxSyncFields || bytes > maxSyncBytes {
		return errInvalidInput
	}
	return nil
}
func writeServerField(ctx context.Context, tx *sql.Tx, user, key, value string) error {
	now := time.Now().UnixMilli()
	var old int64
	err := tx.QueryRowContext(ctx, "SELECT clock FROM polya_sync_fields WHERE user_id=$1 AND key=$2", user, key).Scan(&old)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	if old >= now {
		now = old + 1
	}
	if _, err = putSyncField(ctx, tx, user, key, SyncField{Value: value, Clock: now, Device: "server"}); err != nil {
		return err
	}
	if err = checkSyncQuota(ctx, tx, user); err != nil {
		return err
	}
	return bumpSyncRevision(ctx, tx, user)
}

// Only known fields may be written; identity, permission, review status and
// moderation data never travel through generic sync. Client clocks may not
// leap far into the future. All validation occurs before the transaction.
func validSyncField(key string, f SyncField, now int64) bool {
	if len(key) > 256 || len(f.Value) > 65536 || strings.ContainsRune(key, 0) || strings.ContainsRune(f.Value, 0) || strings.ContainsRune(f.Device, 0) || f.Clock < 0 || f.Clock > now+300000 || len(f.Device) > 128 {
		return false
	}
	namespace, suffix, ok := strings.Cut(key, ".")
	if !ok || suffix == "" {
		return false
	}
	switch namespace {
	case "want", "finished", "like", "bookmark", "follow", "word", "day":
		return f.Value == "0" || f.Value == "1"
	case "pos":
		return len(f.Value) <= 256
	case "rating":
		n, err := strconv.Atoi(f.Value)
		return err == nil && n >= 0 && n <= 100
	case "seconds", "readsec":
		n, err := strconv.ParseInt(f.Value, 10, 64)
		return err == nil && n >= 0 && n <= 2147483647
	default:
		return false
	}
}
func (p *postgresStore) apiGetSync(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	tx, err := p.db.BeginTx(r.Context(), &sql.TxOptions{Isolation: sql.LevelRepeatableRead, ReadOnly: true})
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer tx.Rollback()
	out, err := syncFields(r.Context(), tx, user)
	if !finishTx(w, tx, err) {
		return
	}
	writeJSON(w, 200, out)
}
func (p *postgresStore) apiSync(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	var in SyncRequest
	if !decodeJSON(w, r, &in) {
		return
	}
	if len(in.Fields) > maxSyncFields || len(in.DeviceID) > 128 || strings.ContainsRune(in.DeviceID, 0) {
		writeError(w, 400, "invalid sync request")
		return
	}
	now := time.Now().UnixMilli()
	for key, f := range in.Fields {
		if !validSyncField(key, f, now) {
			writeError(w, 400, "invalid sync field")
			return
		}
		if f.Device == "" {
			f.Device = in.DeviceID
			in.Fields[key] = f
		}
	}
	ctx := r.Context()
	tx, err := p.userTx(ctx, user)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer tx.Rollback()
	changed := false
	for key, f := range in.Fields {
		namespace, id, _ := strings.Cut(key, ".")
		// Ignore stale or invalid references without creating public records.
		switch namespace {
		case "like":
			if err = approvedReview(ctx, tx, id); errors.Is(err, sql.ErrNoRows) {
				continue
			} else if err != nil {
				apiFailure(w, err)
				return
			}
		case "follow":
			if id == user {
				continue
			}
			if f.Value == "1" {
				var target string
				err = tx.QueryRowContext(ctx, "SELECT user_id FROM polya_profiles WHERE user_id=$1 AND is_public", id).Scan(&target)
				if errors.Is(err, sql.ErrNoRows) {
					continue
				}
				if err != nil {
					apiFailure(w, err)
					return
				}
			}
		case "rating":
			var existing string
			err = tx.QueryRowContext(ctx, "SELECT b.id FROM polya_books b WHERE "+publicBookFilter+" AND b.id=$1", id).Scan(&existing)
			if errors.Is(err, sql.ErrNoRows) {
				continue
			}
			if err != nil {
				apiFailure(w, err)
				return
			}
			var locked bool
			err = tx.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM polya_reviews WHERE user_id=$1 AND book_id=$2 AND status='approved')", user, id).Scan(&locked)
			if err != nil {
				apiFailure(w, err)
				return
			}
			if locked {
				continue
			}
		}
		won, err := putSyncField(ctx, tx, user, key, f)
		if err != nil {
			apiFailure(w, err)
			return
		}
		if !won {
			continue
		}
		changed = true
		switch namespace {
		case "like":
			err = updateLike(ctx, tx, user, id, f.Value == "1")
		case "follow":
			err = updateFollow(ctx, tx, user, id, f.Value == "1")
		case "rating":
			value, _ := strconv.Atoi(f.Value)
			err = updateRating(ctx, tx, user, id, value)
		}
		if err != nil {
			apiFailure(w, err)
			return
		}
	}
	if err = checkSyncQuota(ctx, tx, user); err != nil {
		apiFailure(w, err)
		return
	}
	if changed {
		if err = bumpSyncRevision(ctx, tx, user); err != nil {
			apiFailure(w, err)
			return
		}
	}
	out, err := syncFields(ctx, tx, user)
	if !finishTx(w, tx, err) {
		return
	}
	writeJSON(w, 200, out)
}
func (p *postgresStore) apiRecommendations(w http.ResponseWriter, r *http.Request) {
	user := p.user(r)
	ctx := r.Context()
	books, err := p.communityBooks(ctx, "")
	if err != nil {
		apiFailure(w, err)
		return
	}
	// Reuse the pure recommendation algorithm with SQL-backed catalog and
	// only the current reader's signals. No other private state is loaded.
	store := &Store{data: newPersistedData(), now: time.Now}
	for i := range books {
		b := &books[i]
		store.data.Books[b.ID] = b
		store.data.BookOrder = append(store.data.BookOrder, b.ID)
	}
	if user != "" {
		state, err := syncFields(ctx, p.db, user)
		if err != nil {
			apiFailure(w, err)
			return
		}
		store.data.Users[user] = &userState{Fields: state.Fields}
		rows, err := p.db.QueryContext(ctx, `SELECT r.id,r.book_id FROM polya_review_likes l JOIN polya_reviews r ON r.id=l.review_id AND r.status='approved' WHERE l.user_id=$1 LIMIT 10000`, user)
		if err != nil {
			apiFailure(w, err)
			return
		}
		for rows.Next() {
			var id, book string
			if err = rows.Scan(&id, &book); err != nil {
				rows.Close()
				apiFailure(w, err)
				return
			}
			store.data.Reviews[id] = &Review{ID: id, BookID: book, Status: "approved"}
			state.Fields["like."+id] = SyncField{Value: "1"}
		}
		err = rows.Err()
		rows.Close()
		if err != nil {
			apiFailure(w, err)
			return
		}
		grades, err := p.db.QueryContext(ctx, "SELECT book_id,rating FROM polya_reviews WHERE user_id=$1 AND status='approved'", user)
		if err != nil {
			apiFailure(w, err)
			return
		}
		for grades.Next() {
			var id string
			var value int
			if err = grades.Scan(&id, &value); err != nil {
				grades.Close()
				apiFailure(w, err)
				return
			}
			state.Fields["rating."+id] = SyncField{Value: strconv.Itoa(value)}
		}
		err = grades.Err()
		grades.Close()
		if err != nil {
			apiFailure(w, err)
			return
		}
	}
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	result := store.Recommendations(user, limit)
	for i := range result {
		if b := store.data.Books[result[i].Book.ID]; b != nil {
			result[i].Book.ReviewsCount = b.ReviewsCount
		}
	}
	writeJSON(w, 200, map[string]any{"items": result})
}
