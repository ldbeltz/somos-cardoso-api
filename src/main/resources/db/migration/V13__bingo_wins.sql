CREATE TABLE musical_bingo_wins (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    bingo_id BIGINT NOT NULL,
    player_id CHAR(36) NOT NULL,
    round_id BIGINT,
    occurred_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_bingo_wins_round_player UNIQUE (round_id, player_id),
    CONSTRAINT fk_bingo_wins_room FOREIGN KEY (bingo_id) REFERENCES musical_bingos(id),
    CONSTRAINT fk_bingo_wins_player FOREIGN KEY (player_id) REFERENCES players(id),
    CONSTRAINT fk_bingo_wins_round FOREIGN KEY (round_id) REFERENCES musical_bingo_rounds(id),
    INDEX idx_bingo_wins_room (bingo_id)
);

-- Preserve previous winners before resetting their category scores.
INSERT INTO musical_bingo_wins (bingo_id, player_id, round_id, occurred_at)
SELECT DISTINCT b.id, s.player_id,
    (SELECT r.id FROM musical_bingo_rounds r WHERE r.bingo_id = b.id AND r.revealed_at IS NOT NULL ORDER BY r.round_number DESC LIMIT 1),
    CURRENT_TIMESTAMP(6)
FROM musical_bingos b JOIN musical_bingo_scores s ON s.bingo_id = b.id
WHERE s.points >= b.target_points AND s.player_id <> b.dj_id;

UPDATE musical_bingo_scores s JOIN musical_bingo_wins w ON w.bingo_id = s.bingo_id AND w.player_id = s.player_id SET s.points = 0;

-- Previously a bingo ended the room early. Reopen only rooms with unplayed songs.
UPDATE musical_bingos b SET b.phase = CASE WHEN EXISTS (SELECT 1 FROM musical_bingo_rounds r WHERE r.bingo_id = b.id) THEN 'REVEALED' ELSE 'LOBBY' END
WHERE b.phase = 'FINISHED' AND EXISTS (
    SELECT 1 FROM playlists_songs ps WHERE ps.playlist_id = b.playlist_id
    AND NOT EXISTS (SELECT 1 FROM musical_bingo_rounds r WHERE r.bingo_id = b.id AND r.song_id = ps.song_id)
);
