package com.ses.common.util;

import com.ses.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 新しく設定するパスワードの政策。上限は BCrypt が読む 72 byte（UTF-8）: 超えた部分は照合されず、先頭の 72 byte が同じ別の文字列で
 * login できてしまうため、黙って切り捨てずに拒否する（ENT-AUTH-A）。
 */
class PasswordPolicyValidatorTest {

    @Test
    void 文字数ではなくUTF8の72byteまでを受け超えれば拒否する() {
        for (String accepted : List.of("a1" + "x".repeat(70), "a1x" + "あ".repeat(23), "a1" + "é".repeat(35))) {
            assertThat(accepted.getBytes(StandardCharsets.UTF_8)).hasSize(72);
            assertThatCode(() -> PasswordPolicyValidator.validate(accepted)).doesNotThrowAnyException();
        }
        for (String refused : List.of("a1" + "x".repeat(71), "a1xy" + "あ".repeat(23), "a1" + "x".repeat(500))) {
            assertThat(refused.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);
            BusinessException failure = catchThrowableOfType(() -> PasswordPolicyValidator.validate(refused),
                    BusinessException.class);
            assertThat(failure).isNotNull();
            assertThat(failure.getMessageKey()).isEqualTo("error.passwordPolicy.tooLong");
        }
    }

    @Test
    void 既存の下限の政策は変えない() {
        assertThatCode(() -> PasswordPolicyValidator.validate("abcdefg1")).doesNotThrowAnyException();
        for (String refused : java.util.Arrays.asList(null, "", "abc1", "abcdefgh", "12345678")) {
            BusinessException failure = catchThrowableOfType(() -> PasswordPolicyValidator.validate(refused),
                    BusinessException.class);
            assertThat(failure).as("%s", refused).isNotNull();
            assertThat(failure.getMessageKey()).isEqualTo("error.passwordPolicy");
        }
    }

    /** 上限の根拠: prod の encoder は 72 byte より後ろを照合しない（切り捨てた別の文字列と一致してしまう）。 */
    @Test
    void BCryptは72byteより後ろを照合しないため上限が要る() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
        String longest = "a1" + "x".repeat(70);
        String hash = encoder.encode(longest);

        assertThat(encoder.matches(longest, hash)).isTrue();
        assertThat(encoder.matches(longest.substring(0, 71), hash)).isFalse();
        assertThat(encoder.matches(longest + "tail-is-ignored", hash)).isTrue();
    }
}
