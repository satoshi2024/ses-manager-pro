package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.approval.ApprovalDiffItem;
import com.ses.dto.approval.ApprovalRequestView;
import com.ses.dto.certification.EngineerCertificationViewDto;
import com.ses.dto.certificationlearninggap.CertificationSelfView;
import com.ses.dto.customer.CustomerContactDto;
import com.ses.entity.ExternalAccountReference;
import com.ses.service.CustomerContactService;
import com.ses.service.ExternalAccountService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalViewService;
import com.ses.service.certificationlearninggap.CertificationEvidenceAccessService;
import com.ses.service.certificationlearninggap.CertificationLearningGapSelfService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1009: CSV見出しと状態・真偽値が画面と同じ表示名（4言語）で出ること。 */
class CsvExportDisplayNameIssue1009Test {

    private final ResourceBundleMessageSource messageSource = messageSource();

    private static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private void inject(Object controller) {
        ReflectionTestUtils.setField(controller, "messageSource", messageSource);
    }

    @Test
    void myCertificationCsvUsesScreenLabelsInJapaneseAndEnglish() {
        CertificationLearningGapSelfService selfService = mock(CertificationLearningGapSelfService.class);
        EngineerCertificationViewDto record = EngineerCertificationViewDto.builder()
                .id(7L).certificationDisplayName("基本情報").acquiredOn(LocalDate.of(2026, 1, 2))
                .recordState("DRAFT").build();
        when(selfService.certifications(any()))
                .thenReturn(List.of(new CertificationSelfView(record, List.of())));
        MyCertificationLearningGapApiController controller = new MyCertificationLearningGapApiController(
                selfService, mock(CertificationEvidenceAccessService.class));
        inject(controller);

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        String ja = new String(controller.export(null).getBody(), StandardCharsets.UTF_8);
        assertThat(ja).contains("ID,資格,取得日,期限,状態,証憑数", "下書き")
                .doesNotContain("certificationId", "DRAFT");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        String en = new String(controller.export(null).getBody(), StandardCharsets.UTF_8);
        assertThat(en).contains("ID,Certification,Acquired On,Expires On,Status,Evidence Count", "Draft")
                .doesNotContain("certificationId", "DRAFT");
    }

