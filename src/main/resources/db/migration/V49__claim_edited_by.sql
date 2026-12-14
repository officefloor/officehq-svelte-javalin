-- The user who last edited a claim (through its editor or its amount entry); null when never edited.
-- Like its opener, that user cannot settle or approve it.
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(200);
