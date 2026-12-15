-- A plan's amount changes: made on a day (the sheet's today) to a new amount. The plan's own amount is the
-- latest; the claims generated from then on take it, those already generated keep theirs.
CREATE TABLE plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT         NOT NULL REFERENCES plan (id),
    changed_on DATE           NOT NULL,
    amount     DECIMAL(19, 2) NOT NULL
);
