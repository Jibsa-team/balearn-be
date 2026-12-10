CREATE TABLE IF NOT EXISTS mission_score_jobs (
    id BIGINT NOT NULL AUTO_INCREMENT,
    team_id BIGINT NOT NULL,
    team_user_id BIGINT NOT NULL,
    points INT NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY ix_mission_score_ready (next_attempt_at, id),
    KEY ix_mission_score_member (team_user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
