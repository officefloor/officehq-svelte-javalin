-- A sheet's crews: each has a name (stored trimmed, unique on its sheet) and a lead, a person of
-- the sheet. Its members are other people of the sheet, each at most once, never the lead.
CREATE TABLE crew (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name VARCHAR(500) NOT NULL,
    lead_id BIGINT NOT NULL REFERENCES person (id)
);
CREATE UNIQUE INDEX crew_sheet_name ON crew (sheet_id, name);
CREATE TABLE crew_member (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    crew_id BIGINT NOT NULL REFERENCES crew (id),
    person_id BIGINT NOT NULL REFERENCES person (id)
);
CREATE UNIQUE INDEX crew_member_person ON crew_member (crew_id, person_id);
