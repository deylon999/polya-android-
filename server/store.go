package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"
)

var (
	errNotFound     = errors.New("not found")
	errInvalidInput = errors.New("invalid input")
)

type Store struct {
	mu   sync.RWMutex
	path string
	data *persistedData
	now  func() time.Time
}

func NewStore(path string) (*Store, error) {
	s := &Store{path: path, data: newPersistedData(), now: time.Now}
	if path != "" {
		raw, err := os.ReadFile(path)
		if err == nil {
			var d persistedData
			if err := json.Unmarshal(raw, &d); err != nil {
				return nil, fmt.Errorf("read store: %w", err)
			}
			if d.Books == nil {
				d.Books = map[string]*bookRecord{}
			}
			if d.Reviews == nil {
				d.Reviews = map[string]*Review{}
			}
			if d.Ratings == nil {
				d.Ratings = map[string]map[string]int{}
			}
			if d.Users == nil {
				d.Users = map[string]*userState{}
			}
			if d.Comments == nil {
				d.Comments = map[string][]*Comment{}
			}
			if d.Likes == nil {
				d.Likes = map[string]map[string]bool{}
			}
			if d.Follows == nil {
				d.Follows = map[string]map[string]bool{}
			}
			s.data = &d
			return s, nil
		}
		if !os.IsNotExist(err) {
			return nil, err
		}
	}
	s.seed()
	if err := s.persistLocked(); err != nil {
		return nil, err
	}
	return s, nil
}

func (s *Store) nowUnix() int64 { return s.now().UnixMilli() }

func (s *Store) persistLocked() error {
	if s.path == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o755); err != nil {
		return err
	}
	raw, err := json.MarshalIndent(s.data, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}

// canonicalKey intentionally ignores punctuation, letter case and initials so
// that "Э. М. Ремарк" and "Эрих Мария Ремарк" resolve to the same author.
func canonicalKey(title, author, isbn string) string {
	// ISBN is checked separately during upsert so that a book can still be
	// matched by title+author when only one of the two records has an ISBN.
	_ = isbn
	return normalizeTitle(title) + "|" + normalizeAuthor(author)
}

func normalizeISBN(raw string) string {
	var b strings.Builder
	for _, r := range strings.ToUpper(raw) {
		if (r >= '0' && r <= '9') || r == 'X' {
			b.WriteRune(r)
		}
	}
	if len(b.String()) < 10 {
		return ""
	}
	return b.String()
}

func normalizeTitle(raw string) string {
	var b strings.Builder
	lastSpace := false
	for _, r := range foldRune(raw) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
			lastSpace = false
		} else if !lastSpace && b.Len() > 0 {
			b.WriteByte(' ')
			lastSpace = true
		}
	}
	return strings.TrimSpace(b.String())
}

func normalizeAuthor(raw string) string {
	tokens := strings.Fields(normalizeTitle(raw))
	if len(tokens) == 0 {
		return ""
	}
	// Surname is the most stable part across "Имя Фамилия", "Фамилия И. О."
	// and names with middle names. Single-word authors are returned as-is.
	return tokens[len(tokens)-1]
}

func foldRune(raw string) string {
	return strings.Map(func(r rune) rune {
		if r == 'ё' || r == 'Ё' {
			return 'е'
		}
		return unicode.ToLower(r)
	}, raw)
}

