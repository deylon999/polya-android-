package main

import (
	"math"
	"sort"
	"strconv"
	"strings"
)

type affinity struct {
	weight map[string]float64
	source map[string]string // genre -> title of the book that contributed it
}

// Recommendations computes a transparent content-based ranking from synced
// user signals: ratings, finished/reading/wanted books and liked reviews.
func (s *Store) Recommendations(userID string, limit int) []Recommendation {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if limit <= 0 || limit > 50 {
		limit = 10
	}
	fields := map[string]SyncField{}
	if state := s.data.Users[userID]; state != nil {
		for k, v := range state.Fields {
			fields[k] = v
		}
	}

	excluded := map[string]bool{}
	readingProgress := map[string]float64{}
	aff := affinity{weight: map[string]float64{}, source: map[string]string{}}

	addGenres := func(bookID string, delta float64) {
		rec := s.data.Books[bookID]
		if rec == nil || delta == 0 {
			return
		}
		for _, g := range rec.Genres {
			aff.weight[g] += delta
			if delta > 0 {
				if old, ok := aff.weight[g]; !ok || delta >= 0.8 || old <= delta {
					aff.source[g] = rec.Title
				}
			}
		}
	}

	for key, field := range fields {
		switch {
		case strings.HasPrefix(key, "finished."):
			id := strings.TrimPrefix(key, "finished.")
			if field.Value == "1" {
				excluded[id] = true
				addGenres(id, 2.6)
			}
		case strings.HasPrefix(key, "want."):
			id := strings.TrimPrefix(key, "want.")
			if field.Value == "1" {
				excluded[id] = true
				addGenres(id, 1.2)
			}
		case strings.HasPrefix(key, "pos."):
			id := strings.TrimPrefix(key, "pos.")
			progress := parseProgress(field.Value)
			if progress > 0 {
				readingProgress[id] = progress
				addGenres(id, 0.8+progress*1.4)
			}
		case strings.HasPrefix(key, "rating."):
			id := strings.TrimPrefix(key, "rating.")
			value, err := strconv.Atoi(field.Value)
			if err != nil || value < 0 || value > 100 {
				continue
			}
			excluded[id] = true
			if value >= 60 {
				addGenres(id, 0.6+(float64(value)-55)/45*2.8)
			} else if value < 50 {
				addGenres(id, -(float64(50-value) / 50 * 1.2))
			}
		case strings.HasPrefix(key, "like."):
			reviewID := strings.TrimPrefix(key, "like.")
			if field.Value == "1" {
				if review := s.data.Reviews[reviewID]; review != nil {
					addGenres(review.BookID, 0.35)
				}
			}
		}
	}

	// Normalize affinity by the strongest signal so one prolific genre does
	// not drown out every other interest.
	maxAffinity := 0.0
	for _, w := range aff.weight {
		if w > maxAffinity {
			maxAffinity = w
		}
	}

	candidates := make([]Recommendation, 0, len(s.data.BookOrder))
	for _, id := range s.data.BookOrder {
		rec := s.data.Books[id]
		if rec == nil || excluded[id] {
			continue
		}
		// Do not recommend a book that is essentially finished.
		if p := readingProgress[id]; p >= 0.95 {
			continue
		}
		public := rec.public(s.reviewsCountLocked(id))
		genreRaw := 0.0
		topGenre := ""
		topGenreWeight := 0.0
		for _, g := range rec.Genres {
			if w := aff.weight[g]; w > 0 {
				genreRaw += w
				if w > topGenreWeight {
					topGenreWeight = w
					topGenre = g
				}
			}
		}
		genreScore := 0.0
		if maxAffinity > 0 && genreRaw > 0 {
			genreScore = 6.0 * math.Min(1.0, genreRaw/(maxAffinity*1.15))
		}
		qualityScore := 0.0
		if public.RatingTenths != nil {
			qualityScore = float64(*public.RatingTenths) / 10.0
			qualityScore += math.Min(1.2, math.Log10(float64(public.RatingsCount)+1)/4.0)
		}
		score := genreScore + qualityScore
		reason := ""
		if topGenreWeight > 0 {
			source := aff.source[topGenre]
			if source != "" && source != public.Title {
				reason = "Похоже на «" + source + "» — вам близок жанр «" + topGenre + "»"
			} else {
				reason = "Жанр «" + topGenre + "» в ваших интересах"
			}
		} else if public.RatingTenths != nil && public.RatingsCount >= 100 {
			reason = "Высокая оценка читателей"
		} else {
			reason = "Новинка каталога"
		}
		candidates = append(candidates, Recommendation{Book: public, Score: math.Round(score*1000) / 1000, Reason: reason})
	}

	sort.SliceStable(candidates, func(i, j int) bool {
		if math.Abs(candidates[i].Score-candidates[j].Score) > 1e-9 {
			return candidates[i].Score > candidates[j].Score
		}
		if candidates[i].Book.RatingsCount != candidates[j].Book.RatingsCount {
			return candidates[i].Book.RatingsCount > candidates[j].Book.RatingsCount
		}
		return candidates[i].Book.ID < candidates[j].Book.ID
	})
	if len(candidates) > limit {
		candidates = candidates[:limit]
	}
	return candidates
}

func parseProgress(value string) float64 {
	parts := strings.Split(value, "|")
	if len(parts) < 4 {
		return 0
	}
	v, err := strconv.Atoi(parts[3])
	if err != nil {
		return 0
	}
	return math.Max(0, math.Min(1, float64(v)/1000.0))
}
