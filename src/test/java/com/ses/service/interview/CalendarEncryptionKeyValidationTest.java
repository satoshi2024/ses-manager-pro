package com.ses.service.interview;

import com.ses.common.exception.BusinessException;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.InterviewParticipantMapper;
import com.ses.mapper.InterviewScheduleMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.integration.CalendarProviderAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * #1481: prodでカレンダー連携が有効な時、空・短い・開発用既定値の
 * token暗号鍵では起動も接続（暗号化）もできないことを固定する。
 */
class CalendarEncryptionKeyValidationTest {

    private CalendarConnectionServiceImpl newService(String key) {
        return new CalendarConnectionServiceImpl(
                mock(com.ses.mapper.UserCalendarSubscriptionMapper.class),
                mock(com.ses.mapper.UserCalendarConnectionMapper.class),
                mock(com.ses.mapper.CalendarSyncJobMapper.class),
                mock(InterviewScheduleMapper.class),
                mock(InterviewParticipantMapper.class), mock(SysUserMapper.class),
                mock(EngineerAccountLinkMapper.class), mock(CustomerContactMapper.class),
                mock(CustomerMapper.class), mock(ProposalMapper.class), mock(ProjectMapper.class),
                mock(NotificationService.class), mock(IcsGenerator.class), List.of(),
                Clock.fixed(Instant.parse("2027-01-15T01:00:00Z"), ZoneId.of("Asia/Tokyo")),
                key, "");
    }

    private void validate(CalendarConnectionServiceImpl service) throws Exception {
        Method m = CalendarConnectionServiceImpl.class.getDeclaredMethod("validateEncryptionKeyForProd");
        m.setAccessible(true);
        try {
            m.invoke(service);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw e;
        }
    }

    private CalendarConnectionServiceImpl prodEnabled(String key) {
        CalendarConnectionServiceImpl service = newService(key);
        ReflectionTestUtils.setField(service, "activeProfile", "prod");
        ReflectionTestUtils.setField(service, "googleEnabled", true);
        return service;
    }

    @Test
    void prod有効時は空短い開発用既定値の鍵で起動を止める() {
        for (String key : List.of("", "short", "change-me-change-me-change-me-1234",
                "dev-only-change-this-calendar-key", "ses-manager-pro-default-32byte-key!!")) {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> validate(prodEnabled(key)), "key=" + key);
            assertTrue(ex.getMessage().contains("CALENDAR_TOKEN_ENCRYPTION_KEY"), ex.getMessage());
        }
    }

    @Test
    void prod有効時でも32文字以上の鍵なら起動できる() {
        assertDoesNotThrow(() -> validate(prodEnabled("0123456789abcdef0123456789abcdef")));
    }

    @Test
    void prodでも連携無効なら鍵無しで起動できる() {
        CalendarConnectionServiceImpl service = newService("");
        ReflectionTestUtils.setField(service, "activeProfile", "prod");
        assertDoesNotThrow(() -> validate(service));
    }

    @Test
    void prod以外では短い鍵でも起動を止めない() {
        CalendarConnectionServiceImpl service = newService("short");
        ReflectionTestUtils.setField(service, "googleEnabled", true);
        assertDoesNotThrow(() -> validate(service));
    }

    @Test
    void prodでは弱い鍵での暗号化を接続時に拒否する() throws Exception {
        CalendarConnectionServiceImpl service = prodEnabled("short");
        Method encrypt = CalendarConnectionServiceImpl.class.getDeclaredMethod(
                "encryptTokens", CalendarProviderAdapter.TokenSet.class);
        encrypt.setAccessible(true);
        InvocationTargetException ex = assertThrows(InvocationTargetException.class,
                () -> encrypt.invoke(service,
                        new CalendarProviderAdapter.TokenSet("access", "refresh", null, null)));
        assertTrue(ex.getCause() instanceof BusinessException, String.valueOf(ex.getCause()));
        assertEquals("error.calendar.encryptionKeyWeak", ex.getCause().getMessage());
    }
}
