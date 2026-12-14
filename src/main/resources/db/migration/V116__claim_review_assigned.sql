-- A steward can assign a REVIEW claim's review to a user. The assignment stays with the claim
-- whatever its status afterwards; the header counts the REVIEW claims assigned to the signed-in user.
ALTER TABLE claim ADD COLUMN review_assigned VARCHAR(200);
