package com.ses.service.integration;

import com.ses.entity.ExternalMapping;
import com.ses.mapper.ExternalMappingMapper;
import com.ses.service.integration.impl.ExternalMappingServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1177 使わなくなったマッピングを削除できる（他tenantは存在しない扱い）。 */
class ExternalMappingDeleteScopedTest {

    @Test
    void 自tenantのマッピングだけ削除できる() {
        ExternalMappingMapper mapper = mock(ExternalMappingMapper.class);
        ExternalMapping mapping = new ExternalMapping();
        mapping.setId(11L);
        when(mapper.selectByIdScopedToTenant(11L, "default")).thenReturn(mapping);
        when(mapper.deleteById(11L)).thenReturn(1);
        ExternalMappingServiceImpl service = new ExternalMappingServiceImpl(
                mock(IntegrationConnectionService.class), mock(ApplicationContext.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);

        mapping.setConnectionId(5L);
        mapping.setObjectType("ACCOUNT_ITEM");
        mapping.setInternalCode("SALES");

        assertThat(service.deleteMappingScoped(11L, "default")).isTrue();
        verify(mapper).purgeDeletedTwins(5L, "ACCOUNT_ITEM", "SALES");
        verify(mapper).deleteById(11L);

        // 他tenant・不存在は削除せず false
        when(mapper.selectByIdScopedToTenant(12L, "default")).thenReturn(null);
        assertThat(service.deleteMappingScoped(12L, "default")).isFalse();
        verify(mapper, never()).deleteById(12L);
    }
}
