package com.ses.service.certification;

import com.ses.common.exception.BusinessException;
import com.ses.entity.EngineerCertification;
import com.ses.mapper.CertificationEventMapper;
import com.ses.mapper.CertificationMapper;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #642 未来日の取得日は確認（verify）でも更新（renew）でも受け付けない。 */
class CertificationFutureAcquiredOnTest {

    private final EngineerCertificationMapper mapper = mock(EngineerCertificationMapper.class);
    private EngineerCertificationServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new EngineerCertificationServiceImpl(mapper, mock(CertificationMapper.class),
                mock(EngineerMapper.class), mock(CertificationNumberCryptoService.class),
                mock(CertificationEventMapper.class), mock(CertificationEvidenceValidator.class),
                Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneId.of("Asia/Tokyo")));
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 未来日で保存された行は確認で有効化できない() {
        EngineerCertification record = record("SUBMITTED", LocalDate.of(2027, 1, 20));
        when(mapper.selectByTenantIdForUpdate("default", 5L)).thenReturn(record);

        assertThatThrownBy(() -> service.verify(5L, 1, 9L, 10L, 11L, "hash"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("certification.record.acquiredOnFuture");
                });
    }

    @Test
    void 未来日の取得日では更新できない() {
        assertThatThrownBy(() -> service.renew(5L, 1, LocalDate.of(2027, 1, 20),
                LocalDate.of(2030, 1, 20), 9L, "更新"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("certification.record.acquiredOnFuture");
    }

    private EngineerCertification record(String state, LocalDate acquiredOn) {
        EngineerCertification record = new EngineerCertification();
        record.setId(5L);
        record.setTenantId("default");
        record.setRecordState(state);
        record.setAcquiredOn(acquiredOn);
        record.setVersion(1);
        return record;
    }
}
