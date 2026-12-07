-- 手动增量：先完成 001、002；不依赖 003 的发行起点初始化。
-- 先备份并检查约束名；MySQL DDL 隐式提交，失败须检查已执行步骤，不整库回退。
-- 先加新约束再去旧约束，迁移中途不会短暂放开任意来源或金额。
ALTER TABLE growth_coin_transaction ADD CONSTRAINT valid_coin_business_delta CHECK (
    (source_type='ACHIEVEMENT' AND delta IN (1,2))
    OR (source_type='POOL_CLAIM' AND delta=1)
    OR (source_type='SHOP_PURCHASE' AND delta BETWEEN -1000000 AND -1)
);
ALTER TABLE growth_coin_transaction DROP CHECK valid_coin_reward;

CREATE TABLE growth_badge_definition (
    code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    name VARCHAR(40) NOT NULL,
    description VARCHAR(200) NOT NULL,
    icon_key VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    price BIGINT NOT NULL,
    enabled BOOLEAN NOT NULL,
    version BIGINT NOT NULL,
    remaining_stock BIGINT NOT NULL,
    stock_version BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT valid_badge_code CHECK (code REGEXP '^[a-z][a-z0-9_-]{0,47}$' AND code=LOWER(code)),
    CONSTRAINT valid_badge_name CHECK (CHAR_LENGTH(TRIM(name)) BETWEEN 1 AND 40),
    CONSTRAINT valid_badge_icon CHECK (icon_key REGEXP '^[a-z][a-z0-9_-]{0,47}$' AND icon_key=LOWER(icon_key)),
    CONSTRAINT valid_badge_price CHECK (price BETWEEN 1 AND 1000000),
    CONSTRAINT valid_badge_enabled CHECK (enabled IN (0,1)),
    CONSTRAINT positive_badge_version CHECK (version > 0),
    CONSTRAINT single_badge_stock CHECK ((remaining_stock=1 AND stock_version=0) OR (remaining_stock=0 AND stock_version=1)),
    CONSTRAINT valid_badge_time CHECK (created_at > 0 AND updated_at >= created_at)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_badge_order (
    id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    badge_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    definition_version BIGINT NOT NULL,
    name_snapshot VARCHAR(40) NOT NULL,
    icon_key_snapshot VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    price_snapshot BIGINT NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    transaction_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    charged_coins BIGINT NOT NULL,
    balance_after BIGINT NULL,
    wallet_version BIGINT NULL,
    completed_at BIGINT NOT NULL,
    CONSTRAINT uq_badge_order_request UNIQUE (account_id,request_id),
    CONSTRAINT uq_badge_order_transaction UNIQUE (transaction_id),
    CONSTRAINT uq_badge_order_ownership UNIQUE (id,account_id,badge_code,status,completed_at),
    CONSTRAINT fk_badge_order_wallet FOREIGN KEY (account_id) REFERENCES growth_wallet(account_id) ON DELETE RESTRICT,
    CONSTRAINT fk_badge_order_definition FOREIGN KEY (badge_code) REFERENCES growth_badge_definition(code) ON DELETE RESTRICT,
    CONSTRAINT fk_badge_order_transaction_owner FOREIGN KEY (transaction_id,account_id) REFERENCES growth_coin_transaction(id,account_id) ON DELETE RESTRICT,
    CONSTRAINT valid_badge_order_id CHECK (id REGEXP '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' AND id=LOWER(id)),
    CONSTRAINT valid_badge_order_request CHECK (request_id REGEXP '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' AND request_id=LOWER(request_id)),
    CONSTRAINT valid_badge_order_fingerprint CHECK (fingerprint REGEXP '^[0-9a-f]{64}$' AND fingerprint=LOWER(fingerprint)),
    CONSTRAINT valid_badge_order_definition CHECK (definition_version > 0 AND price_snapshot BETWEEN 1 AND 1000000),
    CONSTRAINT valid_badge_order_name CHECK (CHAR_LENGTH(TRIM(name_snapshot)) BETWEEN 1 AND 40),
    CONSTRAINT valid_badge_order_icon CHECK (icon_key_snapshot REGEXP '^[a-z][a-z0-9_-]{0,47}$' AND icon_key_snapshot=LOWER(icon_key_snapshot)),
    CONSTRAINT positive_badge_order_time CHECK (completed_at > 0),
    CONSTRAINT valid_badge_order_result CHECK (
        (status='SUCCEEDED' AND transaction_id IS NOT NULL AND charged_coins=price_snapshot
            AND balance_after IS NOT NULL AND balance_after >= 0 AND wallet_version IS NOT NULL AND wallet_version > 0)
        OR (status IN ('SOLD_OUT','INSUFFICIENT_BALANCE','UNAVAILABLE','PRODUCT_CHANGED')
            AND transaction_id IS NULL AND charged_coins=0 AND balance_after IS NULL AND wallet_version IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_user_badge (
    badge_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    acquired_at BIGINT NOT NULL,
    CONSTRAINT uq_user_badge_owner UNIQUE (badge_code,account_id),
    CONSTRAINT uq_user_badge_order UNIQUE (order_id),
    CONSTRAINT fk_user_badge_success_order FOREIGN KEY (order_id,account_id,badge_code,order_status,acquired_at)
        REFERENCES growth_badge_order(id,account_id,badge_code,status,completed_at) ON DELETE RESTRICT,
    CONSTRAINT owned_badge_success CHECK (order_status='SUCCEEDED'),
    CONSTRAINT positive_badge_acquired_time CHECK (acquired_at > 0),
    INDEX user_badge_account (account_id,badge_code)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE growth_badge_display (
    account_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    badge_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    version BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT fk_badge_display_wallet FOREIGN KEY (account_id) REFERENCES growth_wallet(account_id) ON DELETE RESTRICT,
    CONSTRAINT fk_badge_display_ownership FOREIGN KEY (badge_code,account_id) REFERENCES growth_user_badge(badge_code,account_id) ON DELETE RESTRICT,
    CONSTRAINT valid_badge_display_version CHECK (version >= 0 AND (version > 0 OR badge_code IS NULL)),
    CONSTRAINT valid_badge_display_time CHECK (created_at > 0 AND updated_at >= created_at)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
