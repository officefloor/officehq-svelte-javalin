-- Statements. A person's statement count, and the due-total and date (the sheet's today) of their
-- last statement (both NULL before the first; the total is also NULL when it was n/a).
ALTER TABLE person ADD COLUMN statement_count INT NOT NULL DEFAULT 0;
ALTER TABLE person ADD COLUMN stated_total DECIMAL(16, 2);
ALTER TABLE person ADD COLUMN statement_date DATE;
-- A claim bound by its person's last statement to the figure it had then (stated_due; NULL when
-- that figure was n/a). An unbound claim (stated = FALSE) has a live figure.
ALTER TABLE claim ADD COLUMN stated BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE claim ADD COLUMN stated_due DECIMAL(14, 2);
