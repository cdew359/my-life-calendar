-- Execute once on miji_bookkeeping before deploying the new service.
-- Additive only: existing rows remain NULL for the owner to classify.
ALTER TABLE book_transaction
  ADD COLUMN scope VARCHAR(8) NULL,
  ADD CONSTRAINT valid_book_scope CHECK(scope IS NULL OR scope IN ('FAMILY','PERSONAL'));
