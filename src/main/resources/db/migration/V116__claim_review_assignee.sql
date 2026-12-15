-- The user a steward assigned a REVIEW claim to (one per claim; assigning again replaces it). The assignment
-- stays on the claim once it is reviewed.
CREATE TABLE claim_review_assignee (
    claim_id  BIGINT       NOT NULL PRIMARY KEY REFERENCES claim (id),
    user_name VARCHAR(200) NOT NULL
);
