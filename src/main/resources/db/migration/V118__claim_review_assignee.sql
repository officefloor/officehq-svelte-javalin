-- The user a steward assigned a REVIEW claim to (null when never assigned); kept once the review is done.
ALTER TABLE claim ADD COLUMN review_assignee VARCHAR(200);
