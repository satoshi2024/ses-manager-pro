package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.IssuerProfile;
import com.ses.service.IssuerProfileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 発行法人プロフィール（#823）の保存・解決・legacy fallback・snapshot固定。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class IssuerProfileServiceImplTest {

    private static final Long LEGAL_ENTITY_ID = 987_654L;

    @Autowired
    private IssuerProfileService issuerProfileService;

    @Test
    void 保存したプロフィールと既定口座と既定備考で解決できる() {
        IssuerProfile profile = new IssuerProfile();
        profile.setLegalEntityId(LEGAL_ENTITY_ID);
        profile.setLegalName("株式会社テスト発行");
        profile.setPostalCode("100-0001");
        profile.setAddressLine1("東京都千代田区1-1");
        profile.setPhone("03-0000-0000");
        profile.setRegistrationNumber("T1234567890123");
        profile.setDefaultRemarksJson("{\"INVOICE\":\"振込手数料は貴社にてご負担ください\"}");
        profile.setStaffName("営業 山田");

        IssuerBankAccount sub = account("サブ銀行", 0);
        IssuerBankAccount main = account("メインバンク", 1);
        IssuerProfile saved = issuerProfileService.save(profile, List.of(sub, main));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getProfileVersion()).isEqualTo(1);

        IssuerSnapshot snapshot = issuerProfileService.resolve(LEGAL_ENTITY_ID, "INVOICE");
        assertThat(snapshot.legalName()).isEqualTo("株式会社テスト発行");
        assertThat(snapshot.registrationNumber()).isEqualTo("T1234567890123");
        assertThat(snapshot.bankName()).isEqualTo("メインバンク");
        assertThat(snapshot.bankLine()).contains("メインバンク", "普通", "1234567");
        assertThat(snapshot.defaultRemarks()).isEqualTo("振込手数料は貴社にてご負担ください");
        assertThat(snapshot.staffName()).isEqualTo("営業 山田");
        // 既定備考の無い帳票種別はNULL
        assertThat(issuerProfileService.resolve(LEGAL_ENTITY_ID, "QUOTATION").defaultRemarks()).isNull();
    }

    @Test
    void 再保存で版が進み口座が置換され既定なしは先頭が既定になる() {
        IssuerProfile profile = new IssuerProfile();
        profile.setLegalEntityId(LEGAL_ENTITY_ID);
        profile.setLegalName("株式会社テスト発行");
        issuerProfileService.save(profile, List.of(account("旧銀行", 1)));

        IssuerProfile update = new IssuerProfile();
        update.setLegalEntityId(LEGAL_ENTITY_ID);
        update.setLegalName("株式会社テスト発行（改）");
        IssuerProfile saved = issuerProfileService.save(update, List.of(account("新銀行", 0)));

        assertThat(saved.getProfileVersion()).isEqualTo(2);
        assertThat(saved.getLegalName()).isEqualTo("株式会社テスト発行（改）");
        List<IssuerBankAccount> accounts = issuerProfileService.listBankAccounts(LEGAL_ENTITY_ID);
        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).getBankName()).isEqualTo("新銀行");
        assertThat(accounts.get(0).getDefaultFlag()).isEqualTo(1);
    }

    @Test
    void 検証エラーは保存されない() {
        IssuerProfile profile = new IssuerProfile();
        profile.setLegalEntityId(LEGAL_ENTITY_ID);
        profile.setLegalName("株式会社テスト発行");
        profile.setRegistrationNumber("1234567890123");
        assertThatThrownBy(() -> issuerProfileService.save(profile, List.of()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.issuerProfile.registrationNumberInvalid");

        profile.setRegistrationNumber("T1234567890123");
        assertThatThrownBy(() -> issuerProfileService.save(profile,
                List.of(account("A銀行", 1), account("B銀行", 1))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.issuerProfile.multipleDefaultAccounts");
    }

    @Test
    void プロフィールが無い法人はlegacy設定で解決できる() {
        // 共有DBの company.*（他テストが書き換えうる）に依存しないようモックで固定する。
        com.ses.service.SystemConfigService config =
                org.mockito.Mockito.mock(com.ses.service.SystemConfigService.class);
        org.mockito.Mockito.when(config.getString(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> switch ((String) inv.getArgument(0)) {
                    case "company.name" -> "株式会社レガシー";
                    case "company.invoice-registration-number" -> "T1111111111111";
                    case "company.bank-info" -> "レガシー銀行 普通 1111111";
                    default -> inv.getArgument(1);
                });
        com.ses.mapper.OrganizationUnitMapper orgMapper =
                org.mockito.Mockito.mock(com.ses.mapper.OrganizationUnitMapper.class);
        org.mockito.Mockito.when(orgMapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        com.ses.mapper.LegalEntityUsageMapper usageMapper =
                org.mockito.Mockito.mock(com.ses.mapper.LegalEntityUsageMapper.class);
        IssuerProfileServiceImpl service = new IssuerProfileServiceImpl(
                org.mockito.Mockito.mock(com.ses.mapper.IssuerProfileMapper.class),
                org.mockito.Mockito.mock(com.ses.mapper.IssuerBankAccountMapper.class),
                orgMapper, usageMapper, config, new ObjectMapper());

        // 法人未指定は company.* を使う従来挙動
        IssuerSnapshot snapshot = service.resolve(null, "INVOICE");
        assertThat(snapshot.legalName()).isEqualTo("株式会社レガシー");
        assertThat(snapshot.registrationNumber()).isEqualTo("T1111111111111");

        // 複数法人の環境では他法人の company.*（登録番号・振込先）を使わない。
        // 登録番号警告が他法人の番号で消える食い違いを防ぐ。
        org.mockito.Mockito.when(usageMapper.selectOrganizationLegalEntityIds())
                .thenReturn(List.of(1L, 2L));
        IssuerSnapshot multi = service.resolve(1L, "INVOICE");
        assertThat(multi.legalName()).isNull();
        assertThat(multi.registrationNumber()).isNull();
        assertThat(multi.bankLine()).isEmpty();
    }

    @Test
    void snapshotJSONは往復でき壊れたJSONは現在の解決へ戻る() {
        IssuerProfileServiceImpl service = new IssuerProfileServiceImpl(
                null, null, null, null, null, new ObjectMapper());
        IssuerSnapshot snapshot = new IssuerSnapshot(1L, "株式会社固定", "100-0001",
                "東京都", null, "03-0000-0000", null, null, null, "T1234567890123",
                "銀行", "支店", "普通", "1234567", "カ）コテイ", null,
                null, null, "備考", "担当");
        String json = service.toJson(snapshot);
        assertThat(service.fromJson(json)).isEqualTo(snapshot);
        assertThat(service.fromJson(null)).isNull();
        assertThat(service.fromJson("")).isNull();
        assertThat(service.fromJson("{壊れたJSON")).isNull();
        // snapshot優先: プロフィールが変わっても当時の値を使う
        assertThat(service.resolveForDocument(json, 999L, "INVOICE")).isEqualTo(snapshot);
    }

    @Test
    void bankLineは口座項目が無ければlegacy自由文を使う() {
        IssuerSnapshot legacyOnly = new IssuerSnapshot(null, "会社", null, null, null, null, null,
                null, null, null, null, null, null, null, null, "旧銀行 普通 9999999",
                null, null, null, null);
        assertThat(legacyOnly.bankLine()).isEqualTo("旧銀行 普通 9999999");
        IssuerSnapshot empty = new IssuerSnapshot(null, "会社", null, "住所1", "住所2", null, null,
                null, null, null, null, null, null, null, null, null,
                null, null, null, null);
        assertThat(empty.bankLine()).isEmpty();
        assertThat(empty.addressLine()).isEqualTo("住所1 住所2");
    }

    private IssuerBankAccount account(String bankName, int defaultFlag) {
        IssuerBankAccount account = new IssuerBankAccount();
        account.setBankName(bankName);
        account.setBranchName("本店");
        account.setAccountType("普通");
        account.setAccountNumber("1234567");
        account.setAccountHolderKana("カ）テストハッコウ");
        account.setDefaultFlag(defaultFlag);
        return account;
    }
}
