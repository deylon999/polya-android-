package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
)

const testAdminToken = "test-admin"

func newTestServer(t *testing.T, withFile bool) (*httptest.Server, *Store) {
	t.Helper()
	path := ""
	if withFile {
		path = filepath.Join(t.TempDir(), "data.json")
	}
	store, err := NewStore(path)
	if err != nil {
		t.Fatalf("new store: %v", err)
	}
	srv := httptest.NewServer(NewServer(store, testAdminToken).Handler())
	t.Cleanup(srv.Close)
	return srv, store
}

func requestJSON(t *testing.T, method, url string, body any, headers map[string]string) (*http.Response, []byte) {
	t.Helper()
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			t.Fatalf("marshal: %v", err)
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, url, reader)
	if err != nil {
		t.Fatalf("request: %v", err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("do: %v", err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("read body: %v", err)
	}
	return resp, raw
}

func decodeBody[T any](t *testing.T, raw []byte) T {
	t.Helper()
	var out T
	if err := json.Unmarshal(raw, &out); err != nil {
		t.Fatalf("decode %s: %v", raw, err)
	}
	return out
}

func TestCatalogDeduplicatesNormalizedTitlesAndAuthors(t *testing.T) {
	srv, _ := newTestServer(t, false)

	resp, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/catalog", nil, nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("catalog status %d: %s", resp.StatusCode, raw)
	}
	initial := decodeBody[struct {
		Items []Book `json:"items"`
	}](t, raw)
	if len(initial.Items) != 10 {
		t.Fatalf("expected 10 seeded books, got %d", len(initial.Items))
	}
	seen := map[string]bool{}
	for _, b := range initial.Items {
		key := canonicalKey(b.Title, b.Author, "")
		if seen[key] {
			t.Fatalf("duplicate key in catalog: %s", key)
		}
		seen[key] = true
	}

	// Missing admin token is rejected.
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/books", Book{
		Title: "Три товарища", Author: "Э. М. Ремарк",
	}, nil)
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without admin token, got %d", resp.StatusCode)
	}

	// Same book with punctuation/case/initials differences must merge into rem.
	admin := map[string]string{"X-Admin-Token": testAdminToken}
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/books", Book{
		Title: "  три   ТОВАРИЩА! ", Author: "Э. М. РЕМАРК",
		Description: "Обновлённое описание",
		Genres:      []string{"Классика", "Дружба"},
	}, admin)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("duplicate upsert status %d: %s", resp.StatusCode, raw)
	}
	result := decodeBody[struct {
		Book    Book `json:"book"`
		Created bool `json:"created"`
	}](t, raw)
	if result.Created || result.Book.ID != "rem" {
		t.Fatalf("expected merge into rem, got %+v", result)
	}
	if !strings.Contains(strings.Join(result.Book.Genres, ","), "Дружба") {
		t.Fatalf("genres were not merged: %v", result.Book.Genres)
	}
	if result.Book.RatingsCount != 2078 || result.Book.RatingTenths == nil || *result.Book.RatingTenths != 89 {
		t.Fatalf("rating aggregate was lost during merge: %+v", result.Book)
	}

	// Same ISBN with a different title also maps to the same item.
	_, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/books", Book{
		Title: "1984 (другое издание)", Author: "Дж. Оруэлл", ISBN: "978-5-17-118966-0",
	}, admin)
	result = decodeBody[struct {
		Book    Book `json:"book"`
		Created bool `json:"created"`
	}](t, raw)
	if result.Created || result.Book.ID != "orw" {
		t.Fatalf("expected ISBN merge into orw, got %+v", result)
	}

	// A genuinely new book is created and catalog still has no duplicates.
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/books", Book{
		Title: "Новая книга", Author: "Новый Автор", Genres: []string{"Тест"},
	}, admin)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create status %d: %s", resp.StatusCode, raw)
	}
	_, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/books", Book{
		Title: "новая книга", Author: "новый автор",
	}, admin)
	result = decodeBody[struct {
		Book    Book `json:"book"`
		Created bool `json:"created"`
	}](t, raw)
	if result.Created {
		t.Fatalf("normalized duplicate should not be created twice")
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/catalog", nil, nil)
	final := decodeBody[struct {
		Items []Book `json:"items"`
	}](t, raw)
	if len(final.Items) != 11 {
		t.Fatalf("expected 11 books after adding one, got %d", len(final.Items))
	}
}

