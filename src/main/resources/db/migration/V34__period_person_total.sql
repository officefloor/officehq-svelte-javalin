-- Each person's due-total for a closed period, fixed when the period was closed: the due of their
-- counting claims dated in it. A person with no line (added after the close) shows 0.00 for it.
-- The period's closed_total is the sum of these. Reopening deletes the period's lines.
CREATE TABLE period_person_total (
    period_id BIGINT NOT NULL REFERENCES period (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    total DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
