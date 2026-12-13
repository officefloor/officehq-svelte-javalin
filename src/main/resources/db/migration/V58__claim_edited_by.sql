-- The user who last edited a claim (through its form or its row's amount entry); null: never edited.
-- Like its opener, that user may not settle or approve it.
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(200);
