-- Whether a reminder has escalated the claim (ESCALATE); a claim is escalated at most once, ever.
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
