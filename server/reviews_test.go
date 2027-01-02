package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
)

func TestReviewModerationLifecycle(t *testing.T) {
	path := filepath.Join(t.TempDir(), "reviews.json")
	admin := "admin-long-random-secret-token"
	reader := "reader-long-random-secret-token"
	s, err := newReviewStore(path, admin)
	if err != nil {
		t.Fatal(err)
	}
	svc := newService(&fakeProvider{}, reader)
	h := svc.routes(s)
	call := func(method, path, token, body string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	input := reviewInput{ID: "first", BookID: "rem", BookTitle: "Три товарища", BookAuthor: "Ремарк", Title: "Отзыв", Body: "Очень понравилась книга.", Rating: 92, Read: true}
	put := func() *httptest.ResponseRecorder {
		b, _ := json.Marshal(input)
		return call(http.MethodPut, "/v1/reviews/mine", reader, string(b))
	}
	input.Read = false
	if w := put(); w.Code != 400 {
		t.Fatalf("unread: %d", w.Code)
	}
	input.Read = true
	if w := put(); w.Code != 200 {
		t.Fatalf("create: %d %s", w.Code, w.Body.String())
	}
	if w := call(http.MethodGet, "/v1/reviews/published", reader, ""); w.Body.String() != "[]\n" {
		t.Fatal("pending is public")
	}
	input.Revision = 1
	input.Rating = 85
	if w := put(); w.Code != 200 {
		t.Fatal(w.Code, w.Body.String())
	}
	if w := call(http.MethodPost, "/v1/moderation/reviews", reader, `{"id":"first","revision":2,"decision":"approved","reason":""}`); w.Code != 401 {
		t.Fatal("reader can moderate")
	}
	if w := call(http.MethodPost, "/v1/moderation/reviews", admin, `{"id":"first","revision":1,"decision":"approved","reason":""}`); w.Code != 409 {
		t.Fatal("stale moderation")
	}
	if w := call(http.MethodPost, "/v1/moderation/reviews", admin, `{"id":"first","revision":2,"decision":"approved","reason":""}`); w.Code != 200 {
		t.Fatal(w.Code, w.Body.String())
	}
	input.Revision = 3
	input.Rating = 100
	if w := put(); w.Code != 409 {
		t.Fatal("published score mutable")
	}
	reopened, err := newReviewStore(path, admin)
	if err != nil {
		t.Fatal(err)
	}
	records := reopened.list("approved")
	if len(records) != 1 || records[0].Rating != 85 || records[0].Revision != 3 {
		t.Fatal(records)
	}
}
