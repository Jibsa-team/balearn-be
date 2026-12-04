CREATE TABLE IF NOT EXISTS in_app_notifications (
    id BIGINT NOT NULL AUTO_INCREMENT,
    event_key VARCHAR(100) NOT NULL,
    kind ENUM('CHAT', 'DAILY_MISSIONS', 'NOTICE', 'SCHEDULE_CANCELED', 'SCHEDULE_CHANGED', 'SCHEDULE_REMINDER') NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    read_at DATETIME(6) DEFAULT NULL,
    source_ref VARCHAR(100) DEFAULT NULL,
    summary VARCHAR(255) NOT NULL,
    target_id BIGINT DEFAULT NULL,
    team_user_id BIGINT NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_notification_event (team_user_id, event_key),
    KEY ix_notification_inbox (team_user_id, read_at, occurred_at),
    CONSTRAINT fk_notification_member FOREIGN KEY (team_user_id) REFERENCES team_users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS notification_preferences (
    team_user_id BIGINT NOT NULL,
    chat_enabled BIT(1) NOT NULL,
    mission_enabled BIT(1) NOT NULL,
    schedule_lead_minutes INT NOT NULL,
    PRIMARY KEY (team_user_id),
    CONSTRAINT fk_notification_preferences_member FOREIGN KEY (team_user_id) REFERENCES team_users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
