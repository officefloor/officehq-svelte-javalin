-- The user a steward assigned a REVIEW claim to; null when none.
ALTER TABLE claim ADD COLUMN review_assignee VARCHAR(200);
