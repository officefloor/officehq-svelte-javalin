-- A rate can be withdrawn: its newest version is removed and the version before it applies again.
-- Each older version keeps whether it was forward-only (the value claim_added_seq stood at when it
-- was saved), so the one restored applies to the same claims it did. NULL: it applies to every claim.
ALTER TABLE rate_version ADD COLUMN forward_after BIGINT;
