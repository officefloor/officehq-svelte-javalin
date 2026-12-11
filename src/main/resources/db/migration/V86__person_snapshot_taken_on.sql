-- A snapshot is taken as the sheet's today moves off a day onto another: taken_on is the day it moved
-- onto. Seen as of a date before that day, the move had not yet been made, so the snapshot had not
-- been taken (NULL: not known, judged by taken_for alone).
ALTER TABLE person_snapshot ADD COLUMN taken_on DATE;
