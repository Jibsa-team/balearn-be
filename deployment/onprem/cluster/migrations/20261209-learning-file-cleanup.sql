CREATE TABLE IF NOT EXISTS learning_file_cleanup_jobs (
    file_id BIGINT NOT NULL,
    file_url VARCHAR(255) NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    PRIMARY KEY (file_id),
    KEY ix_learning_file_cleanup_ready (next_attempt_at, file_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
