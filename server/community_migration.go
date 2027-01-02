package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
)

// Legacy IDs were user-supplied and cannot prove ownership. Preserve exact
// source documents in a non-public archive, import catalog metadata only,
// never assign unverified private data or reviews to real accounts.
func (p *postgresStore) archiveLegacy(ctx context.Context, source, path string) error {
	file, err := os.Open(path)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	defer file.Close()
	const limit = 64 << 20
	raw, err := io.ReadAll(io.LimitReader(file, limit+1))
	if err != nil {
		return err
	}
	if len(raw) > limit || !json.Valid(raw) {
		return fmt.Errorf("legacy %s is invalid or exceeds 64 MiB", source)
	}
	digest := sha256.Sum256(raw)
	tx, err := p.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	result, err := tx.ExecContext(ctx, "INSERT INTO polya_legacy_archive(source,digest,payload) VALUES($1,$2,$3) ON CONFLICT DO NOTHING", source, hex.EncodeToString(digest[:]), raw)
	if err != nil {
		return err
	}
	n, err := result.RowsAffected()
	if err != nil {
		return err
	}
	if n != 0 && source == "community" {
		var old persistedData
		if err = json.Unmarshal(raw, &old); err != nil {
			return err
		}
		for _, record := range old.Books {
			if record == nil {
				continue
			}
			b := record.Book
			if !reviewIDPattern.MatchString(b.ID) || !validText(b.Title, 250) || !validText(b.Author, 250) {
				continue
			}
			if err = saveCatalogBook(ctx, tx, b, false, false); err != nil {
				return err
			}
		}
	}
	return tx.Commit()
}