func TestRatingsAggregatePerUserWithoutDoubleCounting(t *testing.T) {
	srv, _ := newTestServer(t, false)
	headers := map[string]string{"X-User-Id": "user-1"}

	post := func(user string, value int) (*http.Response, RatingSummary) {
		resp, raw := requestJSON(t, http.MethodPost, srv.URL+"/api/ratings", map[string]any{
			"bookId": "sol", "value": value,
		}, map[string]string{"X-User-Id": user})
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("rating status %d: %s", resp.StatusCode, raw)
		}
		return resp, decodeBody[RatingSummary](t, raw)
	}

	_, summary := post("user-1", 100)
	if summary.RatingsCount != 1286 {
		t.Fatalf("expected 1286 ratings, got %d", summary.RatingsCount)
	}
	expected := (87*1285 + 100 + 1286/2) / 1286
	if summary.RatingTenths != expected {
		t.Fatalf("expected average %d, got %d", expected, summary.RatingTenths)
	}
	if summary.UserValue == nil || *summary.UserValue != 100 {
		t.Fatalf("userValue missing: %+v", summary)
	}

	// Updating the same user's rating replaces it instead of adding a vote.
	_, updated := post("user-1", 60)
	if updated.RatingsCount != 1286 {
		t.Fatalf("repeat rating must not increase count, got %d", updated.RatingsCount)
	}
	expectedUpdated := (87*1285 + 60 + 1286/2) / 1286
	if updated.RatingTenths != expectedUpdated {
		t.Fatalf("expected updated average %d, got %d", expectedUpdated, updated.RatingTenths)
	}

	// A second user adds a separate vote.
	_, second := post("user-2", 90)
	if second.RatingsCount != 1287 {
		t.Fatalf("expected 1287 ratings, got %d", second.RatingsCount)
	}

	// Catalog reflects the same aggregate.
	_, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/catalog", nil, nil)
	catalog := decodeBody[struct {
		Items []Book `json:"items"`
	}](t, raw)
	var sol *Book
	for i := range catalog.Items {
		if catalog.Items[i].ID == "sol" {
			sol = &catalog.Items[i]
		}
	}
	if sol == nil || sol.RatingsCount != 1287 {
		t.Fatalf("catalog did not update sol rating: %+v", sol)
	}

	// Validation and auth failures.
	resp, _ := requestJSON(t, http.MethodPost, srv.URL+"/api/ratings", map[string]any{"bookId": "sol", "value": 101}, headers)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for rating out of range, got %d", resp.StatusCode)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/ratings", map[string]any{"bookId": "missing", "value": 50}, headers)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for unknown book, got %d", resp.StatusCode)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/ratings", map[string]any{"bookId": "sol", "value": 50}, nil)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 without X-User-Id, got %d", resp.StatusCode)
	}
}

