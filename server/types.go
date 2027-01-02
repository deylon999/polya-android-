package main

import "sort"

// Book is the public representation of a catalog item. Rating fields are
// derived from the aggregate rating table rather than edited directly.
type Book struct {
	ID          string   `json:"id"`
	Title       string   `json:"title"`
	Author      string   `json:"author"`
	CoverAuthor string   `json:"coverAuthor"`
	Metadata    string   `json:"metadata"`
	Difficulty  string   `json:"difficulty"`
	Genres      []string `json:"genres"`
	Description string   `json:"description"`

	RatingTenths *int `json:"ratingTenths,omitempty"`
	RatingsCount int  `json:"ratingsCount"`
	ReviewsCount int  `json:"reviewsCount"`

	ISBN string `json:"isbn,omitempty"`

	CreatedAt int64 `json:"createdAt"`
	UpdatedAt int64 `json:"updatedAt"`
}

type bookRecord struct {
	Book
	CanonicalKey string `json:"canonicalKey"`

	// The seed ratings represent real aggregate data imported when the
	// catalog is initialized. New ratings are added to the same aggregate.
	RatingSum      int64 `json:"ratingSum"`
	AggregateCount int64 `json:"aggregateRatingsCount"`
}

type Review struct {
	ID          string `json:"id"`
	BookID      string `json:"bookId"`
	UserID      string `json:"userId,omitempty"`
	User        string `json:"user"`
	Initials    string `json:"initials"`
	Rating      int    `json:"rating"`
	Title       string `json:"title"`
	Body        string `json:"body"`
	Spoilers    bool   `json:"spoilers"`
	Status      string `json:"status"`
	Revision    int    `json:"revision"`
	Moderation  string `json:"moderationNote,omitempty"`
	ModeratedBy string `json:"moderatedBy,omitempty"`
	ModeratedAt int64  `json:"moderatedAt,omitempty"`
	Likes       int    `json:"likes"`
	Comments    int    `json:"comments"`
	// Liked is filled on copies returned to a viewer and reports whether
	// that viewer has liked this review.
	Liked     *bool `json:"liked,omitempty"`
	CreatedAt int64 `json:"createdAt"`
	UpdatedAt int64 `json:"updatedAt"`
}

// Comment is a short message attached to an approved review.
type Comment struct {
	ID        string `json:"id"`
	ReviewID  string `json:"reviewId"`
	UserID    string `json:"userId,omitempty"`
	User      string `json:"user"`
	Initials  string `json:"initials"`
	Body      string `json:"body"`
	CreatedAt int64  `json:"createdAt"`
	UpdatedAt int64  `json:"updatedAt,omitempty"`
}

// UserProfile is the public view of a reader/author used by subscriptions.
type UserProfile struct {
	ID             string `json:"id"`
	Name           string `json:"name"`
	Initials       string `json:"initials"`
	ReviewsCount   int    `json:"reviewsCount"`
	FollowersCount int    `json:"followersCount"`
	FollowingCount int    `json:"followingCount"`
	IsFollowing    bool   `json:"isFollowing"`
}

const (
	ReviewPending  = "pending"
	ReviewApproved = "approved"
	ReviewRejected = "rejected"
)

type RatingSummary struct {
	BookID       string `json:"bookId"`
	RatingTenths int    `json:"ratingTenths"`
	RatingsCount int    `json:"ratingsCount"`
	UserValue    *int   `json:"userValue,omitempty"`
}

type SyncField struct {
	Value   string `json:"value"`
	Clock   int64  `json:"clock"`
	Device  string `json:"deviceId,omitempty"`
	Updated int64  `json:"updatedAt,omitempty"`
}

type SyncRequest struct {
	DeviceID string               `json:"deviceId"`
	Fields   map[string]SyncField `json:"fields"`
}

type SyncResponse struct {
	UserID     string               `json:"userId"`
	Revision   int64                `json:"revision"`
	Fields     map[string]SyncField `json:"fields"`
	ServerTime int64                `json:"serverTime"`
}

type Recommendation struct {
	Book   Book    `json:"book"`
	Score  float64 `json:"score"`
	Reason string  `json:"reason"`
}

type userState struct {
	Revision int64                `json:"revision"`
	Fields   map[string]SyncField `json:"fields"`
}

type persistedData struct {
	Version     int                        `json:"version"`
	Books       map[string]*bookRecord     `json:"books"`
	BookOrder   []string                   `json:"bookOrder"`
	Reviews     map[string]*Review         `json:"reviews"`
	ReviewOrder []string                   `json:"reviewOrder"`
	Ratings     map[string]map[string]int  `json:"ratings"` // userID -> bookID -> tenths
	Users       map[string]*userState      `json:"users"`
	Comments    map[string][]*Comment      `json:"comments"` // reviewID -> ordered comments
	Likes       map[string]map[string]bool `json:"likes"`    // reviewID -> userID -> liked
	Follows     map[string]map[string]bool `json:"follows"`  // followerID -> followeeID -> true
}

func newPersistedData() *persistedData {
	return &persistedData{
		Version:  2,
		Books:    map[string]*bookRecord{},
		Reviews:  map[string]*Review{},
		Ratings:  map[string]map[string]int{},
		Users:    map[string]*userState{},
		Comments: map[string][]*Comment{},
		Likes:    map[string]map[string]bool{},
		Follows:  map[string]map[string]bool{},
	}
}

func (r *bookRecord) public(reviewsCount int) Book {
	b := r.Book
	b.Genres = append([]string(nil), r.Genres...)
	b.CreatedAt = r.CreatedAt
	b.UpdatedAt = r.UpdatedAt
	b.RatingsCount = int(r.AggregateCount)
	b.ReviewsCount = reviewsCount
	if r.AggregateCount > 0 {
		avg := int((r.RatingSum + r.AggregateCount/2) / r.AggregateCount)
		if avg < 0 {
			avg = 0
		}
		if avg > 100 {
			avg = 100
		}
		b.RatingTenths = &avg
	} else {
		b.RatingTenths = nil
	}
	return b
}

func intPtr(v int) *int { return &v }

func sortedUnique(values []string) []string {
	seen := map[string]bool{}
	out := make([]string, 0, len(values))
	for _, v := range values {
		if v == "" || seen[v] {
			continue
		}
		seen[v] = true
		out = append(out, v)
	}
	sort.Strings(out)
	return out
}
