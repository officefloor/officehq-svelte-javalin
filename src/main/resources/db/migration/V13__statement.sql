-- Statements. A person's statement count, the due-total of their last statement (two decimals,
-- or 'n/a' when it had no figure) and the sheet's today when it was taken (NULL before the first).
ALTER TABLE person ADD COLUMN statement_count INT DEFAULT 0 NOT NULL;
ALTER TABLE person ADD COLUMN stated_total VARCHAR(20);
ALTER TABLE person ADD COLUMN statement_date DATE;
-- A claim that counted at its person's last statement is bound (stated) to the due it had then
-- (stated_due; NULL when it had none, n/a). It shows and totals that figure, whatever later rate or
-- grade changes would make it, until the next statement rebinds or unbinds it. A settled claim's
-- frozen settled_due still comes first.
ALTER TABLE claim ADD COLUMN stated BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(14, 2);
