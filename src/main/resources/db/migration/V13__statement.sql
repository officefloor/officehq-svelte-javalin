-- Statements. Taking a person's statement binds each of their counting (OPEN or SETTLED) claims
-- to the due figure it has at that moment: from then on the claim shows and totals stated_due
-- (null: it had no figure, n/a), whatever later rate or grade changes would make it, until the
-- person's next statement rebinds it. A claim not counting at a statement is unbound (live).
-- A settled claim's frozen due still takes precedence.
ALTER TABLE claim ADD COLUMN stated BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(19, 2);
-- Per person: how many statements were taken, and the last one's due-total (as shown, 'n/a' when
-- it had none) and date (the sheet's today when it was taken).
ALTER TABLE person ADD COLUMN statement_count INT DEFAULT 0 NOT NULL;
ALTER TABLE person ADD COLUMN stated_total VARCHAR(20);
ALTER TABLE person ADD COLUMN statement_date DATE;
