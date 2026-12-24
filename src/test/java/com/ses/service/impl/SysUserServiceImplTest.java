package com.ses.service.impl;

import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.SysUserService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 利用者の作成の試験。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
class SysUserServiceImplTest {

    @Autowired
    private SysUserService sysUserService;
    @Autowired
    private JdbcTemplate jdbc;
    private static final String TENANT = "default";
    @Autowired
    private SysUserMapper sysUserMapper;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    /** ENT-AUTH-E2 P3-1: password を受けない利用者の乱数も、BCrypt の上限（72 byte）に収める（新しい版の encoder は超えると例外）。 */
    @Test
    void passwordを受けない利用者の乱数は72byte以内() {
        java.util.List<String> encoded = new java.util.ArrayList<>();
        Object encoder = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(sysUserService);
        Object original = org.springframework.test.util.ReflectionTestUtils.getField(encoder, "passwordEncoder");
        Object policy = org.springframework.test.util.ReflectionTestUtils.getField(encoder, "localAccountPolicy");
        org.springframework.security.crypto.password.PasswordEncoder recording =
                org.mockito.Mockito.mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        org.mockito.Mockito.when(recording.encode(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            encoded.add(String.valueOf((CharSequence) call.getArgument(0)));
            return "encoded";
        });
        com.ses.service.security.LocalAccountPolicy managed =
                org.mockito.Mockito.mock(com.ses.service.security.LocalAccountPolicy.class);
        org.mockito.Mockito.when(managed.isManaged(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        Authentication authentication = authentication(admin());
        AccountingTenantContextHolder.setTenantId(TENANT);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            org.springframework.test.util.ReflectionTestUtils.setField(encoder, "passwordEncoder", recording);
            org.springframework.test.util.ReflectionTestUtils.setField(encoder, "localAccountPolicy", managed);
            SysUser created = new SysUser();
            created.setUsername("random" + UUID.randomUUID().toString().substring(0, 8));
            created.setRealName("乱数");
            created.setRole("営業");
            sysUserService.createUser(created, authentication);
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(encoder, "passwordEncoder", original);
            org.springframework.test.util.ReflectionTestUtils.setField(encoder, "localAccountPolicy", policy);
        }
        assertThat(encoded).singleElement().satisfies(value -> {
            assertThat(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isBetween(32, 72);
        });
    }

    /** #1193: 自分自身の無効化・削除は汎用文言ではなく専用文言キーで拒む。 */
    @Test
    void 自分自身の無効化と削除は専用文言キーで拒む() {
        long selfId = admin();
        Authentication authentication = authentication(selfId);
        AccountingTenantContextHolder.setTenantId(TENANT);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> sysUserService.updateUserStatus(selfId, 0, authentication))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .satisfies(e -> {
                    var ex = (com.ses.common.exception.BusinessException) e;
                    org.assertj.core.api.Assertions.assertThat(ex.getCode()).isEqualTo(400);
                    org.assertj.core.api.Assertions.assertThat(ex.getMessageKey())
                            .isEqualTo("error.user.selfDisable");
                });
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> sysUserService.deleteUser(selfId, authentication))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .satisfies(e -> {
                    var ex = (com.ses.common.exception.BusinessException) e;
                    org.assertj.core.api.Assertions.assertThat(ex.getCode()).isEqualTo(400);
                    org.assertj.core.api.Assertions.assertThat(ex.getMessageKey())
                            .isEqualTo("error.user.selfDelete");
                });
        // 拒否後も本人の行は有効なまま残る
        assertThat(jdbc.queryForObject("SELECT status FROM sys_user WHERE id = ?", Integer.class, selfId))
                .isEqualTo(1);
    }

    private long admin() {
        String username = "su" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "deleted_flag) VALUES (?, ?, 'pw', '試験', '管理者', 1, 0, 0)", TENANT, username);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private Authentication authentication(long userId) {
        SysUser operator = sysUserMapper.selectById(userId);
        LoginUser principal = new LoginUser(operator, List.of(new SimpleGrantedAuthority("ROLE_管理者")), TENANT);
        return new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities());
    }
}
