package main

import (
	"database/sql"
	"errors"
	"github.com/lib/pq"
	"net/http"
	"regexp"
	"strings"
	"unicode"
	"unicode/utf8"
)

type profileRecord struct {
	ID            string `json:"id"`
	Handle        string `json:"handle"`
	DisplayName   string `json:"display_name"`
	Bio           string `json:"bio"`
	Public        bool   `json:"public"`
	ReviewCount   int    `json:"review_count"`
	AverageRating int    `json:"average_rating"`
}
type profileInput struct {
	Handle      string `json:"handle"`
	DisplayName string `json:"display_name"`
	Bio         string `json:"bio"`
	Public      bool   `json:"public"`
}
type profileDetail struct {
	profileRecord
	Reviews []reviewRecord `json:"reviews"`
}

var handlePattern = regexp.MustCompile(`^[a-z0-9_]{3,24}$`)
var profileIDPattern = regexp.MustCompile(`^[0-9a-f]{32}$`)

func cleanProfile(in *profileInput) bool {
	in.Handle = strings.ToLower(strings.TrimSpace(in.Handle))
	in.DisplayName = strings.TrimSpace(in.DisplayName)
	in.Bio = strings.TrimSpace(in.Bio)
	return handlePattern.MatchString(in.Handle) && utf8.RuneCountInString(in.DisplayName) >= 2 && utf8.RuneCountInString(in.DisplayName) <= 40 && utf8.RuneCountInString(in.Bio) <= 180 &&
		strings.IndexFunc(in.DisplayName, unicode.IsControl) == -1 && strings.IndexFunc(in.Bio, unicode.IsControl) == -1
}

const profileSelect = `SELECT pr.user_id,pr.handle,pr.display_name,pr.bio,pr.is_public,stats.count,stats.average
 FROM polya_profiles pr
 CROSS JOIN LATERAL (SELECT count(*) AS count,COALESCE(ROUND(AVG(rating))::int,0) AS average FROM polya_reviews WHERE user_id=pr.user_id AND status='approved') stats`

func scanProfile(row scanner) (profileRecord, error) {
	var out profileRecord
	err := row.Scan(&out.ID, &out.Handle, &out.DisplayName, &out.Bio, &out.Public, &out.ReviewCount, &out.AverageRating)
	return out, err
}
func (p *postgresStore) myProfile(w http.ResponseWriter, r *http.Request) {
	user := p.user(r)
	if user == "" {
		problem(w, 401, "unauthorized")
		return
	}
	if r.Method == http.MethodPut {
		var in profileInput
		if !decodeReview(w, r, &in) {
			return
		}
		if !cleanProfile(&in) {
			problem(w, 400, "invalid_profile")
			return
		}
		_, err := p.db.ExecContext(r.Context(), `INSERT INTO polya_profiles(user_id,handle,display_name,bio,is_public) VALUES($1,$2,$3,$4,$5)
  ON CONFLICT(user_id) DO UPDATE SET handle=excluded.handle,display_name=excluded.display_name,bio=excluded.bio,is_public=excluded.is_public`, user, in.Handle, in.DisplayName, in.Bio, in.Public)
		if err != nil {
			var pe *pq.Error
			if errors.As(err, &pe) && pe.Code == "23505" {
				problem(w, 409, "handle_taken")
			} else {
				problem(w, 500, "database_error")
			}
			return
		}
	} else if r.Method != http.MethodGet {
		problem(w, 405, "method")
		return
	}
	record, err := scanProfile(p.db.QueryRowContext(r.Context(), profileSelect+" WHERE pr.user_id=$1", user))
	if errors.Is(err, sql.ErrNoRows) {
		respond(w, 200, profileRecord{ID: user})
		return
	}
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, record)
}
func (p *postgresStore) findProfiles(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		problem(w, 405, "method")
		return
	}
	query := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
	query = strings.TrimPrefix(query, "@")
	if utf8.RuneCountInString(query) > 60 {
		problem(w, 400, "invalid_query")
		return
	}
	// Literal substring matching, not user-controlled SQL wildcard syntax.
	rows, err := p.db.QueryContext(r.Context(), profileSelect+" WHERE pr.is_public AND (strpos(pr.handle,$1)>0 OR strpos(lower(pr.display_name),$1)>0) ORDER BY pr.handle LIMIT 30", query)
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	defer rows.Close()
	out := []profileRecord{}
	for rows.Next() {
		rec, err := scanProfile(rows)
		if err != nil {
			problem(w, 500, "database_error")
			return
		}
		out = append(out, rec)
	}
	if rows.Err() != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, out)
}
func (p *postgresStore) publicProfile(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		problem(w, 405, "method")
		return
	}
	id := strings.TrimPrefix(r.URL.Path, "/v1/profiles/")
	if !profileIDPattern.MatchString(id) {
		problem(w, 404, "not_found")
		return
	}
	// A consistent snapshot prevents private profile data from being returned if visibility changes between queries.
	tx, err := p.db.BeginTx(r.Context(), &sql.TxOptions{Isolation: sql.LevelRepeatableRead, ReadOnly: true})
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	defer tx.Rollback()
	record, err := scanProfile(tx.QueryRowContext(r.Context(), profileSelect+" WHERE pr.user_id=$1 AND pr.is_public", id))
	if errors.Is(err, sql.ErrNoRows) {
		problem(w, 404, "not_found")
		return
	}
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	rows, err := tx.QueryContext(r.Context(), "SELECT "+reviewColumns+" FROM polya_reviews WHERE user_id=$1 AND status='approved' ORDER BY updated DESC LIMIT 100", id)
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	reviews := []reviewRecord{}
	for rows.Next() {
		rec, err := scanReview(rows)
		if err != nil {
			rows.Close()
			problem(w, 500, "database_error")
			return
		}
		rec.Reason = ""
		reviews = append(reviews, rec)
	}
	err = rows.Err()
	rows.Close()
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	if tx.Commit() != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, profileDetail{record, reviews})
}
func (p *postgresStore) publishedReviews(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		problem(w, 405, "method")
		return
	}
	rows, err := p.db.QueryContext(r.Context(), `SELECT rv.id,rv.book_id,rv.book_title,rv.book_author,rv.title,rv.body,rv.rating,rv.spoilers,rv.status,rv.revision,rv.updated,
 COALESCE(pr.user_id,''),COALESCE(pr.display_name,''),COALESCE(pr.handle,'')
 FROM polya_reviews rv LEFT JOIN polya_profiles pr ON rv.user_id=pr.user_id AND pr.is_public
 WHERE rv.status='approved' ORDER BY rv.updated DESC LIMIT 1000`)
	if err != nil {
		problem(w, 500, "database_error")
		return
	}
	defer rows.Close()
	out := []reviewRecord{}
	for rows.Next() {
		var rec reviewRecord
		if rows.Scan(&rec.ID, &rec.BookID, &rec.BookTitle, &rec.BookAuthor, &rec.Title, &rec.Body, &rec.Rating, &rec.Spoilers, &rec.Status, &rec.Revision, &rec.Updated, &rec.AuthorID, &rec.AuthorName, &rec.AuthorHandle) != nil {
			problem(w, 500, "database_error")
			return
		}
		rec.Read = true
		out = append(out, rec)
	}
	if rows.Err() != nil {
		problem(w, 500, "database_error")
		return
	}
	respond(w, 200, out)
}
