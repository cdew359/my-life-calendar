CREATE TABLE IF NOT EXISTS book_ledger (
 id VARCHAR(36) PRIMARY KEY,
 owner_id VARCHAR(48) NOT NULL UNIQUE,
 name VARCHAR(40) NOT NULL,
 currency VARCHAR(3) NOT NULL,
 created_at BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS book_category (
 id VARCHAR(36) PRIMARY KEY,
 ledger_id VARCHAR(36) NOT NULL,
 code VARCHAR(32) NOT NULL,
 type VARCHAR(7) NOT NULL,
 name VARCHAR(40) NOT NULL,
 sort_order INT NOT NULL,
 UNIQUE(ledger_id,code),
 CONSTRAINT fk_book_category_ledger FOREIGN KEY(ledger_id) REFERENCES book_ledger(id)
);
CREATE TABLE IF NOT EXISTS book_transaction (
 id VARCHAR(36) PRIMARY KEY,
 ledger_id VARCHAR(36) NOT NULL,
 client_request_id VARCHAR(36) NOT NULL,
 create_fingerprint VARCHAR(64) NOT NULL,
 type VARCHAR(7) NOT NULL,
 amount_cent BIGINT NOT NULL,
 category_id VARCHAR(36) NOT NULL,
 occurred_on DATE NOT NULL,
 remark VARCHAR(200) NOT NULL,
 version BIGINT NOT NULL,
 created_at BIGINT NOT NULL,
 updated_at BIGINT NOT NULL,
 deleted_at BIGINT,
 scope VARCHAR(8),
 CONSTRAINT valid_book_scope CHECK(scope IS NULL OR scope IN ('FAMILY','PERSONAL')),
 UNIQUE(ledger_id,client_request_id),
 CONSTRAINT fk_book_transaction_ledger FOREIGN KEY(ledger_id) REFERENCES book_ledger(id),
 CONSTRAINT fk_book_transaction_category FOREIGN KEY(category_id) REFERENCES book_category(id),
 CONSTRAINT positive_amount CHECK(amount_cent BETWEEN 1 AND 9999999999),
 CONSTRAINT valid_book_type CHECK(type IN ('INCOME','EXPENSE')),
 INDEX book_month (ledger_id,deleted_at,occurred_on,created_at,id),
 INDEX book_category_month (ledger_id,deleted_at,occurred_on,type,category_id)
);
