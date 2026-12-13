-- Statements. Taking a person's statement binds every claim of theirs that counts (open or settled)
-- at that moment to the due figure it has then: stated is true and stated_due holds that figure
-- (null when it was n/a). The claim then shows and totals that figure, whatever later rate or grade
-- changes would make it, until the person's next statement rebinds it (or, when the claim no
-- longer counts, unbinds it: stated false, stated_due null). A settled claim's settled_due still wins.
ALTER TABLE claim ADD COLUMN stated BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(14, 2);
-- On the person: how many statements were taken, and the last one's due-total (null: n/a, or none
-- taken) and date (the sheet's today when it was taken; null: none taken).
ALTER TABLE person ADD COLUMN statement_count INT NOT NULL DEFAULT 0;
ALTER TABLE person ADD COLUMN stated_total DECIMAL(14, 2);
ALTER TABLE person ADD COLUMN statement_date DATE;
