FROM golang:1.24-alpine AS build
WORKDIR /src
COPY go.mod go.sum *.go ./
RUN go mod download github.com/lib/pq
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /polya .
FROM alpine:3.22
RUN apk add --no-cache ca-certificates && addgroup -S polya && adduser -S -G polya polya
COPY --from=build /polya /usr/local/bin/polya
USER polya
ENV POLYA_ADDR=0.0.0.0:8080
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/polya"]
