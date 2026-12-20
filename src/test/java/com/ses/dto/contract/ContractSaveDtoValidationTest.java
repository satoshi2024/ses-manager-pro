package com.ses.dto.contract;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 契約保存の入力検証は項目別のメッセージkeyを返す（#534・#535）。 */
class ContractSaveDtoValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    private static ContractSaveDto valid() {
        ContractSaveDto dto = new ContractSaveDto();
        dto.setEngineerId(1L);
        dto.setProjectId(2L);
        dto.setCustomerId(3L);
        dto.setStartDate(LocalDate.of(2027, 2, 1));
        dto.setEndDate(LocalDate.of(2027, 3, 31));
        dto.setSellingPrice(new BigDecimal("800000"));
        dto.setCostPrice(new BigDecimal("600000"));
        dto.setSettlementHoursMin(new BigDecimal("140"));
        dto.setSettlementHoursMax(new BigDecimal("180"));
        dto.setCommissionRate(new BigDecimal("5.0"));
        dto.setVersion(1);
        return dto;
    }

    private static Set<String> messages(ContractSaveDto dto) {
        return validator.validate(dto, ContractSaveDto.Update.class).stream()
                .map(ConstraintViolation::getMessage).collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void 正しい入力は違反なし() {
        assertThat(messages(valid())).isEmpty();
    }

    @Test
    void 売価と原価の桁超過と精算幅の桁超過は項目別keyになる() {
        // #534: DECIMAL(10,0) を超える売価・原価はDBで500になっていた
        ContractSaveDto selling = valid();
        selling.setSellingPrice(new BigDecimal("99999999999999"));
        assertThat(messages(selling)).containsExactly("error.contract.validation.sellingPriceDigits");

        ContractSaveDto cost = valid();
        cost.setCostPrice(new BigDecimal("99999999999999"));
        assertThat(messages(cost)).containsExactly("error.contract.validation.costPriceDigits");

        ContractSaveDto max = valid();
        max.setSellingPrice(new BigDecimal("9999999999"));
        max.setCostPrice(new BigDecimal("9999999999"));
        assertThat(messages(max)).isEmpty();

        ContractSaveDto hours = valid();
        hours.setSettlementHoursMin(new BigDecimal("99999"));
        hours.setSettlementHoursMax(new BigDecimal("100000"));
        assertThat(messages(hours)).containsExactly("error.contract.validation.settlementMaxDigits",
                "error.contract.validation.settlementMinDigits");
    }

    @Test
    void 負数_期間逆転_手数料率範囲外_精算幅の誤りは項目別keyになる() {
        // #535: 日本語の原文は GlobalExceptionHandler に捨てられ「入力内容に誤りがあります。」だけになっていた
        ContractSaveDto negative = valid();
        negative.setSellingPrice(new BigDecimal("-1"));
        assertThat(messages(negative)).containsExactly("error.contract.validation.sellingPriceNotPositive");

        // #796: 売単価0円も拒否する（原価0円は従来どおり許容）
        ContractSaveDto zero = valid();
        zero.setSellingPrice(BigDecimal.ZERO);
        assertThat(messages(zero)).containsExactly("error.contract.validation.sellingPriceNotPositive");
        ContractSaveDto zeroCost = valid();
        zeroCost.setCostPrice(BigDecimal.ZERO);
        assertThat(messages(zeroCost)).isEmpty();

        ContractSaveDto period = valid();
        period.setStartDate(LocalDate.of(2027, 4, 1));
        assertThat(messages(period)).containsExactly("error.contract.endDateInvalid");

        for (String rate : List.of("150", "-5")) {
            ContractSaveDto commission = valid();
            commission.setCommissionRate(new BigDecimal(rate));
            assertThat(messages(commission)).as(rate).containsExactly("error.contract.commissionRateInvalid");
        }
        ContractSaveDto boundary = valid();
        boundary.setCommissionRate(new BigDecimal("100"));
        assertThat(messages(boundary)).isEmpty();

        ContractSaveDto reversed = valid();
        reversed.setSettlementHoursMin(new BigDecimal("200"));
        reversed.setSettlementHoursMax(new BigDecimal("100"));
        assertThat(messages(reversed)).containsExactly("error.contract.settlementRangeInvalid");

        ContractSaveDto negativeHours = valid();
        negativeHours.setSettlementHoursMin(new BigDecimal("-10"));
        assertThat(messages(negativeHours)).containsExactly("error.contract.settlementHoursInvalid");

        ContractSaveDto missing = new ContractSaveDto();
        assertThat(messages(missing)).containsExactlyInAnyOrder("error.contract.validation.engineerRequired",
                "error.contract.validation.projectRequired", "error.contract.validation.customerRequired",
                "error.contract.validation.startDateRequired", "error.contract.validation.sellingPriceRequired",
                "error.contract.validation.versionRequired");
        // 原価だけはDTOでは必須にしない（#636: 必須かどうかは原価閲覧権限で変わり、
        // 閲覧できない利用者の更新では送られずサーバが旧値を保つ。必須検査はコントローラ）。
        // 送られた原価の負数・桁は従来どおり項目別keyで弾く。
        ContractSaveDto noCost = valid();
        noCost.setCostPrice(null);
        assertThat(messages(noCost)).isEmpty();
        ContractSaveDto negativeCost = valid();
        negativeCost.setCostPrice(new BigDecimal("-1"));
        assertThat(messages(negativeCost)).containsExactly("error.contract.validation.costPriceNegative");
    }

    @Test
    void 全ての検証メッセージは4言語のbundleにあるkeyである() {
        Set<String> keys = new TreeSet<>();
        validator.getConstraintsForClass(ContractSaveDto.class).getConstrainedProperties().forEach(property ->
                property.getConstraintDescriptors().forEach(descriptor ->
                        keys.add(String.valueOf(descriptor.getAttributes().get("message")))));
        assertThat(keys).isNotEmpty().allMatch(key -> key.startsWith("error."), "メッセージkey");
        assertBundled(keys);
    }

    /** 違反のメッセージはすべて4言語のbundleにあるkey（日本語の原文は GlobalExceptionHandler に捨てられる）。 */
    static void assertBundled(Set<String> keys) {
        for (String bundle : List.of("messages", "messages_en", "messages_zh_CN", "messages_ko")) {
            Properties properties = new Properties();
            try (var reader = new InputStreamReader(ContractSaveDtoValidationTest.class
                    .getResourceAsStream("/" + bundle + ".properties"), StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            for (String key : keys) {
                assertThat(properties.getProperty(key)).as(bundle + ": " + key).isNotBlank();
            }
        }
    }

    @Test
    void 桁超過のkeyは4言語にある() {
        assertBundled(Set.of("error.contract.validation.sellingPriceDigits", "error.contract.validation.costPriceDigits",
                "error.contract.validation.settlementMinDigits", "error.contract.validation.settlementMaxDigits"));
    }

    @Test
    void 発注コンプライアンス必須明示事項は保存でき明示nullでクリア対象になる() {
        // #723: 画面（登録・編集モーダル／詳細）から6項目を送れること。
        // キー出現を記録するため、空欄（明示 null）はクリアとして扱われる。
        ContractSaveDto dto = valid();
        dto.setContractDate(LocalDate.of(2027, 1, 20));
        dto.setJobDescription("システム開発");
        dto.setWorkLocation("顧客先（東京）");
        dto.setInspectionDueDate(LocalDate.of(2027, 4, 10));
        dto.setPaymentMethod("銀行振込");
        dto.setPaymentDueDate(LocalDate.of(2027, 5, 31));
        assertThat(messages(dto)).isEmpty();
        assertThat(dto.getPresentAlwaysFields()).contains(
                "contractDate", "jobDescription", "workLocation",
                "inspectionDueDate", "paymentMethod", "paymentDueDate");

        ContractSaveDto cleared = valid();
        cleared.setPaymentDueDate(null);
        assertThat(cleared.getPresentAlwaysFields()).contains("paymentDueDate");
        assertThat(valid().getPresentAlwaysFields()).doesNotContain("paymentDueDate");
    }

    @Test
    void 発注コンプライアンス項目の文字数超過は項目別keyになる() {
        ContractSaveDto dto = valid();
        dto.setJobDescription("あ".repeat(2001));
        assertThat(messages(dto)).containsExactly("error.contract.validation.jobDescriptionTooLong");

        dto = valid();
        dto.setWorkLocation("あ".repeat(256));
        assertThat(messages(dto)).containsExactly("error.contract.validation.workLocationTooLong");

        dto = valid();
        dto.setPaymentMethod("あ".repeat(101));
        assertThat(messages(dto)).containsExactly("error.contract.validation.paymentMethodTooLong");

        assertBundled(Set.of("error.contract.validation.jobDescriptionTooLong",
                "error.contract.validation.workLocationTooLong",
                "error.contract.validation.paymentMethodTooLong"));
    }

    @Test
    void インセンティブ率の桁超過は項目別keyになる() {
        ContractSaveDto dto = valid();
        dto.setCommissionRate(new BigDecimal("12.345"));
        assertThat(messages(dto)).containsExactly("error.contract.commissionRateInvalid");
        dto.setCommissionRate(new BigDecimal("100.00"));
        assertThat(messages(dto)).isEmpty();
    }
}
