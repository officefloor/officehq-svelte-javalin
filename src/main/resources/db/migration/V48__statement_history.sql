-- Every statement taken of a person, numbered 1, 2, ... in the order taken, with its due-total (as
-- shown, 'n/a' when it had none) and date. The person's last statement can be cancelled: its row
-- goes, the claims it bound are live again, and the person shows the statement before it (or none).
CREATE TABLE person_statement (
    person_id      BIGINT      NOT NULL REFERENCES person (id),
    seq            INT         NOT NULL,
    stated_total   VARCHAR(20),
    statement_date DATE,
    PRIMARY KEY (person_id, seq)
);
-- A statement taken before this history was kept is recorded as the person's last.
INSERT INTO person_statement (person_id, seq, stated_total, statement_date)
    SELECT id, statement_count, stated_total, statement_date FROM person WHERE statement_count > 0;
