-- A person's approver: a user who may approve or reject the person's PENDING claims as a steward may.
ALTER TABLE person ADD COLUMN approver VARCHAR(200);
