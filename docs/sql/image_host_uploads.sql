CREATE TABLE IF NOT EXISTS image_host_uploads (
    bucket_name VARCHAR(63) NOT NULL,
    object_name VARCHAR(255) NOT NULL,
    uploader_ip VARCHAR(45) NOT NULL,
    uploaded_at DATETIME NOT NULL COMMENT '上传时间，UTC',
    expires_at DATETIME NOT NULL COMMENT '直链失效时间，UTC',
    retention_days TINYINT UNSIGNED NOT NULL,
    content_type VARCHAR(32) NOT NULL,
    size_bytes BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (bucket_name, object_name),
    INDEX idx_image_host_uploaded_at (uploaded_at),
    INDEX idx_image_host_ip_uploaded_at (uploader_ip, uploaded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
