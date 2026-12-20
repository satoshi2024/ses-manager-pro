package com.ses.controller.api;

import com.ses.dto.form.IssuerProfileDto;
import com.ses.entity.IssuerProfile;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.LegalEntityUsageMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.service.IssuerProfileService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 発行法人プロフィールAPI（#823）の一覧（未登録法人の雛形を含む）と保存の変換。
 */
class IssuerProfileApiControllerTest {

    @Test
    void 一覧は未登録法人を雛形で含む() {
        IssuerProfileService service = mock(IssuerProfileService.class);
        LegalEntityUsageMapper usageMapper = mock(LegalEntityUsageMapper.class);
        OrganizationUnitMapper organizationMapper = mock(OrganizationUnitMapper.class);

        IssuerProfile registered = new IssuerProfile();
        registered.setId(10L);
        registered.setLegalEntityId(1L);
        registered.setLegalName("株式会社登録済");
        when(service.list()).thenReturn(List.of(registered));
        when(service.listBankAccounts(1L)).thenReturn(List.of());
        when(usageMapper.selectOrganizationLegalEntityIds()).thenReturn(List.of(1L, 2L));
        OrganizationUnit root = new OrganizationUnit();
        root.setId(5L);
        root.setName("株式会社未登録");
        when(organizationMapper.selectList(any())).thenReturn(List.of(root));

        IssuerProfileApiController controller =
                new IssuerProfileApiController(service, usageMapper, organizationMapper);
        List<IssuerProfileDto> result = controller.list().getData();

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getId()).isEqualTo(10L);
        assertThat(result.get(1).getId()).isNull();
        assertThat(result.get(1).getLegalEntityId()).isEqualTo(2L);
        assertThat(result.get(1).getLegalName()).isEqualTo("株式会社未登録");
    }

    @Test
    void 保存は既定備考と口座を変換して返す() {
        IssuerProfileService service = mock(IssuerProfileService.class);
        LegalEntityUsageMapper usageMapper = mock(LegalEntityUsageMapper.class);
        OrganizationUnitMapper organizationMapper = mock(OrganizationUnitMapper.class);

        IssuerProfile saved = new IssuerProfile();
        saved.setId(10L);
        saved.setLegalEntityId(1L);
        saved.setLegalName("株式会社登録済");
        saved.setDefaultRemarksJson("{\"INVOICE\":\"備考\"}");
        when(service.save(any(), any())).thenAnswer(invocation -> {
            IssuerProfile profile = invocation.getArgument(0);
            assertThat(profile.getDefaultRemarksJson()).contains("\"INVOICE\":\"備考\"");
            assertThat(invocation.getArgument(1, List.class)).hasSize(1);
            return saved;
        });
        when(service.listBankAccounts(1L)).thenReturn(List.of());

        IssuerProfileDto dto = new IssuerProfileDto();
        dto.setLegalEntityId(1L);
        dto.setLegalName("株式会社登録済");
        dto.getDefaultRemarks().put("INVOICE", "備考");
        dto.getDefaultRemarks().put("QUOTATION", "  ");
        IssuerProfileDto.BankAccountDto bank = new IssuerProfileDto.BankAccountDto();
        bank.setBankName("銀行");
        bank.setDefaultFlag(1);
        dto.getBankAccounts().add(bank);
        dto.getBankAccounts().add(new IssuerProfileDto.BankAccountDto());

        IssuerProfileApiController controller =
                new IssuerProfileApiController(service, usageMapper, organizationMapper);
        IssuerProfileDto result = controller.save(dto).getData();

        assertThat(result.getId()).isEqualTo(10L);
        assertThat(result.getDefaultRemarks()).containsEntry("INVOICE", "備考");
    }
}
