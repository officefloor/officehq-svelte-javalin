-- The user a steward assigned a REVIEW claim to (null: none). Kept once the claim leaves REVIEW.
ALTER TABLE claim ADD COLUMN review_user VARCHAR(200);
