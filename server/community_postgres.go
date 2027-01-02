package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

// Community data is owned by the same authenticated users and reviews as /v1.
// No account identity is accepted from request headers or JSON payloads.
const communitySchema = `
ALTER TABLE polya_users ADD COLUMN IF NOT EXISTS is_moderator boolean NOT NULL DEFAULT false;
CREATE TABLE IF NOT EXISTS polya_books (
    id text PRIMARY KEY,
    metadata jsonb NOT NULL,
    canonical_key text NOT NULL,
    is_public boolean NOT NULL DEFAULT false
);
ALTER TABLE polya_books ADD COLUMN IF NOT EXISTS is_public boolean NOT NULL DEFAULT false;
CREATE INDEX IF NOT EXISTS polya_books_key ON polya_books(canonical_key);
CREATE TABLE IF NOT EXISTS polya_ratings (
    user_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
    book_id text NOT NULL REFERENCES polya_books(id) ON DELETE CASCADE,
    value integer NOT NULL CHECK(value BETWEEN 0 AND 100),
    PRIMARY KEY (user_id,book_id)
);
CREATE INDEX IF NOT EXISTS polya_ratings_book ON polya_ratings(book_id);
CREATE TABLE IF NOT EXISTS polya_review_likes (
    user_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
    review_id text NOT NULL REFERENCES polya_reviews(id) ON DELETE CASCADE,
    PRIMARY KEY(user_id,review_id)
);
CREATE INDEX IF NOT EXISTS polya_review_likes_review ON polya_review_likes(review_id);
CREATE TABLE IF NOT EXISTS polya_comments (
    id text PRIMARY KEY,
    review_id text NOT NULL REFERENCES polya_reviews(id) ON DELETE CASCADE,
    user_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
    client_id text NOT NULL,
    body text NOT NULL CHECK(char_length(body) BETWEEN 1 AND 1000),
    created_at bigint NOT NULL,
    UNIQUE(user_id,client_id)
);
CREATE INDEX IF NOT EXISTS polya_comments_review ON polya_comments(review_id,created_at);
CREATE TABLE IF NOT EXISTS polya_follows (
    follower_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
    target_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
    PRIMARY KEY(follower_id,target_id), CHECK(follower_id<>target_id)
);
CREATE INDEX IF NOT EXISTS polya_follows_target ON polya_follows(target_id);
CREATE TABLE IF NOT EXISTS polya_sync_fields (
    user_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
    key text NOT NULL CHECK(char_length(key) BETWEEN 1 AND 256),
    value text NOT NULL CHECK(octet_length(value)<=65536),
    clock bigint NOT NULL CHECK(clock>=0),
    device text NOT NULL,
    updated bigint NOT NULL,
    PRIMARY KEY(user_id,key)
);
CREATE TABLE IF NOT EXISTS polya_sync_revisions (
    user_id text PRIMARY KEY REFERENCES polya_users(id) ON DELETE CASCADE,
    revision bigint NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS polya_legacy_archive (
    source text NOT NULL,
    digest text NOT NULL,
    payload bytea NOT NULL,
    imported_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(source,digest)
);
`

type sqlRunner interface {
	ExecContext(context.Context, string, ...any) (sql.Result, error)
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
	QueryRowContext(context.Context, string, ...any) *sql.Row
}

func (p *postgresStore) initCommunity(ctx context.Context) error {
	if _, err := p.db.ExecContext(ctx, communitySchema); err != nil {
		return err
	}
	// Seed only catalog metadata. Demo reviews and invented rating totals are
	// never imported into the real accounts' ratings.
	seed := &Store{now: time.Now}
	seed.seed()
	for _, rec := range seed.data.Books {
		b := rec.Book
		if err := saveCatalogBook(ctx, p.db, b, false, true); err != nil {
			return err
		}
	}
	// Existing /v1 reviews may refer to imported titles absent from the seed.
	_, err := p.db.ExecContext(ctx, `INSERT INTO polya_books(id,metadata,canonical_key,is_public)
       SELECT DISTINCT ON (book_id) book_id,jsonb_build_object('id',book_id,'title',book_title,'author',book_author,'coverAuthor',book_author),lower(book_title)||'|'||lower(book_author),false
       FROM polya_reviews ORDER BY book_id,updated DESC ON CONFLICT(id) DO NOTHING`)
	return err
}

