CREATE TABLE IF NOT EXISTS cloud_weekly_settings (
 account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 enabled BOOLEAN NOT NULL,
 next_week DATE NOT NULL,
 next_due BIGINT NOT NULL,
 revision BIGINT NOT NULL,
 INDEX weekly_due(enabled,next_due)
);
CREATE TABLE IF NOT EXISTS cloud_weekly_report (
 account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 week_start DATE NOT NULL,
 kind VARCHAR(10) NOT NULL,
 phase VARCHAR(24) NOT NULL,
 next_run BIGINT,
 task_id CHAR(36) NOT NULL,
 lease_id CHAR(36),
 attempts INT NOT NULL DEFAULT 0,
 snapshot MEDIUMTEXT,
 cutoff BIGINT,
 content_hash CHAR(64),
 ai_text TEXT,
 generated_at BIGINT,
 draft TEXT,
 reflection TEXT,
 goal TEXT,
 version BIGINT NOT NULL DEFAULT 0,
 unread BOOLEAN NOT NULL DEFAULT TRUE,
 PRIMARY KEY(account_id,week_start,kind),
 INDEX weekly_run(next_run)
);
