package com.ses.service.gl.eltax;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.service.NotificationService;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 償却資産申告の12月通知: 送信当日基準の所属、宛先ごとの失敗隔離、key形式の保存。 */
class GlEltaxAssetNotificationServiceTest {

    @Test
    void 一人の権限判定が失敗しても残りへ送り基準日は送信当日でkey形式で保存する() {
        GeneralLedgerProperties properties = new GeneralLedgerProperties();
        properties.setEnabled(true);
        GlFixedAssetMapper assetMapper = mock(GlFixedAssetMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        AttendanceScopeMapper scopeMapper = mock(AttendanceScopeMapper.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        NotificationService notifications = mock(NotificationService.class);
        Clock clock = Clock.fixed(
                LocalDate.of(2026, 12, 15).atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(),
                ZoneId.of("Asia/Tokyo"));
        GlEltaxAssetNotificationService service = new GlEltaxAssetNotificationService(
                properties, assetMapper, userMapper, scopeMapper, authorization, notifications, clock);

        GlFixedAsset asset = new GlFixedAsset();
        asset.setLegalEntityId(9601L);
        asset.setAssetKind("TANGIBLE");
        asset.setDepreciationTreatment("NORMAL");
        asset.setStatus("ACTIVE");
        asset.setInServiceDate(LocalDate.of(2026, 4, 1));
        asset.setAcquisitionCost(new BigDecimal("300000"));
        when(assetMapper.selectList(any())).thenReturn(List.of(asset));

        SysUser failing = manager(1L);
        SysUser succeeding = manager(2L);
        when(userMapper.selectList(any())).thenReturn(List.of(failing, succeeding));
        when(authorization.isAllowedForActor("default", 1L, "マネージャー", "general-ledger.view"))
                .thenThrow(new IllegalStateException("架空の失敗"));
        when(authorization.isAllowedForActor("default", 2L, "マネージャー", "general-ledger.view"))
                .thenReturn(true);
        when(scopeMapper.selectLegalEntityIdsByUser(anyLong(), any())).thenReturn(List.of(9601L));

        assertThat(service.notifyForTenant("default", 2026)).isEqualTo(1);

        // 所属の基準日は12月1日固定ではなく送信当日
        verify(scopeMapper).selectLegalEntityIdsByUser(2L, LocalDate.of(2026, 12, 15));
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notifications).publishToUser(eq(2L), eq(GlEltaxAssetNotificationService.TYPE),
                title.capture(), message.capture(), anyString(), anyString(), eq("general-ledger"));
        assertThat(title.getValue()).startsWith("[\"gl.eltax.notification.title\"");
        assertThat(message.getValue()).startsWith("[\"gl.eltax.notification.message\"");
        assertThat(message.getValue()).contains("2027-02-01");
    }

    @Test
    void スイッチOFFでは何もしない() {
        GeneralLedgerProperties properties = new GeneralLedgerProperties();
        properties.setEnabled(false);
        GlEltaxAssetNotificationService service = new GlEltaxAssetNotificationService(
                properties, mock(GlFixedAssetMapper.class), mock(SysUserMapper.class),
                mock(AttendanceScopeMapper.class), mock(AuthorizationService.class),
                mock(NotificationService.class), Clock.system(ZoneId.of("Asia/Tokyo")));
        assertThat(service.notifyForTenant("default", 2026)).isZero();
    }

    private static SysUser manager(Long id) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setRole("マネージャー");
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }
}
