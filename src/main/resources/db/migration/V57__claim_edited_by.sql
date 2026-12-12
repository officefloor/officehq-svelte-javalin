-- Who last edited the claim (claim form or inline amount); NULL for a claim never edited. Like its
-- opener, that user cannot settle or approve it.
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(255);
