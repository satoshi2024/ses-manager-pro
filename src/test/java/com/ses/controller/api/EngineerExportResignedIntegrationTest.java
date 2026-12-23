package com.ses.controller.api;

import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.OrganizationScopeService;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 要員一覧のExcel・CSV出力の退社済み（#1018）を、実SQL（H2）で確かめる。
 * 管理者・人事は条件を付けなくても退社済みを含み、他のロールには含めない。tenantの境界（#1011）は保つ。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@Transactional
class EngineerExportResignedIntegrationTest {

    private static final String ACTIVE = "出力在籍一郎";
    private static final String RESIGNED = "出力退社次郎";
    private static final String OTHER_TENANT = "出力別社三郎";
    private static final String NO_TENANT = "出力未設定四郎";

    @Autowired
    private ExportApiController excelController;
    @Autowired
    private CsvApiController csvController;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    /** 組織の範囲は対象外（全社）にし、退社済みを外す条件だけで0件になることを確かめる。 */
    @MockitoBean
    private OrganizationScopeService organizationScopeService;

    @BeforeEach
    void setUp() {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        AccountingTenantContextHolder.setTenantId("default");
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        insert(ACTIVE, "default", "Bench", null);
        insert(RESIGNED, "default", "稼動中", LocalDate.of(2026, 12, 1));
        insert(OTHER_TENANT, "other", "稼動中", LocalDate.of(2026, 12, 1));
        insert(NO_TENANT, null, "稼動中", LocalDate.of(2026, 12, 1));
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 管理者の出力は条件なしで退社済みと退社日を含む() throws Exception {
        assertIncludesResigned();
    }

    @Test
    @WithMockUser(username = "hr", roles = "HR")
    void 人事の出力は条件なしで退社済みと退社日を含む() throws Exception {
        assertIncludesResigned();
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 退社済みを含めても他の検索条件は効く() throws Exception {
        assertEquals(Map.of(ACTIVE, ""), csv("出力", "Bench"));
        assertEquals(1, excel("出力", "Bench").size());
        assertEquals(Map.of(RESIGNED, "2026-12-01"), csv("出力", "稼動中"));
    }

    @Test
    @WithMockUser(username = "sales", roles = "営業")
    void 営業の出力は退社済みを含まない() throws Exception {
        assertExcludesResigned();
    }

    @Test
    @WithMockUser(username = "manager", roles = "マネージャー")
    void マネージャーの出力は退社済みを含まない() throws Exception {
        assertExcludesResigned();
    }

    // 氏名で1件ずつ引く（件数の SQL の ORDER BY を、H2 は複数行の集計で受け付けないため。MySQL では通る）。
    private void assertIncludesResigned() throws Exception {
        assertEquals(Map.of(RESIGNED, "2026-12-01"), csv(RESIGNED, null));
        assertEquals(Map.of(ACTIVE, ""), csv(ACTIVE, null));
        assertEquals(Map.of(RESIGNED, LocalDate.of(2026, 12, 1)), excel(RESIGNED, null));
        assertEquals(java.util.Collections.singletonMap(ACTIVE, null), excel(ACTIVE, null));
        for (String outside : java.util.List.of(OTHER_TENANT, NO_TENANT)) {
            assertTrue(csv(outside, null).isEmpty(), "別tenant・tenant未設定を混ぜない: " + outside);
            assertTrue(excel(outside, null).isEmpty(), "別tenant・tenant未設定を混ぜない: " + outside);
        }
    }

    private void assertExcludesResigned() throws Exception {
        assertEquals(Map.of(ACTIVE, ""), csv(ACTIVE, null), "在籍中は今までどおり出る");
        assertTrue(csv(RESIGNED, null).isEmpty());
        assertTrue(excel(RESIGNED, null).isEmpty());
    }

    /** 氏名 → 退社日の列（12列目。見出しは表示言語に依らず日本語）。 */
    private Map<String, String> csv(String fullName, String status) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        csvController.exportEngineers(fullName, status, null, null, null, null, null, response);
        String[] lines = new String(response.getContentAsByteArray(), StandardCharsets.UTF_8).split("\r?\n");
        assertTrue(lines[0].endsWith(",退社日"), lines[0]);
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            String[] columns = lines[i].split(",", -1);
            assertEquals(12, columns.length, lines[i]);
            result.put(columns[0], columns[11]);
        }
        return result;
    }

    private Map<String, LocalDate> excel(String fullName, String status) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        excelController.exportEngineers(fullName, status, null, null, null, null, null, response);
        Map<String, LocalDate> result = new LinkedHashMap<>();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertEquals("退社日", sheet.getRow(0).getCell(7).getStringCellValue());
            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                var date = row.getCell(7) == null ? null : row.getCell(7).getLocalDateTimeCellValue();
                result.put(row.getCell(0).getStringCellValue(), date == null ? null : date.toLocalDate());
            }
        }
        return result;
    }

    private void insert(String name, String tenantId, String status, LocalDate resignedAt) {
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, tenant_id, employment_type, status, deleted_flag, resigned_at) "
                + "VALUES (?, ?, '正社員', ?, 0, ?)", name, tenantId, status, resignedAt);
    }
}
