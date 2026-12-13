-- The sheet's crews: a name (trimmed, not blank, one crew per name on a sheet) and a lead chosen
-- from the sheet's people; seq keeps the order they were added.
CREATE TABLE crew (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(500) NOT NULL,
    lead_id  BIGINT       NOT NULL REFERENCES person (id),
    seq      BIGINT       AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, name)
);
-- A crew's members: people other than its lead, each at most once per crew; seq keeps the order
-- they were added.
CREATE TABLE crew_member (
    sheet_id  VARCHAR(200) NOT NULL,
    crew_name VARCHAR(500) NOT NULL,
    person_id BIGINT       NOT NULL REFERENCES person (id),
    seq       BIGINT       AUTO_INCREMENT,
    PRIMARY KEY (sheet_id, crew_name, person_id),
    FOREIGN KEY (sheet_id, crew_name) REFERENCES crew (sheet_id, name)
);
