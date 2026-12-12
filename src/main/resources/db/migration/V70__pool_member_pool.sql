-- A pool's member may be another pool of the same sheet instead of a person: exactly one of
-- person_id and member_pool_id is set. A pool is a member of at most one pool, never of itself
-- through any chain, and a chain of pools is at most three deep (checked by the server).
ALTER TABLE pool_member ALTER COLUMN person_id SET NULL;
ALTER TABLE pool_member ADD COLUMN member_pool_id BIGINT NULL REFERENCES pool (id);
ALTER TABLE pool_member ADD CONSTRAINT pool_member_one_kind
    CHECK ((person_id IS NULL) <> (member_pool_id IS NULL));
ALTER TABLE pool_member ADD CONSTRAINT pool_member_pool_once UNIQUE (member_pool_id);
