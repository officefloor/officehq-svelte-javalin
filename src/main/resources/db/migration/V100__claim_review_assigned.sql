-- The user a steward assigned a REVIEW claim's review to (null when never assigned). It stays as it
-- was once the claim leaves REVIEW.
ALTER TABLE claim ADD COLUMN review_assigned VARCHAR(200);
