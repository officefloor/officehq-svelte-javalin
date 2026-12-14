-- A person's approver: a user name (trimmed) who may approve or reject the person's PENDING claims
-- as a steward may, or NULL for none.
ALTER TABLE person ADD COLUMN approver VARCHAR(200);
