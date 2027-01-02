package main

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
)

func TestPostgresAccountAndModeration(t *testing.T) {
	dsn := os.Getenv("TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("requires isolated test PostgreSQL")
	}
	admin := "test-admin-long-random-token"
	p, err := openPostgres(context.Background(), dsn, admin)
	if err != nil {
		t.Fatal(err)
	}
	defer p.db.Close()
	svc := newService(&fakeProvider{}, "legacy-test-token")
	svc.postgres = p
	h := svc.routes()
	call := func(method, path, token, body string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	account := func(email string) string {
		b, _ := json.Marshal(map[string]string{"email": email, "password": "example-long-password"})
		w := call("POST", "/v1/auth/register", "", string(b))
		if w.Code != 200 {
			t.Fatal(w.Code, w.Body.String())
		}
		var result map[string]string
		json.Unmarshal(w.Body.Bytes(), &result)
		if result["token"] == "" {
			t.Fatal("missing token")
		}
		login := call("POST", "/v1/auth/login", "", string(b))
		if login.Code != 200 {
			t.Fatal(login.Code, login.Body.String())
		}
		return result["token"]
	}
	a, b := account(randomHex(8)+"@example.test"), account(randomHex(8)+"@example.test")
	// Profiles are opt-in, and only the owner may modify them.
	w := call("GET", "/v1/profiles/me", a, "")
	if w.Code != 200 {
		t.Fatal(w.Code, w.Body.String())
	}
	var own profileRecord
	if json.Unmarshal(w.Body.Bytes(), &own) != nil || own.ID == "" || own.Public {
		t.Fatal("new profile must start private", w.Body.String())
	}
	if w := call("GET", "/v1/profiles/"+own.ID, "", ""); w.Code != 404 {
		t.Fatal("private profile exposed", w.Code)
	}
	handle := "reader_" + randomHex(5)
	profileBody, _ := json.Marshal(profileInput{Handle: handle, DisplayName: "Читатель", Bio: "Люблю книги", Public: true})
	if w := call("PUT", "/v1/profiles/me", "", string(profileBody)); w.Code != 401 {
		t.Fatal("anonymous edit", w.Code)
	}
	if w := call("PUT", "/v1/profiles/me", a, string(profileBody)); w.Code != 200 {
		t.Fatal("profile save", w.Code, w.Body.String())
	}
	if w := call("PUT", "/v1/profiles/me", b, string(profileBody)); w.Code != 409 {
		t.Fatal("duplicate nick", w.Code)
	}
	if w := call("GET", "/v1/profiles?q="+handle, "", ""); w.Code != 200 || !strings.Contains(w.Body.String(), own.ID) || strings.Contains(w.Body.String(), "email") {
		t.Fatal("public search", w.Code, w.Body.String())
	}
	id := randomHex(16)
	input := reviewInput{ID: id, BookID: "rem", BookTitle: "Три товарища", BookAuthor: "Ремарк", Title: "Отзыв", Body: "Прочитано.", Rating: 92, Read: true}
	put := func(token string) *httptest.ResponseRecorder {
		raw, _ := json.Marshal(input)
		return call("PUT", "/v1/reviews/mine", token, string(raw))
	}
	input.Read = false
	if w := put(a); w.Code != 400 {
		t.Fatal(w.Code)
	}
	input.Read = true
	if w := put(a); w.Code != 200 {
		t.Fatal(w.Code, w.Body.String())
	}
	input.ID = randomHex(16)
	if w := put(a); w.Code != 409 {
		t.Fatal("duplicate review for the same book", w.Code)
	}
	input.ID = id
	if w := call("GET", "/v1/profiles/"+own.ID, "", ""); w.Code != 200 || strings.Contains(w.Body.String(), id) {
		t.Fatal("private pending review in profile", w.Code, w.Body.String())
	}
	if w := call("GET", "/v1/reviews/mine", b, ""); w.Body.String() != "[]\n" {
		t.Fatal("foreign private review accessible")
	}
	input.Revision = 1
	input.Rating = 81
	if w := put(b); w.Code != 409 {
		t.Fatal("foreign edit", w.Code)
	}
	if w := put(a); w.Code != 200 {
		t.Fatal(w.Code, w.Body.String())
	}
	moderate := func(token string, revision int) *httptest.ResponseRecorder {
		raw, _ := json.Marshal(map[string]any{"id": id, "revision": revision, "decision": "approved", "reason": ""})
		return call("POST", "/v1/moderation/reviews", token, string(raw))
	}
	if w := moderate(a, 2); w.Code != 401 {
		t.Fatal("reader can moderate", w.Code)
	}
	if w := moderate(admin, 1); w.Code != 409 {
		t.Fatal("stale revision", w.Code)
	}
	if w := moderate(admin, 2); w.Code != 200 {
		t.Fatal(w.Code, w.Body.String())
	}
	input.Revision = 3
	input.Rating = 100
	if w := put(a); w.Code != 409 {
		t.Fatal("approved edit", w.Code)
	}
	if w := call("GET", "/v1/reviews/published", "", ""); w.Code != 200 || !strings.Contains(w.Body.String(), id) {
		t.Fatal(w.Code, w.Body.String())
	}
	w = call("GET", "/v1/profiles/"+own.ID, "", "")
	var public profileDetail
	if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &public) != nil || public.ReviewCount != 1 || public.AverageRating != 81 || len(public.Reviews) != 1 || public.Reviews[0].ID != id {
		t.Fatal("public stats/reviews", w.Code, w.Body.String())
	}
	if w := call("GET", "/v1/reviews/published", "", ""); w.Code != 200 || !strings.Contains(w.Body.String(), own.ID) {
		t.Fatal("public author missing")
	}
	privateBody, _ := json.Marshal(profileInput{Handle: handle, DisplayName: "Читатель", Public: false})
	if w := call("PUT", "/v1/profiles/me", a, string(privateBody)); w.Code != 200 {
		t.Fatal(w.Code)
	}
	if w := call("GET", "/v1/profiles/"+own.ID, "", ""); w.Code != 404 {
		t.Fatal("hidden profile remains public", w.Code)
	}
	if w := call("GET", "/v1/profiles?q="+handle, "", ""); w.Code != 200 || strings.Contains(w.Body.String(), own.ID) {
		t.Fatal("hidden profile remains searchable", w.Body.String())
	}
	if w := call("GET", "/v1/reviews/published", "", ""); w.Code != 200 || strings.Contains(w.Body.String(), own.ID) || !strings.Contains(w.Body.String(), id) {
		t.Fatal("hidden author remains exposed", w.Body.String())
	}
	if w := call("POST", "/v1/auth/logout", a, "{}"); w.Code != 200 {
		t.Fatal(w.Code)
	}
	if w := call("GET", "/v1/reviews/mine", a, ""); w.Code != 401 {
		t.Fatal("revoked session still valid")
	}
}
