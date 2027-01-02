package main

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/hex"
	"errors"
	"github.com/lib/pq"
	"net"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"
)

const schemaSQL = `
CREATE TABLE IF NOT EXISTS polya_users (
 id text PRIMARY KEY, email text UNIQUE NOT NULL, salt bytea NOT NULL, password_hash bytea NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS polya_sessions (
 token_hash bytea PRIMARY KEY, user_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
 expires_at timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS polya_sessions_expiry ON polya_sessions(expires_at);
CREATE TABLE IF NOT EXISTS polya_reviews (
 id text PRIMARY KEY, user_id text NOT NULL REFERENCES polya_users(id) ON DELETE CASCADE,
 book_id text NOT NULL, book_title text NOT NULL, book_author text NOT NULL,
 title text NOT NULL, body text NOT NULL, rating integer NOT NULL CHECK(rating BETWEEN 0 AND 100),
 spoilers boolean NOT NULL, status text NOT NULL CHECK(status IN ('pending','approved','rejected')),
 revision integer NOT NULL CHECK(revision>0), updated bigint NOT NULL, reason text NOT NULL DEFAULT '',
 UNIQUE(user_id,book_id)
);
CREATE INDEX IF NOT EXISTS polya_reviews_status ON polya_reviews(status,updated DESC);
CREATE TABLE IF NOT EXISTS polya_profiles(
 user_id text PRIMARY KEY REFERENCES polya_users(id) ON DELETE CASCADE,
 handle text UNIQUE NOT NULL CHECK(handle ~ '^[a-z0-9_]{3,24}$'),
 display_name text NOT NULL CHECK(char_length(display_name) BETWEEN 2 AND 40),
 bio text NOT NULL DEFAULT '' CHECK(char_length(bio)<=180),
 is_public boolean NOT NULL DEFAULT false
);
CREATE INDEX IF NOT EXISTS polya_profiles_public_handle ON polya_profiles(handle) WHERE is_public;
CREATE INDEX IF NOT EXISTS polya_reviews_user_approved ON polya_reviews(user_id,updated DESC) WHERE status='approved';
`

type authWindow struct {
	minute int64
	count  int
}
type postgresStore struct {
	db        *sql.DB
	admin     *reviewStore
	authSlots chan struct{}
	mu        sync.Mutex
	attempts  map[string]authWindow
}

