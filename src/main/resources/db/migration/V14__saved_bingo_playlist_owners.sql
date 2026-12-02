ALTER TABLE playlists ADD COLUMN owner_id CHAR(36),
    ADD CONSTRAINT fk_playlists_owner FOREIGN KEY (owner_id) REFERENCES users(id),
    ADD INDEX idx_playlists_owner (owner_id);

-- Attribute existing room playlists without exposing unattributed orphan playlists.
UPDATE playlists p JOIN musical_bingos b ON b.playlist_id = p.id
JOIN players dj ON dj.id = b.dj_id SET p.owner_id = dj.user_id WHERE p.owner_id IS NULL;