func (s *Store) seed() {
	now := s.nowUnix()
	s.data = newPersistedData()
	seedBooks := []struct {
		book      Book
		sum       int64
		count     int64
		isbn      string
		createdAt int64
	}{
		{
			book: Book{ID: "rem", Title: "Три товарища", Author: "Эрих Мария Ремарк", CoverAuthor: "Э. М. Ремарк",
				Metadata: "Роман · 1936", Difficulty: "Средняя сложность", Genres: []string{"Классика", "Драма", "Роман"},
				Description: "Трое друзей пытаются найти опору в Германии между войнами. История о любви, дружбе и утрате."},
			sum: 89 * 2078, count: 2078, isbn: "9785213013070",
		},
		{
			book: Book{ID: "sol", Title: "Солярис", Author: "Станислав Лем", CoverAuthor: "Станислав Лем",
				Metadata: "Научная фантастика · 1961", Difficulty: "Средняя сложность", Genres: []string{"Фантастика", "Философия"},
				Description: "Учёные исследуют загадочную планету, которая заставляет их столкнуться с собственными воспоминаниями."},
			sum: 87 * 1285, count: 1285,
		},
		{
			book: Book{ID: "orw", Title: "1984", Author: "Джордж Оруэлл", CoverAuthor: "Джордж Оруэлл",
				Metadata: "Антиутопия · 1949", Difficulty: "Средняя сложность", Genres: []string{"Антиутопия", "Фантастика", "Философия"},
				Description: "В мире тотального контроля Уинстон пытается сохранить право на собственные мысли и сомнения."},
			sum: 89 * 2451, count: 2451, isbn: "9785171189660",
		},
		{
			book: Book{ID: "mst", Title: "Мастер и Маргарита", Author: "Михаил Булгаков", CoverAuthor: "Михаил Булгаков",
				Metadata: "Роман · 1967", Difficulty: "Средняя сложность", Genres: []string{"Классика", "Роман", "Мистика"},
				Description: "Роман о любви, творчестве и свободе, где сатира переплетается с философской притчей."},
			sum: 94 * 3420, count: 3420,
		},
		{
			book: Book{ID: "pre", Title: "Преступление и наказание", Author: "Фёдор Достоевский", CoverAuthor: "Ф. М. Достоевский",
				Metadata: "Классика · 1866", Difficulty: "Высокая сложность", Genres: []string{"Классика", "Драма", "Психология"},
				Description: "История бывшего студента, который пытается проверить границы собственной совести."},
			sum: 92 * 2810, count: 2810,
		},
		{
			book: Book{ID: "lit", Title: "Маленький принц", Author: "Антуан де Сент-Экзюпери", CoverAuthor: "А. де Сент-Экзюпери",
				Metadata: "Философская сказка · 1943", Difficulty: "Лёгкая", Genres: []string{"Философия", "Классика"},
				Description: "Тихая притча о дружбе, ответственности и умении видеть главное."},
			sum: 91 * 4102, count: 4102,
		},
		{
			book: Book{ID: "f451", Title: "451 градус по Фаренгейту", Author: "Рэй Брэдбери", CoverAuthor: "Рэй Брэдбери",
				Metadata: "Антиутопия · 1953", Difficulty: "Средняя сложность", Genres: []string{"Антиутопия", "Фантастика"},
				Description: "Пожарный Гай Монтэг сжигает книги, пока одна встреча не заставляет его усомниться в устройстве мира."},
			sum: 88 * 1930, count: 1930,
		},
		{
			book: Book{ID: "we", Title: "Мы", Author: "Евгений Замятин", CoverAuthor: "Евгений Замятин",
				Metadata: "Антиутопия · 1920", Difficulty: "Средняя сложность", Genres: []string{"Антиутопия", "Фантастика", "Философия"},
				Description: "Город будущего из стекла и чисел, где человек превращён в винтик единого механизма."},
			sum: 85 * 940, count: 940,
		},
		{
			book: Book{ID: "dune", Title: "Дюна", Author: "Фрэнк Герберт", CoverAuthor: "Фрэнк Герберт",
				Metadata: "Научная фантастика · 1965", Difficulty: "Высокая сложность", Genres: []string{"Фантастика", "Философия"},
				Description: "Пустынная планета Арракис, борьба за пряность и взросление наследника великого дома."},
			sum: 90 * 2200, count: 2200,
		},
		{
			book: Book{ID: "sher", Title: "Приключения Шерлока Холмса", Author: "Артур Конан Дойл", CoverAuthor: "Артур Конан Дойл",
				Metadata: "Детектив · 1892", Difficulty: "Лёгкая", Genres: []string{"Детектив", "Классика"},
				Description: "Сборник историй о знаменитом сыщике, который раскрывает дела силой наблюдения и логики."},
			sum: 89 * 1650, count: 1650,
		},
	}
	for i, item := range seedBooks {
		b := item.book
		b.Genres = sortedUnique(b.Genres)
		b.CreatedAt = now - int64(len(seedBooks)-i)*1000
		b.UpdatedAt = b.CreatedAt
		rec := &bookRecord{Book: b, CanonicalKey: canonicalKey(b.Title, b.Author, item.isbn), RatingSum: item.sum, AggregateCount: item.count}
		rec.Book.ISBN = item.isbn
		s.data.Books[b.ID] = rec
		s.data.BookOrder = append(s.data.BookOrder, b.ID)
	}

	seedReviews := []Review{
		{ID: "r1", BookID: "rem", UserID: "alex.s", User: "alex.s", Initials: "АС", Rating: 90,
			Title: "Дружба сильнее времени", Body: "Ремарк не идеализирует героев. Именно поэтому их дружба кажется настоящей.", Likes: 128, Comments: 2, Status: ReviewApproved},
		{ID: "r2", BookID: "sol", UserID: "maria.v", User: "maria.v", Initials: "МВ", Rating: 85,
			Title: "Не про космос, а про нас", Body: "Лем заставляет задуматься: можно ли понять чужой разум, если не понимаешь себя?", Likes: 87, Comments: 1, Status: ReviewApproved},
		{ID: "r3", BookID: "rem", UserID: "maria.v", User: "maria.v", Initials: "МВ", Rating: 95,
			Title: "Тихая сила этой книги", Body: "Ремарк не объясняет, как надо жить. Он показывает, почему важно быть рядом.", Likes: 94, Comments: 1, Status: ReviewApproved},
		{ID: "r4", BookID: "orw", UserID: "alex.s", User: "alex.s", Initials: "АС", Rating: 91,
			Title: "Свобода начинается с мысли", Body: "Книга о цене правды и способности оставаться собой.", Likes: 41, Comments: 1, Status: ReviewApproved},
		{ID: "p1", BookID: "mst", UserID: "ivan.p", User: "ivan.p", Initials: "ИП", Rating: 96,
			Title: "Рукописи не горят", Body: "Роман, в котором каждое слово работает на главную мысль о свободе творчества.", Likes: 0, Comments: 0, Status: ReviewPending},
		{ID: "p2", BookID: "dune", UserID: "lena.k", User: "lena.k", Initials: "ЛК", Rating: 93,
			Title: "Больше чем космоопера", Body: "Экология, религия и политика сплетены в очень стройный мир.", Likes: 0, Comments: 0, Status: ReviewPending},
	}
	for i, r := range seedReviews {
		rv := r
		rv.CreatedAt = now - int64(len(seedReviews)-i)*3600_000
		rv.UpdatedAt = rv.CreatedAt
		if rv.Status == ReviewApproved {
			rv.ModeratedAt = rv.CreatedAt
			rv.ModeratedBy = "seed"
		}
		s.data.Reviews[rv.ID] = &rv
		s.data.ReviewOrder = append(s.data.ReviewOrder, rv.ID)
	}

	seedComments := []Comment{
		{ID: "c1", ReviewID: "r1", UserID: "maria.v", User: "maria.v", Initials: "МВ",
			Body: "Согласна: дружба здесь важнее любых событий."},
		{ID: "c2", ReviewID: "r1", UserID: "ivan.p", User: "ivan.p", Initials: "ИП",
			Body: "Перечитываю каждый год и каждый раз нахожу что-то новое."},
		{ID: "c3", ReviewID: "r2", UserID: "alex.s", User: "alex.s", Initials: "АС",
			Body: "Тоже увидел здесь прежде всего историю о человеке."},
		{ID: "c4", ReviewID: "r3", UserID: "lena.k", User: "lena.k", Initials: "ЛК",
			Body: "Очень точная формулировка."},
		{ID: "c5", ReviewID: "r4", UserID: "maria.v", User: "maria.v", Initials: "МВ",
			Body: "Мысль — последняя свобода, да."},
	}
	for i := range seedComments {
		c := seedComments[i]
		c.CreatedAt = now - int64(len(seedComments)-i)*900_000
		c.UpdatedAt = c.CreatedAt
		s.data.Comments[c.ReviewID] = append(s.data.Comments[c.ReviewID], &c)
	}
}

