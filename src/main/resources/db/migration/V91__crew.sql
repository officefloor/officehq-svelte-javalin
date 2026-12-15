-- The sheet's crews: a name (trimmed, not blank) is on a sheet at most once, with a lead, a person of the
-- sheet; added_seq keeps the order they were added in.
CREATE TABLE crew (
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name      VARCHAR(500) NOT NULL,
    lead_id   BIGINT       NOT NULL REFERENCES person (id),
    added_seq BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
-- A crew's members: people of the sheet other than the crew's lead, each in a crew at most once. A person
-- can be in several crews.
CREATE TABLE crew_member (
    sheet_id  VARCHAR(200) NOT NULL,
    crew      VARCHAR(500) NOT NULL,
    person_id BIGINT       NOT NULL REFERENCES person (id),
    added_seq BIGINT AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, crew, person_id),
    FOREIGN KEY (sheet_id, crew) REFERENCES crew (sheet_id, name)
);
