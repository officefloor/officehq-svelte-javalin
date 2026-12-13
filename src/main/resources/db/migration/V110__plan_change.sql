-- A plan's amount may be changed. Each change is a row: changed_on is the sheet's today when it was
-- made and amount the new amount (also kept as plan.amount, which generate uses from then on; claims
-- already generated keep theirs). A plan lists its changes oldest first.
CREATE TABLE plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200) NOT NULL,
    plan_id    BIGINT NOT NULL,
    changed_on DATE NOT NULL,
    amount     DECIMAL(14, 2) NOT NULL
);
