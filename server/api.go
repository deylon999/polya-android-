package main

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var userIDPattern = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,80}$`)

type Server struct {
	store      *Store
	adminToken string
	mux        *http.ServeMux
}

func NewServer(store *Store, adminToken string) *Server {
	if adminToken == "" {
		adminToken = "polya-admin-dev"
	}
	s := &Server{store: store, adminToken: adminToken, mux: http.NewServeMux()}
	s.routes()
	return s
}

func (s *Server) Handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		defer func() {
			if rec := recover(); rec != nil {
				log.Printf("panic: %v", rec)
				writeError(w, http.StatusInternalServerError, "internal server error")
			}
		}()
		s.mux.ServeHTTP(w, r)
	})
}

func (s *Server) routes() {
	s.mux.HandleFunc("GET /healthz", s.handleHealth)
	s.registerAPI(s.mux)
}

// registerAPI mounts the JSON /api endpoints on an existing mux so the
// community backend can share a server with the /v1 dictionary, account and
// review endpoints.
func (s *Server) registerAPI(mux *http.ServeMux) {
	s.mux = mux
	mux.HandleFunc("GET /api/catalog", s.handleCatalog)
	mux.HandleFunc("GET /api/books/{id}", s.handleBook)
	mux.HandleFunc("GET /api/reviews", s.handleReviews)
	mux.HandleFunc("GET /api/reviews/mine", s.handleMyReviews)
	mux.HandleFunc("POST /api/reviews", s.handleSubmitReview)
	mux.HandleFunc("GET /api/reviews/{id}/comments", s.handleComments)
	mux.HandleFunc("POST /api/reviews/{id}/comments", s.handleAddComment)
	mux.HandleFunc("POST /api/reviews/{id}/like", s.handleLike)
	mux.HandleFunc("POST /api/ratings", s.handleRating)
	mux.HandleFunc("GET /api/users/{id}", s.handleUserProfile)
	mux.HandleFunc("POST /api/users/{id}/follow", s.handleFollow)
	mux.HandleFunc("GET /api/subscriptions", s.handleSubscriptions)
	mux.HandleFunc("GET /api/feed", s.handleFeed)
	mux.HandleFunc("GET /api/recommendations", s.handleRecommendations)
	mux.HandleFunc("GET /api/sync", s.handleGetSync)
	mux.HandleFunc("POST /api/sync", s.handleSync)

	mux.HandleFunc("GET /api/admin/reviews", s.admin(s.handleAdminReviews))
	mux.HandleFunc("POST /api/admin/reviews/{id}/approve", s.admin(s.handleApprove))
	mux.HandleFunc("POST /api/admin/reviews/{id}/reject", s.admin(s.handleReject))
	mux.HandleFunc("POST /api/admin/books", s.admin(s.handleAdminBook))
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"status": "ok", "time": time.Now().UnixMilli()})
}

func (s *Server) handleCatalog(w http.ResponseWriter, r *http.Request) {
	items := s.store.Catalog()
	q := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
	if q != "" {
		filtered := items[:0]
		for _, b := range items {
			haystack := strings.ToLower(b.Title + " " + b.Author + " " + strings.Join(b.Genres, " ") + " " + b.Description)
			if strings.Contains(haystack, q) {
				filtered = append(filtered, b)
			}
		}
		items = filtered
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *Server) handleBook(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	book, ok := s.store.Book(id)
	if !ok {
		writeError(w, http.StatusNotFound, "book not found")
		return
	}
	viewer, _ := optionalUser(r)
	resp := map[string]any{"book": book, "reviews": s.store.ListReviews(id, "popular", viewer)}
	if viewer != "" {
		resp["userRating"] = s.store.UserRating(viewer, id)
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleReviews(w http.ResponseWriter, r *http.Request) {
	sortBy := r.URL.Query().Get("sort")
	if sortBy != "new" {
		sortBy = "popular"
	}
	viewer, _ := optionalUser(r)
	items := s.store.ListReviews(r.URL.Query().Get("bookId"), sortBy, viewer)
	writeJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *Server) handleComments(w http.ResponseWriter, r *http.Request) {
	items, err := s.store.ListComments(r.PathValue("id"))
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *Server) handleAddComment(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	var input AddCommentInput
	if !decodeJSON(w, r, &input) {
		return
	}
	comment, review, err := s.store.AddComment(userID, r.PathValue("id"), input)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"comment": comment, "review": review})
}

func (s *Server) handleLike(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	var input struct {
		Liked bool `json:"liked"`
	}
	if !decodeJSON(w, r, &input) {
		return
	}
	review, err := s.store.SetReviewLike(userID, r.PathValue("id"), input.Liked)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	liked := review.Liked != nil && *review.Liked
	writeJSON(w, http.StatusOK, map[string]any{
		"reviewId": review.ID,
		"likes":    review.Likes,
		"liked":    liked,
	})
}

func (s *Server) handleUserProfile(w http.ResponseWriter, r *http.Request) {
	viewer, _ := optionalUser(r)
	profile, err := s.store.Profile(viewer, r.PathValue("id"))
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, profile)
}

func (s *Server) handleFollow(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	var input struct {
		Follow bool `json:"follow"`
	}
	if !decodeJSON(w, r, &input) {
		return
	}
	profile, err := s.store.SetFollow(userID, r.PathValue("id"), input.Follow)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, profile)
}

func (s *Server) handleSubscriptions(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": s.store.Subscriptions(userID)})
}

func (s *Server) handleFeed(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	sortBy := r.URL.Query().Get("sort")
	if sortBy != "new" {
		sortBy = "popular"
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": s.store.Feed(userID, sortBy)})
}

func (s *Server) handleMyReviews(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": s.store.ListUserReviews(userID)})
}

func (s *Server) handleSubmitReview(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	var input SubmitReviewInput
	if !decodeJSON(w, r, &input) {
		return
	}
	review, rating, err := s.store.SubmitReview(userID, input)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"review": review, "rating": rating})
}

func (s *Server) handleRating(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	var input struct {
		BookID string `json:"bookId"`
		Value  int    `json:"value"`
	}
	if !decodeJSON(w, r, &input) {
		return
	}
	summary, err := s.store.UpsertRating(userID, input.BookID, input.Value)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, summary)
}

func (s *Server) handleRecommendations(w http.ResponseWriter, r *http.Request) {
	userID, _ := optionalUser(r)
	limit := 10
	if raw := r.URL.Query().Get("limit"); raw != "" {
		if v, err := strconv.Atoi(raw); err == nil {
			limit = v
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": s.store.Recommendations(userID, limit)})
}

func (s *Server) handleGetSync(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	writeJSON(w, http.StatusOK, s.store.UserSync(userID))
}

func (s *Server) handleSync(w http.ResponseWriter, r *http.Request) {
	userID, ok := requireUser(w, r)
	if !ok {
		return
	}
	var req SyncRequest
	if !decodeJSON(w, r, &req) {
		return
	}
	resp, err := s.store.Sync(userID, req.DeviceID, req.Fields)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleAdminReviews(w http.ResponseWriter, r *http.Request) {
	status := r.URL.Query().Get("status")
	if status == "" {
		status = ReviewPending
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": s.store.ListAdminReviews(status)})
}

func (s *Server) handleApprove(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Reason string `json:"reason"`
	}
	// Reason is optional; an empty body is accepted.
	if r.Body != nil && r.ContentLength != 0 {
		if !decodeJSON(w, r, &input) {
			return
		}
	}
	review, err := s.store.ModerateReview(r.PathValue("id"), "approve", input.Reason, "admin")
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"review": review})
}

func (s *Server) handleReject(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Reason string `json:"reason"`
	}
	if r.Body != nil && r.ContentLength != 0 {
		if !decodeJSON(w, r, &input) {
			return
		}
	}
	review, err := s.store.ModerateReview(r.PathValue("id"), "reject", input.Reason, "admin")
	if err != nil {
		writeDomainError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"review": review})
}

func (s *Server) handleAdminBook(w http.ResponseWriter, r *http.Request) {
	var input Book
	if !decodeJSON(w, r, &input) {
		return
	}
	book, created, err := s.store.UpsertBook(input)
	if err != nil {
		writeDomainError(w, err)
		return
	}
	status := http.StatusOK
	if created {
		status = http.StatusCreated
	}
	writeJSON(w, status, map[string]any{"book": book, "created": created})
}

func (s *Server) admin(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token := strings.TrimSpace(r.Header.Get("X-Admin-Token"))
		if auth := r.Header.Get("Authorization"); token == "" && strings.HasPrefix(strings.ToLower(auth), "bearer ") {
			token = strings.TrimSpace(auth[7:])
		}
		if len(token) == 0 || subtle.ConstantTimeCompare([]byte(token), []byte(s.adminToken)) != 1 {
			writeError(w, http.StatusUnauthorized, "admin authorization required")
			return
		}
		next(w, r)
	}
}

func optionalUser(r *http.Request) (string, bool) {
	id := strings.TrimSpace(r.Header.Get("X-User-Id"))
	if id == "" || !userIDPattern.MatchString(id) {
		return "", false
	}
	return id, true
}

func requireUser(w http.ResponseWriter, r *http.Request) (string, bool) {
	id, ok := optionalUser(r)
	if !ok {
		writeError(w, http.StatusBadRequest, "X-User-Id header is required")
		return "", false
	}
	return id, true
}

func decodeJSON(w http.ResponseWriter, r *http.Request, dst any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 2<<20)
	dec := json.NewDecoder(r.Body)
	if err := dec.Decode(dst); err != nil {
		if errors.Is(err, io.EOF) {
			writeError(w, http.StatusBadRequest, "request body is required")
		} else {
			writeError(w, http.StatusBadRequest, "invalid JSON body")
		}
		return false
	}
	if err := dec.Decode(&struct{}{}); err != io.EOF {
		writeError(w, http.StatusBadRequest, "request body must contain a single JSON object")
		return false
	}
	return true
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(value); err != nil {
		log.Printf("write response: %v", err)
	}
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]any{"error": message})
}

func writeDomainError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, errNotFound):
		writeError(w, http.StatusNotFound, "not found")
	case errors.Is(err, errInvalidInput):
		writeError(w, http.StatusBadRequest, strings.TrimPrefix(err.Error(), errInvalidInput.Error()+": "))
	default:
		log.Printf("internal error: %v", err)
		writeError(w, http.StatusInternalServerError, "internal server error")
	}
}
