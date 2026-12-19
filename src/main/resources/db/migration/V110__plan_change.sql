-- A plan's amount can be changed. Each change is a row: the sheet's today it was made on and the
-- new amount. plan.amount holds the amount in effect now, used for the claims generated from then
-- on; claims already generated keep theirs.
CREATE TABLE plan_change (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    plan_id BIGINT NOT NULL REFERENCES plan (id),
    changed_on DATE NOT NULL,
    amount DECIMAL(19, 2) NOT NULL
);
