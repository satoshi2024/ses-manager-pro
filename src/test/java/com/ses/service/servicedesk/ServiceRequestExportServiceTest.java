package com.ses.service.servicedesk;

import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.entity.Customer;
import com.ses.mapper.CustomerMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ServiceRequestExportServiceTest {

    @Autowired
    private ServiceRequestExportService exportService;

    @Autowired
    private ServiceRequestService serviceRequestService;

    @Autowired
    private CustomerMapper customerMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private Customer testCustomer;
    private Long createdRequestId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        testCustomer = Customer.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .companyName("CSVテスト顧客-" + UUID.randomUUID().toString().substring(0, 6))
                .build();
        customerMapper.insert(testCustomer);

        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("BILLING")
                .priority("P2")
                .subject("CSVエクスポート検証問い合わせ")
                .description("請求書送付先変更の依頼")
                .build();
        createdRequestId = serviceRequestService.createRequest(req, 100L, false, null).getId();
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    @DisplayName("CSVエクスポートがUTF-8 BOM付きで出力されヘッダーとデータが含まれること")
    void testExportCsv_withBomAndHeaders() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportRequestsToCsv(baos, null, null, null, null, testCustomer.getId());

        byte[] bytes = baos.toByteArray();
        assertTrue(bytes.length > 3, "データが出力されていること");

        byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        assertArrayEquals(bom, new byte[]{bytes[0], bytes[1], bytes[2]}, "先頭にUTF-8 BOMが付与されていること");

        String csvText = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        assertTrue(csvText.contains("リクエスト番号") && csvText.contains("顧客名") && csvText.contains("カテゴリ"),
                "ヘッダー行が含まれていること");
        assertTrue(csvText.contains("CSVエクスポート検証問い合わせ"), "作成した問い合わせデータが含まれていること");
        assertTrue(csvText.contains(testCustomer.getCompanyName()), "顧客名が含まれていること");
    }

    @Test
    @DisplayName("CSVのユーザー入力フィールドは数式として解釈されないこと")
    void testExportCsv_neutralizesFormulaFields() {
        Customer formulaCustomer = Customer.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .companyName("=1+1")
                .build();
        customerMapper.insert(formulaCustomer);
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(formulaCustomer.getId()).category("BILLING").priority("P2")
                .subject("+cmd").description("@SUM(A1)\r\n次の行").build();
        serviceRequestService.createRequest(req, 100L, false, null);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportRequestsToCsv(baos, null, null, null, null, formulaCustomer.getId());
        String csvText = new String(baos.toByteArray(), 3, baos.size() - 3, StandardCharsets.UTF_8);
        assertTrue(csvText.contains("'=1+1"));
        assertTrue(csvText.contains("'+cmd"));
    }

    /**
     * #337 M3: 初回応答日時列・解決日時列は現在ラウンドのclock値に揃える。再オープン後
     * （現在ラウンド未応答・未解決）は本体に残る1回目ラウンドの日時を出さず空欄にし、
     * 判定も未応答・未解決になること。現在ラウンドで実績がある場合はclockの日時が出ること。
     */
    @Test
    @DisplayName("CSV初回応答日時列・解決日時列は現在ラウンドのclock値に揃うこと (#337)")
    void testExportCsv_firstResponseColumnUsesCurrentRoundClock() {
        // 本体（1回目ラウンド）の初回応答日時・解決日時だけが残り、現在ラウンドは未応答・未解決の状態を作る。
        jdbcTemplate.update("UPDATE t_service_request SET first_response_at = ?, resolved_at = ?, "
                        + "reopen_count = 1, status = 'IN_PROGRESS' WHERE id = ?",
                java.sql.Timestamp.valueOf("2026-01-01 09:00:00"),
                java.sql.Timestamp.valueOf("2026-01-03 15:00:00"), createdRequestId);
        jdbcTemplate.update("UPDATE t_service_sla_clock SET round_no = 2, first_responded_at = NULL, "
                + "resolved_at = NULL WHERE service_request_id = ?", createdRequestId);

        String[] columns = exportRowColumns();
        assertEquals("", columns[7], "現在ラウンド未応答なら初回応答日時列は空欄: " + String.join(",", columns));
        assertTrue(columns[8].contains("未応答"), "SLA判定も未応答: " + columns[8]);
        assertEquals("", columns[10], "現在ラウンド未解決なら解決日時列は空欄: " + String.join(",", columns));
        assertTrue(columns[11].contains("未解決"), "SLA判定も未解決: " + columns[11]);

        // 現在ラウンドで応答・解決済みならclockの日時を出し、本体の古い日時を出さない。
        jdbcTemplate.update("UPDATE t_service_sla_clock SET first_responded_at = ?, resolved_at = ? "
                        + "WHERE service_request_id = ?",
                java.sql.Timestamp.valueOf("2026-02-02 10:30:00"),
                java.sql.Timestamp.valueOf("2026-02-04 16:45:00"), createdRequestId);
        columns = exportRowColumns();
        assertTrue(columns[7].contains("2026-02-02 10:30"), "clockの初回応答日時: " + columns[7]);
        assertTrue(!columns[7].contains("2026-01-01"), "本体の旧ラウンド日時を出さない: " + columns[7]);
        assertTrue(columns[10].contains("2026-02-04 16:45"), "clockの解決日時: " + columns[10]);
        assertTrue(!columns[10].contains("2026-01-03"), "本体の旧ラウンド解決日時を出さない: " + columns[10]);
    }

    private String[] exportRowColumns() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        exportService.exportRequestsToCsv(baos, null, null, null, null, testCustomer.getId());
        String csvText = new String(baos.toByteArray(), 3, baos.size() - 3, StandardCharsets.UTF_8);
        String dataLine = csvText.lines().skip(1).findFirst().orElseThrow();
        return dataLine.split(",", -1);
    }
}