func TestReviewModerationWorkflow(t *testing.T) {
	srv, _ := newTestServer(t, false)
	user := map[string]string{"X-User-Id": "moderation-user"}
	admin := map[string]string{"X-Admin-Token": testAdminToken}

	resp, raw := requestJSON(t, http.MethodPost, srv.URL+"/api/reviews", SubmitReviewInput{
		BookID: "sol", User: "Тестер", Initials: "Т", Rating: 94,
		Title: "Отличная книга", Body: "Очень понравилось.",
	}, user)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("submit review status %d: %s", resp.StatusCode, raw)
	}
	created := decodeBody[struct {
		Review Review        `json:"review"`
		Rating RatingSummary `json:"rating"`
	}](t, raw)
	if created.Review.Status != ReviewPending {
		t.Fatalf("new review must be pending, got %s", created.Review.Status)
	}
	if created.Rating.RatingsCount != 1286 || created.Rating.UserValue == nil || *created.Rating.UserValue != 94 {
		t.Fatalf("review rating was not recorded: %+v", created.Rating)
	}

	// Pending review is not public.
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews?bookId=sol", nil, nil)
	public := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	for _, r := range public.Items {
		if r.ID == created.Review.ID {
			t.Fatalf("pending review leaked into public feed")
		}
	}

	// Admin endpoints require token.
	resp, _ = requestJSON(t, http.MethodGet, srv.URL+"/api/admin/reviews?status=pending", nil, user)
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for non-admin, got %d", resp.StatusCode)
	}
	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/admin/reviews?status=pending", nil, admin)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("admin queue status %d: %s", resp.StatusCode, raw)
	}
	queue := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	found := false
	for _, r := range queue.Items {
		if r.ID == created.Review.ID {
			found = true
		}
	}
	if !found {
		t.Fatalf("submitted review missing from admin queue")
	}

	// Approve makes it public.
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/reviews/"+created.Review.ID+"/approve", map[string]string{}, admin)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("approve status %d: %s", resp.StatusCode, raw)
	}
	approved := decodeBody[struct {
		Review Review `json:"review"`
	}](t, raw)
	if approved.Review.Status != ReviewApproved || approved.Review.ModeratedBy != "admin" {
		t.Fatalf("unexpected approved review: %+v", approved.Review)
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews?bookId=sol", nil, nil)
	public = decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	found = false
	for _, r := range public.Items {
		if r.ID == created.Review.ID {
			found = true
		}
	}
	if !found {
		t.Fatalf("approved review missing from public feed")
	}

	// Second review rejected with reason disappears from public but stays in admin history.
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/reviews", SubmitReviewInput{
		BookID: "sol", Rating: 20, Title: "Спам", Body: "Ссылка",
	}, user)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("submit second review status %d: %s", resp.StatusCode, raw)
	}
	second := decodeBody[struct {
		Review Review `json:"review"`
	}](t, raw)
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/reviews/"+second.Review.ID+"/reject", map[string]string{
		"reason": "Спам и реклама",
	}, admin)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("reject status %d: %s", resp.StatusCode, raw)
	}
	rejected := decodeBody[struct {
		Review Review `json:"review"`
	}](t, raw)
	if rejected.Review.Status != ReviewRejected || rejected.Review.Moderation != "Спам и реклама" {
		t.Fatalf("unexpected rejected review: %+v", rejected.Review)
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/admin/reviews?status=rejected", nil, admin)
	rejectedQueue := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	if len(rejectedQueue.Items) == 0 || rejectedQueue.Items[0].ID != second.Review.ID {
		t.Fatalf("rejected review missing from moderation history")
	}

	// Validation.
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/reviews", SubmitReviewInput{
		BookID: "sol", Title: " ", Body: " ", Rating: 50,
	}, user)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for empty review, got %d", resp.StatusCode)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/reviews/unknown/approve", nil, admin)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for unknown review, got %d", resp.StatusCode)
	}
}

func TestMyReviewsListsAllStatusesForAuthorOnly(t *testing.T) {
	srv, _ := newTestServer(t, false)
	user := map[string]string{"X-User-Id": "author-1"}
	admin := map[string]string{"X-Admin-Token": testAdminToken}

	resp, raw := requestJSON(t, http.MethodPost, srv.URL+"/api/reviews", SubmitReviewInput{
		BookID: "dune", Rating: 91, Title: "Моя рецензия", Body: "Текст",
	}, user)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("submit status %d: %s", resp.StatusCode, raw)
	}
	created := decodeBody[struct {
		Review Review `json:"review"`
	}](t, raw)
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/admin/reviews/"+created.Review.ID+"/reject", map[string]string{
		"reason": "Недостаточно подробно",
	}, admin)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("reject status %d", resp.StatusCode)
	}

	resp, _ = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews/mine", nil, nil)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 without user header, got %d", resp.StatusCode)
	}
	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews/mine", nil, user)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("mine status %d: %s", resp.StatusCode, raw)
	}
	mine := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	if len(mine.Items) != 1 || mine.Items[0].ID != created.Review.ID || mine.Items[0].Status != ReviewRejected ||
		mine.Items[0].Moderation != "Недостаточно подробно" {
		t.Fatalf("unexpected own reviews: %+v", mine.Items)
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews/mine", nil, map[string]string{"X-User-Id": "other"})
	other := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	if len(other.Items) != 0 {
		t.Fatalf("another user must not see foreign reviews: %+v", other.Items)
	}
}

