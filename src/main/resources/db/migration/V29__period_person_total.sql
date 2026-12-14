-- Each person's due-total for a closed period, fixed when it was closed (the figures of their claims
-- that count dated in it, as PeriodController works them out). Closing writes a row for every person
-- on the sheet then; a person added later has none and shows 0.00. Reopening drops the period's
-- rows. The period's closed_total is the sum of its rows.
CREATE TABLE period_person_total (
    period_id BIGINT         NOT NULL REFERENCES period (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    total     DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
