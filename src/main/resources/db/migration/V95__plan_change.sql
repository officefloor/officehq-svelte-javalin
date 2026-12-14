-- A plan's amount changes: each on the sheet's today when it was made (changed_on), to the new
-- amount. The plan's amount is the latest; claims already generated keep theirs. Listed oldest first.
CREATE TABLE plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_id    BIGINT         NOT NULL REFERENCES plan (id),
    sheet_id   VARCHAR(200)   NOT NULL,
    changed_on DATE           NOT NULL,
    amount     DECIMAL(19, 2) NOT NULL
);
CREATE INDEX plan_change_plan ON plan_change (plan_id);
