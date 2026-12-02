ALTER TABLE players ADD COLUMN bingo_room_id BIGINT,
    ADD INDEX idx_players_bingo_room (bingo_room_id),
    ADD CONSTRAINT fk_players_bingo_room FOREIGN KEY (bingo_room_id) REFERENCES musical_bingos(id),
    ADD CONSTRAINT ck_players_bingo_guest CHECK (bingo_room_id IS NULL OR (user_id IS NULL AND phone_number IS NULL));
