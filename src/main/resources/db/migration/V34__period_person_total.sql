-- Closing a period fixes each person's due-total for it as well, at that moment: one row per
-- person on the sheet then (0.00 for a person with no counted claim in it). A person added later
-- has no row and shows 0.00 for the closed period. Reopening the period deletes its rows. The
-- period's closed_total is the sum of its rows.
CREATE TABLE period_person_total (
    period_id BIGINT        NOT NULL REFERENCES period (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    total     DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
