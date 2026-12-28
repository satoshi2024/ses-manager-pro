package com.ses.service.search.provider;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.BpCompany;
import com.ses.mapper.BpCompanyMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1562: BP会社マスタが横断検索に出て、tenant・営業scope・認可で漏れない。 */
@ExtendWith(MockitoExtension.class)
class BpCompanySearchProviderTest {

    @Mock private BpCompanyMapper bpCompanyMapper;
    @Mock private DataScopeService dataScopeService;
    @InjectMocks private BpCompanySearchProvider provider;

    @BeforeAll
    static void initializeTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), BpCompany.class);
    }

    @AfterEach
    void clear() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    private BpCompany company(Long id) {
        BpCompany c = BpCompany.builder()
                .tenantId(1L).legalName("架空緑丘テック株式会社").nameKana("カクウミドリオカテック")
                .status("ACTIVE").build();
        c.setId(id);
        return c;
    }

    @Test
    void マスタ会社が詳細リンク付きで出てtenantで絞る() {
        AccountingTenantContextHolder.setTenantId("default");
        Page<BpCompany> page = new Page<>(1, 10);
        page.setRecords(List.of(company(7L)));
        when(bpCompanyMapper.selectPage(any(Page.class), any())).thenReturn(page);

        List<GlobalSearchResultDTO> results = provider.search("緑丘", 10);

        assertThat(provider.getType()).isEqualTo("BP_COMPANY_MASTER");
        assertThat(provider.getRequiredActionKey()).isEqualTo("bp-company.view");
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getTitle()).isEqualTo("架空緑丘テック株式会社");
        assertThat(results.get(0).getUrl()).isEqualTo("/bp-company/7");
        assertThat(results.get(0).getStatus()).isEqualTo("ACTIVE");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<BpCompany>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(bpCompanyMapper).selectPage(any(Page.class), captor.capture());
        captor.getValue().getSqlSegment();
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(1L, "%緑丘%");
    }

    @Test
    void 営業scopeでは担当営業が自分だけに絞り利用者不明なら0件() {
        AccountingTenantContextHolder.setTenantId("default");
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("42", null, List.of()));
        Page<BpCompany> page = new Page<>(1, 10);
        page.setRecords(List.of());
        when(bpCompanyMapper.selectPage(any(Page.class), any())).thenReturn(page);

        provider.search("緑丘", 10);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<BpCompany>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(bpCompanyMapper).selectPage(any(Page.class), captor.capture());
        captor.getValue().getSqlSegment();
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(42L);

        SecurityContextHolder.clearContext();
        assertThat(provider.search("緑丘", 10)).isEmpty();
    }

    @Test
    void 対応付けできないtenantでは検索せず0件() {
        AccountingTenantContextHolder.setTenantId("tenant-abc");
        assertThat(provider.search("緑丘", 10)).isEmpty();
        verify(bpCompanyMapper, never()).selectPage(any(Page.class), any());
        assertThat(BpCompanySearchProvider.legacyBpTenantId("3")).isEqualTo(3L);
        assertThat(BpCompanySearchProvider.legacyBpTenantId(null)).isNull();
    }

    @Test
    void 表示側はマスタと外部要員を分けて出す() throws Exception {
        String common = Files.readString(Path.of("src/main/resources/static/js/common.js"));
        assertThat(common).contains("'BP_COMPANY_MASTER'", "search.type.bpAvailability",
                "bpCompany.status.' + status");
    }
}
