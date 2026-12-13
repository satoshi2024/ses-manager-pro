package com.ses.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.report.ReportTemplateVersionCreateRequest;
import com.ses.entity.ReportTemplate;
import com.ses.entity.ReportTemplateVersion;
import com.ses.mapper.ReportTemplateMapper;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.report.impl.ReportTemplateServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class ReportTemplateServiceImplTest {

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void draftVersionは画面からsectionとrecipientを編集できる() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        ReportTemplateVersion version = draftVersion();
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(versionMapper.update(any(ReportTemplateVersion.class), any())).thenReturn(1);
        ReportTemplateVersionCreateRequest request = new ReportTemplateVersionCreateRequest();
        request.setSectionConfigJson("{\"sections\":[\"sales\"]}");
        request.setRecipientConfigJson("{\"roles\":[\"管理者\"]}");

        ReportTemplateVersion result = service.updateVersion(3L, request);

        assertThat(result.getSectionConfigJson()).contains("sales");
        assertThat(result.getRecipientConfigJson()).contains("管理者");
        verify(versionMapper).update(eq(version), any());
        verify(versionMapper).selectOne(any());
    }

    @Test
    void publishedVersionは編集できない() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        ReportTemplateVersion version = draftVersion();
        version.setStatus("PUBLISHED");
        when(versionMapper.selectOne(any())).thenReturn(version);

        assertThatThrownBy(() -> service.updateVersion(3L, new ReportTemplateVersionCreateRequest()))
                .hasMessageContaining("error.managementReport.publishedVersionImmutable");
    }

    @Test
    void section設定がJSONとして読めないversionは作成できない() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        when(templateMapper.selectOne(any())).thenReturn(new ReportTemplate());
        when(versionMapper.selectList(any())).thenReturn(java.util.List.of());
        ReportTemplateVersionCreateRequest request = new ReportTemplateVersionCreateRequest();
        request.setSectionConfigJson("{abc");
        request.setRecipientConfigJson("{\"userIds\":[2]}");

        assertThatThrownBy(() -> service.createVersion(1L, request))
                .hasMessageContaining("error.managementReport.sectionConfigInvalid");
        verify(versionMapper, never()).insert(any(ReportTemplateVersion.class));
    }

    @Test
    void 未知のsection名や不正な受信者設定は保存できない() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        when(versionMapper.selectOne(any())).thenReturn(draftVersion());

        ReportTemplateVersionCreateRequest unknownSection = new ReportTemplateVersionCreateRequest();
        unknownSection.setSectionConfigJson("{\"sections\":[\"unknown-section\"]}");
        assertThatThrownBy(() -> service.updateVersion(3L, unknownSection))
                .hasMessageContaining("error.managementReport.sectionConfigInvalid");

        when(versionMapper.selectOne(any())).thenReturn(draftVersion());
        ReportTemplateVersionCreateRequest badRecipient = new ReportTemplateVersionCreateRequest();
        badRecipient.setRecipientConfigJson("{\"roles\":[\"営業\"]}");
        assertThatThrownBy(() -> service.updateVersion(3L, badRecipient))
                .hasMessageContaining("error.managementReport.recipientConfigInvalid");
        verify(versionMapper, never()).update(any(ReportTemplateVersion.class), any());
    }

    @Test
    void 設定が誤ったversionは公開できず前版もARCHIVEDにしない() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        ReportTemplateVersion version = draftVersion();
        version.setSectionConfigJson("{abc");
        when(versionMapper.selectOne(any())).thenReturn(version);

        assertThatThrownBy(() -> service.publishVersion(3L))
                .hasMessageContaining("error.managementReport.sectionConfigInvalid");
        verify(versionMapper, never()).update(any(), any());
    }

    @Test
    void versionを公開するとテンプレートがACTIVEになる() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        ReportTemplateVersion version = draftVersion();
        version.setTemplateId(7L);
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(versionMapper.update(any(ReportTemplateVersion.class), any())).thenReturn(1);

        service.publishVersion(3L);

        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ReportTemplate>>
                captor = org.mockito.ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        verify(templateMapper).update(org.mockito.ArgumentMatchers.isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet()).contains("status");
    }

    @Test
    void 公開済みversionがあるテンプレートは一覧でACTIVEと表示される() {
        ReportTemplateMapper templateMapper = mock(ReportTemplateMapper.class);
        ReportTemplateVersionMapper versionMapper = mock(ReportTemplateVersionMapper.class);
        ReportTemplateServiceImpl service = new ReportTemplateServiceImpl(templateMapper, versionMapper,
                new ObjectMapper());
        ReportTemplate template = new ReportTemplate();
        template.setId(7L);
        template.setStatus("DRAFT");
        ReportTemplateVersion published = new ReportTemplateVersion();
        published.setTemplateId(7L);
        when(templateMapper.selectList(any())).thenReturn(java.util.List.of(template));
        when(versionMapper.selectList(any())).thenReturn(java.util.List.of(published));

        assertThat(service.listTemplates()).singleElement()
                .extracting(ReportTemplate::getStatus).isEqualTo("ACTIVE");
    }

    private ReportTemplateVersion draftVersion() {
        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setId(3L);
        version.setStatus("DRAFT");
        version.setSectionConfigJson("{\"sections\":[\"sales\"]}");
        version.setFormatConfigJson("{\"formats\":[\"PDF\",\"XLSX\",\"CSV\"]}");
        version.setRecipientConfigJson("{\"roles\":[\"管理者\",\"マネージャー\"]}");
        version.setScopeConfigJson("{\"ownerType\":\"CURRENT_USER_SCOPE\"}");
        version.setTimezoneId("Asia/Tokyo");
        version.setRetentionYears(7);
        return version;
    }
}
