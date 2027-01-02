package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

type reviewRecord struct {
	ID           string `json:"id"`
	BookID       string `json:"book_id"`
	BookTitle    string `json:"book_title"`
	BookAuthor   string `json:"book_author"`
	Title        string `json:"title"`
	Body         string `json:"body"`
	Rating       int    `json:"rating"`
	Spoilers     bool   `json:"spoilers"`
	Read         bool   `json:"read"`
	Status       string `json:"status"`
	Revision     int    `json:"revision"`
	Updated      int64  `json:"updated"`
	Reason       string `json:"reason,omitempty"`
	AuthorID     string `json:"author_id,omitempty"`
	AuthorName   string `json:"author_name,omitempty"`
	AuthorHandle string `json:"author_handle,omitempty"`
}
type reviewInput struct {
	ID         string `json:"id"`
	BookID     string `json:"book_id"`
	BookTitle  string `json:"book_title"`
	BookAuthor string `json:"book_author"`
	Title      string `json:"title"`
	Body       string `json:"body"`
	Rating     int    `json:"rating"`
	Spoilers   bool   `json:"spoilers"`
	Read       bool   `json:"read"`
	Revision   int    `json:"revision"`
}
type reviewStore struct {
	mu           sync.Mutex
	records      map[string]reviewRecord
	path         string
	adminHash    [32]byte
	adminEnabled bool
}

var reviewIDPattern = regexp.MustCompile(`^[a-zA-Z0-9_-]{1,100}$`)

func newReviewStore(path, adminToken string) (*reviewStore, error) {
	s := &reviewStore{records: map[string]reviewRecord{}, path: path, adminHash: sha256.Sum256([]byte(adminToken)), adminEnabled: len(adminToken) >= 24}
	if path == "" {
		return s, nil
	}
	raw, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	if err = json.Unmarshal(raw, &s.records); err != nil {
		return nil, err
	}
	if s.records == nil {
		s.records = map[string]reviewRecord{}
	}
	return s, nil
}

