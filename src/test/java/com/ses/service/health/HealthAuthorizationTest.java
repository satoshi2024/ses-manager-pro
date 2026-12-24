package com.ses.service.health;

import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.PermissionGroup;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.PermissionGroupActionMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.security.impl.AuthorizationServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** 健康情報は指名者だけ（#1260）。管理者・HR・全体baseline・group無しは全て拒否する。 */
@ExtendWith(MockitoExtension.class)
class HealthAuthorizationTest {

    private static final List<String> HEALTH_ACTIONS = List.of(
            "health-worker.view", "health-check.view", "doctor-interview.view", "stress-check.view");

    @Mock
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Mock
    private PermissionGroupActionMapper permissionGroupActionMapper;
    @Mock
    private PermissionGroupMapper permissionGroupMapper;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private AuthorizationServiceImpl service() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId("default");
        return new AuthorizationServiceImpl(userPermissionGroupMapper, permissionGroupActionMapper,
                permissionGroupMapper, properties);
    }

    private void authenticate(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("user-" + id);
        user.setRole(role);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()), null, List.of()));
    }

    private boolean allowed(String action) {
        return service().isAllowed(SecurityContextHolder.getContext().getAuthentication(), action);
    }

    @Test
    void group無しの管理者とHRは健康情報を見られない() {
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of());
        for (String role : List.of("管理者", "HR", "マネージャー", "営業", "要員")) {
            authenticate(7L, role);
            for (String action : HEALTH_ACTIONS) {
                assertFalse(allowed(action), role + " " + action);
            }
        }
    }

    @Test
    void 全体baselineだけのgroupでは開かない() {
        authenticate(1L, "管理者");
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setGroupId(1L);
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment));
        PermissionGroup group = new PermissionGroup();
        group.setId(1L);
        group.setEnabled(1);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group));
        // 拒否0件・許可0件（'*' は候補に入らないため当たらない）。
        when(permissionGroupActionMapper.selectCount(any())).thenReturn(0L);
        for (String action : HEALTH_ACTIONS) {
            assertFalse(allowed(action), action);
        }
        // 通常のactionは管理者として従来どおり許可される。
        assertTrue(allowed("user.view"));
    }

    @Test
    void 指名groupの明示割当だけが開く() {
        authenticate(3L, "HR");
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setGroupId(7L);
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment));
        PermissionGroup group = new PermissionGroup();
        group.setId(7L);
        group.setEnabled(1);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group));
        // 1 actionごとに「拒否→許可」。health-check は許可1、stress-check は許可0。
        when(permissionGroupActionMapper.selectCount(any())).thenReturn(0L, 1L, 0L, 0L);
        assertTrue(allowed("health-check.view"));
        assertFalse(allowed("stress-check.view"));
    }

    @Test
    void 明示拒否が指名割当より優先される() {
        authenticate(3L, "HR");
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setGroupId(7L);
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment));
        PermissionGroup group = new PermissionGroup();
        group.setId(7L);
        group.setEnabled(1);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group));
        when(permissionGroupActionMapper.selectCount(any())).thenReturn(1L);
        assertFalse(allowed("health-check.view"));
    }
}
