-- Closing a period fixes, at that moment, each person's due-total for it (the figures of their
-- counting claims dated in it), for every person then on the sheet. A person with no row for a
-- closed period (added later) shows 0.00 for it. Reopening the period removes its rows.
CREATE TABLE period_person_total (
    period_id BIGINT        NOT NULL REFERENCES period (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    total     DECIMAL(16, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
