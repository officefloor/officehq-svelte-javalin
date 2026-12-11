-- A person's own terms are dated: person.terms are their terms from the beginning of time (null for
-- none); each person_terms row is their terms from its from-date until the next one, null where
-- they have none of their own from then (their grade's or the sheet's apply). A person and
-- from-date have one row; recording it again replaces it.
CREATE TABLE person_terms (
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    terms     INT,
    PRIMARY KEY (person_id, from_date)
);
CREATE TRIGGER person_terms_history AFTER INSERT, UPDATE, DELETE ON person_terms FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
