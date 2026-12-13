-- The sheet's crews: a name (trimmed, not blank, at most once per sheet) and a lead, a person of the
-- sheet. Members are other people of the sheet: never the crew's lead, at most once in a crew.
CREATE TABLE crew (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    name     VARCHAR(200) NOT NULL,
    lead_id  BIGINT NOT NULL,
    UNIQUE (sheet_id, name)
);

CREATE TABLE crew_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL,
    crew_id   BIGINT NOT NULL,
    person_id BIGINT NOT NULL,
    UNIQUE (crew_id, person_id)
);
