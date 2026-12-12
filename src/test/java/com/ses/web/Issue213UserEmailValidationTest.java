package com.ses.web;

import com.ses.dto.user.SysUserWriteRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #213: メール形式でない値は項目別メッセージ付きで弾く（空欄は可）。 */
class Issue213UserEmailValidationTest {
    @Test
    void invalidEmailIsRejectedWithItemMessage() throws Exception {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        SysUserWriteRequest request = new SysUserWriteRequest();
        request.setUsername("QA7-test01");
        request.setEmail("not-an-email");
        assertThat(validator.validate(request))
                .anyMatch(v -> "email".equals(v.getPropertyPath().toString())
                        && "error.user.email.invalid".equals(v.getMessage()));

        request.setEmail("");
        assertThat(validator.validate(request))
                .noneMatch(v -> "email".equals(v.getPropertyPath().toString()));
        request.setEmail("user@example.com");
        assertThat(validator.validate(request))
                .noneMatch(v -> "email".equals(v.getPropertyPath().toString()));

        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("error.user.email.invalid=");
        }
        String js = new ClassPathResource("static/js/modules/user.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("error.user.email.invalid").contains("checkValidity()");
    }
}
