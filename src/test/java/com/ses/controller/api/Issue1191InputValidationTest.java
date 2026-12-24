package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.entity.BpAvailability;
import com.ses.entity.EngineerCareer;
import com.ses.entity.ExternalAccountSystem;
import com.ses.service.BpAvailabilityIngestionService;
import com.ses.service.BpAvailabilityService;
import com.ses.service.BpCompanyService;
import com.ses.service.EngineerCareerService;
import com.ses.service.EngineerService;
import com.ses.service.ProjectIngestionService;
import com.ses.service.report.ReportDocumentService;
import com.ses.service.report.ReportRecipientPreviewService;
import com.ses.service.report.ReportSnapshotService;
import com.ses.service.report.ReportTemplateService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1191: 入力不足・無いIDで500になっていたAPIの回帰テスト。
 * ファイル無し・header無しは GlobalExceptionHandlerTest 側で固定する。
 */
class Issue1191InputValidationTest {

    private static void assertCode(int expected, org.junit.jupiter.api.function.Executable executable) {
        BusinessException e = assertThrows(BusinessException.class, executable);
        assertEquals(expected, e.getCode());
    }

    @Test
    void 資産ステータス未指定は400() {
        AssetApiController controller = new AssetApiController(
                mock(com.ses.service.AssetService.class),
                mock(com.ses.service.AssetEventService.class),
                mock(com.ses.service.AssetAssignmentService.class),
                mock(com.ses.service.AssetLostIncidentService.class),
                mock(com.ses.service.AssetScopeService.class));
        assertCode(400, () -> controller.changeStatus(1L, new AssetApiController.StatusChangeRequest()));
    }

    @Test
    void 管理レポート受信者確認の対象月未指定は400() {
        ManagementReportApiController controller = new ManagementReportApiController(
                mock(ReportTemplateService.class), mock(ReportSnapshotService.class),
                mock(ReportRecipientPreviewService.class), mock(ReportDocumentService.class));
        assertCode(400, () -> controller.preview(1L, new ManagementReportApiController.ReportPreviewRequest(null)));
        assertCode(400, () -> controller.preview(1L, new ManagementReportApiController.ReportPreviewRequest("2026-13")));
    }

    @Test
    void 無い要員への経歴登録は404() {
        EngineerService engineerService = mock(EngineerService.class);
        when(engineerService.getById(999L)).thenReturn(null);
        EngineerCareerApiController controller = new EngineerCareerApiController(
                mock(EngineerCareerService.class), engineerService, mock(DataScopeService.class));
        assertCode(404, () -> controller.save(999L, new EngineerCareer()));
    }

    @Test
    void 外部システム種別未指定は400() {
        com.ses.service.impl.ExternalAccountServiceImpl service =
                new com.ses.service.impl.ExternalAccountServiceImpl(
                        mock(com.ses.mapper.ExternalAccountSystemMapper.class),
                        mock(com.ses.mapper.ExternalAccountReferenceMapper.class),
                        mock(com.ses.service.provider.ExternalAccountProviderClient.class),
                        mock(com.ses.service.ExternalAccountRevokeConfirmationService.class),
                        mock(com.ses.service.security.LegalEntityContextService.class),
                        mock(com.ses.mapper.EngineerMapper.class),
                        mock(com.ses.mapper.SysUserMapper.class),
                        mock(com.ses.mapper.AttendanceScopeMapper.class),
                        mock(com.ses.service.ExternalAccountRevocationOutbox.class),
                        mock(org.springframework.jdbc.core.JdbcTemplate.class));
        ExternalAccountSystem system = new ExternalAccountSystem();
        system.setSystemCode("EXAMPLE");
        system.setSystemName("Example");
        assertCode(400, () -> service.saveSystem(system));
    }

    @Test
    void 無い要員のスキルシートは404() {
        EngineerService engineerService = mock(EngineerService.class);
        when(engineerService.getById(999L)).thenReturn(null);
        com.ses.service.skillsheet.SkillSheetGenerator generator =
                new com.ses.service.skillsheet.SkillSheetGenerator(
                        engineerService,
                        mock(com.ses.service.EngineerSkillService.class),
                        mock(EngineerCareerService.class),
                        mock(com.ses.mapper.EngineerCertificationMapper.class),
                        mock(com.ses.common.util.PdfFontUtils.class),
                        mock(com.ses.service.SystemConfigService.class),
                        new com.fasterxml.jackson.databind.ObjectMapper());
        assertCode(404, () -> generator.generatePdf(999L));
        assertCode(404, () -> generator.generateExcel(999L));
    }

    @Test
    void 無い外部要員在庫の更新と削除は404() {
        BpAvailabilityService service = mock(BpAvailabilityService.class);
        when(service.updateForCurrentTenant(org.mockito.ArgumentMatchers.eq(999L),
                org.mockito.ArgumentMatchers.any())).thenReturn(false);
        when(service.removeForCurrentTenant(999L)).thenReturn(false);
        BpAvailabilityApiController controller = new BpAvailabilityApiController(
                service, mock(BpCompanyService.class));
        assertCode(404, () -> controller.update(999L, new BpAvailability()));
        assertCode(404, () -> controller.delete(999L));
    }

    @Test
    void 空本文の貼付取込は400で取込行を作らない() {
        ProjectIngestionApiController projectController = new ProjectIngestionApiController(
                mock(ProjectIngestionService.class),
                mock(org.springframework.context.MessageSource.class));
        assertCode(400, () -> projectController.paste(Map.of()));
        assertCode(400, () -> projectController.paste(Map.of("text", "  ")));

        BpAvailabilityIngestionApiController bpController = new BpAvailabilityIngestionApiController(
                mock(BpAvailabilityIngestionService.class),
                mock(org.springframework.context.MessageSource.class));
        assertCode(400, () -> bpController.paste(Map.of()));
        assertCode(400, () -> bpController.paste(Map.of("text", "")));
    }
}
