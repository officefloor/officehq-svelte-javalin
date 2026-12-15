-- A claim's comments, in the order they were written: each by its user, on the sheet's today then.
-- Its sheet is the claim's (no sheet_id of its own, so it follows the claim wherever the claim goes).
CREATE TABLE claim_comment (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    claim_id BIGINT NOT NULL,
    by_user VARCHAR(255) NOT NULL,
    made_on DATE NOT NULL,
    body VARCHAR(4000) NOT NULL
);
CREATE INDEX claim_comment_claim ON claim_comment (claim_id, id);
