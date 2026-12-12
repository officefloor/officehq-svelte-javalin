-- Each person's due-total for a closed period, fixed when the period was closed (one row for every
-- person on the sheet at that moment; a person added later has none and shows 0.00). Reopening the
-- period removes its rows, making the figures live again.
CREATE TABLE period_person_total (
    period_id BIGINT        NOT NULL REFERENCES period (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    due       DECIMAL(16, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
