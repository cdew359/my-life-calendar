-- 手动增量迁移：在现有成长基础表上执行，先备份并确认约束名称。
-- MySQL DDL 会隐式提交：失败后检查已执行步骤，不宣称整份脚本可以事务回滚。
ALTER TABLE growth_coin_transaction ADD CONSTRAINT valid_coin_reward CHECK (
    (source_type = 'ACHIEVEMENT' AND delta IN (1,2))
    OR (source_type = 'POOL_CLAIM' AND delta = 1)
);
ALTER TABLE growth_coin_transaction ADD CONSTRAINT uq_coin_transaction_owner UNIQUE (id,account_id);
ALTER TABLE growth_coin_transaction DROP CHECK valid_coin_achievement_reward;

CREATE TABLE growth_coin_pool (
    pool_id VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    issuance_start_date DATE NOT NULL,
    issued_through DATE NULL,
    total_issued BIGINT NOT NULL DEFAULT 0,
    total_claimed BIGINT NOT NULL DEFAULT 0,
    available BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT fixed_daily_pool CHECK (pool_id = 'daily'),
    CONSTRAINT valid_pool_totals CHECK (total_issued >= 0 AND total_claimed >= 0 AND total_claimed <= total_issued AND available >= 0 AND available = total_issued-total_claimed),
    CONSTRAINT valid_pool_version CHECK (version >= 0),
    CONSTRAINT valid_pool_time CHECK (created_at > 0 AND updated_at >= created_at),
    CONSTRAINT valid_pool_dates CHECK (
        (issued_through IS NULL AND total_issued=0)
        OR (issued_through IS NOT NULL AND issued_through >= issuance_start_date AND total_issued=TIMESTAMPDIFF(DAY,issuance_start_date,issued_through)+1)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_coin_issue (
    pool_id VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issue_date DATE NOT NULL,
    amount BIGINT NOT NULL,
    issued_at BIGINT NOT NULL,
    PRIMARY KEY (pool_id,issue_date),
    CONSTRAINT fk_coin_issue_pool FOREIGN KEY (pool_id) REFERENCES growth_coin_pool(pool_id) ON DELETE RESTRICT,
    CONSTRAINT fixed_issue_amount CHECK (amount=1),
    CONSTRAINT positive_issue_time CHECK (issued_at > 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_coin_request (
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    transaction_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    amount BIGINT NOT NULL,
    balance_after BIGINT NULL,
    wallet_version BIGINT NULL,
    completed_at BIGINT NOT NULL,
    PRIMARY KEY (account_id,request_id),
    CONSTRAINT uq_coin_request_transaction UNIQUE (transaction_id),
    CONSTRAINT fk_coin_request_wallet FOREIGN KEY (account_id) REFERENCES growth_wallet(account_id) ON DELETE RESTRICT,
    CONSTRAINT fk_coin_request_owner FOREIGN KEY (transaction_id,account_id) REFERENCES growth_coin_transaction(id,account_id) ON DELETE RESTRICT,
    CONSTRAINT valid_coin_request_id CHECK (request_id REGEXP '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' AND request_id=LOWER(request_id)),
    CONSTRAINT valid_coin_fingerprint CHECK (fingerprint REGEXP '^[0-9a-f]{64}$' AND fingerprint=LOWER(fingerprint)),
    CONSTRAINT fixed_coin_operation CHECK (operation='COIN_CLAIM'),
    CONSTRAINT positive_coin_request_time CHECK (completed_at > 0),
    CONSTRAINT valid_coin_request_result CHECK (
        (status='SUCCEEDED' AND transaction_id IS NOT NULL AND amount=1 AND balance_after IS NOT NULL AND balance_after >= 1 AND wallet_version IS NOT NULL AND wallet_version > 0)
        OR (status='SOLD_OUT' AND transaction_id IS NULL AND amount=0 AND balance_after IS NULL AND wallet_version IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
