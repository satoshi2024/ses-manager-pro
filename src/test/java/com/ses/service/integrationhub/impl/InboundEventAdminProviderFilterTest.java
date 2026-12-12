package com.ses.service.integrationhub.impl;

import com.ses.mapper.InboundEventMapper;
import com.ses.mapper.InboundEventReplayRequestMapper;
import com.ses.service.security.AuthorizationService;
import com.ses.service.integrationhub.InboundEventAdminReferenceCodec;
import com.ses.service.integrationhub.InboundEventBindingValidator;
import com.ses.service.integrationhub.InboundEventProcessor;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 連携元フィルタの部分一致（#278）。 */
class InboundEventAdminProviderFilterTest {

    @Test
    void 連携元は部分一致パターンで検索する() {
        InboundEventMapper mapper = mock(InboundEventMapper.class);
        when(mapper.selectAdminPage(null, "%partner%", 25L, 0L)).thenReturn(List.of());
        when(mapper.countAdminPage(null, "%partner%")).thenReturn(8L);
        InboundEventAdminServiceImpl service = new InboundEventAdminServiceImpl(mapper,
                mock(InboundEventReplayRequestMapper.class), mock(AuthorizationService.class),
                mock(InboundEventProcessor.class), mock(InboundEventBindingValidator.class),
                mock(InboundEventAdminReferenceCodec.class));

        service.page(1, 25, null, "partner");

        verify(mapper).selectAdminPage(null, "%partner%", 25L, 0L);
        verify(mapper).countAdminPage(null, "%partner%");
    }

    @Test
    void アンダースコアはワイルドカードとして扱わない() {
        InboundEventMapper mapper = mock(InboundEventMapper.class);
        when(mapper.selectAdminPage(null, "%a!_b%", 25L, 0L)).thenReturn(List.of());
        InboundEventAdminServiceImpl service = new InboundEventAdminServiceImpl(mapper,
                mock(InboundEventReplayRequestMapper.class), mock(AuthorizationService.class),
                mock(InboundEventProcessor.class), mock(InboundEventBindingValidator.class),
                mock(InboundEventAdminReferenceCodec.class));

        service.page(1, 25, null, "a_b");

        verify(mapper).selectAdminPage(null, "%a!_b%", 25L, 0L);
    }
}
