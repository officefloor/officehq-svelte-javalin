package net.officefloor.hq.app;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * The H2 trigger on each table {@link History} follows (see V48__row_history.sql): records every
 * insert, update and delete of a row as its next version, in the changing transaction.
 */
public final class HistoryTrigger implements org.h2.api.Trigger {

    private History.Table table;

    @Override
    public void init(Connection conn, String schemaName, String triggerName, String tableName, boolean before,
            int type) throws SQLException {
        table = History.table(conn, tableName);
    }

    @Override
    public void fire(Connection conn, Object[] oldRow, Object[] newRow) throws SQLException {
        History.record(conn, table, oldRow, newRow);
    }
}
