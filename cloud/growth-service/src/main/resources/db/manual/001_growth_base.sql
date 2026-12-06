-- 空库基础表；已有成长基础表时不要执行。只供显式手动迁移，不在启动时执行。
CREATE TABLE growth_achievement_definition (
    code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    name VARCHAR(40) NOT NULL,
    description VARCHAR(200) NOT NULL,
    metric_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_value BIGINT NOT NULL,
    level VARCHAR(5) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    enabled BOOLEAN NOT NULL,
    version BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT valid_achievement_metric CHECK (metric_type IN ('PLAN_COMPLETED_COUNT', 'DIARY_ENTRY_COUNT')),
    CONSTRAINT valid_achievement_target CHECK (target_value BETWEEN 1 AND 1000000000),
    CONSTRAINT valid_achievement_level CHECK (level IN ('SMALL', 'LARGE')),
    CONSTRAINT positive_achievement_version CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_user_achievement (
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    achievement_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    definition_version BIGINT NOT NULL,
    name_snapshot VARCHAR(40) NOT NULL,
    metric_type_snapshot VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_value_snapshot BIGINT NOT NULL,
    metric_value_snapshot BIGINT NOT NULL,
    level_snapshot VARCHAR(5) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reward_coins BIGINT NOT NULL,
    reward_reference VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    unlocked_at BIGINT NOT NULL,
    PRIMARY KEY (account_id, achievement_code),
    CONSTRAINT fk_user_achievement_definition FOREIGN KEY (achievement_code)
        REFERENCES growth_achievement_definition(code) ON DELETE RESTRICT,
    CONSTRAINT positive_unlocked_version CHECK (definition_version > 0),
    CONSTRAINT valid_unlocked_metric CHECK (metric_type_snapshot IN ('PLAN_COMPLETED_COUNT', 'DIARY_ENTRY_COUNT')),
    CONSTRAINT valid_unlocked_target CHECK (target_value_snapshot BETWEEN 1 AND 1000000000),
    CONSTRAINT reached_unlocked_target CHECK (metric_value_snapshot >= target_value_snapshot),
    CONSTRAINT valid_unlocked_reward CHECK (
        (level_snapshot = 'SMALL' AND reward_coins = 1)
        OR (level_snapshot = 'LARGE' AND reward_coins = 2)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_wallet (
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    balance BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT nonnegative_wallet_balance CHECK (balance >= 0),
    CONSTRAINT nonnegative_wallet_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_coin_transaction (
    id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    wallet_version BIGINT NOT NULL,
    source_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_reference VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    delta BIGINT NOT NULL,
    balance_after BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    CONSTRAINT uq_coin_source UNIQUE (account_id, source_type, source_reference),
    CONSTRAINT uq_coin_wallet_version UNIQUE (account_id, wallet_version),
    CONSTRAINT fk_coin_wallet FOREIGN KEY (account_id)
        REFERENCES growth_wallet(account_id) ON DELETE RESTRICT,
    CONSTRAINT positive_coin_wallet_version CHECK (wallet_version > 0),
    CONSTRAINT nonnegative_coin_balance CHECK (balance_after >= 0),
    CONSTRAINT valid_coin_achievement_reward CHECK (
        source_type = 'ACHIEVEMENT' AND delta IN (1, 2)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
