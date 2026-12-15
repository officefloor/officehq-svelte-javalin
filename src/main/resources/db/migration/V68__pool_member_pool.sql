-- A pool's member may be another pool of the sheet instead of a person: exactly one of person_id and
-- member_pool is set. A pool is a member of at most one pool; a person is in a pool at most once.
ALTER TABLE pool_member DROP PRIMARY KEY;
ALTER TABLE pool_member ALTER COLUMN person_id SET NULL;
ALTER TABLE pool_member ADD COLUMN member_pool VARCHAR(500);
ALTER TABLE pool_member ADD CONSTRAINT pool_member_one_kind
    CHECK ((person_id IS NULL) <> (member_pool IS NULL));
ALTER TABLE pool_member ADD CONSTRAINT pool_member_person_once UNIQUE (sheet_id, pool, person_id);
ALTER TABLE pool_member ADD CONSTRAINT pool_member_pool_once UNIQUE (sheet_id, member_pool);
ALTER TABLE pool_member ADD CONSTRAINT pool_member_pool_fk
    FOREIGN KEY (sheet_id, member_pool) REFERENCES pool (sheet_id, name);