// reviewViewLocked returns a copy safe to serialize: the comment counter is
// derived from the stored comments and the per-viewer liked flag is filled in.
func (s *Store) reviewViewLocked(r *Review, viewerID string) Review {
	copy := *r
	copy.Comments = len(s.data.Comments[r.ID])
	copy.Liked = nil
	if viewerID != "" {
		liked := s.data.Likes[r.ID][viewerID]
		copy.Liked = &liked
	}
	return copy
}

func (s *Store) reviewsCountLocked(bookID string) int {
	count := 0
	for _, r := range s.data.Reviews {
		if r.BookID == bookID && r.Status == ReviewApproved {
			count++
		}
	}
	return count
}

// UpsertBook adds a catalog entry or merges it into an existing duplicate.
// Duplicate detection uses ISBN first, then a normalized title + author key.
func (s *Store) UpsertBook(input Book) (Book, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	input.Title = strings.TrimSpace(input.Title)
	input.Author = strings.TrimSpace(input.Author)
	if input.Title == "" || input.Author == "" {
		return Book{}, false, fmt.Errorf("%w: title and author are required", errInvalidInput)
	}
	if len([]rune(input.Title)) > 300 || len([]rune(input.Author)) > 200 {
		return Book{}, false, fmt.Errorf("%w: book metadata is too long", errInvalidInput)
	}
	if input.ID == "" {
		input.ID = newID("book")
	}
	if _, exists := s.data.Books[input.ID]; exists {
		return Book{}, false, fmt.Errorf("%w: book id already exists", errInvalidInput)
	}
	key := canonicalKey(input.Title, input.Author, input.ISBN)
	if key == "|" {
		return Book{}, false, fmt.Errorf("%w: title and author are required", errInvalidInput)
	}
	for _, id := range s.data.BookOrder {
		existing := s.data.Books[id]
		if existing == nil {
			continue
		}
		sameISBN := normalizeISBN(input.ISBN) != "" && normalizeISBN(input.ISBN) == normalizeISBN(existing.ISBN)
		if existing.CanonicalKey == key || sameISBN {
			mergeBook(existing, input)
			existing.UpdatedAt = s.nowUnix()
			if err := s.persistLocked(); err != nil {
				return Book{}, false, err
			}
			return existing.public(s.reviewsCountLocked(existing.ID)), false, nil
		}
	}

	input.Genres = sortedUnique(input.Genres)
	input.ISBN = normalizeISBN(input.ISBN)
	now := s.nowUnix()
	input.CreatedAt = now
	input.UpdatedAt = now
	rec := &bookRecord{Book: input, CanonicalKey: key}
	s.data.Books[input.ID] = rec
	s.data.BookOrder = append(s.data.BookOrder, input.ID)
	if err := s.persistLocked(); err != nil {
		return Book{}, false, err
	}
	return rec.public(0), true, nil
}

