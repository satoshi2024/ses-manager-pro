package com.ses.migrator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 古い instance にだけある登録を探す処理（{@link LostRecords#compare}）を、試験の application と同じ schema の 2 つの H2 で確かめる。戻した DB と
 * 古い instance を 1 つずつに見立てる。
 */
class LostRecordsTest {

    private static final LostRecords.Source ENGINEERS = LostRecords.SOURCES.get(0);
    private static final LostRecords.Source INVOICES = LostRecords.SOURCES.stream().filter(source -> source.table().equals(LostRecords.INVOICES))
            .findFirst().orElseThrow();

    private UploadsTestDatabase restored;
    private UploadsTestDatabase old;

    @BeforeEach
    void 二つのDBを作る() throws Exception {
        restored = UploadsTestDatabase.create();
        old = UploadsTestDatabase.create();
        for (UploadsTestDatabase database : List.of(restored, old)) {
            database.sql("DELETE FROM t_engineer");
            database.sql("DELETE FROM t_invoice");
        }
    }

    @AfterEach
    void 閉じる() throws Exception {
        restored.close();
        old.close();
    }

    @Test
    void 古いinstanceにだけある行を戻す時点の直前に始まった物も含めて見つける() throws Exception {
        for (long id : new long[]{5001, 5002, 5003, 5005}) {
            engineer(restored, id);
        }
        for (long id : new long[]{5001, 5002, 5003, 5004, 5005, 5006, 5007, 5009}) {
            engineer(old, id);
        }
        LostRecords.Found found = LostRecords.compare(ENGINEERS, restored.connection(), old.connection());
        assertThat(found.missing()).isFalse();
        assertThat(found.tooMany()).isFalse();
        // 5004 は戻した DB の最大の ID より前（戻す時点の直前に始まり、後で確定した登録）
        assertThat(found.rows()).extracting(LostRecords.Row::id).containsExactly(5004L, 5006L, 5007L, 5009L);
        assertThat(found.rows()).allSatisfy(row -> {
            assertThat(row.createdAt()).startsWith("2026-12-08 10:");
            assertThat(row.invoiceNo()).isNull();
        });
        assertThat(LostRecords.ranges(found.rows().stream().map(LostRecords.Row::id).toList())).containsExactly("5004", "5006〜5007", "5009");
    }

    @Test
    void 戻したDBにだけある行と古いinstanceの行が無い表は一覧に出さない() throws Exception {
        engineer(restored, 7001);
        assertThat(LostRecords.compare(ENGINEERS, restored.connection(), old.connection()).rows()).isEmpty();
        engineer(old, 7001);
        assertThat(LostRecords.compare(ENGINEERS, restored.connection(), old.connection()).rows()).isEmpty();
    }

    @Test
    void 請求書は番号と状態と取消を読み戻したDBの最後の番号を引ける() throws Exception {
        invoice(restored, 8001, "INV-202612-0001", "送付済", 0);
        invoice(restored, 8002, "INV-202612-0002", "未送付", 0);
        invoice(old, 8001, "INV-202612-0001", "送付済", 0);
        invoice(old, 8002, "INV-202612-0002", "未送付", 0);
        invoice(old, 8003, "INV-202612-0003", "送付済", 0);
        invoice(old, 8004, "INV-202612-0004", "送付済", 1);
        invoice(old, 8005, "INV-202701-0001", "送付済", 0);
        LostRecords.Found found = LostRecords.compare(INVOICES, restored.connection(), old.connection());
        assertThat(found.rows()).extracting(LostRecords.Row::id).containsExactly(8003L, 8004L, 8005L);
        Map<String, List<String>> groups = LostRecords.invoiceNumbers(found.rows());
        assertThat(groups).containsExactly(
                Map.entry("2026-12（送付済・取消）", List.of("INV-202612-0004")),
                Map.entry("2026-12（送付済）", List.of("INV-202612-0003")),
                Map.entry("2027-01（送付済）", List.of("INV-202701-0001")));
        assertThat(LostRecords.lastInvoiceNo(restored.connection(), "INV-202612-")).isEqualTo("INV-202612-0002");
        assertThat(LostRecords.lastInvoiceNo(restored.connection(), "INV-202701-")).isNull();
    }

    @Test
    void 表が無ければ無いと返し最後の操作の時刻は操作の記録から読む() throws Exception {
        old.sql("DROP TABLE t_candidate");
        LostRecords.Source candidates = LostRecords.SOURCES.stream().filter(source -> source.table().equals("t_candidate")).findFirst().orElseThrow();
        LostRecords.Found found = LostRecords.compare(candidates, restored.connection(), old.connection());
        assertThat(found.missing()).isTrue();
        assertThat(found.rows()).isEmpty();
        restored.sql("DELETE FROM t_audit_log");
        assertThat(LostRecords.lastOperationAt(restored.connection())).isNull();
    }

    private static void engineer(UploadsTestDatabase database, long id) throws Exception {
        database.sql("INSERT INTO t_engineer (id, full_name, employment_type, created_at) VALUES (" + id + ", '氏名は読まない', '正社員', "
                + "TIMESTAMP '2026-12-08 10:" + String.format("%02d", id % 60) + ":00')");
    }

    private static void invoice(UploadsTestDatabase database, long id, String number, String status, int deleted) throws Exception {
        database.sql("INSERT INTO t_invoice (id, invoice_no, customer_id, billing_month, subtotal, tax, total, status, deleted_flag, created_at) VALUES ("
                + id + ", '" + number + "', 1, '" + number.substring(4, 8) + "-" + number.substring(8, 10) + "', 100, 10, 110, '" + status + "', "
                + deleted + ", TIMESTAMP '2026-12-08 10:30:00')");
    }
}
