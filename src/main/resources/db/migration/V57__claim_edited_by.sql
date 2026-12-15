-- The user who last saved a claim through its form or its row's amount entry; null until it is edited.
-- Like its opener, they may not settle or approve it (four eyes).
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(255);
