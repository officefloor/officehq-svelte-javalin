-- The sheet's crews: a name, stored without surrounding spaces and unique on the sheet (compared
-- without regard to case), and a lead chosen from the sheet's people; listed in the order added.
CREATE TABLE crew (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200) NOT NULL,
    name_key VARCHAR(200) GENERATED ALWAYS AS (LOWER(name)),
    lead_id  BIGINT       NOT NULL REFERENCES person (id),
    CONSTRAINT crew_name_unique UNIQUE (sheet_id, name_key)
);
CREATE TRIGGER crew_history AFTER INSERT, UPDATE, DELETE ON crew FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';

-- A crew's members, besides its lead: a person at most once per crew, never the crew's lead.
CREATE TABLE crew_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    crew_id   BIGINT       NOT NULL REFERENCES crew (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    CONSTRAINT crew_member_once UNIQUE (crew_id, person_id)
);
CREATE INDEX crew_member_crew ON crew_member (crew_id, id);
CREATE TRIGGER crew_member_history AFTER INSERT, UPDATE, DELETE ON crew_member FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
