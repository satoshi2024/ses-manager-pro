package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 保全の記録の増え方を見るための数（内容は読まない）。更新の前・変更の直前・失敗の後に読み、作業の間に記録が増えていない
 * （app が止まっていた）ことと、snapshot から戻して失う記録が無いことを確かめるために使う。
 */
record JournalRecords(String heads, String revisions, String leaseGenerations, String events, String leases) {

    private static final String SQL = "SELECT (SELECT COUNT(*) FROM pj_head), (SELECT COALESCE(SUM(revision), 0) FROM pj_head), "
            + "(SELECT COALESCE(SUM(lease_generation), 0) FROM pj_head), (SELECT COUNT(*) FROM pj_event), "
            + "(SELECT COUNT(*) FROM pj_lease)";

    static JournalRecords read(Connection connection) throws SQLException {
        List<String> row = MigratorConnections.rows(connection, SQL).get(0);
        return new JournalRecords(row.get(0), row.get(1), row.get(2), row.get(3), row.get(4));
    }

    /** 証拠に出す形。 */
    Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("heads", heads);
        map.put("revisions", revisions);
        map.put("leaseGenerations", leaseGenerations);
        map.put("events", events);
        map.put("leases", leases);
        return map;
    }
}
