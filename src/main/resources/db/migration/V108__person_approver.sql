-- A person's approver: a user name who may approve or reject the person's PENDING claims as a
-- steward may (the opener and the last editor still may not). Null for none.
ALTER TABLE person ADD COLUMN approver VARCHAR(200);
