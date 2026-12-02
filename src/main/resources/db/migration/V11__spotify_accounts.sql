CREATE TABLE spotify_accounts (
    user_id CHAR(36) NOT NULL PRIMARY KEY,
    access_token TEXT NOT NULL,
    refresh_token TEXT NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    display_name VARCHAR(200),
    premium BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT fk_spotify_accounts_user FOREIGN KEY (user_id) REFERENCES users(id)
);
