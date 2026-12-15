package com.ses.service.portal;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.dto.portal.PortalBpAvailabilityDto;
import com.ses.dto.portal.PortalBpAvailabilityRequest;
import com.ses.entity.BpAvailability;
import com.ses.entity.BpCompany;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.portal.impl.PortalBpServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #589: 空き要員の任意項目を空にして保存したらnullでクリアされる。 */
@ExtendWith(MockitoExtension.class)
class Issue589PortalBpAvailabilityClearTest {

    @Mock private BpAvailabilityMapper availabilityMapper;
    @Mock private BpPaymentMapper paymentMapper;
    @Mock private BpCompanyMapper bpCompanyMapper;
    @Mock private DocumentLinkMapper documentLinkMapper;
    @Mock private DocumentVersionMapper documentVersionMapper;
    @Mock private DocumentMapper documentMapper;
    @Mock private BpCompanyService bpCompanyService;
    @Mock private BpTermsResolver bpTermsResolver;
    @Mock private DocumentService documentService;
    @Mock private ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    private PortalBpServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PortalBpServiceImpl(
                availabilityMapper, paymentMapper, bpCompanyMapper, documentLinkMapper,
                documentVersionMapper, documentMapper, bpCompanyService, bpTermsResolver,
                documentService, approvalTargetAdapterRegistry,
                Clock.fixed(Instant.parse("2026-09-11T00:00:00Z"), ZoneId.of("Asia/Tokyo")));
        AccountingTenantContextHolder.setTenantId("default");
        when(bpCompanyMapper.selectByIdForTenant(eq(10L), any())).thenReturn(
                BpCompany.builder().legalName("BP社").build());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void updateAvailability_任意項目の明示nullを全てクリアとして更新する() {
        BpAvailability existing = new BpAvailability();
        existing.setId(7L);
        existing.setBpCompanyId(10L);
        existing.setTenantId("default");
        existing.setInitialName("A.T");
        existing.setSkillsJson("[\"Java\"]");
        existing.setUnitPrice(700000L);
        existing.setAvailableFrom(LocalDate.of(2026, 10, 1));
        existing.setExperienceYears(5);
        existing.setRemarks("備考");
        existing.setStatus(PortalBpServiceImpl.AVAILABILITY_REJECTED);
        when(availabilityMapper.selectOne(any())).thenReturn(existing);
        when(availabilityMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        PortalBpAvailabilityRequest request = new PortalBpAvailabilityRequest();
        request.setInitialName("A.T");
        request.setSkillsJson(null);
        request.setUnitPrice(new BigDecimal("700000"));
        request.setAvailableFrom(null);
        request.setExperienceYears(null);
        request.setRemarks(null);

        PortalBpAvailabilityDto result = service.updateAvailability(7L, 10L, request);

        assertThat(result.getSkillsJson()).isNull();
        assertThat(result.getAvailableFrom()).isNull();
        assertThat(result.getExperienceYears()).isNull();
        assertThat(result.getRemarks()).isNull();
        assertThat(result.getStatus()).isEqualTo(PortalBpServiceImpl.AVAILABILITY_PENDING);

        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(availabilityMapper).update(isNull(), captor.capture());
        UpdateWrapper<?> wrapper = (UpdateWrapper<?>) captor.getValue();
        // not_null戦略に頼らず、クリア対象列がSET句に現れ、値がnullであること。
        assertThat(wrapper.getSqlSet()).contains("skills_json", "available_from",
                "experience_years", "remarks");
        assertThat(wrapper.getParamNameValuePairs().values().stream()
                .filter(java.util.Objects::isNull).count()).isGreaterThanOrEqualTo(4);
        assertThat(wrapper.getSqlSegment()).contains("bp_company_id", "tenant_id", "status");
    }
}
