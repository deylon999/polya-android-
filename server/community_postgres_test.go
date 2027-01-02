package main

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestCommunityPostgresIdentityAndUnifiedReviews(t *testing.T) {
	dsn := os.Getenv("TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("requires isolated PostgreSQL")
	}
	p, err := openPostgres(context.Background(), dsn, "test-admin-long-distinct-secret")
	if err != nil {
		t.Fatal(err)
	}
	defer p.db.Close()
	svc := newService(&fakeProvider{}, "test-access-token")
	svc.postgres = p
	h := svc.routes()
	call := func(method, path, token, forged string, body any) *httptest.ResponseRecorder {
		var raw []byte
		if body != nil {
			raw, _ = json.Marshal(body)
		}
		r := httptest.NewRequest(method, path, strings.NewReader(string(raw)))
		if token != "" {
			r.Header.Set("Authorization", "Bearer "+token)
		}
		if forged != "" {
			r.Header.Set("X-User-Id", forged)
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	require := func(w *httptest.ResponseRecorder, status int) {
		t.Helper()
		if w.Code != status {
			t.Fatalf("expected %d got %d: %s", status, w.Code, w.Body.String())
		}
	}
	register := func() (string, string) {
		w := call("POST", "/v1/auth/register", "", "", map[string]string{"email": randomHex(12) + "@example.test", "password": "long-test-password"})
		require(w, 200)
		var out map[string]string
		if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
			t.Fatal(err)
		}
		return out["user_id"], out["token"]
	}
	author, a := register()
	reader, b := register()
	t.Cleanup(func() { _, _ = p.db.Exec("DELETE FROM polya_users WHERE id IN ($1,$2)", author, reader) })
	// Old identity header does not grant access even if it names a real user.
	require(call("GET", "/api/sync", "", author, nil), 401)
	require(call("POST", "/api/ratings", "", author, map[string]any{"bookId": "rem", "value": 80}), 401)
	require(call("GET", "/api/admin/reviews", a, "", nil), 403)
	require(call("GET", "/api/users/"+author, "", "", nil), 404)
	require(call("POST", "/api/users/"+author+"/follow", b, "", map[string]bool{"follow": true}), 404)
	profile := profileInput{Handle: "reader_" + randomHex(5), DisplayName: "Настоящий автор", Public: true}
	require(call("PUT", "/v1/profiles/me", a, "", profile), 200)
	id := randomHex(16)
	bookID := "test-" + randomHex(8)
	in := reviewInput{ID: id, BookID: bookID, BookTitle: "Imported test book", BookAuthor: "Test author", Rating: 90, Title: "Review", Body: "Text", Read: true}
	require(call("PUT", "/v1/reviews/mine", a, "", in), 200)
	require(call("GET", "/api/books/"+bookID, "", "", nil), 404)
	require(call("POST", "/api/reviews", a, "", map[string]any{}), 410)
	require(call("POST", "/api/reviews/"+id+"/like", b, "", map[string]bool{"liked": true}), 404)
	if _, err = p.db.Exec("UPDATE polya_users SET is_moderator=true WHERE id=$1", reader); err != nil {
		t.Fatal(err)
	}
	require(call("GET", "/api/admin/reviews", b, "", nil), 200)
	require(call("POST", "/api/admin/reviews/"+id+"/approve", b, "", map[string]int{"revision": 2}), 409)
	require(call("POST", "/api/admin/reviews/"+id+"/approve", b, "", map[string]int{"revision": 1}), 200)
	require(call("GET", "/api/books/"+bookID, "", "", nil), 200)
	require(call("POST", "/api/admin/reviews/"+id+"/reject", b, "", map[string]any{"revision": 2, "reason": "too late"}), 409)
	w := call("GET", "/v1/reviews/published", "", "", nil)
	require(w, 200)
	if !strings.Contains(w.Body.String(), id) {
		t.Fatal("v1 cannot see community moderation", w.Body.String())
	}
	w = call("GET", "/api/reviews?bookId="+bookID, b, "", nil)
	require(w, 200)
	if !strings.Contains(w.Body.String(), id) {
		t.Fatal("community cannot see v1 submission", w.Body.String())
	}
	require(call("POST", "/api/ratings", a, "", map[string]any{"bookId": bookID, "value": 10}), 409)
	require(call("POST", "/api/reviews/"+id+"/like", b, author, map[string]bool{"liked": true}), 200)
	require(call("POST", "/api/reviews/"+id+"/like", b, author, map[string]bool{"liked": true}), 200)
	var count int
	if err = p.db.QueryRow("SELECT count(*) FROM polya_review_likes WHERE review_id=$1 AND user_id=$2", id, reader).Scan(&count); err != nil || count != 1 {
		t.Fatal("like identity or idempotency", count, err)
	}
	comment := map[string]string{"clientId": "retry-1", "body": "Nice book", "user": "Fake author"}
	w = call("POST", "/api/reviews/"+id+"/comments", b, author, comment)
	require(w, 201)
	if strings.Contains(w.Body.String(), "Fake author") || strings.Contains(w.Body.String(), reader) {
		t.Fatal("client identity or private profile leaked")
	}
	require(call("POST", "/api/reviews/"+id+"/comments", b, author, comment), 201)
	if err = p.db.QueryRow("SELECT count(*) FROM polya_comments WHERE review_id=$1", id).Scan(&count); err != nil || count != 1 {
		t.Fatal("duplicate comments", count, err)
	}
	require(call("POST", "/api/users/"+author+"/follow", b, "", map[string]bool{"follow": true}), 200)
	w = call("GET", "/api/feed", b, "", nil)
	require(w, 200)
	if !strings.Contains(w.Body.String(), id) {
		t.Fatal("follow feed", w.Body.String())
	}
	profile.Public = false
	require(call("PUT", "/v1/profiles/me", a, "", profile), 200)
	require(call("GET", "/api/users/"+author, "", "", nil), 404)
	w = call("GET", "/api/feed", b, "", nil)
	require(w, 200)
	if strings.Contains(w.Body.String(), id) {
		t.Fatal("private follow feed")
	}
	w = call("GET", "/api/reviews?bookId="+bookID, "", "", nil)
	require(w, 200)
	if strings.Contains(w.Body.String(), author) {
		t.Fatal("private author leaked")
	}
	fields := SyncRequest{DeviceID: "device-1", Fields: map[string]SyncField{"want.rem": {Value: "1", Clock: time.Now().UnixMilli()}}}
	require(call("POST", "/api/sync", b, author, fields), 200)
	w = call("GET", "/api/sync", a, reader, nil)
	require(w, 200)
	if strings.Contains(w.Body.String(), "want.rem") {
		t.Fatal("forged header leaked reader sync data")
	}
	fields.Fields["draft.fake"] = SyncField{Value: "approved", Clock: time.Now().UnixMilli()}
	require(call("POST", "/api/sync", b, "", fields), 400)
	fields.Fields = map[string]SyncField{"want.rem": {Value: "0", Clock: time.Now().Add(24 * time.Hour).UnixMilli()}}
	require(call("POST", "/api/sync", b, "", fields), 400)
	require(call("POST", "/v1/auth/logout", b, "", nil), 200)
	require(call("GET", "/api/sync", b, "", nil), 401)
	// Archive is durable and idempotent, fake legacy identities are not promoted.
	legacy := filepath.Join(t.TempDir(), "legacy.json")
	payload := []byte(`{"books":{},"users":{"spoofed":{"fields":{"want.rem":{"value":"1"}}}}}`)
	if err = os.WriteFile(legacy, payload, 0600); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		if err = p.archiveLegacy(context.Background(), "community", legacy); err != nil {
			t.Fatal(err)
		}
	}
	if err = p.db.QueryRow("SELECT count(*) FROM polya_legacy_archive WHERE source='community' AND payload=$1", payload).Scan(&count); err != nil || count != 1 {
		t.Fatal("archive not idempotent", count, err)
	}
}

func TestSyncFieldValidation(t *testing.T) {
	now := time.Now().UnixMilli()
	for _, key := range []string{"draft.x", "is_moderator", "user.id", "review.status"} {
		if validSyncField(key, SyncField{Value: "1", Clock: now}, now) {
			t.Fatalf("allowed %s", key)
		}
	}
	if !validSyncField("pos.rem", SyncField{Value: "1|2|3|400", Clock: now}, now) {
		t.Fatal("valid progress rejected")
	}
}
