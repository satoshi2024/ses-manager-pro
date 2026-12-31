package com.ses.service.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.gl.GlClosingDtos.PendingItemView;
import com.ses.entity.gl.GlAutoJournalPending;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.gl.GlAutoJournalPendingMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlDraftMapper;
import com.ses.mapper.gl.GlPeriodEventMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlPeriodMonthMapper;
import com.ses.mapper.gl.GlPostingRequestMapper;
import com.ses.service.gl.impl.GlPeriodClosingServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1681: 止まった一覧の再試行ボタンは {@code postingRequestId} の有無で出し分けるため、
 * 一覧DTOがその値を返さないと再試行可能な項目でもボタンが出ない。
 */
class GlPendingItemViewTest {

    private final GlScopeService scopeService = mock(GlScopeService.class);
    private final GlAutoJournalPendingMapper pendingMapper = mock(GlAutoJournalPendingMapper.class);
    private final GlPeriodClosingServiceImpl service = new GlPeriodClosingServiceImpl(
            mock(GeneralLedgerProperties.class), scopeService,
            mock(GlPeriodMapper.class), mock(GlPeriodMonthMapper.class), mock(GlPeriodEventMapper.class),
            pendingMapper, mock(GlDraftMapper.class), mock(GlBookMapper.class), mock(GlBookService.class),
            mock(MonthlyClosingMapper.class), mock(GlPostingRequestMapper.class), mock(MessageSource.class),
            Clock.systemUTC());

    private static GlAutoJournalPending pending(long id, Long postingRequestId) {
        GlAutoJournalPending p = new GlAutoJournalPending();
        p.setId(id);
        p.setTenantId("default");
        p.setLegalEntityId(10L);
        p.setWorkMonth("2026-10");
        p.setSourceType("INVOICE");
        p.setSourceId(100L + id);
        p.setSourceEvent("INVOICE_SENT");
        p.setPostingRequestId(postingRequestId);
        p.setReasonCode("ACCOUNT_MISSING");
        p.setReasonMessage("科目が未設定です");
        p.setStatus("PENDING");
        p.setCreatedAt(LocalDateTime.of(2026, 10, 31, 12, 0));
        return p;
    }

    @Test
    void 止まった一覧は再試行可能な依頼IDを返し依頼無しはnullのまま返す() throws Exception {
        when(scopeService.requireTenantId()).thenReturn("default");
        when(scopeService.requireLegalEntityAccess(10L)).thenReturn(10L);
        when(scopeService.isAdmin()).thenReturn(false);
        when(pendingMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(pending(1L, 777L), pending(2L, null)));

        List<PendingItemView> views = service.listPendingItems(10L, "2026-10");

        assertThat(views).hasSize(2);
        assertThat(views.get(0).getPostingRequestId()).isEqualTo(777L);
        assertThat(views.get(0).getLegalEntityId()).isEqualTo(10L);
        assertThat(views.get(0).getSourceId()).isEqualTo(101L);
        assertThat(views.get(1).getPostingRequestId()).isNull();

        // 画面が参照するJSONキー名で出ること（DTO項目名の変更で再びボタンが消えないこと）
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        assertThat(mapper.writeValueAsString(views.get(0))).contains("\"postingRequestId\":777");
        assertThat(mapper.writeValueAsString(views.get(1))).contains("\"postingRequestId\":null");

        verify(scopeService).requireTenantId();
        verify(scopeService).requireLegalEntityAccess(10L);
    }

    @Test
    void 無視した項目の応答でも依頼IDが欠けない() {
        when(scopeService.requireTenantId()).thenReturn("default");
        when(pendingMapper.selectByIdForUpdate(1L, "default")).thenReturn(pending(1L, 777L));
        when(scopeService.currentUserId()).thenReturn(9000L);

        PendingItemView view = service.ignorePendingItem(1L, "当月は計上不要");

        assertThat(view.getPostingRequestId()).isEqualTo(777L);
        assertThat(view.getStatus()).isEqualTo("IGNORED");
        verify(scopeService).assertEntityAccess("default", 10L);
    }

    @Test
    void 画面の再試行ボタン条件とDTO項目が一致する() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/gl-entries.js"));
        assertThat(js).contains("p.status === 'PENDING' && p.postingRequestId");
        assertThat(js).contains("btn-retry-pending");
        assertThat(PendingItemView.class.getDeclaredField("postingRequestId").getType())
                .isEqualTo(Long.class);
    }
}