func mergeBook(dst *bookRecord, src Book) {
	if src.Description != "" {
		dst.Description = src.Description
	}
	if src.Metadata != "" {
		dst.Metadata = src.Metadata
	}
	if src.Difficulty != "" {
		dst.Difficulty = src.Difficulty
	}
	if src.CoverAuthor != "" {
		dst.CoverAuthor = src.CoverAuthor
	}
	if src.CoverAuthor == "" && dst.CoverAuthor == "" {
		dst.CoverAuthor = dst.Author
	}
	dst.Genres = sortedUnique(append(dst.Genres, src.Genres...))
}

func (s *Store) Catalog() []Book {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]Book, 0, len(s.data.BookOrder))
	for _, id := range s.data.BookOrder {
		if rec := s.data.Books[id]; rec != nil {
			out = append(out, rec.public(s.reviewsCountLocked(id)))
		}
	}
	return out
}

func (s *Store) Book(id string) (Book, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	rec := s.data.Books[id]
	if rec == nil {
		return Book{}, false
	}
	return rec.public(s.reviewsCountLocked(id)), true
}

func (s *Store) BookExists(id string) bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.data.Books[id] != nil
}

func (s *Store) ListReviews(bookID, sortBy, viewerID string) []Review {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]Review, 0)
	for _, id := range s.data.ReviewOrder {
		r := s.data.Reviews[id]
		if r == nil || r.Status != ReviewApproved {
			continue
		}
		if bookID != "" && r.BookID != bookID {
			continue
		}
		out = append(out, s.reviewViewLocked(r, viewerID))
	}
	if sortBy == "new" {
		sortReviews(out, func(a, b Review) bool { return a.CreatedAt > b.CreatedAt })
	} else {
		sortReviews(out, func(a, b Review) bool {
			if a.Likes != b.Likes {
				return a.Likes > b.Likes
			}
			return a.CreatedAt > b.CreatedAt
		})
	}
	return out
}

// ListUserReviews returns every review authored by userID regardless of
// moderation status, so the client can show review progress.
func (s *Store) ListUserReviews(userID string) []Review {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]Review, 0)
	for _, id := range s.data.ReviewOrder {
		r := s.data.Reviews[id]
		if r == nil || r.UserID != userID {
			continue
		}
		out = append(out, s.reviewViewLocked(r, userID))
	}
	sortReviews(out, func(a, b Review) bool { return a.CreatedAt > b.CreatedAt })
	return out
}

// sortReviews is a tiny wrapper to keep sorting deterministic.
func sortReviews(items []Review, less func(a, b Review) bool) {
	for i := 1; i < len(items); i++ {
		for j := i; j > 0 && less(items[j], items[j-1]); j-- {
			items[j], items[j-1] = items[j-1], items[j]
		}
	}
}