func saveCatalogBook(ctx context.Context, db sqlRunner, b Book, replace, public bool) error {
	b.RatingTenths = nil
	b.RatingsCount = 0
	b.ReviewsCount = 0
	raw, err := json.Marshal(b)
	if err != nil {
		return err
	}
	query := `INSERT INTO polya_books(id,metadata,canonical_key,is_public) VALUES($1,$2::jsonb,$3,$4) ON CONFLICT(id) DO UPDATE SET is_public=polya_books.is_public OR excluded.is_public`
	if replace {
		query = `INSERT INTO polya_books(id,metadata,canonical_key,is_public) VALUES($1,$2::jsonb,$3,$4) ON CONFLICT(id) DO UPDATE SET metadata=excluded.metadata,canonical_key=excluded.canonical_key,is_public=excluded.is_public`
	}
	_, err = db.ExecContext(ctx, query, b.ID, string(raw), canonicalKey(b.Title, b.Author, b.ISBN), public)
	return err
}

// The approved review is authoritative over a standalone score. A user
// contributes at most one score to a work, and pending reviews are not public.
const publicBookFilter = `(b.is_public OR EXISTS(SELECT 1 FROM polya_reviews v WHERE v.book_id=b.id AND v.status='approved'))`
const bookSelect = `SELECT b.id,b.metadata,coalesce(a.sum,0),coalesce(a.count,0),
 (SELECT count(*) FROM polya_reviews WHERE book_id=b.id AND status='approved')
 FROM polya_books b LEFT JOIN LATERAL (
  SELECT sum(v) AS sum,count(*) AS count FROM (
   SELECT rating AS v FROM polya_reviews WHERE book_id=b.id AND status='approved'
   UNION ALL SELECT value FROM polya_ratings r WHERE r.book_id=b.id AND NOT EXISTS(
      SELECT 1 FROM polya_reviews v WHERE v.book_id=r.book_id AND v.user_id=r.user_id AND v.status='approved')
  ) values_by_user
 ) a ON true`

func scanBook(row scanner) (bookRecord, error) {
	var b bookRecord
	var id string
	var raw []byte
	var count int
	err := row.Scan(&id, &raw, &b.RatingSum, &b.AggregateCount, &count)
	if err != nil {
		return b, err
	}
	if err = json.Unmarshal(raw, &b.Book); err != nil {
		return b, err
	}
	b.ID = id
	b.ReviewsCount = count
	return b, nil
}

func (p *postgresStore) communityBooks(ctx context.Context, query string) ([]bookRecord, error) {
	rows, err := p.db.QueryContext(ctx, bookSelect+" WHERE "+publicBookFilter+` AND (strpos(lower(coalesce(b.metadata->>'title','')||' '||coalesce(b.metadata->>'author','')||' '||coalesce(b.metadata->>'description','')||' '||coalesce(b.metadata->>'genres','')),lower($1))>0 OR $1='') ORDER BY b.id LIMIT 1000`, query)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []bookRecord{}
	for rows.Next() {
		b, err := scanBook(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, b)
	}
	return out, rows.Err()
}

func (p *postgresStore) registerCommunity(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/catalog", p.apiCatalog)
	mux.HandleFunc("GET /api/books/{id}", p.apiBook)
	mux.HandleFunc("GET /api/reviews", p.apiReviews)
	mux.HandleFunc("GET /api/reviews/mine", p.apiMine)
	mux.HandleFunc("POST /api/reviews", func(w http.ResponseWriter, r *http.Request) {
		if p.apiUser(w, r) == "" {
			return
		}
		writeError(w, http.StatusGone, "Use PUT /v1/reviews/mine with a stable review ID and revision")
	})
	mux.HandleFunc("GET /api/reviews/{id}/comments", p.apiComments)
	mux.HandleFunc("POST /api/reviews/{id}/comments", p.apiAddComment)
	mux.HandleFunc("POST /api/reviews/{id}/like", p.apiLike)
	mux.HandleFunc("POST /api/ratings", p.apiRating)
	mux.HandleFunc("GET /api/users/{id}", p.apiProfile)
	mux.HandleFunc("POST /api/users/{id}/follow", p.apiFollow)
	mux.HandleFunc("GET /api/subscriptions", p.apiSubscriptions)
	mux.HandleFunc("GET /api/feed", p.apiFeed)
	mux.HandleFunc("GET /api/recommendations", p.apiRecommendations)
	mux.HandleFunc("GET /api/sync", p.apiGetSync)
	mux.HandleFunc("POST /api/sync", p.apiSync)
	mux.HandleFunc("GET /api/admin/reviews", p.apiAdminReviews)
	mux.HandleFunc("POST /api/admin/reviews/{id}/approve", p.apiModerate)
	mux.HandleFunc("POST /api/admin/reviews/{id}/reject", p.apiModerate)
	mux.HandleFunc("POST /api/admin/books", p.apiAdminBook)
}

