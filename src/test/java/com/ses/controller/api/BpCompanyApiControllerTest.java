package com.ses.controller.api;

import com.ses.entity.BpCompany;
import com.ses.service.BpCompanyService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BpCompanyApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BpCompanyService bpCompanyService;

    @Autowired
    private com.ses.mapper.BpBankAccountMapper bankAccountMapper;

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("取引停止(SUSPENDED)のBP会社がAutocomplete候補APIの検索結果からSQLレベルで除外されることの検証")
    void autocompleteExcludesSuspendedCompaniesTest() throws Exception {
        // 1. 有効なBP会社
        BpCompany activeCompany = BpCompany.builder()
                .legalName("アクティブパートナー株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(activeCompany);

        // 2. 取引停止のBP会社
        BpCompany suspendedCompany = BpCompany.builder()
                .legalName("取引停止パートナー株式会社")
                .entityType("CORPORATE")
                .status("SUSPENDED")
                .build();
        bpCompanyService.createBpCompany(suspendedCompany);

        // 3. Autocomplete API 呼出し
        mockMvc.perform(get("/api/bp-companies/autocomplete"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[?(@.legalName == 'アクティブパートナー株式会社')]").exists())
                .andExpect(jsonPath("$.data[?(@.legalName == '取引停止パートナー株式会社')]").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("口座登録APIはマスク済みDTOのみを返し、復号値・暗号文をレスポンスに含めない")
    void bankAccountApiReturnsMaskedDtoOnly() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("口座APIテストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        mockMvc.perform(post("/api/bp-companies/{id}/bank-accounts", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"bankName\":\"三井住友銀行\",\"branchName\":\"本店\",\"accountType\":\"ORDINARY\","
                                + "\"accountNumber\":\"9876543210\",\"accountHolder\":\"テストタロウ\","
                                + "\"validFrom\":\"2026-01-01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.maskedLabel").value("****3210"))
                .andExpect(jsonPath("$.data.approvalStatus").value("PENDING"))
                .andExpect(jsonPath("$.data.encryptedAccountNumber").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("口座登録で金融機関名が上限超過・口座番号未入力なら500ではなく項目別400（#569）")
    void bankAccountApiRejectsTooLongAndMissingWithFieldMessages() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("口座検証テストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        mockMvc.perform(post("/api/bp-companies/{id}/bank-accounts", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"bankName\":\"" + "あ".repeat(150) + "\",\"branchName\":\"本店\","
                                + "\"accountType\":\"ORDINARY\",\"accountNumber\":\"1234567\","
                                + "\"accountHolder\":\"テストタロウ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("金融機関名は100文字以内")));

        mockMvc.perform(post("/api/bp-companies/{id}/bank-accounts", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"bankName\":\"銀行\",\"branchName\":\"本店\",\"accountHolder\":\"テストタロウ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("口座番号は必須です")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("口座承認APIはPENDINGからの状態CAS遷移で承認できる")
    void bankAccountApprovalApi() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("口座承認テストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);
        com.ses.dto.bpcompany.BpBankAccountDto account = bpCompanyService.addBankAccount(
                company.getId(), "みずほ銀行", "本店", "ORDINARY", "1234567890", "テストタロウ",
                java.time.LocalDate.of(2026, 1, 1), null);

        mockMvc.perform(put("/api/bp-companies/{id}/bank-accounts/{accountId}/approval",
                        company.getId(), account.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"approved\":true}"))
                .andExpect(status().isForbidden());

        // #1630: 登録した本人は承認できない。別の人が登録した口座なら承認できる
        com.ses.entity.BpBankAccount registered = bankAccountMapper.selectById(account.getId());
        registered.setRegisteredBy(registered.getRegisteredBy() + 1);
        bankAccountMapper.updateById(registered);
        mockMvc.perform(put("/api/bp-companies/{id}/bank-accounts/{accountId}/approval",
                        company.getId(), account.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"approved\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser(roles = "営業")
    @DisplayName("営業ロールによる法適用区分更新は403 Forbiddenで拒否されることの検証 (P1-03)")
    void salesRoleCannotUpdateApplicabilityTest() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("権限テストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        mockMvc.perform(put("/api/bp-companies/{id}/compliance-applicability", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"applicability\":\"EXEMPT\",\"note\":\"営業からの変更試行\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("重複候補APIが同名の既存BP会社を返す（#317）")
    void duplicateCandidatesApi() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("重複APIテスト株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        mockMvc.perform(get("/api/bp-companies/duplicate-candidates")
                        .param("legalName", "重複APIテスト株式会社"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[?(@.legalName == '重複APIテスト株式会社')]").exists())
                .andExpect(jsonPath("$.data[0].matchedBy[0]").value("NAME"));
    }

    @Test
    @WithMockUser(username = "1", roles = "管理者")
    @DisplayName("取引停止にしたBP会社をステータスAPIで取引中へ戻せる（#314）")
    void adminCanResumeSuspendedCompany() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("再開APIテストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        mockMvc.perform(put("/api/bp-companies/{id}/status", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"status\":\"SUSPENDED\",\"reason\":\"支払遅延のため\",\"startDate\":\"2026-12-01\",\"endDate\":\"2026-12-31\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"));

        mockMvc.perform(put("/api/bp-companies/{id}/status", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"status\":\"ACTIVE\",\"reason\":\"画面からの変更操作\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.suspensionReason").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("基本情報をPUTで編集でき、空欄はクリア・未送信は保持される（#315）")
    void updateBasicInfo_clearsBlankAndKeepsUnsent() throws Exception {
        BpCompany company = BpCompany.builder()
                .legalName("編集前BP株式会社")
                .nameKana("ヘンシュウマエ")
                .entityType("CORPORATE")
                .corporateNumber("9234567890123")
                .representative("旧代表")
                .address("東京都千代田区1-1")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);
        Integer version = bpCompanyService.getBpCompanyDetail(company.getId()).getVersion();

        // nameKana は未送信（保持）、address は空文字（明示クリア）
        mockMvc.perform(put("/api/bp-companies/{id}", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"編集後BP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"corporateNumber\":\"9234567890123\",\"representative\":\"新代表\","
                                + "\"address\":\"\",\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.legalName").value("編集後BP株式会社"))
                .andExpect(jsonPath("$.data.representative").value("新代表"))
                .andExpect(jsonPath("$.data.nameKana").value("ヘンシュウマエ"))
                .andExpect(jsonPath("$.data.address").value(org.hamcrest.Matchers.nullValue()));

        // version 未送信は400、古い version は409
        mockMvc.perform(put("/api/bp-companies/{id}", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"編集後BP株式会社\",\"entityType\":\"CORPORATE\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/bp-companies/{id}", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"編集後BP株式会社\",\"entityType\":\"CORPORATE\",\"version\":"
                                + version + "}"))
                .andExpect(status().isConflict());
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("法人番号・適格請求書登録番号の形式が不正なら項目別400になる（#316）")
    void create_rejectsInvalidCorporateAndInvoiceNumbers() throws Exception {
        mockMvc.perform(post("/api/bp-companies")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"形式テストBP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"corporateNumber\":\"abc12\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("法人番号は13桁の数字")));

        mockMvc.perform(post("/api/bp-companies")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"形式テストBP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"invoiceRegistrationNumber\":\"X99\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("適格請求書登録番号は「T+13桁の数字」")));

        // 正式名称・区分の必須も項目別400（以前は検証が効いていなかった）
        mockMvc.perform(post("/api/bp-companies")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"\",\"entityType\":\"CORPORATE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("正式名称を入力してください")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("正しい形式・空欄・全角や小文字tの表記ゆれは登録できる（#316）")
    void create_acceptsValidAndNormalizedNumbers() throws Exception {
        mockMvc.perform(post("/api/bp-companies")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"形式正常BP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"corporateNumber\":\"9234567890123\","
                                + "\"invoiceRegistrationNumber\":\"t9234567890123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.corporateNumber").value("9234567890123"))
                .andExpect(jsonPath("$.data.invoiceRegistrationNumber").value("T9234567890123"));

        // 全角数字は正規化して受理し、空欄の登録番号は NULL で保存する
        mockMvc.perform(post("/api/bp-companies")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"全角番号BP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"corporateNumber\":\"９２３４５６７８９０１２３\","
                                + "\"invoiceRegistrationNumber\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.corporateNumber").value("9234567890123"))
                .andExpect(jsonPath("$.data.invoiceRegistrationNumber")
                        .value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("汎用作成・編集ではapplicabilityNoteを書けず、専用APIの記録が残る")
    void genericSaveCannotWriteApplicabilityNote() throws Exception {
        // 作成時に送っても保存されない
        mockMvc.perform(post("/api/bp-companies")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"メモ保護BP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"applicabilityNote\":\"作成時の改竄\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.applicabilityNote")
                        .value(org.hamcrest.Matchers.nullValue()));

        BpCompany company = BpCompany.builder()
                .legalName("メモ保護編集BP株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);
        bpCompanyService.updateComplianceApplicability(
                company.getId(), "EXEMPT", "管理者の判定メモ", 10L);
        Integer version = bpCompanyService.getBpCompanyDetail(company.getId()).getVersion();

        // 編集時に送っても専用APIのメモ・確認者は変わらない
        mockMvc.perform(put("/api/bp-companies/{id}", company.getId())
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"legalName\":\"メモ保護編集BP株式会社\",\"entityType\":\"CORPORATE\","
                                + "\"applicabilityNote\":\"編集時の改竄\",\"version\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.applicabilityNote").value("管理者の判定メモ"))
                .andExpect(jsonPath("$.data.applicabilityCheckedBy").value(10));
    }

    @Test
    @WithMockUser(roles = "営業")
    @DisplayName("リスク通知生成APIは営業ロールでは403になる（管理者限定）")
    void salesRoleCannotGenerateRiskNotifications() throws Exception {
        mockMvc.perform(post("/api/bp-companies/generate-risk-notifications").with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "管理者")
    @DisplayName("リスク通知生成APIは管理者なら実行できる")
    void adminCanGenerateRiskNotifications() throws Exception {
        mockMvc.perform(post("/api/bp-companies/generate-risk-notifications").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }
}
