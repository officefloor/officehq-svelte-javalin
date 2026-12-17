-- The sheet's pools: a name, stored without surrounding spaces and unique on the sheet, and its
-- members, each a person of the sheet with a share percent (more than 0.00, at most 100.00). A person
-- is in a pool at most once, and may be in several pools.
CREATE TABLE pool (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    name     VARCHAR(200) NOT NULL,
    CONSTRAINT pool_unique UNIQUE (sheet_id, name)
);
CREATE TABLE pool_member (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL REFERENCES sheet (id),
    pool_id   BIGINT        NOT NULL REFERENCES pool (id),
    person_id BIGINT        NOT NULL REFERENCES person (id),
    share     DECIMAL(5, 2) NOT NULL CHECK (share > 0 AND share <= 100),
    CONSTRAINT pool_member_unique UNIQUE (pool_id, person_id)
);
CREATE INDEX pool_member_pool ON pool_member (pool_id, id);
CREATE TRIGGER pool_undo AFTER INSERT, UPDATE, DELETE ON pool FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
CREATE TRIGGER pool_member_undo AFTER INSERT, UPDATE, DELETE ON pool_member FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
