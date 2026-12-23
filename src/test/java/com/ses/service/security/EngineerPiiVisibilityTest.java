package com.ses.service.security;

import com.ses.entity.Engineer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #1119: 生年月日・性別は管理者・HRだけ。営業・マネージャー・要員・未認証は伏せる。 */
class EngineerPiiVisibilityTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String role) {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user", null, authorities));
    }

    private Engineer engineerWithPii() {
        Engineer engineer = new Engineer();
        engineer.setGender("女性");
        engineer.setBirthDate(LocalDate.of(1990, 5, 10));
        return engineer;
    }

    @Test
    void 管理者とHRだけが見られる() {
        for (String role : List.of("管理者", "HR")) {
            authenticateAs(role);
            assertThat(EngineerPiiVisibility.canView()).as(role).isTrue();
        }
        for (String role : List.of("営業", "マネージャー", "要員")) {
            authenticateAs(role);
            assertThat(EngineerPiiVisibility.canView()).as(role).isFalse();
        }
        SecurityContextHolder.clearContext();
        assertThat(EngineerPiiVisibility.canView()).isFalse();
        assertThat(EngineerPiiVisibility.canView(null)).isFalse();
    }

    @Test
    void CSV出力用のmaskAllは権限が無い時だけ伏せる() {
        Engineer salesRow = engineerWithPii();
        authenticateAs("営業");
        EngineerPiiVisibility.maskAllIfUnauthorized(List.of(salesRow));
        assertThat(salesRow.getGender()).isNull();
        assertThat(salesRow.getBirthDate()).isNull();

        Engineer hrRow = engineerWithPii();
        authenticateAs("HR");
        EngineerPiiVisibility.maskAllIfUnauthorized(List.of(hrRow));
        assertThat(hrRow.getGender()).isEqualTo("女性");
        assertThat(hrRow.getBirthDate()).isEqualTo(LocalDate.of(1990, 5, 10));
    }

    @Test
    void 更新時の保持と新規登録時の破棄() {
        Engineer existing = engineerWithPii();

        authenticateAs("営業");
        Engineer update = new Engineer();
        EngineerPiiVisibility.preserveOnUpdate(update, existing);
        assertThat(update.getGender()).isEqualTo("女性");
        assertThat(update.getBirthDate()).isEqualTo(LocalDate.of(1990, 5, 10));

        Engineer create = engineerWithPii();
        EngineerPiiVisibility.discardOnCreate(create);
        assertThat(create.getGender()).isNull();
        assertThat(create.getBirthDate()).isNull();

        authenticateAs("HR");
        Engineer hrUpdate = new Engineer();
        EngineerPiiVisibility.preserveOnUpdate(hrUpdate, existing);
        assertThat(hrUpdate.getGender()).isNull();
        Engineer hrCreate = engineerWithPii();
        EngineerPiiVisibility.discardOnCreate(hrCreate);
        assertThat(hrCreate.getGender()).isEqualTo("女性");
    }
}
