-- A person's claims: an amount (0.00 or more, two decimals), a date (defaults to the sheet's
-- today) and a note (may be empty). Listed newest first (by id).
CREATE TABLE claim (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    person_id  BIGINT         NOT NULL REFERENCES person (id),
    amount     DECIMAL(19, 2) NOT NULL CHECK (amount >= 0),
    claim_date DATE           NOT NULL,
    note       VARCHAR(2000)  DEFAULT '' NOT NULL
);
CREATE INDEX claim_person ON claim (person_id, id);
