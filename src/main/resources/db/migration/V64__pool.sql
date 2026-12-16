-- The sheet's pools: a name (stored trimmed, unique on the sheet) and members. A member is a person
-- of the sheet with a share percent (more than 0.00, at most 100.00, two decimals); a person is in a
-- pool at most once but may be in several pools. A pool's total share counts a retired member's
-- share (one with a retirement date, whatever the date) as 0.00; it is balanced at exactly 100.00.
CREATE TABLE pool (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200) NOT NULL
);
CREATE UNIQUE INDEX pool_sheet_name ON pool (sheet_id, name);

CREATE TABLE pool_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    pool_id   BIGINT        NOT NULL REFERENCES pool (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL CHECK (share > 0 AND share <= 100)
);
CREATE UNIQUE INDEX pool_member_pool_person ON pool_member (pool_id, person_id);
