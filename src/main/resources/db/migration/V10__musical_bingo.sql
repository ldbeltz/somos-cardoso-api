CREATE TABLE songs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(200) NOT NULL,
    artist VARCHAR(200) NOT NULL,
    release_year INT NOT NULL,
    region VARCHAR(32) NOT NULL,
    link VARCHAR(2048)
);

CREATE TABLE playlists (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    link VARCHAR(2048)
);

CREATE TABLE playlists_songs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    playlist_id BIGINT NOT NULL,
    song_id BIGINT NOT NULL,
    CONSTRAINT uk_playlists_songs_pair UNIQUE (playlist_id, song_id),
    CONSTRAINT fk_playlists_songs_playlist FOREIGN KEY (playlist_id) REFERENCES playlists(id),
    CONSTRAINT fk_playlists_songs_song FOREIGN KEY (song_id) REFERENCES songs(id)
);

CREATE TABLE musical_bingos (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    code VARCHAR(12) NOT NULL,
    type VARCHAR(16) NOT NULL,
    dj_id CHAR(36) NOT NULL,
    playlist_id BIGINT NOT NULL,
    target_points INT NOT NULL,
    duration_seconds INT,
    phase VARCHAR(16) NOT NULL,
    CONSTRAINT uk_musical_bingos_code UNIQUE (code),
    CONSTRAINT fk_musical_bingos_dj FOREIGN KEY (dj_id) REFERENCES players(id),
    CONSTRAINT fk_musical_bingos_playlist FOREIGN KEY (playlist_id) REFERENCES playlists(id),
    CONSTRAINT ck_musical_bingos_target_points CHECK (target_points > 0),
    CONSTRAINT ck_musical_bingos_duration CHECK (duration_seconds IN (30, 45, 60)),
    INDEX idx_musical_bingos_phase (phase)
);

CREATE TABLE musical_bingo_members (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    bingo_id BIGINT NOT NULL,
    player_id CHAR(36) NOT NULL,
    CONSTRAINT uk_musical_bingo_members_pair UNIQUE (bingo_id, player_id),
    CONSTRAINT fk_musical_bingo_members_room FOREIGN KEY (bingo_id) REFERENCES musical_bingos(id),
    CONSTRAINT fk_musical_bingo_members_player FOREIGN KEY (player_id) REFERENCES players(id)
);

CREATE TABLE musical_bingo_rounds (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    bingo_id BIGINT NOT NULL,
    song_id BIGINT NOT NULL,
    round_number INT NOT NULL,
    bucket VARCHAR(32) NOT NULL,
    started_at DATETIME(6),
    ends_at DATETIME(6),
    revealed_at DATETIME(6),
    CONSTRAINT uk_musical_bingo_rounds_number UNIQUE (bingo_id, round_number),
    CONSTRAINT uk_musical_bingo_rounds_song UNIQUE (bingo_id, song_id),
    CONSTRAINT fk_musical_bingo_rounds_room FOREIGN KEY (bingo_id) REFERENCES musical_bingos(id),
    CONSTRAINT fk_musical_bingo_rounds_song FOREIGN KEY (song_id) REFERENCES songs(id),
    INDEX idx_musical_bingo_rounds_due (revealed_at, ends_at)
);

CREATE TABLE musical_bingo_guesses (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    round_id BIGINT NOT NULL,
    player_id CHAR(36) NOT NULL,
    guess_year INT NOT NULL,
    CONSTRAINT uk_musical_bingo_guesses_pair UNIQUE (round_id, player_id),
    CONSTRAINT fk_musical_bingo_guesses_round FOREIGN KEY (round_id) REFERENCES musical_bingo_rounds(id),
    CONSTRAINT fk_musical_bingo_guesses_player FOREIGN KEY (player_id) REFERENCES players(id)
);

CREATE TABLE musical_bingo_scores (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    bingo_id BIGINT NOT NULL,
    player_id CHAR(36) NOT NULL,
    bucket VARCHAR(32) NOT NULL,
    points INT NOT NULL,
    CONSTRAINT uk_musical_bingo_scores_bucket UNIQUE (bingo_id, player_id, bucket),
    CONSTRAINT fk_musical_bingo_scores_member FOREIGN KEY (bingo_id, player_id)
        REFERENCES musical_bingo_members(bingo_id, player_id),
    CONSTRAINT ck_musical_bingo_scores_points CHECK (points >= 0)
);
