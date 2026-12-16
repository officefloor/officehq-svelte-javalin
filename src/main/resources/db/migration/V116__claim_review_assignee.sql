-- A steward can assign a REVIEW claim to a user: the user it was last assigned to (null when never).
ALTER TABLE claim ADD COLUMN review_assignee VARCHAR(255);
