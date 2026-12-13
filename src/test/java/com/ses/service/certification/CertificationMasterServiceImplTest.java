package com.ses.service.certification;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Certification;
import com.ses.mapper.CertificationMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CertificationMasterServiceImplTest {

    @Mock private CertificationMapper mapper;
    private CertificationMasterService service;

    @BeforeEach
    void setUp() {
        service = new CertificationMasterServiceImpl(mapper, new CertificationIdentityNormalizer());
        AccountingTenantContextHolder.setTenantId("default");
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void masterを登録し一覧更新無効化できる() {
        Certification input = new Certification();
        input.setDisplayName("基本情報技術者");
        input.setIssuerDisplay("IPA");
        input.setExternalCode("FE");
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.selectOne(any())).thenReturn(master(10L, "旧資格", 1));
        when(mapper.update(org.mockito.ArgumentMatchers.<Certification>isNull(), any())).thenReturn(1);

        Certification created = service.createMaster(input, 7L);
        Certification updated = new Certification();
        updated.setDisplayName("新資格");
        updated.setIssuerDisplay("IPA");
        updated.setExternalCode("FE2");
        updated = service.updateMaster(10L, updated, 7L, 0);
        Certification deactivated = service.deactivateMaster(10L, 7L, 1);

        assertEquals("基本情報技術者", created.getDisplayName());
        assertEquals("新資格", updated.getDisplayName());
        assertEquals(0, deactivated.getActiveFlag());
        verify(mapper).insert(any(Certification.class));
        verify(mapper, org.mockito.Mockito.times(2)).update(org.mockito.ArgumentMatchers.<Certification>isNull(), any());
    }

    @Test
    void duplicateidentityは更新を拒否する() {
        Certification input = new Certification();
        input.setDisplayName("同一資格");
        input.setIssuerDisplay("issuer");
        input.setExternalCode("CODE");
        when(mapper.selectOne(any())).thenReturn(master(10L, "旧", 1));
        when(mapper.selectCount(any())).thenReturn(1L);

        assertThrows(BusinessException.class, () -> service.updateMaster(10L, input, 7L, 0));
    }

    @Test
    void active指定なし一覧は有効masterだけを読む() {
        when(mapper.selectList(any())).thenReturn(List.of(master(1L, "A", 1)));
        assertEquals(1, service.listMasters(false).size());
    }

    @Test
    void expectedVersionがない更新とtenant偽装は拒否する() {
        Certification input = new Certification();
        input.setTenantId("other-tenant");
        input.setDisplayName("資格");
        assertThrows(BusinessException.class, () -> service.updateMaster(10L, input, 7L, null));
        assertThrows(BusinessException.class, () -> service.createMaster(input, 7L));
    }

    @Test
    void 列長を超える資格名発行元外部コードは400で拒否する() {
        Certification longName = new Certification();
        longName.setDisplayName("あ".repeat(201));
        BusinessException e1 = assertThrows(BusinessException.class, () -> service.createMaster(longName, 7L));
        assertEquals(400, e1.getCode());
        assertEquals("certification.master.nameTooLong", e1.getMessageKey());

        Certification longIssuer = new Certification();
        longIssuer.setDisplayName("資格");
        longIssuer.setIssuerDisplay("あ".repeat(201));
        assertEquals("certification.master.issuerTooLong",
                assertThrows(BusinessException.class, () -> service.createMaster(longIssuer, 7L)).getMessageKey());

        Certification longCode = new Certification();
        longCode.setDisplayName("資格");
        longCode.setExternalCode("A".repeat(101));
        assertEquals("certification.master.externalCodeTooLong",
                assertThrows(BusinessException.class, () -> service.createMaster(longCode, 7L)).getMessageKey());
    }

    @Test
    void 資格名未入力と期限月数不正は項目別に拒否する() {
        assertEquals("certification.master.nameRequired",
                assertThrows(BusinessException.class, () -> service.createMaster(new Certification(), 7L)).getMessageKey());
        Certification noMonths = new Certification();
        noMonths.setDisplayName("資格");
        noMonths.setExpiryType("FIXED_MONTHS");
        assertEquals("certification.master.expiryMonthsInvalid",
                assertThrows(BusinessException.class, () -> service.createMaster(noMonths, 7L)).getMessageKey());
        Certification negative = new Certification();
        negative.setDisplayName("資格");
        negative.setExpiryType("FIXED_MONTHS");
        negative.setExpiryMonths(-5);
        assertEquals("certification.master.expiryMonthsInvalid",
                assertThrows(BusinessException.class, () -> service.createMaster(negative, 7L)).getMessageKey());
    }

    private Certification master(Long id, String name, int active) {
        Certification certification = new Certification();
        certification.setId(id);
        certification.setTenantId("default");
        certification.setDisplayName(name);
        certification.setIssuerDisplay("IPA");
        certification.setExternalCode("CODE-" + id);
        certification.setIdentityKey("key-" + id);
        certification.setActiveFlag(active);
        certification.setVersion(0);
        certification.setRuleVersion(1);
        return certification;
    }
}
