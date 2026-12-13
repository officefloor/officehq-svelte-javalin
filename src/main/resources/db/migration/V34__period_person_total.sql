-- Closing a period also fixes each person's due-total for it at that moment: one row per person on
-- the sheet when it was closed (a person added later has none, and shows 0.00). Reopening the
-- period removes its rows, so the figures are live again. The period's closed_total is the sum of
-- these rows.
CREATE TABLE period_person_total (
    period_id BIGINT         NOT NULL REFERENCES period (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    total     DECIMAL(14, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