func TestLikesCommentsFollowsAndFeed(t *testing.T) {
	srv, store := newTestServer(t, true)
	reader := map[string]string{"X-User-Id": "reader-1"}
	other := map[string]string{"X-User-Id": "reader-2"}

	// Seeded review has seeded comments.
	resp, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/reviews/r1/comments", nil, nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("comments status %d: %s", resp.StatusCode, raw)
	}
	seeded := decodeBody[struct {
		Items []Comment `json:"items"`
	}](t, raw)
	if len(seeded.Items) < 2 {
		t.Fatalf("expected seeded comments, got %d", len(seeded.Items))
	}

	// Adding a comment increments the review comment counter.
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/reviews/r1/comments", AddCommentInput{
		User: "Читатель", Initials: "Ч", Body: "  Полезно  ",
	}, reader)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("add comment status %d: %s", resp.StatusCode, raw)
	}
	added := decodeBody[struct {
		Comment Comment `json:"comment"`
		Review  Review  `json:"review"`
	}](t, raw)
	if added.Comment.Body != "Полезно" || added.Comment.UserID != "reader-1" {
		t.Fatalf("unexpected comment: %+v", added.Comment)
	}
	if added.Review.Comments != len(seeded.Items)+1 {
		t.Fatalf("comment counter not updated: %+v", added.Review)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/reviews/r1/comments", AddCommentInput{Body: "   "}, reader)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for empty comment, got %d", resp.StatusCode)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/reviews/r1/comments", AddCommentInput{Body: "x"}, nil)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 without user header, got %d", resp.StatusCode)
	}
	resp, _ = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews/missing/comments", nil, nil)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for unknown review comments, got %d", resp.StatusCode)
	}

	// Like endpoint is idempotent and per-user.
	like := func(headers map[string]string, reviewID string, liked bool) (int, bool) {
		resp, raw := requestJSON(t, http.MethodPost, srv.URL+"/api/reviews/"+reviewID+"/like", map[string]any{"liked": liked}, headers)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("like status %d: %s", resp.StatusCode, raw)
		}
		out := decodeBody[struct {
			Likes int  `json:"likes"`
			Liked bool `json:"liked"`
		}](t, raw)
		return out.Likes, out.Liked
	}
	likes, liked := like(reader, "r1", true)
	if likes != 129 || !liked {
		t.Fatalf("expected 129 likes and liked=true, got %d %v", likes, liked)
	}
	likes, _ = like(reader, "r1", true)
	if likes != 129 {
		t.Fatalf("repeated like was double-counted: %d", likes)
	}
	likes, _ = like(other, "r1", false)
	if likes != 129 {
		t.Fatalf("unlike from a non-liker changed count: %d", likes)
	}
	likes, liked = like(other, "r1", true)
	if likes != 130 || !liked {
		t.Fatalf("second user like failed: %d %v", likes, liked)
	}
	likes, liked = like(reader, "r1", false)
	if likes != 129 || liked {
		t.Fatalf("unlike failed: %d %v", likes, liked)
	}

	// Public feed exposes viewer-specific liked flag and comment count.
	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/reviews?bookId=rem", nil, other)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("reviews status %d: %s", resp.StatusCode, raw)
	}
	public := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	var r1 *Review
	for i := range public.Items {
		if public.Items[i].ID == "r1" {
			r1 = &public.Items[i]
		}
	}
	if r1 == nil || r1.Liked == nil || !*r1.Liked || r1.Likes != 129 || r1.Comments != len(seeded.Items)+1 {
		t.Fatalf("unexpected public review view: %+v", r1)
	}

	// Offline likes arrive through sync and are reconciled idempotently.
	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/sync", SyncRequest{
		DeviceID: "phone",
		Fields:   map[string]SyncField{"like.r2": {Value: "1", Clock: 100}},
	}, reader)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("sync like status %d: %s", resp.StatusCode, raw)
	}
	bookResp, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/books/sol", nil, reader)
	if bookResp.StatusCode != http.StatusOK {
		t.Fatalf("book status %d: %s", bookResp.StatusCode, raw)
	}
	bookView := decodeBody[struct {
		Reviews []Review `json:"reviews"`
	}](t, raw)
	if len(bookView.Reviews) == 0 || bookView.Reviews[0].Likes != 88 || bookView.Reviews[0].Liked == nil || !*bookView.Reviews[0].Liked {
		t.Fatalf("synced like was not applied: %+v", bookView.Reviews)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/sync", SyncRequest{
		DeviceID: "phone",
		Fields:   map[string]SyncField{"like.r2": {Value: "0", Clock: 200}},
	}, reader)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("sync unlike status %d", resp.StatusCode)
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/books/sol", nil, reader)
	bookView = decodeBody[struct {
		Reviews []Review `json:"reviews"`
	}](t, raw)
	if bookView.Reviews[0].Likes != 87 || (bookView.Reviews[0].Liked != nil && *bookView.Reviews[0].Liked) {
		t.Fatalf("synced unlike was not applied: %+v", bookView.Reviews[0])
	}

	// Follows, profile counters, subscriptions and feed.
	follow := func(headers map[string]string, target string, value bool) UserProfile {
		resp, raw := requestJSON(t, http.MethodPost, srv.URL+"/api/users/"+target+"/follow", map[string]any{"follow": value}, headers)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("follow status %d: %s", resp.StatusCode, raw)
		}
		return decodeBody[UserProfile](t, raw)
	}
	alex := follow(reader, "alex.s", true)
	if !alex.IsFollowing || alex.FollowersCount != 1 || alex.ReviewsCount != 2 || alex.Name != "alex.s" {
		t.Fatalf("unexpected follow profile: %+v", alex)
	}
	if again := follow(reader, "alex.s", true); again.FollowersCount != 1 {
		t.Fatalf("repeated follow changed followers count: %+v", again)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/users/reader-1/follow", map[string]any{"follow": true}, reader)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("self-follow must be rejected, got %d", resp.StatusCode)
	}
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/users/nobody/follow", map[string]any{"follow": true}, reader)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for unknown user, got %d", resp.StatusCode)
	}

	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/feed?sort=new", nil, reader)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("feed status %d: %s", resp.StatusCode, raw)
	}
	feed := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	if len(feed.Items) != 2 {
		t.Fatalf("expected 2 reviews from followed author, got %d", len(feed.Items))
	}
	for _, r := range feed.Items {
		if r.UserID != "alex.s" {
			t.Fatalf("foreign review leaked into feed: %+v", r)
		}
	}
	if feed.Items[0].CreatedAt < feed.Items[1].CreatedAt {
		t.Fatalf("new feed is not sorted newest first")
	}
	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/subscriptions", nil, reader)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("subscriptions status %d: %s", resp.StatusCode, raw)
	}
	subs := decodeBody[struct {
		Items []UserProfile `json:"items"`
	}](t, raw)
	if len(subs.Items) != 1 || subs.Items[0].ID != "alex.s" || !subs.Items[0].IsFollowing {
		t.Fatalf("unexpected subscriptions: %+v", subs.Items)
	}
	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/feed", nil, other)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("empty feed status %d: %s", resp.StatusCode, raw)
	}
	if empty := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw); len(empty.Items) != 0 {
		t.Fatalf("feed for non-following user must be empty: %+v", empty.Items)
	}

	// Unfollow removes the author from subscriptions and feed.
	unfollowed := follow(reader, "alex.s", false)
	if unfollowed.IsFollowing || unfollowed.FollowersCount != 0 {
		t.Fatalf("unfollow failed: %+v", unfollowed)
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/feed", nil, reader)
	if feed = decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw); len(feed.Items) != 0 {
		t.Fatalf("feed must be empty after unfollow: %+v", feed.Items)
	}

	// Offline follow arrives through sync.
	resp, _ = requestJSON(t, http.MethodPost, srv.URL+"/api/sync", SyncRequest{
		DeviceID: "phone",
		Fields:   map[string]SyncField{"follow.maria.v": {Value: "1", Clock: 300}},
	}, other)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("sync follow status %d", resp.StatusCode)
	}
	_, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/feed", nil, other)
	otherFeed := decodeBody[struct {
		Items []Review `json:"items"`
	}](t, raw)
	if len(otherFeed.Items) != 2 {
		t.Fatalf("expected synced follow feed with 2 reviews, got %d", len(otherFeed.Items))
	}
	profileResp, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/users/maria.v", nil, other)
	if profileResp.StatusCode != http.StatusOK {
		t.Fatalf("profile status %d: %s", profileResp.StatusCode, raw)
	}
	maria := decodeBody[UserProfile](t, raw)
	if !maria.IsFollowing || maria.FollowersCount != 1 || maria.ReviewsCount != 2 {
		t.Fatalf("unexpected synced profile: %+v", maria)
	}

	// New state survives store reload.
	if _, err := NewStore(store.path); err != nil {
		t.Fatalf("reload store: %v", err)
	}
	reloaded, err := NewStore(store.path)
	if err != nil {
		t.Fatalf("reopen store: %v", err)
	}
	if subs := reloaded.Subscriptions("reader-2"); len(subs) != 1 || subs[0].ID != "maria.v" {
		t.Fatalf("follows were not persisted: %+v", subs)
	}
	comments, err := reloaded.ListComments("r1")
	if err != nil || len(comments) != len(seeded.Items)+1 {
		t.Fatalf("comments were not persisted: %v %+v", err, comments)
	}
}

