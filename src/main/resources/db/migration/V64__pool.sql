-- A sheet's pools: each has a name (stored trimmed, unique on its sheet) and members. A member is a
-- person of the sheet with a share percent (two decimals, more than 0.00 and at most 100.00); a
-- person is in a pool at most once, and may be in several pools.
CREATE TABLE pool (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name VARCHAR(500) NOT NULL
);
CREATE UNIQUE INDEX pool_sheet_name ON pool (sheet_id, name);
CREATE TABLE pool_member (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    pool_id BIGINT NOT NULL REFERENCES pool (id),
    person_id BIGINT NOT NULL REFERENCES person (id),
    share DECIMAL(5, 2) NOT NULL CHECK (share > 0 AND share <= 100)
);
CREATE UNIQUE INDEX pool_member_person ON pool_member (pool_id, person_id);
