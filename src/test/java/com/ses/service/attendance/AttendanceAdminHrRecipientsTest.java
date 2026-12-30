package com.ses.service.attendance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.YearMonth;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1534 RT-1508-02: 勤怠お知らせの管理者・HR 宛先解決と HR×月 1 回キャッシュの検証。 */
class AttendanceAdminHrRecipientsTest {

    /** Springを起動するtestより先に走っても、LambdaQueryWrapperの列名を解決できるようにする。 */
    @BeforeAll
    static void initializeTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUser.class);
    }

    private static SysUser user(long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setRole(role);
        user.setTenantId("default");
        user.setStatus(1);
        return user;
    }

    @Test
    void HRは所属法人だけ届き_所属なしと法人空は届かず_管理者は全部届く() {
        SysUserMapper sysUserMapper = mock(SysUserMapper.class);
        AttendanceScopeResolver resolver = mock(AttendanceScopeResolver.class);
        YearMonth target = YearMonth.of(2026, 8);

        when(sysUserMapper.selectList(any())).thenReturn(List.of(
                user(1L, "管理者"),
                user(2L, "HR"), // 法人10のみ
                user(3L, "HR"), // 法人20のみ
                user(4L, "HR")  // 所属なし
        ));
        when(resolver.allowedHrLegalEntityIds(2L, target.atEndOfMonth())).thenReturn(Set.of(10L));
        when(resolver.allowedHrLegalEntityIds(3L, target.atEndOfMonth())).thenReturn(Set.of(20L));
        when(resolver.allowedHrLegalEntityIds(4L, target.atEndOfMonth())).thenReturn(Set.of());

        AttendanceAdminHrRecipients recipients =
                AttendanceAdminHrRecipients.load(sysUserMapper, resolver, "default", target);

        assertEquals(List.of(1L, 2L),
                recipients.forLegalEntity(10L).stream().map(SysUser::getId).toList());
        assertEquals(List.of(1L, 3L),
                recipients.forLegalEntity(20L).stream().map(SysUser::getId).toList());
        assertEquals(List.of(1L),
                recipients.forLegalEntity(null).stream().map(SysUser::getId).toList());
        assertEquals(List.of(1L),
                recipients.forLegalEntity(99L).stream().map(SysUser::getId).toList());

        // 要員・法人が複数あっても、HR 1 人×対象月 1 回しか調べない
        verify(resolver, times(1)).allowedHrLegalEntityIds(2L, target.atEndOfMonth());
        verify(resolver, times(1)).allowedHrLegalEntityIds(3L, target.atEndOfMonth());
        verify(resolver, times(1)).allowedHrLegalEntityIds(4L, target.atEndOfMonth());

        // tenant 条件が入っていることを確認
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<SysUser>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(sysUserMapper, times(1)).selectList(captor.capture());
        String segment = captor.getValue().getSqlSegment();
        assertTrue(segment.contains("tenant_id"), "tenant_id 絞り込みが必要: " + segment);
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains("default"));
    }

    @Test
    void tenantか対象月が空なら誰も返さない() {
        SysUserMapper sysUserMapper = mock(SysUserMapper.class);
        AttendanceScopeResolver resolver = mock(AttendanceScopeResolver.class);

        assertTrue(AttendanceAdminHrRecipients.load(sysUserMapper, resolver, "", YearMonth.of(2026, 8))
                .forLegalEntity(10L).isEmpty());
        assertTrue(AttendanceAdminHrRecipients.load(sysUserMapper, resolver, "default", null)
                .forLegalEntity(10L).isEmpty());
    }
}
