-- Each statement taken on a person, in order (seq 1 is the first), so the last one can be cancelled
-- and the person then shows the one before it. due_total is the statement's due-total ('n/a' when it
-- had none), statement_date the sheet's today when it was taken.
CREATE TABLE statement (
    sheet_id VARCHAR(200) NOT NULL,
    person_id BIGINT NOT NULL,
    seq INT NOT NULL,
    due_total VARCHAR(20) NOT NULL,
    statement_date DATE NOT NULL,
    PRIMARY KEY (sheet_id, person_id, seq)
);
-- People stated before this history was kept: their last statement is known.
INSERT INTO statement (sheet_id, person_id, seq, due_total, statement_date)
    SELECT sheet_id, id, statement_count, stated_total, statement_date FROM person
    WHERE statement_count > 0 AND stated_total IS NOT NULL AND statement_date IS NOT NULL;
