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
}
