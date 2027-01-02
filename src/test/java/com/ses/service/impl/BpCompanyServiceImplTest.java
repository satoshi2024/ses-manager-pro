package com.ses.service.impl;

import com.ses.dto.bpcompany.BpBankAccountDto;
import com.ses.dto.bpcompany.BpCompanyDto;
import com.ses.dto.bpcompany.BpTermsDto;
import com.ses.entity.BpBankAccount;
import com.ses.entity.BpCompany;
import com.ses.entity.BpTerms;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpTermsMapper;
import com.ses.service.BpCompanyService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class BpCompanyServiceImplTest {

    @Autowired
    private BpCompanyService bpCompanyService;

    @Autowired
    private BpBankAccountMapper bpBankAccountMapper;

    @Autowired
    private BpCompanyMapper bpCompanyMapper;

    @Autowired
    private BpTermsMapper bpTermsMapper;

    @Test
    @DisplayName("BP会社の作成・取得とcomplianceApplicabilityがnullの時『未確認』であることの検証")
    void createAndGetBpCompany() {
        BpCompany company = BpCompany.builder()
                .tenantId(1L)
                .legalName("株式会社テストBP")
                .nameKana("カブシキガイシャテストビーピー")
                .entityType("CORPORATE")
                .corporateNumber("9234567890123")
                .invoiceRegistrationNumber("T9234567890123")
                .status("ACTIVE")
                .build();

        bpCompanyService.createBpCompany(company);
        assertNotNull(company.getId());

        BpCompanyDto detail = bpCompanyService.getBpCompanyDetail(company.getId());
        assertEquals("株式会社テストBP", detail.getLegalName());

        // complianceApplicability が null の場合は未確認状態であること
        assertNull(detail.getComplianceApplicability());

        // 法適用情報の更新
        bpCompanyService.updateComplianceApplicability(company.getId(), "FREELANCE_ACT", "フリーランス法適用対象", 10L);

        BpCompanyDto updatedDetail = bpCompanyService.getBpCompanyDetail(company.getId());
        assertEquals("FREELANCE_ACT", updatedDetail.getComplianceApplicability());
        assertEquals("フリーランス法適用対象", updatedDetail.getApplicabilityNote());
    }

    @Test
    @DisplayName("BP会社更新はクライアントversion必須・不一致は409")
    void updateBpCompany_requiresClientVersionAndRejectsStale() {
        BpCompany company = BpCompany.builder()
                .legalName("楽観ロックBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);
        BpCompanyDto created = bpCompanyService.getBpCompanyDetail(company.getId());
        Integer version = created.getVersion();
        assertNotNull(version);

        BpCompany missingVersion = new BpCompany();
        missingVersion.setId(company.getId());
        missingVersion.setLegalName("version無し");
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.updateBpCompany(missingVersion));

        BpCompany stale = new BpCompany();
        stale.setId(company.getId());
        stale.setLegalName("古いversion");
        stale.setVersion(version - 1);
        com.ses.common.exception.BusinessException staleEx = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.updateBpCompany(stale));
        assertEquals(409, staleEx.getCode());

        BpCompany ok = new BpCompany();
        ok.setId(company.getId());
        ok.setLegalName("新しい名称");
        ok.setVersion(version);
        BpCompany updated = bpCompanyService.updateBpCompany(ok);
        assertEquals("新しい名称", updated.getLegalName());
        assertEquals(version + 1, updated.getVersion());
    }

    @Test
    @DisplayName("銀行口座の登録時に口座番号がマスクされ、復号値がDTOに漏洩しないことの検証")
    void bankAccountMaskingTest() {
        BpCompany company = BpCompany.builder()
                .legalName("口座テストBP")
                .entityType("CORPORATE")
                .build();
        bpCompanyService.createBpCompany(company);

        BpBankAccountDto account = bpCompanyService.addBankAccount(
                company.getId(),
                "三菱UFJ銀行",
                "本店営業部",
                "ORDINARY",
                "1234567",
                "テストタロウ",
                LocalDate.now(),
                null
        );

        assertNotNull(account.getId());
        assertEquals("****4567", account.getMaskedLabel());

        List<BpBankAccountDto> bankAccounts = bpCompanyService.getBankAccounts(company.getId());
        assertEquals(1, bankAccounts.size());
        BpBankAccountDto dto = bankAccounts.get(0);
        assertEquals("****4567", dto.getMaskedLabel());
        assertEquals("三菱UFJ銀行", dto.getBankName());

        // 保存値は平文・Base64ではなくAES暗号文であること（復号値は通常APIで返さない）
        BpBankAccount stored = bpBankAccountMapper.selectById(account.getId());
        assertNotNull(stored.getEncryptedAccountNumber());
        assertNotEquals("1234567", stored.getEncryptedAccountNumber());
        assertFalse(stored.getEncryptedAccountNumber().contains("1234567"));
        assertEquals("PENDING", stored.getApprovalStatus());

        // 承認状態CAS: PENDING -> APPROVED は成功し、2回目（二重承認）は拒否される
        bpCompanyService.updateBankAccountApproval(account.getId(), "APPROVED", 10L);
        BpBankAccount approved = bpBankAccountMapper.selectById(account.getId());
        assertEquals("APPROVED", approved.getApprovalStatus());
        org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.updateBankAccountApproval(account.getId(), "REJECTED", 10L));
    }

    @Test
    @DisplayName("支払口座は登録した本人が承認できない。ほかの管理者は承認でき、登録者の記録が無い口座は従来どおり（#1630）")
    void bankAccountNeedsAnotherApprover() {
        BpCompany company = BpCompany.builder().legalName("承認分離BP").entityType("CORPORATE").build();
        bpCompanyService.createBpCompany(company);
        try {
            authenticate(10L);
            BpBankAccountDto account = bpCompanyService.addBankAccount(company.getId(), "架空銀行", "本店",
                    "ORDINARY", "1111231", "名義", LocalDate.of(2026, 12, 24), null);
            assertEquals(10L, bpBankAccountMapper.selectById(account.getId()).getRegisteredBy());
            assertTrue(bankAccount(company.getId(), account.getId()).isSelfRegistered());

            com.ses.common.exception.BusinessException denied = assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> bpCompanyService.updateBankAccountApproval(account.getId(), "APPROVED", 10L));
            assertEquals(403, denied.getCode());
            assertEquals("error.bpCompany.bankAccount.selfApproval", denied.getMessageKey());
            assertEquals("PENDING", bpBankAccountMapper.selectById(account.getId()).getApprovalStatus());

            authenticate(11L);
            assertFalse(bankAccount(company.getId(), account.getId()).isSelfRegistered());
            bpCompanyService.updateBankAccountApproval(account.getId(), "APPROVED", 11L);
            assertEquals("APPROVED", bpBankAccountMapper.selectById(account.getId()).getApprovalStatus());

            // 間違えて登録した口座は、本人が却下して取り消せる
            BpBankAccountDto mistaken = bpCompanyService.addBankAccount(company.getId(), "架空銀行", "誤り支店",
                    "ORDINARY", "2221231", "名義", LocalDate.of(2026, 12, 25), null);
            bpCompanyService.updateBankAccountApproval(mistaken.getId(), "REJECTED", 11L);
            assertEquals("REJECTED", bpBankAccountMapper.selectById(mistaken.getId()).getApprovalStatus());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        // 登録者の記録が無い口座（この変更より前の登録・外注先ポータルからの提出）は承認できる
        BpBankAccountDto legacy = bpCompanyService.addBankAccount(company.getId(), "架空銀行", "旧支店",
                "ORDINARY", "3331231", "名義", LocalDate.of(2026, 12, 26), null);
        assertNull(bpBankAccountMapper.selectById(legacy.getId()).getRegisteredBy());
        bpCompanyService.updateBankAccountApproval(legacy.getId(), "APPROVED", 10L);
        assertEquals("APPROVED", bpBankAccountMapper.selectById(legacy.getId()).getApprovalStatus());
    }

    private BpBankAccountDto bankAccount(Long companyId, Long accountId) {
        return bpCompanyService.getBankAccounts(companyId).stream()
                .filter(a -> accountId.equals(a.getId())).findFirst().orElseThrow();
    }

    private static void authenticate(long userId) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        String.valueOf(userId), "n/a", List.of(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者"))));
    }

    @Test
    @DisplayName("新しい口座の承認で前の承認済み口座に終了日が入る（#1201）。却下では残る")
    void approvingNewBankAccountClosesPrevious() {
        BpCompany company = BpCompany.builder()
                .legalName("口座切替BP")
                .entityType("CORPORATE")
                .build();
        bpCompanyService.createBpCompany(company);

        BpBankAccountDto oldAccount = bpCompanyService.addBankAccount(
                company.getId(), "架空銀行", "本店", "ORDINARY", "1111231", "旧名義",
                LocalDate.of(2026, 12, 24), null);
        bpCompanyService.updateBankAccountApproval(oldAccount.getId(), "APPROVED", 10L);

        // 却下では前の口座は無期限のまま
        BpBankAccountDto rejected = bpCompanyService.addBankAccount(
                company.getId(), "架空銀行", "却下支店", "ORDINARY", "2229999", "却下名義",
                LocalDate.of(2026, 12, 24), null);
        bpCompanyService.updateBankAccountApproval(rejected.getId(), "REJECTED", 10L);
        assertNull(bpBankAccountMapper.selectById(oldAccount.getId()).getValidTo());

        BpBankAccountDto newAccount = bpCompanyService.addBankAccount(
                company.getId(), "架空銀行", "ポータル支店", "ORDINARY", "3334321", "新名義",
                LocalDate.of(2026, 12, 24), null);
        bpCompanyService.updateBankAccountApproval(newAccount.getId(), "APPROVED", 10L);

        BpBankAccount closed = bpBankAccountMapper.selectById(oldAccount.getId());
        assertEquals("APPROVED", closed.getApprovalStatus());
        assertEquals(LocalDate.of(2026, 12, 23), closed.getValidTo());
        assertNull(bpBankAccountMapper.selectById(newAccount.getId()).getValidTo());
    }

    @Test
    @DisplayName("BpTermsの支払確定日基準でのEffective判定テスト")
    void bpTermsResolverTest() {
        BpCompany company = BpCompany.builder()
                .legalName("条件テストBP")
                .entityType("CORPORATE")
                .build();
        bpCompanyService.createBpCompany(company);

        // 過去の条件 (2026-01-01 ～ 2026-06-30): 翌月末払い (30日)
        BpTerms term1 = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2026, 1, 1))
                .effectiveTo(LocalDate.of(2026, 6, 30))
                .closingDay(31)
                .paymentMonthOffset(1)
                .paymentDay(30)
                .maxPaymentDays(60)
                .build();
        bpCompanyService.addTerms(company.getId(), term1);

        // 新条件 (2026-07-01 ～): 当月末払い (15日)
        BpTerms term2 = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2026, 7, 1))
                .effectiveTo(null)
                .closingDay(31)
                .paymentMonthOffset(0)
                .paymentDay(15)
                .maxPaymentDays(45)
                .build();
        bpCompanyService.addTerms(company.getId(), term2);

        // 2026-05-15 時点での解決 -> 過去条件 (term1)
        BpTermsDto activeMay = bpCompanyService.getActiveTermsAsOf(company.getId(), LocalDate.of(2026, 5, 15));
        assertNotNull(activeMay);
        assertEquals(60, activeMay.getMaxPaymentDays());
        assertEquals(1, activeMay.getPaymentMonthOffset());

        // 2026-07-15 時点での解決 -> 新条件 (term2)
        BpTermsDto activeJuly = bpCompanyService.getActiveTermsAsOf(company.getId(), LocalDate.of(2026, 7, 15));
        assertNotNull(activeJuly);
        assertEquals(45, activeJuly.getMaxPaymentDays());
        assertEquals(0, activeJuly.getPaymentMonthOffset());
    }

    @Test
    @DisplayName("BP会社一覧検索がIDの昇順（小さい順）でソートされることの検証")
    void searchBpCompanies_ordersByIdAscending() {
        BpCompany companyA = BpCompany.builder().legalName("昇順テスト会社A").entityType("CORPORATE").status("ACTIVE").build();
        BpCompany companyB = BpCompany.builder().legalName("昇順テスト会社B").entityType("CORPORATE").status("ACTIVE").build();
        bpCompanyService.createBpCompany(companyA);
        bpCompanyService.createBpCompany(companyB);

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<BpCompanyDto> page = bpCompanyService.searchBpCompanies("昇順テスト会社", null, "ACTIVE", 1, 10);
        assertTrue(page.getRecords().size() >= 2);
        assertTrue(page.getRecords().get(0).getId() < page.getRecords().get(1).getId(),
                "ID昇順（小さい順）でソートされている必要があります");
    }

    @Test
    @DisplayName("tenant指定検索はSQL側でtenantを絞り、取得上限で他tenantに押し出されないこと")
    void searchBpCompanies_tenant条件はSQL側で適用される() {
        String keyword = "tenant絞込テスト会社";
        BpCompany otherTenant = BpCompany.builder().tenantId(2L)
                .legalName(keyword + "他").entityType("CORPORATE").status("ACTIVE").build();
        BpCompany ownTenant = BpCompany.builder().tenantId(1L)
                .legalName(keyword + "自").entityType("CORPORATE").status("ACTIVE").build();
        bpCompanyService.createBpCompany(otherTenant);
        bpCompanyService.createBpCompany(ownTenant);

        // 上限1件でも自tenantの会社が返る（取得後filterでは他tenantが先に来て消える）。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<BpCompanyDto> page =
                bpCompanyService.searchBpCompanies(keyword, null, "ACTIVE", 1, 1, 1L);
        assertEquals(1, page.getRecords().size());
        assertEquals(ownTenant.getId(), page.getRecords().get(0).getId());
        assertEquals(1L, page.getRecords().get(0).getTenantId());
    }

    @Test
    @DisplayName("無期限支払条件（effectiveTo=null）の変更は前日で閉じて履歴を残すこと（#1658）")
    void addTerms_openEndedEffectiveTo_succeedsAndDetectsOverlap() {
        BpCompany company = BpCompany.builder()
                .legalName("無期限支払条件テスト株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        BpTerms openEnded = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2025, 4, 1))
                .effectiveTo(null)
                .closingDay(31)
                .paymentMonthOffset(1)
                .paymentDay(31)
                .feeBearer("PAYER")
                .paymentMethod("BANK_TRANSFER")
                .maxPaymentDays(60)
                .build();
        BpTerms saved = bpCompanyService.addTerms(company.getId(), openEnded);
        assertNotNull(saved.getId());

        // #1658: 無期限の現行条件への後続登録は「変更」として、現行を前日で閉じる。
        BpTerms overlapping = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2025, 6, 1))
                .effectiveTo(null)
                .closingDay(31)
                .paymentMonthOffset(1)
                .paymentDay(30)
                .maxPaymentDays(60)
                .build();
        BpTerms changed = bpCompanyService.addTerms(company.getId(), overlapping);
        assertNotNull(changed.getId());
        BpTermsDto before = bpCompanyService.getActiveTermsAsOf(company.getId(), LocalDate.of(2025, 5, 31));
        assertEquals(31, before.getPaymentDay());
        assertEquals(LocalDate.of(2025, 5, 31), before.getEffectiveTo());
        BpTermsDto after = bpCompanyService.getActiveTermsAsOf(company.getId(), LocalDate.of(2025, 6, 1));
        assertEquals(30, after.getPaymentDay());
    }

    @Test
    @DisplayName("同日修正で負担区分を変えると例外理由・承認者・承認日時がDBから消えること（#1658）")
    void addTerms_sameDayBearerChange_clearsExceptionApprovalInDb() {
        BpCompany company = BpCompany.builder()
                .legalName("同日修正クリアテスト株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        BpTerms payee = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2026, 4, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(31)
                .feeBearer("PAYEE").paymentMethod("BANK_TRANSFER")
                .feeBearerExceptionReason("書面合意あり").feeBearerApprovedBy(9L)
                .feeBearerApprovedAt(java.time.LocalDateTime.of(2026, 3, 1, 10, 0))
                .maxPaymentDays(60)
                .build();
        BpTerms saved = bpCompanyService.addTerms(company.getId(), payee);
        Integer versionBefore = bpTermsMapper.selectById(saved.getId()).getVersion();

        // 開始日が同じ修正で発注者負担へ戻す。旧例外・承認が残ってはいけない。
        BpTerms payer = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2026, 4, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(31)
                .feeBearer("PAYER").paymentMethod("BANK_TRANSFER")
                .maxPaymentDays(60)
                .build();
        bpCompanyService.addTerms(company.getId(), payer);

        BpTerms reread = bpTermsMapper.selectById(saved.getId());
        assertEquals("PAYER", reread.getFeeBearer());
        assertNull(reread.getFeeBearerExceptionReason());
        assertNull(reread.getFeeBearerApprovedBy());
        assertNull(reread.getFeeBearerApprovedAt());
        assertEquals(versionBefore + 1, reread.getVersion());
    }

    @Test
    @DisplayName("法適用区分を未確認・メモ空欄へ戻すとDBから消えること（#1658横掃）")
    void updateComplianceApplicability_clearingWritesNullInDb() {
        BpCompany company = BpCompany.builder()
                .legalName("法適用クリアテスト株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);
        bpCompanyService.updateComplianceApplicability(company.getId(), "EXEMPT", "対象外の根拠", 10L);
        assertEquals("EXEMPT", bpCompanyMapper.selectById(company.getId()).getComplianceApplicability());

        bpCompanyService.updateComplianceApplicability(company.getId(), null, null, 10L);

        BpCompany reread = bpCompanyMapper.selectById(company.getId());
        assertNull(reread.getComplianceApplicability());
        assertNull(reread.getApplicabilityNote());
    }

    @Test
    @DisplayName("重複候補は正規化名称・法人番号・登録番号で同一テナント内だけ警告する（#317）")
    void findDuplicateCandidates_matchesNameAndNumbersWithinTenant() {
        BpCompany existing = BpCompany.builder()
                .tenantId(1L)
                .legalName("重複テスト株式会社")
                .entityType("CORPORATE")
                .corporateNumber("9234567890123")
                .invoiceRegistrationNumber("T9234567890123")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(existing);

        BpCompany otherTenant = BpCompany.builder()
                .tenantId(2L)
                .legalName("重複テスト株式会社")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(otherTenant);

        // 法人格表記のゆらぎ（株式会社の有無）でも同名として候補になる
        var byName = bpCompanyService.findDuplicateCandidates("重複テスト", null, null, null);
        assertEquals(1, byName.size());
        assertEquals(existing.getId(), byName.get(0).getId());
        assertTrue(byName.get(0).getMatchedBy().contains("NAME"));

        var byCorporate = bpCompanyService.findDuplicateCandidates(
                "別会社", "9234567890123", null, null);
        assertEquals(1, byCorporate.size());
        assertTrue(byCorporate.get(0).getMatchedBy().contains("CORPORATE_NUMBER"));

        var byInvoice = bpCompanyService.findDuplicateCandidates(
                "別会社", null, "t9234567890123", null);
        assertEquals(1, byInvoice.size());
        assertTrue(byInvoice.get(0).getMatchedBy().contains("INVOICE_NUMBER"));

        // 自分自身は除外でき、一致がなければ空
        assertTrue(bpCompanyService.findDuplicateCandidates(
                "重複テスト株式会社", null, null, existing.getId()).isEmpty());
        assertTrue(bpCompanyService.findDuplicateCandidates(
                "存在しない会社", "9999999999999", null, null).isEmpty());
    }

    @Test
    @DisplayName("取引停止から取引中へ戻すと停止理由・期間・承認者が消える（#314）")
    void resumeFromSuspended_clearsSuspensionFields() {
        BpCompany company = BpCompany.builder()
                .legalName("取引再開テストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);

        BpCompany suspend = new BpCompany();
        suspend.setId(company.getId());
        suspend.setStatus("SUSPENDED");
        suspend.setSuspensionReason("支払遅延のため");
        suspend.setSuspensionStartDate(LocalDate.of(2026, 12, 1));
        suspend.setSuspensionEndDate(LocalDate.of(2026, 12, 31));
        suspend.setSuspensionApprovedBy(10L);
        suspend.setVersion(bpCompanyService.getBpCompanyDetail(company.getId()).getVersion());
        BpCompany suspended = bpCompanyService.updateBpCompany(suspend);
        assertEquals("SUSPENDED", suspended.getStatus());
        assertEquals("支払遅延のため", suspended.getSuspensionReason());

        BpCompany resume = new BpCompany();
        resume.setId(company.getId());
        resume.setStatus("ACTIVE");
        resume.setVersion(suspended.getVersion());
        BpCompany resumed = bpCompanyService.updateBpCompany(resume);
        assertEquals("ACTIVE", resumed.getStatus());
        assertNull(resumed.getSuspensionReason());
        assertNull(resumed.getSuspensionStartDate());
        assertNull(resumed.getSuspensionEndDate());
        assertNull(resumed.getSuspensionApprovedBy());
    }

    @Test
    @DisplayName("取引停止は理由・期間・承認者が無いと設定できない（#1142）")
    void suspendRequiresReasonPeriodApprover() {
        BpCompany company = BpCompany.builder()
                .legalName("停止要件テストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(company);
        Integer version = bpCompanyService.getBpCompanyDetail(company.getId()).getVersion();

        BpCompany noReason = new BpCompany();
        noReason.setId(company.getId());
        noReason.setStatus("SUSPENDED");
        noReason.setVersion(version);
        com.ses.common.exception.BusinessException e1 = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.updateBpCompany(noReason));
        assertEquals("error.bpCompany.suspension.reasonRequired", e1.getMessageKey());

        BpCompany noPeriod = new BpCompany();
        noPeriod.setId(company.getId());
        noPeriod.setStatus("SUSPENDED");
        noPeriod.setSuspensionReason("支払遅延のため");
        noPeriod.setSuspensionApprovedBy(10L);
        noPeriod.setVersion(version);
        com.ses.common.exception.BusinessException e2 = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.updateBpCompany(noPeriod));
        assertEquals("error.bpCompany.suspension.periodRequired", e2.getMessageKey());
    }

    @Test
    @DisplayName("仮BPの名称変更で正規化名称が同期し、旧名称では重複候補にならない")
    void provisionalRename_syncsNormalizedName() {
        BpCompany provisional = BpCompany.builder()
                .legalName("仮同期テスト株式会社")
                .entityType("PROVISIONAL")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(provisional);
        assertEquals("仮同期テスト", bpCompanyService.getById(provisional.getId()).getNormalizedName());

        BpCompany rename = new BpCompany();
        rename.setId(provisional.getId());
        rename.setLegalName("仮同期改名株式会社");
        rename.setEntityType("PROVISIONAL");
        rename.setVersion(bpCompanyService.getBpCompanyDetail(provisional.getId()).getVersion());
        BpCompany renamed = bpCompanyService.updateBpCompany(rename);
        assertEquals("仮同期改名", renamed.getNormalizedName());

        assertEquals(1, bpCompanyService.findDuplicateCandidates("仮同期改名", null, null, null).size());
        assertTrue(bpCompanyService.findDuplicateCandidates("仮同期テスト", null, null, null).isEmpty());
    }

    @Test
    @DisplayName("仮BPは正規化名称が重なる作成・改名を409で拒否する")
    void provisionalNormalizedNameCollision_rejected() {
        BpCompany first = BpCompany.builder()
                .legalName("仮衝突テスト株式会社")
                .entityType("PROVISIONAL")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(first);

        BpCompany duplicate = BpCompany.builder()
                .legalName("仮衝突テスト")
                .entityType("PROVISIONAL")
                .status("ACTIVE")
                .build();
        com.ses.common.exception.BusinessException createEx = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.createBpCompany(duplicate));
        assertEquals(409, createEx.getCode());

        BpCompany other = BpCompany.builder()
                .legalName("仮衝突別会社株式会社")
                .entityType("PROVISIONAL")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(other);
        BpCompany rename = new BpCompany();
        rename.setId(other.getId());
        rename.setLegalName("仮衝突テスト株式会社");
        rename.setEntityType("PROVISIONAL");
        rename.setVersion(bpCompanyService.getBpCompanyDetail(other.getId()).getVersion());
        com.ses.common.exception.BusinessException renameEx = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.updateBpCompany(rename));
        assertEquals(409, renameEx.getCode());
    }

    @Test
    @DisplayName("重複候補は空白入り正式名称と全角保存の法人番号もSQL絞り込みで拾う")
    void findDuplicateCandidates_matchesSpacedNameAndFullWidthNumber() {
        BpCompany spaced = BpCompany.builder()
                .tenantId(1L)
                .legalName("空白 候補 株式会社")
                .entityType("CORPORATE")
                .corporateNumber("９８７６５４３２１０９８７")
                .status("ACTIVE")
                .build();
        // 全角の法人番号は入力検査より前から残っている行だけなので、検査を通さず直接保存する。
        bpCompanyService.save(spaced);

        var byName = bpCompanyService.findDuplicateCandidates("空白候補", null, null, null);
        assertEquals(1, byName.size());
        assertEquals(spaced.getId(), byName.get(0).getId());
        assertTrue(byName.get(0).getMatchedBy().contains("NAME"));

        var byCorporate = bpCompanyService.findDuplicateCandidates(
                "別会社", "9876543210987", null, null);
        assertEquals(1, byCorporate.size());
        assertTrue(byCorporate.get(0).getMatchedBy().contains("CORPORATE_NUMBER"));
    }

    @Test
    @DisplayName("不存在BP会社への条件・口座追加と子リソース読取は範囲OFFでも404（孤児行防止）")
    void childResourcesRejectMissingCompany() {
        Long missingId = 987654321L;
        BpTerms terms = BpTerms.builder()
                .effectiveFrom(LocalDate.of(2026, 1, 1))
                .closingDay(31).paymentMonthOffset(1).paymentDay(30).maxPaymentDays(60)
                .build();
        assertEquals(404, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.addTerms(missingId, terms)).getCode());
        assertEquals(404, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.addBankAccount(missingId, "銀行", "支店", "ORDINARY",
                        "1234567", "名義", LocalDate.now(), null)).getCode());
        assertEquals(404, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.getBankAccounts(missingId)).getCode());
        assertEquals(404, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.getActiveTermsAsOf(missingId, LocalDate.now())).getCode());
    }

    @Test
    @DisplayName("重複候補は保存済みnormalized_name一致だけでもNAME候補になる（正式名称とずれる旧データ）")
    void findDuplicateCandidates_matchesStoredNormalizedName() {
        BpCompany provisional = BpCompany.builder()
                .legalName("旧表記テスト株式会社")
                .entityType("PROVISIONAL")
                .status("ACTIVE")
                .build();
        bpCompanyService.createBpCompany(provisional);
        // 旧データ等で normalized_name が正式名称の再正規化結果とずれている状態を作る
        BpCompany stored = bpCompanyMapper.selectById(provisional.getId());
        stored.setNormalizedName("別名キー");
        bpCompanyMapper.updateById(stored);

        var candidates = bpCompanyService.findDuplicateCandidates("別名キー", null, null, null);
        assertEquals(1, candidates.size());
        assertEquals(provisional.getId(), candidates.get(0).getId());
        assertTrue(candidates.get(0).getMatchedBy().contains("NAME"));
    }

    @Test
    @DisplayName("基本契約名・締結日を保存し、未送信では保持・明示クリアでNULLになる（#858 項目7）")
    void basicContract_savePreserveAndClear() {
        BpCompany company = BpCompany.builder()
                .legalName("基本契約テストBP")
                .entityType("CORPORATE")
                .status("ACTIVE")
                .basicContractName("業務委託基本契約")
                .basicContractDate(LocalDate.of(2025, 4, 1))
                .build();
        bpCompanyService.createBpCompany(company);

        BpCompanyDto detail = bpCompanyService.getBpCompanyDetail(company.getId());
        assertEquals("業務委託基本契約", detail.getBasicContractName());
        assertEquals(LocalDate.of(2025, 4, 1), detail.getBasicContractDate());

        // 未送信（出現記録なし）の部分更新では基本契約を消さない。
        BpCompany rename = new BpCompany();
        rename.setId(company.getId());
        rename.setLegalName("基本契約テストBP改");
        rename.setVersion(detail.getVersion());
        bpCompanyService.updateBpCompany(rename, java.util.Set.of());
        BpCompanyDto preserved = bpCompanyService.getBpCompanyDetail(company.getId());
        assertEquals("業務委託基本契約", preserved.getBasicContractName());
        assertEquals(LocalDate.of(2025, 4, 1), preserved.getBasicContractDate());

        // 明示的に空で送信された場合だけNULLクリアする。
        BpCompany clear = new BpCompany();
        clear.setId(company.getId());
        clear.setLegalName("基本契約テストBP改");
        clear.setVersion(preserved.getVersion());
        bpCompanyService.updateBpCompany(clear,
                java.util.Set.of("basicContractName", "basicContractDate"));
        BpCompanyDto cleared = bpCompanyService.getBpCompanyDetail(company.getId());
        assertNull(cleared.getBasicContractName());
        assertNull(cleared.getBasicContractDate());
    }

    @Test
    @DisplayName("法人番号・法人の登録番号は検査用数字を確認し、変更しない既存値と個人の登録番号は通す")
    void checkDigitIsValidatedOnlyForChangedCorporateNumbers() {
        assertCheckDigitRejected(BpCompany.builder().tenantId(1L).legalName("検査数字A").entityType("CORPORATE")
                .corporateNumber("1234567890123").build());
        assertCheckDigitRejected(BpCompany.builder().tenantId(1L).legalName("検査数字B").entityType("CORPORATE")
                .invoiceRegistrationNumber("T1234567890123").build());
        BpCompany individual = BpCompany.builder().tenantId(1L).legalName("検査数字個人").entityType("INDIVIDUAL")
                .invoiceRegistrationNumber("T1234567890123").build();
        assertNotNull(bpCompanyService.createBpCompany(individual).getId());

        BpCompany legacy = BpCompany.builder().tenantId(1L).legalName("検査数字既存").entityType("CORPORATE")
                .corporateNumber("1234567890123").status("ACTIVE").build();
        bpCompanyService.save(legacy);
        BpCompany edit = new BpCompany();
        edit.setId(legacy.getId());
        edit.setLegalName("検査数字既存（改名）");
        edit.setCorporateNumber("1234567890123");
        edit.setVersion(bpCompanyService.getById(legacy.getId()).getVersion());
        assertEquals("検査数字既存（改名）", bpCompanyService.updateBpCompany(edit).getLegalName());
    }

    private void assertCheckDigitRejected(BpCompany company) {
        assertEquals(400, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> bpCompanyService.createBpCompany(company)).getCode());
    }
}
