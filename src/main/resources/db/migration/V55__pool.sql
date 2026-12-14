-- The sheet's pools: a name (trimmed, not blank, one pool per name on a sheet), listed in the order
-- added, each with members: a person of the sheet with a share percent (more than 0.00, at most
-- 100.00). A person is in a pool at most once, but may be in several pools.
CREATE TABLE pool (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(600) NOT NULL,
    position BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, name)
);

CREATE TABLE pool_member (
    sheet_id  VARCHAR(200)  NOT NULL,
    pool_name VARCHAR(600)  NOT NULL,
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL CHECK (share > 0 AND share <= 100),
    position  BIGINT        NOT NULL,
    PRIMARY KEY (sheet_id, pool_name, person_id),
    FOREIGN KEY (sheet_id, pool_name) REFERENCES pool (sheet_id, name)
);