func (p *postgresStore) allowAuth(remote string) bool {
	host, _, err := net.SplitHostPort(remote)
	if err != nil {
		host = remote
	}
	now := time.Now().Unix() / 60
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(p.attempts) > 5000 {
		for k, v := range p.attempts {
			if v.minute != now {
				delete(p.attempts, k)
			}
		}
	}
	w := p.attempts[host]
	if w.minute != now {
		w = authWindow{minute: now}
	}
	if w.count >= 20 || len(p.attempts) >= 6000 {
		return false
	}
	w.count++
	p.attempts[host] = w
	return true
}
func openPostgres(ctx context.Context, dsn, admin string) (*postgresStore, error) {
	db, err := sql.Open("postgres", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(10)
	db.SetMaxIdleConns(4)
	db.SetConnMaxLifetime(30 * time.Minute)
	if err = db.PingContext(ctx); err != nil {
		db.Close()
		return nil, err
	}
	if _, err = db.ExecContext(ctx, schemaSQL); err != nil {
		db.Close()
		return nil, err
	}
	a, _ := newReviewStore("", admin)
	p := &postgresStore{db: db, admin: a, authSlots: make(chan struct{}, 4), attempts: make(map[string]authWindow)}
	if err := p.initCommunity(ctx); err != nil {
		db.Close()
		return nil, err
	}
	return p, nil
}
func randomHex(n int) string { b := make([]byte, n); rand.Read(b); return hex.EncodeToString(b) }
func hashPassword(password string, salt []byte) []byte {
	key, err := pbkdf2.Key(sha256.New, password, salt, 600000, 32)
	if err != nil {
		panic(err)
	}
	return key
}

var emailPattern = regexp.MustCompile(`^[^@\s]+@[^@\s]+\.[^@\s]+$`)

func (p *postgresStore) auth(w http.ResponseWriter, r *http.Request, registration bool) {
	if r.Method != http.MethodPost {
		problem(w, 405, "method")
		return
	}
	if !p.allowAuth(r.RemoteAddr) {
		problem(w, 429, "rate_limit")
		return
	}
	var input struct {
		Email    string `json:"email"`
		Password string `json:"password"`
	}
	if !decodeReview(w, r, &input) {
		return
	}
	email := strings.ToLower(strings.TrimSpace(input.Email))
	if len(email) > 254 || !emailPattern.MatchString(email) || len(input.Password) < 10 || len(input.Password) > 256 {
		problem(w, 400, "invalid_credentials")
		return
	}
	select {
	case p.authSlots <- struct{}{}:
		defer func() { <-p.authSlots }()
	default:
		problem(w, 429, "busy")
		return
	}
	ctx := r.Context()
	var id string
	var salt, hash []byte
	if registration {
		id = randomHex(16)
		salt = make([]byte, 16)
		rand.Read(salt)
		hash = hashPassword(input.Password, salt)
		_, err := p.db.ExecContext(ctx, "INSERT INTO polya_users(id,email,salt,password_hash) VALUES($1,$2,$3,$4)", id, email, salt, hash)
		if err != nil {
			var pe *pq.Error
			if errors.As(err, &pe) && pe.Code == "23505" {
				problem(w, 409, "email_exists")
			} else {
				problem(w, 500, "database_error")
			}
			return
		}
	} else {
		err := p.db.QueryRowContext(ctx, "SELECT id,salt,password_hash FROM polya_users WHERE email=$1", email).Scan(&id, &salt, &hash)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			problem(w, 500, "database_error")
			return
		}
		if err != nil {
			salt = make([]byte, 16)
			hash = make([]byte, 32)
		}
		candidate := hashPassword(input.Password, salt)
		if subtle.ConstantTimeCompare(candidate, hash) != 1 || id == "" {
			problem(w, 401, "invalid_credentials")
			return
		}
	}
	token := randomHex(32)
	digest := sha256.Sum256([]byte(token))
	_, err := p.db.ExecContext(ctx, "INSERT INTO polya_sessions(token_hash,user_id,expires_at) VALUES($1,$2,now()+interval '30 days')", digest[:], id)
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, map[string]string{"token": token, "user_id": id, "email": email})
}
func sessionDigest(r *http.Request) ([32]byte, bool) {
	raw := r.Header.Get("Authorization")
	if !strings.HasPrefix(raw, "Bearer ") || len(raw) != 71 {
		return [32]byte{}, false
	}
	return sha256.Sum256([]byte(strings.TrimPrefix(raw, "Bearer "))), true
}
func (p *postgresStore) user(r *http.Request) string {
	digest, ok := sessionDigest(r)
	if !ok {
		return ""
	}
	var id string
	if p.db.QueryRowContext(r.Context(), "SELECT user_id FROM polya_sessions WHERE token_hash=$1 AND expires_at>now()", digest[:]).Scan(&id) != nil {
		return ""
	}
	return id
}
func (p *postgresStore) logout(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		problem(w, 405, "method")
		return
	}
	digest, ok := sessionDigest(r)
	if !ok {
		problem(w, 401, "unauthorized")
		return
	}
	if _, err := p.db.ExecContext(r.Context(), "DELETE FROM polya_sessions WHERE token_hash=$1", digest[:]); err != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, map[string]bool{"ok": true})
}

const reviewColumns = "id,book_id,book_title,book_author,title,body,rating,spoilers,status,revision,updated,reason"

type scanner interface{ Scan(...any) error }