// Atomic replacement: keep the previous state if the durable write fails.
func (s *reviewStore) persist(records map[string]reviewRecord) error {
	if s.path == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0700); err != nil {
		return err
	}
	b, err := json.Marshal(records)
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(s.path), ".reviews-*.tmp")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if _, err = f.Write(b); err != nil {
		_ = f.Close()
		return err
	}
	if err = f.Sync(); err != nil {
		_ = f.Close()
		return err
	}
	if err = f.Close(); err != nil {
		return err
	}
	return os.Rename(f.Name(), s.path)
}
func (s *reviewStore) replace(r reviewRecord) error {
	next := make(map[string]reviewRecord, len(s.records)+1)
	for id, v := range s.records {
		next[id] = v
	}
	next[r.ID] = r
	if err := s.persist(next); err != nil {
		return err
	}
	s.records = next
	return nil
}
func (s *reviewStore) list(status string) []reviewRecord {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]reviewRecord, 0)
	for _, r := range s.records {
		if status == "" || r.Status == status {
			out = append(out, r)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Updated > out[j].Updated })
	return out
}
func decodeReview(w http.ResponseWriter, r *http.Request, target any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 16384)
	defer r.Body.Close()
	dec := json.NewDecoder(r.Body)
	dec.DisallowUnknownFields()
	if dec.Decode(target) != nil || dec.Decode(new(any)) != io.EOF {
		problem(w, 400, "invalid_request")
		return false
	}
	return true
}
func validReview(in reviewInput) bool {
	return reviewIDPattern.MatchString(in.ID) && reviewIDPattern.MatchString(in.BookID) &&
		bounded(in.BookTitle, 200) && utf8.RuneCountInString(in.BookAuthor) <= 160 && bounded(in.Title, 120) &&
		bounded(in.Body, 2000) && in.Rating >= 0 && in.Rating <= 100 && in.Revision >= 0 && in.Read
}
func (s *reviewStore) put(w http.ResponseWriter, r *http.Request) {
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
	s.mu.Lock()
	defer s.mu.Unlock()
	old, exists := s.records[in.ID]
	if exists {
		if old.Status == "approved" {
			problem(w, 409, "locked")
			return
		}
		if old.BookID != in.BookID || old.Revision != in.Revision {
			problem(w, 409, "stale_revision")
			return
		}
	} else {
		if in.Revision != 0 {
			problem(w, 409, "stale_revision")
			return
		}
		for _, v := range s.records {
			if v.BookID == in.BookID {
				problem(w, 409, "duplicate_book")
				return
			}
		}
		if len(s.records) >= 5000 {
			problem(w, 429, "queue_full")
			return
		}
	}
	rec := reviewRecord{ID: in.ID, BookID: in.BookID, BookTitle: in.BookTitle, BookAuthor: in.BookAuthor, Title: in.Title, Body: in.Body, Rating: in.Rating, Spoilers: in.Spoilers, Read: true, Status: "pending", Revision: in.Revision + 1, Updated: time.Now().UnixMilli()}
	if err := s.replace(rec); err != nil {
		problem(w, 500, "storage_error")
		return
	}
	respond(w, 200, rec)
}
func (s *reviewStore) isAdmin(r *http.Request) bool {
	if !s.adminEnabled {
		return false
	}
	auth := r.Header.Get("Authorization")
	if !strings.HasPrefix(auth, "Bearer ") {
		return false
	}
	hash := sha256.Sum256([]byte(strings.TrimPrefix(auth, "Bearer ")))
	return subtle.ConstantTimeCompare(hash[:], s.adminHash[:]) == 1
}
func (s *reviewStore) moderate(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID       string `json:"id"`
		Revision int    `json:"revision"`
		Decision string `json:"decision"`
		Reason   string `json:"reason"`
	}
	if !decodeReview(w, r, &in) {
		return
	}
	if !reviewIDPattern.MatchString(in.ID) || (in.Decision != "approved" && in.Decision != "rejected") || utf8.RuneCountInString(in.Reason) > 300 || (in.Decision == "rejected" && strings.TrimSpace(in.Reason) == "") {
		problem(w, 400, "invalid_decision")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	rec, ok := s.records[in.ID]
	if !ok {
		problem(w, 404, "not_found")
		return
	}
	if rec.Status != "pending" || rec.Revision != in.Revision {
		problem(w, 409, "stale_revision")
		return
	}
	rec.Status = in.Decision
	rec.Revision++
	rec.Updated = time.Now().UnixMilli()
	rec.Reason = strings.TrimSpace(in.Reason)
	if err := s.replace(rec); err != nil {
		problem(w, 500, "storage_error")
		return
	}
	respond(w, 200, rec)
}
func (s *reviewStore) register(mux *http.ServeMux, readerAuth func(*http.Request) bool) {
	mux.HandleFunc("/v1/reviews/mine", func(w http.ResponseWriter, r *http.Request) {
		if !readerAuth(r) {
			problem(w, 401, "unauthorized")
			return
		}
		switch r.Method {
		case http.MethodGet:
			respond(w, 200, s.list(""))
		case http.MethodPut:
			s.put(w, r)
		default:
			problem(w, 405, "method")
		}
	})
	mux.HandleFunc("/v1/reviews/published", func(w http.ResponseWriter, r *http.Request) {
		if !readerAuth(r) {
			problem(w, 401, "unauthorized")
			return
		}
		if r.Method != http.MethodGet {
			problem(w, 405, "method")
			return
		}
		respond(w, 200, s.list("approved"))
	})
	mux.HandleFunc("/v1/moderation/reviews", func(w http.ResponseWriter, r *http.Request) {
		if !s.isAdmin(r) {
			problem(w, 401, "unauthorized")
			return
		}
		switch r.Method {
		case http.MethodGet:
			respond(w, 200, s.list("pending"))
		case http.MethodPost:
			s.moderate(w, r)
		default:
			problem(w, 405, "method")
		}
	})
}
