-- The user a steward assigned a REVIEW claim to (null: none). It stays on the claim once reviewed.
ALTER TABLE claim ADD COLUMN review_assignee VARCHAR(200);
