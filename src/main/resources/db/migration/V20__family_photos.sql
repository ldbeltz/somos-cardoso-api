CREATE TABLE family_photos (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    uploaded_by CHAR(36) NOT NULL,
    uploaded_at DATETIME(6) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    storage_path VARCHAR(64) NOT NULL UNIQUE,
    content_type VARCHAR(32) NOT NULL,
    CONSTRAINT fk_family_photo_user FOREIGN KEY (uploaded_by) REFERENCES users(id)
);
