-- The signed-in user who last edited the claim (through the claim form or the row's amount entry);
-- NULL for a claim never edited. Like its opener, the last editor may not settle or approve it.
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(255);
