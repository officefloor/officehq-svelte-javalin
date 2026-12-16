-- A plan's amount changes: the sheet's today the plan's amount was changed on and the new amount.
-- claim_plan.amount holds the amount in force now; it applies to the claims generated from then on,
-- while claims already generated keep theirs.
CREATE TABLE claim_plan_change (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id   VARCHAR(200)   NOT NULL REFERENCES sheet (id),
    plan_id    BIGINT         NOT NULL REFERENCES claim_plan (id) ON DELETE CASCADE,
    changed_on DATE           NOT NULL,
    amount     DECIMAL(14, 2) NOT NULL CHECK (amount >= 0)
);
CREATE INDEX claim_plan_change_plan ON claim_plan_change (plan_id);
