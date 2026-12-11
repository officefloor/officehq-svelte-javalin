-- The sheet's pools: a name, stored without surrounding spaces and unique on the sheet (compared
-- without regard to case), listed in the order they were added.
CREATE TABLE pool (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200) NOT NULL,
    name_key VARCHAR(200) GENERATED ALWAYS AS (LOWER(name)),
    CONSTRAINT pool_name_unique UNIQUE (sheet_id, name_key)
);
CREATE TRIGGER pool_history AFTER INSERT, UPDATE, DELETE ON pool FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';

-- A pool's members: a person at most once per pool, with a share in hundredths of a percent
-- (1 to 10000, i.e. 0.01% to 100.00%). A person may be in several pools.
CREATE TABLE pool_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200) NOT NULL REFERENCES sheet (id),
    pool_id   BIGINT       NOT NULL REFERENCES pool (id),
    person_id BIGINT       NOT NULL REFERENCES person (id),
    share     INT          NOT NULL CHECK (share > 0 AND share <= 10000),
    CONSTRAINT pool_member_once UNIQUE (pool_id, person_id)
);
CREATE INDEX pool_member_pool ON pool_member (pool_id, id);
CREATE TRIGGER pool_member_history AFTER INSERT, UPDATE, DELETE ON pool_member FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
