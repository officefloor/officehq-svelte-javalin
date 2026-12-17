-- A sheet's crews: a crew's name is unique on its sheet, and it has a lead, a person of the sheet.
-- A crew's members are other people of the sheet; a person is a member of a crew at most once and
-- is never a member of a crew they lead.
CREATE TABLE crew (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(255) NOT NULL,
    lead_id   BIGINT NOT NULL REFERENCES person (id),
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT crew_name UNIQUE (sheet_id, name)
);

CREATE TABLE crew_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    crew_id   BIGINT NOT NULL REFERENCES crew (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    by_user   VARCHAR(255) NOT NULL,
    CONSTRAINT crew_member_once UNIQUE (crew_id, person_id)
);
