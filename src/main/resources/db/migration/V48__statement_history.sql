-- Each statement taken of a person, in order (seq 1 is their first), with the due-total it recorded
-- (as person.stated_total) and the sheet's today when it was taken. A steward may cancel a person's
-- last statement: its row goes, and the person shows the one before it (or none). A person who had
-- statements before this history began is given one row for their last.
CREATE TABLE statement (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL,
    seq INT NOT NULL,
    stated_total VARCHAR(20),
    statement_date DATE,
    CONSTRAINT statement_person_seq UNIQUE (person_id, seq)
);
INSERT INTO statement (sheet_id, person_id, seq, stated_total, statement_date)
    SELECT sheet_id, id, statement_count, stated_total, statement_date FROM person WHERE statement_count > 0;