func scanReview(row scanner) (reviewRecord, error) {
	var r reviewRecord
	err := row.Scan(&r.ID, &r.BookID, &r.BookTitle, &r.BookAuthor, &r.Title, &r.Body, &r.Rating, &r.Spoilers, &r.Status, &r.Revision, &r.Updated, &r.Reason)
	r.Read = true
	return r, err
}
func (p *postgresStore) list(w http.ResponseWriter, r *http.Request, filter string, args ...any) {
	rows, err := p.db.QueryContext(r.Context(), "SELECT "+reviewColumns+" FROM polya_reviews WHERE "+filter+" ORDER BY updated DESC LIMIT 1000", args...)
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	defer rows.Close()
	records := []reviewRecord{}
	for rows.Next() {
		record, err := scanReview(rows)
		if err != nil {
			problem(w, 500, "database_error")
			return
		}
		records = append(records, record)
	}
	if rows.Err() != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, records)
}
func (p *postgresStore) mine(w http.ResponseWriter, r *http.Request) {
	user := p.user(r)
	if user == "" {
		problem(w, 401, "unauthorized")
		return
	}
	if r.Method == http.MethodGet {
		p.list(w, r, "user_id=$1", user)
		return
	}
	if r.Method != http.MethodPut {
		problem(w, 405, "method")
		return
	}
	var in reviewInput
	if !decodeReview(w, r, &in) {
		return
	}
	in.Title = strings.TrimSpace(in.Title)
	in.Body = strings.TrimSpace(in.Body)
	if !validReview(in) {
		problem(w, 400, "invalid_review")
		return
	}
	// Keep a newly imported book visible to the catalog using the same ID.
	if in.Revision == 0 {
		if err := saveCatalogBook(r.Context(), p.db, Book{ID: in.BookID, Title: in.BookTitle, Author: in.BookAuthor, CoverAuthor: in.BookAuthor}, false, false); err != nil {
			problem(w, 500, "database_error")
			return
		}
	}
	// One atomic statement enforces ownership, revision, and approved immutability.
	var row *sql.Row
	if in.Revision == 0 {
		row = p.db.QueryRowContext(r.Context(), `INSERT INTO polya_reviews(id,user_id,book_id,book_title,book_author,title,body,rating,spoilers,status,revision,updated)
  VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,'pending',1,$10) ON CONFLICT DO NOTHING RETURNING `+reviewColumns,
			in.ID, user, in.BookID, in.BookTitle, in.BookAuthor, in.Title, in.Body, in.Rating, in.Spoilers, time.Now().UnixMilli())
	} else {
		row = p.db.QueryRowContext(r.Context(), `UPDATE polya_reviews SET title=$1,body=$2,rating=$3,spoilers=$4,status='pending',revision=revision+1,updated=$5,reason=''
  WHERE id=$6 AND user_id=$7 AND book_id=$8 AND revision=$9 AND status<>'approved' RETURNING `+reviewColumns,
			in.Title, in.Body, in.Rating, in.Spoilers, time.Now().UnixMilli(), in.ID, user, in.BookID, in.Revision)
	}
	record, err := scanReview(row)
	if errors.Is(err, sql.ErrNoRows) {
		problem(w, 409, "stale_locked_or_duplicate")
		return
	}
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, record)
}
func (p *postgresStore) moderate(w http.ResponseWriter, r *http.Request) {
	if !p.admin.isAdmin(r) {
		problem(w, 401, "unauthorized")
		return
	}
	if r.Method == http.MethodGet {
		p.list(w, r, "status='pending'")
		return
	}
	if r.Method != http.MethodPost {
		problem(w, 405, "method")
		return
	}
	var in struct {
		ID       string `json:"id"`
		Revision int    `json:"revision"`
		Decision string `json:"decision"`
		Reason   string `json:"reason"`
	}
	if !decodeReview(w, r, &in) {
		return
	}
	if !reviewIDPattern.MatchString(in.ID) || (in.Decision != "approved" && in.Decision != "rejected") || len([]rune(in.Reason)) > 300 || (in.Decision == "rejected" && strings.TrimSpace(in.Reason) == "") {
		problem(w, 400, "invalid_decision")
		return
	}
	row := p.db.QueryRowContext(r.Context(), `UPDATE polya_reviews SET status=$1,reason=$2,revision=revision+1,updated=$3 WHERE id=$4 AND revision=$5 AND status='pending' RETURNING `+reviewColumns,
		in.Decision, strings.TrimSpace(in.Reason), time.Now().UnixMilli(), in.ID, in.Revision)
	record, err := scanReview(row)
	if errors.Is(err, sql.ErrNoRows) {
		problem(w, 409, "stale_revision")
		return
	}
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, record)
}
func (p *postgresStore) register(mux *http.ServeMux) {
	mux.HandleFunc("/v1/auth/register", func(w http.ResponseWriter, r *http.Request) { p.auth(w, r, true) })
	mux.HandleFunc("/v1/auth/login", func(w http.ResponseWriter, r *http.Request) { p.auth(w, r, false) })
	mux.HandleFunc("/v1/auth/logout", p.logout)
	mux.HandleFunc("/v1/reviews/mine", p.mine)
	mux.HandleFunc("/v1/reviews/published", p.publishedReviews)
	mux.HandleFunc("/v1/profiles/me", p.myProfile)
	mux.HandleFunc("/v1/profiles", p.findProfiles)
	mux.HandleFunc("/v1/profiles/", p.publicProfile)
	mux.HandleFunc("/v1/moderation/reviews", p.moderate)
	p.registerCommunity(mux)
}
