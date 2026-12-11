-- A closed period's due-total for each person on the sheet when it was closed: the due of their
-- claims that count dated in the period, fixed then. A person added later has no row (0.00). The
-- rows go when the period is reopened. The period's closed_total is the sum of these.
CREATE TABLE period_person_total (
    period_id BIGINT        NOT NULL REFERENCES period (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    total     DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
