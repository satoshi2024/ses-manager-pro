package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.compliance.ComplianceApprovalEventOptionDto;
import com.ses.entity.ComplianceMappingApprovalEvent;
import com.ses.mapper.ComplianceMappingApprovalEventMapper;
import com.ses.mapper.ComplianceMappingVersionMapper;
import com.ses.service.compliance.ComplianceTenantResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #517: 有効化で選ぶ承認イベント一覧（allow-list・tenant境界）のテスト。 */
class ComplianceApprovalEventsOptionTest {

    private final ComplianceMappingVersionMapper versionMapper = mock(ComplianceMappingVersionMapper.class);
    private final ComplianceMappingApprovalEventMapper approvalEventMapper =
            mock(ComplianceMappingApprovalEventMapper.class);
    private final ComplianceTenantResolver tenantResolver = mock(ComplianceTenantResolver.class);
    private ComplianceGateAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        when(tenantResolver.currentTenantId()).thenReturn("default");
        service = new ComplianceGateAdminServiceImpl(
                null, null, null, null, versionMapper, null, null, null, null, null, null, null,
                null, null, null, null, null, null, approvalEventMapper, null, null, null, null, null,
                tenantResolver);
    }

    @Test
    void 自tenantのmappingの承認イベントだけをallowlistで返す() throws Exception {
        when(versionMapper.selectCount(any())).thenReturn(1L);
        ComplianceMappingApprovalEvent event = new ComplianceMappingApprovalEvent();
        event.setId(77L);
        event.setOccurredAt(LocalDateTime.of(2026, 12, 14, 10, 30));
        event.setActorDisplayNameSnapshot("承認 太郎");
        event.setReason("出してはいけない理由");
        event.setMappingHash("secret-hash");
        when(approvalEventMapper.selectByMapping("default", 9L, "APPROVE")).thenReturn(List.of(event));

        List<ComplianceApprovalEventOptionDto> result = service.listApprovalEvents(9L);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).id()).isEqualTo(77L);
        assertThat(result.get(0).actorDisplayName()).isEqualTo("承認 太郎");
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(result);
        assertThat(json).contains("\"id\":77", "承認 太郎")
                .doesNotContain("reason", "mappingHash", "secret-hash", "出してはいけない理由");
    }

    @Test
    void 他tenantまたは存在しないmappingは404でイベントを引かない() {
        when(versionMapper.selectCount(any())).thenReturn(0L);

        assertThatThrownBy(() -> service.listApprovalEvents(404L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(404);
        verify(approvalEventMapper, never()).selectByMapping(any(), any(), any());
    }
}