func (s *Store) ListAdminReviews(status string) []Review {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]Review, 0)
	for _, id := range s.data.ReviewOrder {
		r := s.data.Reviews[id]
		if r == nil {
			continue
		}
		if status != "" && status != "all" && r.Status != status {
			continue
		}
		out = append(out, s.reviewViewLocked(r, ""))
	}
	sortReviews(out, func(a, b Review) bool { return a.CreatedAt > b.CreatedAt })
	return out
}

type SubmitReviewInput struct {
	BookID   string `json:"bookId"`
	User     string `json:"user"`
	Initials string `json:"initials"`
	Rating   int    `json:"rating"`
	Title    string `json:"title"`
	Body     string `json:"body"`
	Spoilers bool   `json:"spoilers"`
}

func (s *Store) SubmitReview(userID string, input SubmitReviewInput) (Review, RatingSummary, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if userID == "" {
		return Review{}, RatingSummary{}, fmt.Errorf("%w: user id is required", errInvalidInput)
	}
	if s.data.Books[input.BookID] == nil {
		return Review{}, RatingSummary{}, errNotFound
	}
	input.Title = strings.TrimSpace(input.Title)
	input.Body = strings.TrimSpace(input.Body)
	if input.Title == "" || input.Body == "" {
		return Review{}, RatingSummary{}, fmt.Errorf("%w: title and body are required", errInvalidInput)
	}
	if len([]rune(input.Title)) > 120 || len([]rune(input.Body)) > 2000 {
		return Review{}, RatingSummary{}, fmt.Errorf("%w: review is too long", errInvalidInput)
	}
	if input.Rating < 0 || input.Rating > 100 {
		return Review{}, RatingSummary{}, fmt.Errorf("%w: rating must be between 0 and 100", errInvalidInput)
	}
	user := strings.TrimSpace(input.User)
	if user == "" {
		user = userID
	}
	if len([]rune(user)) > 80 {
		user = string([]rune(user)[:80])
	}
	initials := strings.TrimSpace(input.Initials)
	if initials == "" {
		initials = "Я"
	}
	if len([]rune(initials)) > 4 {
		initials = string([]rune(initials)[:4])
	}
	now := s.nowUnix()
	review := &Review{
		ID: newID("rev"), BookID: input.BookID, UserID: userID, User: user, Initials: initials,
		Rating: input.Rating, Title: input.Title, Body: input.Body, Spoilers: input.Spoilers,
		Status: ReviewPending, CreatedAt: now, UpdatedAt: now,
	}
	s.data.Reviews[review.ID] = review
	s.data.ReviewOrder = append(s.data.ReviewOrder, review.ID)
	summary := s.upsertRatingLocked(userID, input.BookID, input.Rating)
	if err := s.persistLocked(); err != nil {
		return Review{}, RatingSummary{}, err
	}
	return s.reviewViewLocked(review, userID), summary, nil
}

func (s *Store) ModerateReview(id, action, reason, admin string) (Review, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	r := s.data.Reviews[id]
	if r == nil {
		return Review{}, errNotFound
	}
	switch action {
	case "approve":
		r.Status = ReviewApproved
		r.Moderation = strings.TrimSpace(reason)
	case "reject":
		r.Status = ReviewRejected
		r.Moderation = strings.TrimSpace(reason)
		if r.Moderation == "" {
			r.Moderation = "Не соответствует правилам сообщества"
		}
	default:
		return Review{}, fmt.Errorf("%w: unknown moderation action", errInvalidInput)
	}
	if len([]rune(r.Moderation)) > 500 {
		r.Moderation = string([]rune(r.Moderation)[:500])
	}
	r.ModeratedBy = admin
	r.ModeratedAt = s.nowUnix()
	r.UpdatedAt = r.ModeratedAt
	if err := s.persistLocked(); err != nil {
		return Review{}, err
	}
	return s.reviewViewLocked(r, ""), nil
}

func initialsForName(name string) string {
	parts := strings.FieldsFunc(name, func(r rune) bool { return !unicode.IsLetter(r) })
	var b strings.Builder
	for _, p := range parts {
		for _, r := range p {
			b.WriteString(strings.ToUpper(string(r)))
			break
		}
		if b.Len() >= 4 {
			break
		}
	}
	if b.Len() == 0 {
		return "Я"
	}
	runes := []rune(b.String())
	if len(runes) > 4 {
		runes = runes[:4]
	}
	return string(runes)
}

