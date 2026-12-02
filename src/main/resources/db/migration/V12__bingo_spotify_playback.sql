ALTER TABLE musical_bingos
    ADD COLUMN playback_mode VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    ADD COLUMN device_id VARCHAR(200),
    ADD COLUMN playback_error VARCHAR(300);
