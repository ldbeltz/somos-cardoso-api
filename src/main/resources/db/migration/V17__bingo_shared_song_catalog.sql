-- Preserve songs and rounds; every room now uses the shared song catalog.
ALTER TABLE musical_bingos DROP FOREIGN KEY fk_musical_bingos_playlist;
ALTER TABLE musical_bingos DROP COLUMN playlist_id;
DROP TABLE playlists_songs;
DROP TABLE playlists;