// setLikeLocked applies an idempotent like state and reports whether anything
// changed. It is shared by the HTTP endpoint and sync reconciliation.
func (s *Store) setLikeLocked(userID, reviewID string, liked bool) bool {
	r := s.data.Reviews[reviewID]
	if r == nil || r.Status != ReviewApproved || userID == "" {
		return false
	}
	current := s.data.Likes[reviewID][userID]
	if current == liked {
		return false
	}
	if liked {
		if s.data.Likes[reviewID] == nil {
			s.data.Likes[reviewID] = map[string]bool{}
		}
		s.data.Likes[reviewID][userID] = true
		r.Likes++
	} else {
		delete(s.data.Likes[reviewID], userID)
		if r.Likes > 0 {
			r.Likes--
		}
	}
	return true
}

func (s *Store) SetReviewLike(userID, reviewID string, liked bool) (Review, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if userID == "" {
		return Review{}, fmt.Errorf("%w: user id is required", errInvalidInput)
	}
	r := s.data.Reviews[reviewID]
	if r == nil || r.Status != ReviewApproved {
		return Review{}, errNotFound
	}
	if s.setLikeLocked(userID, reviewID, liked) {
		if err := s.persistLocked(); err != nil {
			return Review{}, err
		}
	}
	return s.reviewViewLocked(r, userID), nil
}

func (s *Store) ListComments(reviewID string) ([]Comment, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	r := s.data.Reviews[reviewID]
	if r == nil || r.Status != ReviewApproved {
		return nil, errNotFound
	}
	src := s.data.Comments[reviewID]
	out := make([]Comment, 0, len(src))
	for _, c := range src {
		out = append(out, *c)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].CreatedAt < out[j].CreatedAt })
	return out, nil
}

type AddCommentInput struct {
	User     string `json:"user"`
	Initials string `json:"initials"`
	Body     string `json:"body"`
}

func (s *Store) AddComment(userID, reviewID string, input AddCommentInput) (Comment, Review, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if userID == "" {
		return Comment{}, Review{}, fmt.Errorf("%w: user id is required", errInvalidInput)
	}
	r := s.data.Reviews[reviewID]
	if r == nil || r.Status != ReviewApproved {
		return Comment{}, Review{}, errNotFound
	}
	body := strings.TrimSpace(input.Body)
	if body == "" {
		return Comment{}, Review{}, fmt.Errorf("%w: comment body is required", errInvalidInput)
	}
	if len([]rune(body)) > 1000 {
		return Comment{}, Review{}, fmt.Errorf("%w: comment is too long", errInvalidInput)
	}
	user := strings.TrimSpace(input.User)
	if user == "" {
		user = userID
	}
	if len([]rune(user)) > 80 {
		user = string([]rune(user)[:80])
	}
	initials := strings.TrimSpace(input.Initials)
	if initials == "" {
		initials = initialsForName(user)
	}
	if len([]rune(initials)) > 4 {
		initials = string([]rune(initials)[:4])
	}
	now := s.nowUnix()
	comment := &Comment{
		ID: newID("cmt"), ReviewID: reviewID, UserID: userID, User: user,
		Initials: initials, Body: body, CreatedAt: now, UpdatedAt: now,
	}
	s.data.Comments[reviewID] = append(s.data.Comments[reviewID], comment)
	r.UpdatedAt = now
	if err := s.persistLocked(); err != nil {
		return Comment{}, Review{}, err
	}
	return *comment, s.reviewViewLocked(r, userID), nil
}

func (s *Store) userExistsLocked(userID string) bool {
	if userID == "" {
		return false
	}
	if s.data.Users[userID] != nil {
		return true
	}
	for _, r := range s.data.Reviews {
		if r.UserID == userID {
			return true
		}
	}
	for _, list := range s.data.Comments {
		for _, c := range list {
			if c.UserID == userID {
				return true
			}
		}
	}
	return false
}

func (s *Store) setFollowLocked(followerID, targetID string, follow bool) bool {
	if followerID == "" || targetID == "" || followerID == targetID || len(targetID) > 80 {
		return false
	}
	current := s.data.Follows[followerID][targetID]
	if current == follow {
		return false
	}
	if follow {
		if s.data.Follows[followerID] == nil {
			s.data.Follows[followerID] = map[string]bool{}
		}
		s.data.Follows[followerID][targetID] = true
	} else {
		delete(s.data.Follows[followerID], targetID)
		if len(s.data.Follows[followerID]) == 0 {
			delete(s.data.Follows, followerID)
		}
	}
	return true
}

