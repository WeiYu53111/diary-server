-- Android devices. One code per device, consumed atomically during pairing.
CREATE TABLE IF NOT EXISTS android_device (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    owner VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    code_hash BINARY(32) UNIQUE,
    code_until DATETIME NOT NULL,
    token_hash BINARY(32) UNIQUE,
    valid_until DATETIME,
    revoked_at DATETIME,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;
