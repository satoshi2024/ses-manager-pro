package com.ses.dto.report;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** #553 テンプレートキー・名称の上限超過を500ではなく項目別の400（メッセージkey）にする回帰テスト。 */
class ReportTemplateCreateRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static Set<String> messages(String key, String name) {
        ReportTemplateCreateRequest request = new ReportTemplateCreateRequest();
        request.setTemplateKey(key);
        request.setTemplateName(name);
        return validator.validate(request).stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
    }

    @Test
    void 列長以内なら違反しない() {
        assertThat(messages("k".repeat(100), "名".repeat(200))).isEmpty();
    }

    @Test
    void テンプレートキー101文字と名称201文字は項目別のkeyで拒否する() {
        assertThat(messages("k".repeat(101), "月次管理レポート"))
                .containsExactly("error.managementReport.validation.templateKeyTooLong");
        assertThat(messages("monthly", "名".repeat(201)))
                .containsExactly("error.managementReport.validation.templateNameTooLong");
    }

    @Test
    void 未入力も項目別のkeyで拒否する() {
        assertThat(messages(" ", "月次管理レポート"))
                .containsExactly("error.managementReport.validation.templateKeyRequired");
        assertThat(messages("monthly", null))
                .containsExactly("error.managementReport.validation.templateNameRequired");
    }
}
