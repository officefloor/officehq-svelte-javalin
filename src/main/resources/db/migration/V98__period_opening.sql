-- Each person's opening balance for a period: pasted amounts added up, counted in the person's
-- carried figure for the period (live, and in the figure fixed when the period is closed).
CREATE TABLE period_opening (
    period_id BIGINT         NOT NULL REFERENCES period (id),
    person_id BIGINT         NOT NULL REFERENCES person (id),
    sheet_id  VARCHAR(200)   NOT NULL,
    amount    DECIMAL(16, 2) NOT NULL,
    PRIMARY KEY (period_id, person_id)
);
