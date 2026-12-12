-- Each person's due-total for a period, fixed when the period was closed (a person added later has
-- none: 0.00). Removed when the period is reopened, so the figures are live again.
CREATE TABLE period_person_due (
    period_id BIGINT        NOT NULL REFERENCES period (id) ON DELETE CASCADE,
    person_id BIGINT        NOT NULL REFERENCES person (id) ON DELETE CASCADE,
    due       DECIMAL(19, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
