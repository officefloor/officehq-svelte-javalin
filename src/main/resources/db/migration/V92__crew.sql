-- The sheet's crews: a name, stored without surrounding spaces and unique on the sheet, and a lead,
-- a person of the sheet; and its members, each a person of the sheet other than the lead, in a crew
-- at most once (a person may be in several crews).
CREATE TABLE crew (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(200) NOT NULL,
    lead_id   BIGINT       NOT NULL REFERENCES person (id),
    CONSTRAINT crew_unique UNIQUE (sheet_id, name)
);
CREATE TABLE crew_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    crew_id   BIGINT       NOT NULL REFERENCES crew (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    CONSTRAINT crew_member_unique UNIQUE (crew_id, person_id)
);
CREATE INDEX crew_member_crew ON crew_member (crew_id, id);
CREATE TRIGGER crew_undo AFTER INSERT, UPDATE, DELETE ON crew FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER crew_member_undo AFTER INSERT, UPDATE, DELETE ON crew_member FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
