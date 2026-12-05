-- 仅用于 H2 MySQL 模式的约束测试，不是生产迁移，由测试显式加载。
-- 不加入应用 sql.init；正式 MySQL 需另验 ASCII 二进制排序规则和并发语义。
CREATE TABLE IF NOT EXISTS growth_wallet (
    account_id VARCHAR(48) PRIMARY KEY,
    balance BIGINT DEFAULT 0 NOT NULL,
    version BIGINT DEFAULT 0 NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT nonnegative_wallet_balance CHECK (balance >= 0),
    CONSTRAINT nonnegative_wallet_version CHECK (version >= 0)
);

CREATE TABLE IF NOT EXISTS growth_coin_transaction (
    id VARCHAR(36) PRIMARY KEY,
    account_id VARCHAR(48) NOT NULL,
    wallet_version BIGINT NOT NULL,
    source_type VARCHAR(32) NOT NULL,
    source_reference VARCHAR(80) NOT NULL,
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
);
