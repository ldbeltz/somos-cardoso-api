-- Preserve code-only entry for rooms created before public discovery was introduced.
ALTER TABLE musical_bingos ADD COLUMN locked BOOLEAN NOT NULL DEFAULT TRUE;
