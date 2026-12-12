-- A steward can lock a period: while locked it cannot be reopened. Locking and unlocking change
-- nothing else about it.
ALTER TABLE period ADD COLUMN locked BOOLEAN DEFAULT FALSE NOT NULL;
