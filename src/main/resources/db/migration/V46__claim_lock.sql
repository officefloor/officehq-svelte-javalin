-- A claim's editor held open by a user: the claim is locked for every other user until the editor
-- is saved or cancelled, or the sheet's today changes (which removes every lock of the sheet).
CREATE TABLE claim_lock (
    claim_id  BIGINT       PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    user_name VARCHAR(200) NOT NULL
);
CREATE INDEX claim_lock_sheet ON claim_lock (sheet_id);