func (s *Store) profileLocked(viewerID, targetID string) UserProfile {
	p := UserProfile{ID: targetID, Name: targetID, Initials: initialsForName(targetID)}
	latestAt := int64(-1)
	for _, r := range s.data.Reviews {
		if r.UserID != targetID {
			continue
		}
		p.ReviewsCount++
		if r.CreatedAt > latestAt {
			latestAt = r.CreatedAt
			p.Name = r.User
			if r.Initials != "" {
				p.Initials = r.Initials
			}
		}
	}
	if p.Name == targetID {
		for _, list := range s.data.Comments {
			for _, c := range list {
				if c.UserID != targetID || c.CreatedAt <= latestAt {
					continue
				}
				latestAt = c.CreatedAt
				p.Name = c.User
				if c.Initials != "" {
					p.Initials = c.Initials
				}
			}
		}
	}
	for follower, set := range s.data.Follows {
		if set[targetID] {
			p.FollowersCount++
		}
		if viewerID != "" && viewerID != targetID && follower == viewerID {
			p.IsFollowing = set[targetID]
		}
	}
	p.FollowingCount = len(s.data.Follows[targetID])
	return p
}

func (s *Store) Profile(viewerID, targetID string) (UserProfile, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if !s.userExistsLocked(targetID) {
		return UserProfile{}, errNotFound
	}
	return s.profileLocked(viewerID, targetID), nil
}

func (s *Store) SetFollow(followerID, targetID string, follow bool) (UserProfile, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if followerID == "" {
		return UserProfile{}, fmt.Errorf("%w: user id is required", errInvalidInput)
	}
	if targetID == "" || followerID == targetID {
		return UserProfile{}, fmt.Errorf("%w: cannot follow this user", errInvalidInput)
	}
	if !s.userExistsLocked(targetID) {
		return UserProfile{}, errNotFound
	}
	if s.setFollowLocked(followerID, targetID, follow) {
		if err := s.persistLocked(); err != nil {
			return UserProfile{}, err
		}
	}
	return s.profileLocked(followerID, targetID), nil
}

func (s *Store) Subscriptions(viewerID string) []UserProfile {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]UserProfile, 0)
	if viewerID == "" {
		return out
	}
	for targetID := range s.data.Follows[viewerID] {
		p := s.profileLocked(viewerID, targetID)
		p.IsFollowing = true
		out = append(out, p)
	}
	sort.SliceStable(out, func(i, j int) bool {
		ni, nj := strings.ToLower(out[i].Name), strings.ToLower(out[j].Name)
		if ni != nj {
			return ni < nj
		}
		return out[i].ID < out[j].ID
	})
	return out
}

// Feed returns approved reviews authored by users followed by viewerID.
func (s *Store) Feed(viewerID, sortBy string) []Review {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]Review, 0)
	followed := s.data.Follows[viewerID]
	if len(followed) == 0 {
		return out
	}
	for _, id := range s.data.ReviewOrder {
		r := s.data.Reviews[id]
		if r == nil || r.Status != ReviewApproved || !followed[r.UserID] {
			continue
		}
		out = append(out, s.reviewViewLocked(r, viewerID))
	}
	if sortBy == "new" {
		sortReviews(out, func(a, b Review) bool { return a.CreatedAt > b.CreatedAt })
	} else {
		sortReviews(out, func(a, b Review) bool {
			if a.Likes != b.Likes {
				return a.Likes > b.Likes
			}
			return a.CreatedAt > b.CreatedAt
		})
	}
	return out
}

// reconcileRelationsLocked applies likes and follows encoded as LWW sync
// fields. It is idempotent, so retries never double-count.
func (s *Store) reconcileRelationsLocked(userID string, state *userState) bool {
	changed := false
	for key, field := range state.Fields {
		switch {
		case strings.HasPrefix(key, "like."):
			if s.setLikeLocked(userID, strings.TrimPrefix(key, "like."), field.Value == "1") {
				changed = true
			}
		case strings.HasPrefix(key, "follow."):
			if s.setFollowLocked(userID, strings.TrimPrefix(key, "follow."), field.Value == "1") {
				changed = true
			}
		}
	}
	return changed
}

