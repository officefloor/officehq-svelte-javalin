-- A sheet's crews: a name (trimmed, not blank, each on the sheet once) and a lead, a person of the
-- same sheet; in the order added.
CREATE TABLE crew (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id       VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name           VARCHAR(200) NOT NULL,
    lead_person_id BIGINT       NOT NULL REFERENCES person (id),
    UNIQUE (sheet_id, name)
);
-- A crew's members, besides its lead: people of the same sheet, each in a crew at most once, in the
-- order added. A person can be in several crews.
CREATE TABLE crew_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    crew_id   BIGINT NOT NULL REFERENCES crew (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    UNIQUE (crew_id, person_id)
);
