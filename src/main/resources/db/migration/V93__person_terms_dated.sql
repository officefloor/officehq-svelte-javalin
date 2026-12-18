-- A person's own terms are dated: a save with a from-date records the terms (null: none, so the
-- grade's or the sheet's terms apply) from that date, keeping the ones already recorded and
-- replacing one recorded from the same date. person.terms stays the terms from the beginning of
-- time. The person's terms in force on a date are those of the latest from-date on or before it,
-- else person.terms.
CREATE TABLE person_terms (
    person_id BIGINT NOT NULL REFERENCES person (id),
    from_date DATE   NOT NULL,
    terms     INT,
    PRIMARY KEY (person_id, from_date)
);
-- Rewound by the as-of view like every other row of a sheet.
CREATE TRIGGER person_terms_undo AFTER INSERT, UPDATE, DELETE ON person_terms FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
