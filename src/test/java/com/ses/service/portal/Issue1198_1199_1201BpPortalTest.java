package com.ses.service.portal;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.portal.PortalBpPaymentDto;
import com.ses.entity.BpBankAccount;
import com.ses.entity.BpCompany;
import com.ses.entity.BpTerms;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.impl.BpBankAccountChangeAdapter;
import com.ses.service.portal.impl.PortalBpServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** #1198 支払日付・支払予定 / #1199 担当営業の画面 / #1201 口座変更の承認差分。 */
@ExtendWith(MockitoExtension.class)
class Issue1198_1199_1201BpPortalTest {

    @Mock private BpAvailabilityMapper availabilityMapper;
    @Mock private BpPaymentMapper paymentMapper;
    @Mock private BpCompanyMapper bpCompanyMapper;
    @Mock private BpBankAccountMapper bankAccountMapper;
    @Mock private DocumentLinkMapper documentLinkMapper;
    @Mock private DocumentVersionMapper documentVersionMapper;
    @Mock private DocumentMapper documentMapper;
    @Mock private BpCompanyService bpCompanyService;
    @Mock private BpTermsResolver bpTermsResolver;
    @Mock private DocumentService documentService;
    @Mock private ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    private PortalBpServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PortalBpServiceImpl(
                availabilityMapper, paymentMapper, bpCompanyMapper, documentLinkMapper,
                documentVersionMapper, documentMapper, bpCompanyService, bpTermsResolver,
                documentService, approvalTargetAdapterRegistry,
                Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneId.of("Asia/Tokyo")));
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private PortalBpPaymentDto payment(long id, String workMonth, String status, LocalDate paidDate) {
        PortalBpPaymentDto dto = new PortalBpPaymentDto();
        dto.setId(id);
        dto.setWorkMonth(workMonth);
        dto.setStatus(status);
        dto.setPaidDate(paidDate);
        return dto;
    }

    @Test
    void 支払予定は作業月の締め日から計算し支払済には出さない_1198() {
        when(bpCompanyMapper.selectByIdForTenant(eq(10L), any()))
                .thenReturn(BpCompany.builder().legalName("BP社").build());
        Page<PortalBpPaymentDto> page = new Page<>(1, 100, 3);
        page.setRecords(List.of(
                payment(1L, "2026-10", "未払", null),
                payment(2L, "2026-11", "未払", null),
                payment(3L, "2026-12", "支払済", LocalDate.of(2026, 12, 23))));
        when(paymentMapper.selectPortalPageDto(any(), eq(10L), any())).thenReturn(page);
        when(documentLinkMapper.findDocumentIdsByTargetForTenant(any(), any(), any()))
                .thenReturn(List.of());
        BpTerms terms = new BpTerms();
        terms.setClosingDay(31);
        terms.setPaymentMonthOffset(1);
        terms.setPaymentDay(15);
        when(bpTermsResolver.resolveTermsAsOf(eq(10L), any())).thenReturn(terms);

        List<PortalBpPaymentDto> records = service.payments(1, 100, 10L, null).getRecords();

        // 今日（2026-12-24）基準ではなく作業月基準: 10月分→11/15、11月分→12/15
        assertThat(records.get(0).getPaymentScheduleDate()).isEqualTo("2026-11-15");
        assertThat(records.get(1).getPaymentScheduleDate()).isEqualTo("2026-12-15");
        // 支払済には予定を出さず、支払日は日付のみ
        assertThat(records.get(2).getPaymentScheduleDate()).isNull();
        assertThat(records.get(2).getPaidDate()).isEqualTo(LocalDate.of(2026, 12, 23));
    }

    @Test
    void 口座変更の差分に会社と前後の口座とポータル申請が出る_1201() {
        BpBankAccount previous = BpBankAccount.builder()
                .bpCompanyId(10L).bankName("架空銀行").branchName("本店")
                .accountType("ORDINARY").accountHolder("旧名義").maskedLabel("****1231")
                .validFrom(LocalDate.of(2026, 12, 24)).approvalStatus("APPROVED").build();
        previous.setId(100L);
        BpBankAccount next = BpBankAccount.builder()
                .bpCompanyId(10L).bankName("架空銀行").branchName("ポータル支店")
                .accountType("ORDINARY").accountHolder("新名義").maskedLabel("****4321")
                .validFrom(LocalDate.of(2026, 12, 24)).approvalStatus("PENDING").build();
        next.setId(101L);
        when(bankAccountMapper.selectById(101L)).thenReturn(next);
        when(bankAccountMapper.selectList(any())).thenReturn(List.of(previous));
        when(bpCompanyMapper.selectById(10L))
                .thenReturn(BpCompany.builder().legalName("テストBP株式会社").build());

        BpBankAccountChangeAdapter adapter = new BpBankAccountChangeAdapter(
                bankAccountMapper, bpCompanyMapper, bpCompanyService, new ObjectMapper());
        ApprovalSnapshot snapshot = adapter.snapshot(101L, Map.of("source", "BP_PORTAL"));

        @SuppressWarnings("unchecked")
        Map<String, Object> bankAccount = (Map<String, Object>) snapshot.diff().get("bankAccount");
        assertThat(bankAccount.get("before")).isEqualTo("架空銀行 本店 普通 ****1231");
        assertThat(bankAccount.get("after")).isEqualTo("架空銀行 ポータル支店 普通 ****4321");
        @SuppressWarnings("unchecked")
        Map<String, Object> company = (Map<String, Object>) snapshot.diff().get("bpCompanyName");
        assertThat(company.get("after")).isEqualTo("テストBP株式会社");
        @SuppressWarnings("unchecked")
        Map<String, Object> source = (Map<String, Object>) snapshot.diff().get("requestSource");
        assertThat(source.get("after")).isEqualTo("approval.diffValue.bpPortal");
        assertThat(snapshot.payload()).containsEntry("source", "BP_PORTAL");
    }

    @Test
    void BP会社の登録編集画面に担当営業の選択欄がある_1199() throws Exception {
        for (String template : List.of(
                "src/main/resources/templates/bp-company/list.html",
                "src/main/resources/templates/bp-company/detail.html")) {
            String html = Files.readString(Path.of(template));
            assertThat(html).contains("id=\"formPrimarySalesUserId\"");
        }
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/bp-company.js"));
        assertThat(js).contains("/api/engineers/sales-user-options");
        assertThat(js).contains("primarySalesUserId:");
        assertThat(js).contains("c.primarySalesUserId");
    }

    @Test
    void ポータル画面は支払日を日付だけ出し支払済に予定を出さない_1198() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        assertThat(js).contains("String(p.paidDate).slice(0, 10)");
        assertThat(js).contains("p.status === '支払済' ? ''");
    }
}
