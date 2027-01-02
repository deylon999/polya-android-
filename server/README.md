# Polya backend — Go + PostgreSQL

The service supports registration, login, revocable 30-day sessions, personal review moderation and the contextual dictionary. The Android app keeps imported books, reading settings, vocabulary and reading statistics locally. This is a beta, not a production deployment.

## Start locally

Install Docker (with Compose). In the server directory make an untracked `.env` file:

```dotenv
POSTGRES_PASSWORD=replace_with_long_random_alphanumeric_password
POLYA_ADMIN_TOKEN=replace_with_distinct_random_token_at_least_24_chars
# Optional: dictionary AI provider
OPENAI_API_KEY=
```

Use randomly generated secrets, not the sample strings. Use URL-safe alphanumeric database passwords with this Compose file. Then run:

```sh
docker compose up --build -d
curl http://localhost:8080/healthz
```

The database is private to the Compose network, data is stored in the pgdata volume. The HTTP API is bound to localhost. Android emulator debug build: open Profile → Account, enter `http://10.0.2.2:8080`, email and password, register/login. Physical phones and production require an HTTPS reverse proxy and public hostname. Never send the admin token or OpenAI key to client devices. Register/login requires a password of at least 10 characters; passwords are salted and hashed with PBKDF2-HMAC-SHA256 (600,000 iterations), session tokens stored as digests, client session token encrypted via Android Keystore. Rate limits are in-memory and beta-grade.

For standalone Go: set `DATABASE_URL`, `POLYA_ADMIN_TOKEN`, optionally `OPENAI_API_KEY`, then `go mod download github.com/lib/pq` and `go run .`. Tables are initialized on startup. See `postgres.go`. Use a PostgreSQL role restricted to this app's database. Enable verified TLS for remote database connections. Do not expose the database port.

## Moderation

The moderator lists pending records using a distinct admin secret and submits a decision with the exact current revision. Author edits increment the revision; stale decisions return 409. Approved reviews are immutable; rejected reviews can be corrected and resubmitted. Readers cannot change another user's private review. Only approved reviews appear in the published feed.

```sh
curl -H "Authorization: Bearer $POLYA_ADMIN_TOKEN" http://localhost:8080/v1/moderation/reviews
curl -X POST -H "Authorization: Bearer $POLYA_ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"id":"REVIEW_ID","revision":1,"decision":"approved","reason":""}' \
  http://localhost:8080/v1/moderation/reviews
```

For rejection use decision `rejected` and a reason. No moderator web dashboard yet. A reader confirms that the book was read; the server does not attempt to verify a physical book. Review uniqueness works per user and book identifier; imported books currently have device-local identifiers. A shared ISBN/catalog and cross-device library sync are future work.

## Community JSON API (combined build)

The same binary also serves the offline-first community API under `/api/...`:

- `GET /api/catalog`, `GET /api/books/{id}`, `GET /api/recommendations`
- `GET /api/reviews`, `GET /api/reviews/mine`, `POST /api/reviews`
- `POST /api/reviews/{id}/like`, `GET|POST /api/reviews/{id}/comments`
- `POST /api/ratings`, `GET /api/users/{id}`, `POST /api/users/{id}/follow`, `GET /api/subscriptions`, `GET /api/feed`
- `POST|GET /api/sync` (last-write-wins fields such as `want.*`, `finished.*`, `pos.*`, `rating.*`, `like.*`, `follow.*`, `readsec.*`, `seconds.*`, `word.*`, `draft.*`)
- Moderation: `GET /api/admin/reviews?status=pending|approved|rejected`, `POST /api/admin/reviews/{id}/approve`, `POST /api/admin/reviews/{id}/reject`, `POST /api/admin/books` — require `X-Admin-Token`.

Configuration: `POLYA_ADDR` (default `127.0.0.1:8080`), `POLYA_DATA` (community store, default `polya-data.json`), `POLYA_REVIEWS_DATA` (JSON fallback for `/v1` reviews when `DATABASE_URL` is not set, default `polya-reviews.json`), `POLYA_ADMIN_TOKEN` (optional; if unset the community API accepts the dev token `polya-admin-dev`), `POLYA_ACCESS_TOKEN`, `OPENAI_API_KEY`, `DATABASE_URL`. PostgreSQL is optional for local runs; without it accounts/profiles and PostgreSQL-backed `/v1` reviews are disabled, while the `/api` community endpoints, `/v1/words/explain`, `/healthz` and the JSON `/v1/reviews` fallback remain available.

## Tests

`go test -race ./...`; set `TEST_DATABASE_URL` to a separate disposable database to run real integration tests. GitHub Actions starts a PostgreSQL service. Do not use a production database for tests.

Before public launch: verified email and password reset, account deletion, moderation dashboard, rate limits at the reverse proxy, session cleanup, database migrations, monitoring, backups and load/security testing. No hosted instance is included.

## Reader profiles (0.5.0)

- `GET /v1/profiles/me`, `PUT /v1/profiles/me` require the reader's session. PUT accepts `handle`, `display_name`, `bio`, `public`. Handle is globally unique (lowercase Latin, digits, underscores; 3–24 chars).
- `GET /v1/profiles?q=<name-or-handle>` returns up to 30 opted-in profiles; `GET /v1/profiles/<id>` returns an opted-in profile, aggregate published-review statistics and up to 100 approved reviews. Private profiles return 404.
- Published reviews expose author identity only while the author has opted in. Account email, reading history, dictionary and unpublished reviews are never returned from these endpoints.
- The schema adds `polya_profiles` idempotently. Restart/rebuild backend to apply it. Profile names and bios are not yet moderated; add reporting and moderation before a public launch.
