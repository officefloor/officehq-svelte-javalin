-- The statements taken for each person, numbered from 1 in the order taken (seq), with the
-- due-total (NULL when it was n/a) and the date of each, so the last one can be cancelled and the
-- row shows the one before it. The person's statement_count, stated_total and statement_date stay
-- those of the last statement kept here.
CREATE TABLE statement (
    person_id   BIGINT       NOT NULL REFERENCES person (id),
    seq         INT          NOT NULL,
    stated_total DECIMAL(16, 2),
    statement_date DATE      NOT NULL,
    PRIMARY KEY (person_id, seq)
);
-- Statements taken before the history was kept: the last one is known, earlier ones are not.
INSERT INTO statement (person_id, seq, stated_total, statement_date)
    SELECT id, statement_count, stated_total, statement_date FROM person
    WHERE statement_count > 0 AND statement_date IS NOT NULL;