    @Test
    void externalAccountCsvUsesScreenLabels() {
        ExternalAccountService service = mock(ExternalAccountService.class);
        ExternalAccountReference reference = new ExternalAccountReference();
        reference.setId(3L);
        reference.setSystemId(2L);
        reference.setAccountIdentifier("a@example.com");
        reference.setStatus("REVOKED");
        reference.setRevokeRequestedBy(9L);
        reference.setRevokeConfirmedBy(9L);
        reference.setActorType("HUMAN");
        reference.setConfirmationSource("MANUAL_API");
        Page<ExternalAccountReference> page = new Page<>(1, 10000, 1);
        page.setRecords(List.of(reference));
        when(service.searchAccountsByKeyword(any(), anyInt(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(page);
        ExternalAccountApiController controller = new ExternalAccountApiController(service,
                mock(com.ses.service.AssetScopeService.class), mock(com.ses.mapper.SysUserMapper.class),
                mock(com.ses.service.impl.AssetAssigneeNameResolver.class));
        inject(controller);

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        String ja = new String(controller.export(null, null, null, null, null).getBody(), StandardCharsets.UTF_8);
        assertThat(ja).contains("ID,システムID,アカウント識別子,ステータス,要求起票者,確認主体,確認チャネル",
                        "失効済", "担当者", "画面・API")
                .doesNotContain("system_id", "REVOKED", "HUMAN", "MANUAL_API");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        String en = new String(controller.export(null, null, null, null, null).getBody(), StandardCharsets.UTF_8);
        assertThat(en).contains("Revoked", "Staff member", "Screen / API")
                .doesNotContain("system_id", "REVOKED", "MANUAL_API");
    }

    @Test
    void approvalDiffCsvUsesScreenLabelsAndYesNo() {
        ApprovalViewService viewService = mock(ApprovalViewService.class);
        ApprovalRequestView view = new ApprovalRequestView(1L, "AR-1", "CONTRACT", "CONTRACT", 2L, 1L,
                10L, 1L, BigDecimal.TEN, "in_review", 1, null, null, "/contract/list?id=2",
                List.of(new ApprovalDiffItem("status", "状態", "DRAFT", "APPROVED", true, false),
                        new ApprovalDiffItem("cost", "原価", null, null, true, true)),
                List.of(), Map.of(), true, true, true, false, false, "契約", "CT-1", "申請 太郎", List.of("承認 花子"), true);
        when(viewService.detail(any(), any(), any(), any())).thenReturn(view);
        ApprovalApiController controller = new ApprovalApiController(
                mock(ApprovalEngineService.class), viewService);
        inject(controller);

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        String ja = new String(controller.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(ja).contains("項目コード,項目,変更前,変更後,変更有無,値非表示",
                        "下書き", "承認済", "はい", "いいえ")
                .doesNotContain("field,label,before", ",true", ",false", "DRAFT", "APPROVED");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        String en = new String(controller.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(en).contains("Field Code,Field,Before,After,Changed,Value Hidden", "Yes", "No")
                .doesNotContain(",true", ",false");
    }

    /** #1526: 承認差分のCSVで、契約状態の4つすべてが4言語の表示名（日本語は「稼働中」）で出る。 */
    @Test
    void approvalDiffCsvLocalizesAllContractStatusesInAllFourLocales() {
        ApprovalViewService viewService = mock(ApprovalViewService.class);
        ApprovalRequestView view = new ApprovalRequestView(1L, "AR-1", "CONTRACT", "CONTRACT", 2L, 1L,
                10L, 1L, BigDecimal.TEN, "in_review", 1, null, null, "/contract/list?id=2",
                List.of(new ApprovalDiffItem("status", "契約状態", "準備中", "稼動中", true, false),
                        new ApprovalDiffItem("status", "契約状態", "終了", "解約", true, false)),
                List.of(), Map.of(), true, true, true, false, false, "契約", "CT-1", "申請 太郎", List.of("承認 花子"), true);
        when(viewService.detail(any(), any(), any(), any())).thenReturn(view);

        // messageSource未配線のsliceでも「稼動中」は契約管理の表示名「稼働中」になる。
        ApprovalApiController unwired = new ApprovalApiController(
                mock(ApprovalEngineService.class), viewService);
        String fallbackCsv = new String(unwired.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(fallbackCsv).contains("準備中,稼働中", "終了,解約").doesNotContain("稼動中");

        ApprovalApiController controller = new ApprovalApiController(
                mock(ApprovalEngineService.class), viewService);
        inject(controller);

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        String ja = new String(controller.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(ja).contains("準備中,稼働中", "終了,解約").doesNotContain("稼動中");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        String en = new String(controller.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(en).contains("Preparing,Active", "Ended,Cancelled")
                .doesNotContain("準備中", "稼動中", "稼働中", "終了", "解約");

        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        String zh = new String(controller.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(zh).contains("准备中,履行中", "已结束,已解约")
                .doesNotContain("準備中", "稼動中", "稼働中", "終了", "解約");

        LocaleContextHolder.setLocale(Locale.KOREAN);
        String ko = new String(controller.export(1L, mock(Authentication.class)).getBody(),
                StandardCharsets.UTF_8);
        assertThat(ko).contains("준비 중,가동 중", "종료,해지")
                .doesNotContain("準備中", "稼動中", "稼働中", "終了", "解約");
    }

    @Test
    void customerContactCsvUsesScreenLabels() {
        CustomerContactService service = mock(CustomerContactService.class);
        CustomerContactDto dto = new CustomerContactDto();
        dto.setId(1L);
        dto.setName("担当者");
        dto.setDepartment("営業部");
        dto.setPosition("課長");
        dto.setEmail("a@example.com");
        dto.setPrimaryFlag(1);
        dto.setValidFrom(LocalDate.of(2026, 1, 1));
        dto.setStatus("有効");
        when(service.list(any(), any())).thenReturn(List.of(dto));
        CustomerContactApiController controller = new CustomerContactApiController(service);
        inject(controller);

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        String ja = new String(controller.export(5L, null).getBody(), StandardCharsets.UTF_8);
        assertThat(ja).contains("ID,氏名,部署,役職,メール,電話,主担当,有効開始日,有効終了日,状態", "はい", "有効")
                .doesNotContain("valid_from", "primary");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        String en = new String(controller.export(5L, null).getBody(), StandardCharsets.UTF_8);
        assertThat(en).contains("ID,Name,Department,Position,Email,Phone,Primary,Valid from,Valid to,Status",
                        "Yes", "Active")
                .doesNotContain("valid_from");
    }

    @Test
    void chineseAndKoreanHeadersAreNotInternalNames() {
        // 4言語とも見出しキーが解決できること（未定義ならキー文字列がそのまま出る）。
        for (Locale locale : List.of(Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            for (String key : List.of("myCertGap.csv.evidenceCount", "asset.accounts.csv.systemId",
                    "asset.accounts.csv.actorTypeDisplay", "approval.csv.fieldCode",
                    "approval.csv.changed", "approval.csv.masked", "customer.contacts.csv.department")) {
                assertThat(messageSource.getMessage(key, null, locale)).isNotEqualTo(key);
            }
        }
    }
}