func TestSyncUsesLastWriteWinsAndIsolatesUsers(t *testing.T) {
	srv, store := newTestServer(t, false)
	alice := map[string]string{"X-User-Id": "alice"}
	bob := map[string]string{"X-User-Id": "bob"}

	post := func(headers map[string]string, device string, fields map[string]SyncField) SyncResponse {
		resp, raw := requestJSON(t, http.MethodPost, srv.URL+"/api/sync", SyncRequest{DeviceID: device, Fields: fields}, headers)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("sync status %d: %s", resp.StatusCode, raw)
		}
		return decodeBody[SyncResponse](t, raw)
	}

	first := post(alice, "device-a", map[string]SyncField{
		"want.sol":   {Value: "1", Clock: 100},
		"pos.rem":    {Value: "0|2|40|250", Clock: 100},
		"word.суета": {Value: "1", Clock: 100},
	})
	if first.Revision != 1 || len(first.Fields) != 3 {
		t.Fatalf("unexpected first sync: %+v", first)
	}

	// Older clock from another device must not overwrite.
	second := post(alice, "device-b", map[string]SyncField{
		"want.sol": {Value: "0", Clock: 50},
		"pos.rem":  {Value: "5|0|0|900", Clock: 200},
	})
	if second.Fields["want.sol"].Value != "1" {
		t.Fatalf("stale write overwrote newer field: %+v", second.Fields["want.sol"])
	}
	if second.Fields["pos.rem"].Value != "5|0|0|900" {
		t.Fatalf("newer write did not win: %+v", second.Fields["pos.rem"])
	}

	// Tombstone with newer clock wins.
	third := post(alice, "device-a", map[string]SyncField{
		"want.sol": {Value: "0", Clock: 300},
	})
	if third.Fields["want.sol"].Value != "0" {
		t.Fatalf("tombstone did not win: %+v", third.Fields["want.sol"])
	}

	// GET returns the same state.
	resp, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/sync", nil, alice)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("get sync status %d: %s", resp.StatusCode, raw)
	}
	fetched := decodeBody[SyncResponse](t, raw)
	if fetched.Fields["want.sol"].Value != "0" || fetched.Fields["pos.rem"].Value != "5|0|0|900" {
		t.Fatalf("unexpected synced state: %+v", fetched)
	}

	// Bob does not see Alice's data.
	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/sync", nil, bob)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("bob sync status %d: %s", resp.StatusCode, raw)
	}
	bobState := decodeBody[SyncResponse](t, raw)
	if len(bobState.Fields) != 0 || bobState.Revision != 0 {
		t.Fatalf("user isolation broken: %+v", bobState)
	}

	// Persistence survives reopening the store.
	if _, err := NewStore(store.path); err != nil {
		t.Fatalf("reload store: %v", err)
	}
}