func (p *postgresStore) apiUser(w http.ResponseWriter, r *http.Request) string {
	id := p.user(r)
	if id == "" {
		writeError(w, http.StatusUnauthorized, "Authentication required")
	}
	return id
}
func (p *postgresStore) moderator(w http.ResponseWriter, r *http.Request) string {
	id := p.apiUser(w, r)
	if id == "" {
		return ""
	}
	var allowed bool
	if err := p.db.QueryRowContext(r.Context(), "SELECT is_moderator FROM polya_users WHERE id=$1", id).Scan(&allowed); err != nil {
		apiFailure(w, err)
		return ""
	}
	if !allowed {
		writeError(w, http.StatusForbidden, "Moderator role required")
		return ""
	}
	return id
}
func apiFailure(w http.ResponseWriter, err error) {
	if errors.Is(err, sql.ErrNoRows) {
		writeError(w, 404, "not found")
		return
	}
	if errors.Is(err, errInvalidInput) {
		writeError(w, 400, "invalid input")
		return
	}
	writeDomainError(w, err)
}

func (p *postgresStore) apiCatalog(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if len(q) > 300 {
		writeError(w, 400, "query too long")
		return
	}
	records, err := p.communityBooks(r.Context(), q)
	if err != nil {
		apiFailure(w, err)
		return
	}
	out := []Book{}
	for _, b := range records {
		out = append(out, b.public(b.ReviewsCount))
	}
	writeJSON(w, 200, map[string]any{"items": out})
}
func (p *postgresStore) apiBook(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	b, err := scanBook(p.db.QueryRowContext(r.Context(), bookSelect+" WHERE "+publicBookFilter+" AND b.id=$1", id))
	if err != nil {
		apiFailure(w, err)
		return
	}
	viewer := p.user(r)
	reviews, err := p.communityReviews(r.Context(), viewer, "r.status='approved' AND r.book_id=$3", "popular", id)
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"book": b.public(b.ReviewsCount), "reviews": reviews})
}

// Only the public profile join may expose an author's ID/name. Private
// moderation reasons are selected explicitly for owner/moderator routes.
const communityReviewSelect = `SELECT r.id,r.book_id,coalesce(pr.user_id,''),coalesce(pr.display_name,'Читатель'),
 r.rating,r.title,r.body,r.spoilers,r.status,r.revision,r.updated,
 CASE WHEN r.user_id=$1 OR $2 THEN r.reason ELSE '' END,
 (SELECT count(*) FROM polya_review_likes l WHERE l.review_id=r.id) AS likes,
 (SELECT count(*) FROM polya_comments c WHERE c.review_id=r.id) AS comments,
 EXISTS(SELECT 1 FROM polya_review_likes l WHERE l.review_id=r.id AND l.user_id=$1)
 FROM polya_reviews r LEFT JOIN polya_profiles pr ON pr.user_id=r.user_id AND pr.is_public`

