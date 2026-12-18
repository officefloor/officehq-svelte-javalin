-- Every change to a sheet's stored rows, in the order made: the table, the kind of change (I, U, D),
-- the sheet's today when it was made, the row's key (its primary key, or its whole content when the
-- table has none) and, for an insert, the row; for an update, the columns it changed. Written by the
-- History trigger on each table (see History.install). A statement as of a date replays the changes
-- made while the sheet's today was on or before it to see the sheet as it stood then.
CREATE TABLE row_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    table_name VARCHAR(200) NOT NULL,
    op CHAR(1) NOT NULL,
    made_on DATE NOT NULL,
    row_key VARBINARY(1000000) NOT NULL,
    row_data VARBINARY(1000000)
);
CREATE INDEX row_history_sheet ON row_history (sheet_id, id);