func (s *Store) UpsertRating(userID, bookID string, value int) (RatingSummary, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if userID == "" {
		return RatingSummary{}, fmt.Errorf("%w: user id is required", errInvalidInput)
	}
	if s.data.Books[bookID] == nil {
		return RatingSummary{}, errNotFound
	}
	if value < 0 || value > 100 {
		return RatingSummary{}, fmt.Errorf("%w: rating must be between 0 and 100", errInvalidInput)
	}
	summary := s.upsertRatingLocked(userID, bookID, value)
	if err := s.persistLocked(); err != nil {
		return RatingSummary{}, err
	}
	return summary, nil
}

func (s *Store) upsertRatingLocked(userID, bookID string, value int) RatingSummary {
	rec := s.data.Books[bookID]
	byBook := s.data.Ratings[userID]
	if byBook == nil {
		byBook = map[string]int{}
		s.data.Ratings[userID] = byBook
	}
	if old, ok := byBook[bookID]; ok {
		rec.RatingSum += int64(value - old)
	} else {
		rec.RatingSum += int64(value)
		rec.AggregateCount++
	}
	byBook[bookID] = value
	rec.UpdatedAt = s.nowUnix()
	avg := 0
	if rec.AggregateCount > 0 {
		avg = int((rec.RatingSum + rec.AggregateCount/2) / rec.AggregateCount)
	}
	return RatingSummary{BookID: bookID, RatingTenths: avg, RatingsCount: int(rec.AggregateCount), UserValue: intPtr(value)}
}

func (s *Store) UserRating(userID, bookID string) *int {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if byBook := s.data.Ratings[userID]; byBook != nil {
		if v, ok := byBook[bookID]; ok {
			return intPtr(v)
		}
	}
	return nil
}

func (s *Store) Sync(userID, deviceID string, incoming map[string]SyncField) (SyncResponse, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if userID == "" {
		return SyncResponse{}, fmt.Errorf("%w: user id is required", errInvalidInput)
	}
	if len(incoming) > 10000 {
		return SyncResponse{}, fmt.Errorf("%w: too many sync fields", errInvalidInput)
	}
	state := s.data.Users[userID]
	if state == nil {
		state = &userState{Fields: map[string]SyncField{}}
		s.data.Users[userID] = state
	}
	now := s.nowUnix()
	changed := false
	for key, field := range incoming {
		if key == "" || len(key) > 256 || len(field.Value) > 65536 {
			return SyncResponse{}, fmt.Errorf("%w: invalid sync field", errInvalidInput)
		}
		if field.Device == "" {
			field.Device = deviceID
		}
		if len(field.Device) > 128 {
			field.Device = field.Device[:128]
		}
		existing, ok := state.Fields[key]
		if !ok || syncFieldWins(field, existing) {
			field.Updated = now
			state.Fields[key] = field
			changed = true
		}
	}
	if s.reconcileRelationsLocked(userID, state) {
		changed = true
	}
	if changed {
		state.Revision++
		if err := s.persistLocked(); err != nil {
			return SyncResponse{}, err
		}
	}
	copyFields := make(map[string]SyncField, len(state.Fields))
	for k, v := range state.Fields {
		copyFields[k] = v
	}
	return SyncResponse{UserID: userID, Revision: state.Revision, Fields: copyFields, ServerTime: now}, nil
}

func (s *Store) UserSync(userID string) SyncResponse {
	s.mu.RLock()
	defer s.mu.RUnlock()
	state := s.data.Users[userID]
	fields := map[string]SyncField{}
	var rev int64
	if state != nil {
		rev = state.Revision
		for k, v := range state.Fields {
			fields[k] = v
		}
	}
	return SyncResponse{UserID: userID, Revision: rev, Fields: fields, ServerTime: s.nowUnix()}
}

func syncFieldWins(incoming, existing SyncField) bool {
	if incoming.Clock != existing.Clock {
		return incoming.Clock > existing.Clock
	}
	if incoming.Device != existing.Device {
		return incoming.Device > existing.Device
	}
	return incoming.Value > existing.Value
}

func (s *Store) UserSyncFields(userID string) map[string]SyncField {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := map[string]SyncField{}
	if state := s.data.Users[userID]; state != nil {
		for k, v := range state.Fields {
			out[k] = v
		}
	}
	return out
}

func newID(prefix string) string {
	b := make([]byte, 10)
	if _, err := rand.Read(b); err != nil {
		return fmt.Sprintf("%s-%d", prefix, time.Now().UnixNano())
	}
	return prefix + "-" + hex.EncodeToString(b)
}
