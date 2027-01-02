package main

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

type fakeProvider struct{ calls atomic.Int32 }

func (f *fakeProvider) Explain(_ context.Context, q lookupRequest) (definition, error) {
	f.calls.Add(1)
	return definition{Lemma: "ключ", Sense: "замок", Meaning: "Предмет, которым открывают замок.", Context: "В предложении речь о ключе от двери.", Example: "Я открыл дверь ключом.", VisualKind: "object", VisualBefore: "Ключ в руке", VisualAfter: "Открытая дверь"}, nil
}
func TestLookupAuthorizationAndCache(t *testing.T) {
	f := &fakeProvider{}
	s := newService(f, "test-long-random-access-token")
	h := s.routes()
	call := func(token, body string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodPost, "/v1/words/explain", strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	body := `{"word":"ключом","sentence":"Он открыл дверь ключом."}`
	if w := call("wrong", body); w.Code != 401 {
		t.Fatal(w.Code)
	}
	if w := call("test-long-random-access-token", `{"word":"123","sentence":""}`); w.Code != 400 {
		t.Fatal(w.Code)
	}
	for i := 0; i < 2; i++ {
		w := call("test-long-random-access-token", body)
		if w.Code != 200 {
			t.Fatal(w.Code, w.Body.String())
		}
		var d definition
		if json.Unmarshal(w.Body.Bytes(), &d) != nil || d.Lemma != "ключ" {
			t.Fatal(w.Body.String())
		}
	}
	if f.calls.Load() != 1 {
		t.Fatal("cache should avoid repeated paid calls")
	}
}
func TestProviderContract(t *testing.T) {
	f := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer test" {
			t.Error("wrong credentials")
		}
		var body map[string]any
		if json.NewDecoder(r.Body).Decode(&body) != nil {
			t.Error("invalid provider request")
		}
		if body["store"] != false {
			t.Error("store must be disabled")
		}
		text, _ := json.Marshal(definition{Lemma: "ключ", Sense: "замок", Meaning: "Предмет, которым открывают замок.", Context: "В предложении это ключ от двери.", Example: "Я открыл дверь ключом.", VisualKind: "object", VisualBefore: "Ключ в руке", VisualAfter: "Открытая дверь"})
		_ = json.NewEncoder(w).Encode(map[string]any{"status": "completed", "output": []any{map[string]any{"type": "message", "content": []any{map[string]any{"type": "output_text", "text": string(text)}}}}})
	}))
	defer f.Close()
	p := openAI{"test", "test-model", f.Client(), f.URL}
	d, err := p.Explain(context.Background(), lookupRequest{"ключом", "Он открыл дверь ключом."})
	if err != nil || d.Lemma != "ключ" {
		t.Fatal(d, err)
	}
}
