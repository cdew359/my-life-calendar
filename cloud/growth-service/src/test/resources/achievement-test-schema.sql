-- 仅用于 H2 MySQL 模式的约束测试，不是生产迁移，不在应用启动时执行。
-- H2 VARCHAR 默认区分大小写；正式 MySQL 迁移需显式采用 ASCII 二进制排序规则。
CREATE TABLE IF NOT EXISTS growth_achievement_definition (
    code VARCHAR(48) PRIMARY KEY,
    name VARCHAR(40) NOT NULL,
    description VARCHAR(200) NOT NULL,
    metric_type VARCHAR(32) NOT NULL,
    target_value BIGINT NOT NULL,
    level VARCHAR(5) NOT NULL,
    enabled BOOLEAN NOT NULL,
    version BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT valid_achievement_metric CHECK (metric_type IN ('PLAN_COMPLETED_COUNT', 'DIARY_ENTRY_COUNT')),
    CONSTRAINT valid_achievement_target CHECK (target_value BETWEEN 1 AND 1000000000),
    CONSTRAINT valid_achievement_level CHECK (level IN ('SMALL', 'LARGE')),
    CONSTRAINT positive_achievement_version CHECK (version > 0)
);

CREATE TABLE IF NOT EXISTS growth_user_achievement (
    account_id VARCHAR(48) NOT NULL,
    achievement_code VARCHAR(48) NOT NULL,
    definition_version BIGINT NOT NULL,
    name_snapshot VARCHAR(40) NOT NULL,
    metric_type_snapshot VARCHAR(32) NOT NULL,
    target_value_snapshot BIGINT NOT NULL,
    metric_value_snapshot BIGINT NOT NULL,
    level_snapshot VARCHAR(5) NOT NULL,
    reward_coins BIGINT NOT NULL,
    reward_reference VARCHAR(80) NOT NULL,
    unlocked_at BIGINT NOT NULL,
    PRIMARY KEY (account_id, achievement_code),
    CONSTRAINT fk_user_achievement_definition FOREIGN KEY (achievement_code)
        REFERENCES growth_achievement_definition(code),
    CONSTRAINT positive_unlocked_version CHECK (definition_version > 0),
    CONSTRAINT valid_unlocked_metric CHECK (metric_type_snapshot IN ('PLAN_COMPLETED_COUNT', 'DIARY_ENTRY_COUNT')),
    CONSTRAINT valid_unlocked_target CHECK (target_value_snapshot BETWEEN 1 AND 1000000000),
    CONSTRAINT reached_unlocked_target CHECK (metric_value_snapshot >= target_value_snapshot),
    CONSTRAINT valid_unlocked_reward CHECK (
        (level_snapshot = 'SMALL' AND reward_coins = 1)
        OR (level_snapshot = 'LARGE' AND reward_coins = 2)
    )
);