func scanCommunityReview(row scanner) (Review, error) {
	var v Review
	var liked bool
	err := row.Scan(&v.ID, &v.BookID, &v.UserID, &v.User, &v.Rating, &v.Title, &v.Body, &v.Spoilers, &v.Status, &v.Revision, &v.UpdatedAt, &v.Moderation, &v.Likes, &v.Comments, &liked)
	v.Initials = initialsForName(v.User)
	v.CreatedAt = v.UpdatedAt
	v.Liked = &liked
	return v, err
}
func (p *postgresStore) communityReviews(ctx context.Context, viewer, filter, sortBy string, args ...any) ([]Review, error) {
	// The SQL fragments are fixed server constants. Request values are bound
	// parameters, never concatenated.
	admin := filter == "($3='all' OR r.status=$3)"
	order := "r.updated DESC,r.id"
	if sortBy == "popular" {
		order = "likes DESC,r.updated DESC,r.id"
	}
	values := append([]any{viewer, admin}, args...)
	rows, err := p.db.QueryContext(ctx, communityReviewSelect+" WHERE "+filter+" ORDER BY "+order+" LIMIT 100", values...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Review{}
	for rows.Next() {
		v, err := scanCommunityReview(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, v)
	}
	return out, rows.Err()
}
func (p *postgresStore) apiReviews(w http.ResponseWriter, r *http.Request) {
	out, err := p.communityReviews(r.Context(), p.user(r), "r.status='approved' AND ($3='' OR r.book_id=$3)", r.URL.Query().Get("sort"), r.URL.Query().Get("bookId"))
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": out})
}
func (p *postgresStore) apiMine(w http.ResponseWriter, r *http.Request) {
	id := p.apiUser(w, r)
	if id == "" {
		return
	}
	out, err := p.communityReviews(r.Context(), id, "r.user_id=$1", "new")
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": out})
}
func (p *postgresStore) apiFeed(w http.ResponseWriter, r *http.Request) {
	id := p.apiUser(w, r)
	if id == "" {
		return
	}
	out, err := p.communityReviews(r.Context(), id, "r.status='approved' AND pr.is_public AND EXISTS(SELECT 1 FROM polya_follows f WHERE f.follower_id=$1 AND f.target_id=r.user_id)", r.URL.Query().Get("sort"))
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": out})
}

func (p *postgresStore) apiAdminReviews(w http.ResponseWriter, r *http.Request) {
	id := p.moderator(w, r)
	if id == "" {
		return
	}
	status := r.URL.Query().Get("status")
	if status == "" {
		status = "pending"
	}
	if status != "all" && status != "pending" && status != "approved" && status != "rejected" {
		writeError(w, 400, "invalid status")
		return
	}
	out, err := p.communityReviews(r.Context(), id, "($3='all' OR r.status=$3)", "new", status)
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": out})
}
func (p *postgresStore) apiModerate(w http.ResponseWriter, r *http.Request) {
	id := p.moderator(w, r)
	if id == "" {
		return
	}
	var in struct {
		Revision int    `json:"revision"`
		Reason   string `json:"reason"`
	}
	if !decodeJSON(w, r, &in) {
		return
	}
	decision := "approved"
	if strings.HasSuffix(r.URL.Path, "/reject") {
		decision = "rejected"
	}
	in.Reason = strings.TrimSpace(in.Reason)
	if in.Revision < 1 || utf8.RuneCountInString(in.Reason) > 300 || (decision == "rejected" && in.Reason == "") {
		writeError(w, 400, "revision and valid moderation reason required")
		return
	}
	row := p.db.QueryRowContext(r.Context(), `UPDATE polya_reviews SET status=$1,reason=$2,revision=revision+1,updated=$3 WHERE id=$4 AND revision=$5 AND status='pending' RETURNING `+reviewColumns, decision, in.Reason, time.Now().UnixMilli(), r.PathValue("id"), in.Revision)
	rec, err := scanReview(row)
	if errors.Is(err, sql.ErrNoRows) {
		writeError(w, 409, "stale revision")
		return
	}
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"review": Review{ID: rec.ID, BookID: rec.BookID, Rating: rec.Rating, Title: rec.Title, Body: rec.Body, Spoilers: rec.Spoilers, Status: rec.Status, Revision: rec.Revision, Moderation: rec.Reason, UpdatedAt: rec.Updated}})
}
func (p *postgresStore) apiAdminBook(w http.ResponseWriter, r *http.Request) {
	if p.moderator(w, r) == "" {
		return
	}
	var b Book
	if !decodeJSON(w, r, &b) {
		return
	}
	b.Title = strings.TrimSpace(b.Title)
	b.Author = strings.TrimSpace(b.Author)
	if b.ID == "" {
		b.ID = randomHex(16)
	}
	if !reviewIDPattern.MatchString(b.ID) || b.Title == "" || b.Author == "" || utf8.RuneCountInString(b.Title) > 250 || utf8.RuneCountInString(b.Author) > 250 || len(b.Description) > 16000 || len(b.Genres) > 30 {
		writeError(w, 400, "invalid book")
		return
	}
	ctx := r.Context()
	// Reuse an existing work when the normalized title and author match.
	var existing string
	err := p.db.QueryRowContext(ctx, "SELECT id FROM polya_books WHERE canonical_key=$1 ORDER BY id LIMIT 1", canonicalKey(b.Title, b.Author, b.ISBN)).Scan(&existing)
	if err == nil {
		b.ID = existing
	} else if !errors.Is(err, sql.ErrNoRows) {
		apiFailure(w, err)
		return
	}
	if err = saveCatalogBook(ctx, p.db, b, true, true); err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"book": b, "created": existing == ""})
}

