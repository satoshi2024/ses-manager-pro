package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.BreakGlassService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** ENT-AUTH-E2 P2-3: DB の照合順序（アクセント・見えない文字を区別しない）だけで一致した行を、入力された名前の利用者としない。 */
class CustomUserDetailsServiceTest {

    private final SysUserMapper mapper = mock(SysUserMapper.class);
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private CustomUserDetailsService service;

    @BeforeEach
    @SuppressWarnings("deprecation")
    void setUp() {
        oidc.setLocalLoginEnabled(true);
        oidc.setTenantId("default");
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("alice");
        user.setPassword("x");
        user.setRole("営業");
        user.setStatus(1);
        user.setTenantId("default");
        when(mapper.selectByUsername(any())).thenReturn(user);
        service = new CustomUserDetailsService(mapper, oidc, mock(BreakGlassService.class), new LocalPasswordLoginPolicy(oidc),
                NoOpPasswordEncoder.getInstance());
    }

    @Test
    void 照合順序だけで一致した行は未知の利用者として扱う() {
        for (String input : new String[]{"alic\u00e9", "ali\u00adce", "\u00e1lice"}) {
            assertThatThrownBy(() -> service.loadUserByUsername(input)).as(input).isInstanceOf(UsernameNotFoundException.class);
        }
        for (String input : new String[]{"alice", "ALICE", " alice ", "\uff41\uff4c\uff49\uff43\uff45"}) {
            assertThat(service.loadUserByUsername(input).getUsername()).as(input).isEqualTo("alice");
        }
    }
}
