-- The sheet's crews: a name (trimmed, not blank, one crew per name on a sheet), listed in the order
-- added, each with a lead (a person of the sheet) and members (people of the sheet other than the
-- lead, each at most once), listed in the order added.
CREATE TABLE crew (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(600) NOT NULL,
    lead_id  BIGINT       NOT NULL REFERENCES person (id),
    position BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, name)
);

CREATE TABLE crew_member (
    sheet_id  VARCHAR(200) NOT NULL,
    crew_name VARCHAR(600) NOT NULL,
    person_id BIGINT       NOT NULL REFERENCES person (id),
    position  BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, crew_name, person_id),
    FOREIGN KEY (sheet_id, crew_name) REFERENCES crew (sheet_id, name)
);