func validText(s string, max int) bool {
	return s != "" && utf8.RuneCountInString(s) <= max && strings.IndexFunc(s, func(r rune) bool { return unicode.IsControl(r) && r != '\n' && r != '\t' }) < 0
}

// Lock the actual account row for mutations. This serializes sync writes and
// direct social updates for an account without locking other readers.
func (p *postgresStore) userTx(ctx context.Context, user string) (*sql.Tx, error) {
	tx, err := p.db.BeginTx(ctx, nil)
	if err != nil {
		return nil, err
	}
	var id string
	if err = tx.QueryRowContext(ctx, "SELECT id FROM polya_users WHERE id=$1 FOR UPDATE", user).Scan(&id); err != nil {
		tx.Rollback()
		return nil, err
	}
	return tx, nil
}
func finishTx(w http.ResponseWriter, tx *sql.Tx, err error) bool {
	if err == nil {
		err = tx.Commit()
	}
	if err != nil {
		apiFailure(w, err)
		return false
	}
	return true
}

func (p *postgresStore) apiComments(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	id := r.PathValue("id")
	if err := approvedReview(ctx, p.db, id); err != nil {
		apiFailure(w, err)
		return
	}
	rows, err := p.db.QueryContext(ctx, `SELECT c.id,c.review_id,coalesce(pr.user_id,''),coalesce(pr.display_name,'Читатель'),c.body,c.created_at
    FROM polya_comments c JOIN polya_reviews rv ON rv.id=c.review_id AND rv.status='approved'
    LEFT JOIN polya_profiles pr ON pr.user_id=c.user_id AND pr.is_public
    WHERE c.review_id=$1 ORDER BY c.created_at,c.id LIMIT 200`, id)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer rows.Close()
	out := []Comment{}
	for rows.Next() {
		var c Comment
		if err = rows.Scan(&c.ID, &c.ReviewID, &c.UserID, &c.User, &c.Body, &c.CreatedAt); err != nil {
			apiFailure(w, err)
			return
		}
		c.Initials = initialsForName(c.User)
		out = append(out, c)
	}
	if err = rows.Err(); err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": out})
}
func approvedReview(ctx context.Context, db sqlRunner, id string) error {
	var exists string
	return db.QueryRowContext(ctx, "SELECT id FROM polya_reviews WHERE id=$1 AND status='approved'", id).Scan(&exists)
}
func (p *postgresStore) apiAddComment(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	var in struct {
		Body     string `json:"body"`
		ClientID string `json:"clientId"`
	}
	if !decodeJSON(w, r, &in) {
		return
	}
	in.Body = strings.TrimSpace(in.Body)
	if !validText(in.Body, 1000) || !reviewIDPattern.MatchString(in.ClientID) {
		writeError(w, 400, "invalid comment or clientId")
		return
	}
	ctx := r.Context()
	review := r.PathValue("id")
	tx, err := p.userTx(ctx, user)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer tx.Rollback()
	if err = approvedReview(ctx, tx, review); err != nil {
		apiFailure(w, err)
		return
	}
	var count int
	if err = tx.QueryRowContext(ctx, "SELECT count(*) FROM polya_comments WHERE user_id=$1 AND created_at>$2", user, time.Now().Add(-time.Minute).UnixMilli()).Scan(&count); err != nil {
		apiFailure(w, err)
		return
	}
	if count >= 20 {
		writeError(w, 429, "too many comments")
		return
	}
	id := randomHex(16)
	_, err = tx.ExecContext(ctx, `INSERT INTO polya_comments(id,review_id,user_id,client_id,body,created_at) VALUES($1,$2,$3,$4,$5,$6) ON CONFLICT(user_id,client_id) DO NOTHING`, id, review, user, in.ClientID, in.Body, time.Now().UnixMilli())
	if err != nil {
		apiFailure(w, err)
		return
	}
	var c Comment
	err = tx.QueryRowContext(ctx, `SELECT c.id,c.review_id,coalesce(pr.user_id,''),coalesce(pr.display_name,'Читатель'),c.body,c.created_at FROM polya_comments c LEFT JOIN polya_profiles pr ON pr.user_id=c.user_id AND pr.is_public WHERE c.user_id=$1 AND c.client_id=$2`, user, in.ClientID).Scan(&c.ID, &c.ReviewID, &c.UserID, &c.User, &c.Body, &c.CreatedAt)
	if err != nil {
		apiFailure(w, err)
		return
	}
	if c.ReviewID != review || c.Body != in.Body {
		writeError(w, 409, "clientId already used")
		return
	}
	c.Initials = initialsForName(c.User)
	err = tx.QueryRowContext(ctx, "SELECT count(*) FROM polya_comments WHERE review_id=$1", review).Scan(&count)
	if !finishTx(w, tx, err) {
		return
	}
	writeJSON(w, 201, map[string]any{"comment": c, "review": map[string]int{"comments": count}})
}
func (p *postgresStore) apiLike(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	var in struct {
		Liked bool `json:"liked"`
	}
	if !decodeJSON(w, r, &in) {
		return
	}
	ctx := r.Context()
	id := r.PathValue("id")
	tx, err := p.userTx(ctx, user)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer tx.Rollback()
	if err = approvedReview(ctx, tx, id); err != nil {
		apiFailure(w, err)
		return
	}
	if err = updateLike(ctx, tx, user, id, in.Liked); err != nil {
		apiFailure(w, err)
		return
	}
	var count int
	err = tx.QueryRowContext(ctx, "SELECT count(*) FROM polya_review_likes WHERE review_id=$1", id).Scan(&count)
	if err == nil {
		err = writeServerField(ctx, tx, user, "like."+id, boolString(in.Liked))
	}
	if !finishTx(w, tx, err) {
		return
	}
	writeJSON(w, 200, map[string]any{"reviewId": id, "likes": count, "liked": in.Liked})
}
func updateLike(ctx context.Context, tx *sql.Tx, user, id string, liked bool) error {
	if liked {
		_, err := tx.ExecContext(ctx, "INSERT INTO polya_review_likes(user_id,review_id) VALUES($1,$2) ON CONFLICT DO NOTHING", user, id)
		return err
	}
	_, err := tx.ExecContext(ctx, "DELETE FROM polya_review_likes WHERE user_id=$1 AND review_id=$2", user, id)
	return err
}
func boolString(b bool) string {
	if b {
		return "1"
	}
	return "0"
}

