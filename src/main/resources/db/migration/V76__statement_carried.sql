-- Statements carried to another person by a merge or a transfer rank behind that person's own: a person's
-- last statement is their lowest-ranked one, then the latest taken (by id). Statements taken rank 0; a
-- person's statements carried to someone who already has statements rank after all of theirs.
ALTER TABLE statement ADD COLUMN carried_rank INT NOT NULL DEFAULT 0;