func TestRecommendationsArePersonalAndExcludeHandledBooks(t *testing.T) {
	srv, _ := newTestServer(t, false)
	user := map[string]string{"X-User-Id": "reader-1"}

	resp, raw := requestJSON(t, http.MethodGet, srv.URL+"/api/recommendations", nil, nil)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("cold recommendations status %d: %s", resp.StatusCode, raw)
	}
	cold := decodeBody[struct {
		Items []Recommendation `json:"items"`
	}](t, raw)
	if len(cold.Items) != 10 || cold.Items[0].Book.ID != "mst" {
		t.Fatalf("unexpected cold-start ranking: %+v", cold.Items)
	}
	for i := 1; i < len(cold.Items); i++ {
		if cold.Items[i].Score > cold.Items[i-1].Score {
			t.Fatalf("recommendations are not sorted by score")
		}
	}

	resp, raw = requestJSON(t, http.MethodPost, srv.URL+"/api/sync", SyncRequest{
		DeviceID: "phone",
		Fields: map[string]SyncField{
			"finished.rem": {Value: "1", Clock: 100},
			"rating.sol":   {Value: "95", Clock: 100},
			"want.orw":     {Value: "1", Clock: 100},
			"like.r4":      {Value: "1", Clock: 100},
		},
	}, user)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("sync status %d: %s", resp.StatusCode, raw)
	}

	resp, raw = requestJSON(t, http.MethodGet, srv.URL+"/api/recommendations?limit=4", nil, user)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("personal recommendations status %d: %s", resp.StatusCode, raw)
	}
	personal := decodeBody[struct {
		Items []Recommendation `json:"items"`
	}](t, raw)
	if len(personal.Items) != 4 {
		t.Fatalf("expected 4 recommendations, got %d", len(personal.Items))
	}
	excluded := map[string]bool{"rem": true, "sol": true, "orw": true}
	topMatchesInterest := false
	interestGenres := map[string]bool{"Фантастика": true, "Философия": true, "Антиутопия": true,
		"Классика": true, "Драма": true, "Роман": true}
	for i, rec := range personal.Items {
		if excluded[rec.Book.ID] {
			t.Fatalf("handled book %s was recommended", rec.Book.ID)
		}
		if i > 0 && rec.Score > personal.Items[i-1].Score {
			t.Fatalf("ranking is not sorted")
		}
		if rec.Reason == "" {
			t.Fatalf("recommendation %s has no explanation", rec.Book.ID)
		}
		if i == 0 {
			for _, g := range rec.Book.Genres {
				if interestGenres[g] {
					topMatchesInterest = true
				}
			}
		}
	}
	if !topMatchesInterest {
		t.Fatalf("top recommendation does not match inferred interests: %+v", personal.Items[0])
	}
	if !strings.Contains(personal.Items[0].Reason, "вам") && !strings.Contains(personal.Items[0].Reason, "вас") && !strings.Contains(personal.Items[0].Reason, "Похоже") {
		t.Fatalf("explanation is not personal: %q", personal.Items[0].Reason)
	}
}
