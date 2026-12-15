package com.ses.service.portal;

import com.ses.common.exception.BusinessException;
import com.ses.dto.portal.PortalBpAvailabilityRequest;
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
import com.ses.service.impl.BpAvailabilityFieldRules;
import com.ses.service.portal.impl.PortalBpServiceImpl;
import jakarta.validation.Validation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #590: スキル/経歴の文字数上限と単価上限を400で拒否する。 */
@ExtendWith(MockitoExtension.class)
class Issue590PortalBpAvailabilityLimitsTest {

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
        org.mockito.Mockito.lenient().when(bpCompanyMapper.selectByIdForTenant(eq(10L), any())).thenReturn(
                BpCompany.builder().legalName("BP社").build());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private static PortalBpAvailabilityRequest request() {
        PortalBpAvailabilityRequest req = new PortalBpAvailabilityRequest();
        req.setInitialName("A.T");
        req.setUnitPrice(new BigDecimal("700000"));
        return req;
    }

    @Test
    void createAvailability_スキル2001文字は400で保存しない() {
        PortalBpAvailabilityRequest req = request();
        req.setSkillsJson("J".repeat(2001));
        assertThatThrownBy(() -> service.createAvailability(10L, req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.portal.bp.skillsTooLong");
        verify(availabilityMapper, never()).insert(any(com.ses.entity.BpAvailability.class));
    }

    @Test
    void createAvailability_単価15桁は400で保存しない() {
        PortalBpAvailabilityRequest req = request();
        req.setUnitPrice(new BigDecimal("999999999999999"));
        assertThatThrownBy(() -> service.createAvailability(10L, req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.portal.bp.unitPriceTooLarge");
        verify(availabilityMapper, never()).insert(any(com.ses.entity.BpAvailability.class));
    }

    @Test
    void beanValidationでも上限超過を検出する() {
        PortalBpAvailabilityRequest req = request();
        req.setSkillsJson("J".repeat(70000));
        req.setUnitPrice(new BigDecimal("999999999999999"));
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var violations = factory.getValidator().validate(req);
            assertThat(violations).extracting(v -> v.getMessage())
                    .contains("error.portal.bp.skillsTooLong", "error.portal.bp.unitPriceTooLarge");
        }
    }

    @Test
    void 内部編集入口の共通規則でも上限を拒否し境界値は通す() {
        BpAvailabilityFieldRules.assertSkills("J".repeat(2000));
        BpAvailabilityFieldRules.assertUnitPrice(9_999_999_999L);
        assertThatThrownBy(() -> BpAvailabilityFieldRules.assertSkills("J".repeat(2001)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.bpAvailability.validation.skillsTooLong");
        assertThatThrownBy(() -> BpAvailabilityFieldRules.assertUnitPrice(10_000_000_000L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.bpAvailability.validation.unitPriceTooLarge");
    }
}
