-- Statements. Taking a person's statement binds each of their claims that counts (OPEN or SETTLED)
-- to the figure it has at that moment: stated is set and stated_due holds the figure (empty when
-- it had none), which the claim then shows and totals until the next statement rebinds it. A claim
-- that does not count at a statement is left unbound (stated cleared, its due live again).
ALTER TABLE claim ADD COLUMN stated BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(14, 2);
-- A person's statements: how many were taken, and the last one's due-total ('n/a' when it had
-- none) and date (the sheet's today when it was taken).
ALTER TABLE person ADD COLUMN statement_count INT DEFAULT 0 NOT NULL;
ALTER TABLE person ADD COLUMN stated_total VARCHAR(20);
ALTER TABLE person ADD COLUMN statement_date DATE;
