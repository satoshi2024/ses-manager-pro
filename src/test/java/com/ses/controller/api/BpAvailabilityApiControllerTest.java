package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.bpcompany.BpCompanyDto;
import com.ses.service.BpAvailabilityService;
import com.ses.service.BpCompanyService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 所属BP候補APIがtenant条件をSQL側（検索引数）で適用し、他tenantの会社名を返さないこと。 */
class BpAvailabilityApiControllerTest {

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void bpCompanyOptions_他tenantの会社は候補に出ない() {
        BpCompanyService bpCompanyService = mock(BpCompanyService.class);
        // tenant条件は検索（SQL）側で適用されるため、返るのは自tenant分だけ。
        // 取得後filterだと500件上限で自tenant分が打ち切られる回帰を防ぐ。
        Page<BpCompanyDto> page = new Page<>(1, 500, 1);
        page.setRecords(List.of(
                BpCompanyDto.builder().id(9L).tenantId(1L).legalName("自tenantの会社").build()));
        when(bpCompanyService.searchBpCompanies(null, null, "ACTIVE", 1, 500, 1L)).thenReturn(page);
        AccountingTenantContextHolder.setTenantId("default");

        BpAvailabilityApiController controller = new BpAvailabilityApiController(
                mock(BpAvailabilityService.class), bpCompanyService);

        var options = controller.bpCompanyOptions().getData();
        assertEquals(1, options.size());
        assertEquals(9L, options.get(0).getId());
        assertEquals("自tenantの会社", options.get(0).getName());
        org.mockito.Mockito.verify(bpCompanyService)
                .searchBpCompanies(null, null, "ACTIVE", 1, 500, 1L);
    }
}
