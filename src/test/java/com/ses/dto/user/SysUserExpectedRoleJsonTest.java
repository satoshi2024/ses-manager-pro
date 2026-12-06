package com.ses.dto.user;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-E4 review P3-2: 「操作の前に見た role」（{@code SysUser.expectedRole}）は server が行の lock の前に読んだ値だけで、利用者 API の
 * JSON から入れられない（入ると、並んだ昇格を検出する比較を利用者が好きな値にできる）。応答にも出さない。
 */
class SysUserExpectedRoleJsonTest {

    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    @Test
    void 利用者のAPIの入力のexpectedRoleは読まれず出力にも出ない() throws Exception {
        SysUserWriteRequest request = mapper.readValue(
                "{\"username\":\"p3-target\",\"role\":\"営業\",\"expectedRole\":\"管理者\"}", SysUserWriteRequest.class);
        assertThat(request.getRole()).isEqualTo("営業");
        assertThat(request.getExpectedRole()).isNull();
        assertThat(request.toEntity().getExpectedRole()).isNull();

        SysUser user = mapper.readValue("{\"username\":\"p3-target\",\"expectedRole\":\"管理者\"}", SysUser.class);
        assertThat(user.getExpectedRole()).isNull();
        user.setExpectedRole("営業");
        assertThat(mapper.writeValueAsString(user)).doesNotContain("expectedRole");
    }
}
