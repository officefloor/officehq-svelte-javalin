-- A pool member may be another pool of the sheet (member_pool_id) instead of a person: each member is
-- exactly one of the two. A pool is a member of at most one pool; it cannot contain itself through
-- any chain, and a chain of pools is at most three deep (both checked when a member is added).
ALTER TABLE pool_member ALTER COLUMN person_id SET NULL;
ALTER TABLE pool_member ADD COLUMN member_pool_id BIGINT REFERENCES pool (id);
ALTER TABLE pool_member ADD CONSTRAINT pool_member_one CHECK ((person_id IS NULL) <> (member_pool_id IS NULL));
ALTER TABLE pool_member ADD CONSTRAINT pool_member_pool_unique UNIQUE (member_pool_id);
-- Altering pool_member may leave its as-of trigger (V64) bound to the table's intermediate copy:
-- re-create it.
DROP TRIGGER pool_member_undo;
CREATE TRIGGER pool_member_undo AFTER INSERT, UPDATE, DELETE ON pool_member FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