func (p *postgresStore) apiRating(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	var in struct {
		BookID string `json:"bookId"`
		Value  int    `json:"value"`
	}
	if !decodeJSON(w, r, &in) {
		return
	}
	if in.Value < 0 || in.Value > 100 {
		writeError(w, 400, "invalid rating")
		return
	}
	ctx := r.Context()
	tx, err := p.userTx(ctx, user)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer tx.Rollback()
	var locked bool
	err = tx.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM polya_reviews WHERE user_id=$1 AND book_id=$2 AND status='approved')", user, in.BookID).Scan(&locked)
	if err != nil {
		apiFailure(w, err)
		return
	}
	if locked {
		writeError(w, 409, "approved review rating is immutable")
		return
	}
	if err = updateRating(ctx, tx, user, in.BookID, in.Value); err != nil {
		apiFailure(w, err)
		return
	}
	b, err := scanBook(tx.QueryRowContext(ctx, bookSelect+" WHERE b.id=$1", in.BookID))
	if err != nil {
		apiFailure(w, err)
		return
	}
	if err = writeServerField(ctx, tx, user, "rating."+in.BookID, fmt.Sprint(in.Value)); !finishTx(w, tx, err) {
		return
	}
	pub := b.public(b.ReviewsCount)
	rating := 0
	if pub.RatingTenths != nil {
		rating = *pub.RatingTenths
	}
	writeJSON(w, 200, RatingSummary{BookID: in.BookID, RatingTenths: rating, RatingsCount: pub.RatingsCount, UserValue: &in.Value})
}
func updateRating(ctx context.Context, tx *sql.Tx, user, book string, value int) error {
	var id string
	if err := tx.QueryRowContext(ctx, "SELECT b.id FROM polya_books b WHERE "+publicBookFilter+" AND b.id=$1", book).Scan(&id); err != nil {
		return err
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO polya_ratings(user_id,book_id,value) VALUES($1,$2,$3)
      ON CONFLICT(user_id,book_id) DO UPDATE SET value=excluded.value`, user, book, value)
	return err
}

const communityProfileSelect = `SELECT pr.user_id,pr.display_name,(SELECT count(*) FROM polya_reviews r WHERE r.user_id=pr.user_id AND r.status='approved'),
 (SELECT count(*) FROM polya_follows f JOIN polya_profiles fp ON fp.user_id=f.follower_id AND fp.is_public WHERE f.target_id=pr.user_id),
 (SELECT count(*) FROM polya_follows f JOIN polya_profiles fp ON fp.user_id=f.target_id AND fp.is_public WHERE f.follower_id=pr.user_id),
 EXISTS(SELECT 1 FROM polya_follows f WHERE f.follower_id=$1 AND f.target_id=pr.user_id)
 FROM polya_profiles pr WHERE pr.is_public`

func scanCommunityProfile(row scanner) (UserProfile, error) {
	var v UserProfile
	err := row.Scan(&v.ID, &v.Name, &v.ReviewsCount, &v.FollowersCount, &v.FollowingCount, &v.IsFollowing)
	v.Initials = initialsForName(v.Name)
	return v, err
}
func (p *postgresStore) apiProfile(w http.ResponseWriter, r *http.Request) {
	v, err := scanCommunityProfile(p.db.QueryRowContext(r.Context(), communityProfileSelect+" AND pr.user_id=$2", p.user(r), r.PathValue("id")))
	if err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, v)
}
func (p *postgresStore) apiSubscriptions(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	rows, err := p.db.QueryContext(r.Context(), communityProfileSelect+" AND EXISTS(SELECT 1 FROM polya_follows f WHERE f.follower_id=$1 AND f.target_id=pr.user_id) ORDER BY pr.handle LIMIT 200", user)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer rows.Close()
	out := []UserProfile{}
	for rows.Next() {
		v, err := scanCommunityProfile(rows)
		if err != nil {
			apiFailure(w, err)
			return
		}
		out = append(out, v)
	}
	if err = rows.Err(); err != nil {
		apiFailure(w, err)
		return
	}
	writeJSON(w, 200, map[string]any{"items": out})
}
func (p *postgresStore) apiFollow(w http.ResponseWriter, r *http.Request) {
	user := p.apiUser(w, r)
	if user == "" {
		return
	}
	var in struct {
		Follow bool `json:"follow"`
	}
	if !decodeJSON(w, r, &in) {
		return
	}
	target := r.PathValue("id")
	if user == target {
		writeError(w, 400, "self follow")
		return
	}
	ctx := r.Context()
	tx, err := p.userTx(ctx, user)
	if err != nil {
		apiFailure(w, err)
		return
	}
	defer tx.Rollback()
	if err = updateFollow(ctx, tx, user, target, in.Follow); err != nil {
		apiFailure(w, err)
		return
	}
	v, err := scanCommunityProfile(tx.QueryRowContext(ctx, communityProfileSelect+" AND pr.user_id=$2", user, target))
	if !in.Follow && errors.Is(err, sql.ErrNoRows) {
		v = UserProfile{ID: target}
		err = nil
	}
	if err == nil {
		err = writeServerField(ctx, tx, user, "follow."+target, boolString(in.Follow))
	}
	if !finishTx(w, tx, err) {
		return
	}
	writeJSON(w, 200, v)
}
func updateFollow(ctx context.Context, tx *sql.Tx, user, target string, follow bool) error {
	if user == target {
		return errInvalidInput
	}
	if follow {
		var id string
		if err := tx.QueryRowContext(ctx, "SELECT user_id FROM polya_profiles WHERE user_id=$1 AND is_public", target).Scan(&id); err != nil {
			return err
		}
		_, err := tx.ExecContext(ctx, "INSERT INTO polya_follows(follower_id,target_id) VALUES($1,$2) ON CONFLICT DO NOTHING", user, target)
		return err
	}
	_, err := tx.ExecContext(ctx, "DELETE FROM polya_follows WHERE follower_id=$1 AND target_id=$2", user, target)
	return err
}
