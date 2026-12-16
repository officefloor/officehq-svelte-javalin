-- The user who last saved an edit of a claim (its form or its row's amount entry); null when never
-- edited. Like its opener, that user may not settle or approve it (four eyes).
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(200);
