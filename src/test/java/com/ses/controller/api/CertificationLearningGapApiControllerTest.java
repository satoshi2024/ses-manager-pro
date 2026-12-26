package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.dto.certificationlearninggap.CertificationLearningGapFilter;
import com.ses.dto.certificationlearninggap.CertificationLearningGapRow;
import com.ses.service.certificationlearninggap.CertificationLearningGapQueryService;
import com.ses.service.certificationlearninggap.CertificationLearningGapTrainingApprovalService;
import com.ses.service.certificationlearninggap.CertificationEvidenceAccessService;
import com.ses.service.certificationlearninggap.CertificationLearningGapAiService;
import com.ses.service.certification.CertificationMasterService;
import com.ses.service.certification.EngineerCertificationService;
import com.ses.service.training.TrainingCourseMasterService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A1のlist/detail/count/exportが同一query serviceへ委譲されることを固定する。 */
class CertificationLearningGapApiControllerTest {

    private final CertificationLearningGapQueryService queryService = mock(CertificationLearningGapQueryService.class);
    private final CertificationLearningGapApiController controller = new CertificationLearningGapApiController(
            queryService, mock(CertificationLearningGapTrainingApprovalService.class),
            mock(CertificationEvidenceAccessService.class), mock(CertificationLearningGapAiService.class),
            mock(CertificationMasterService.class), mock(EngineerCertificationService.class),
            mock(TrainingCourseMasterService.class), messageSource());

    private static org.springframework.context.MessageSource messageSource() {
        org.springframework.context.support.ResourceBundleMessageSource source =
                new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setDefaultLocale(java.util.Locale.JAPANESE);
        return source;
    }
    private final Authentication authentication = new TestingAuthenticationToken("100", "n", "ROLE_HR");

    @Test
    void listDetailCountExportは同じservice境界を使いexportに番号を含めない() {
        CertificationLearningGapRow row = new CertificationLearningGapRow(1L, "対象 一郎", "Bench", "RESIGNED",
                List.of(), List.of(), "historical_data_unavailable", "supply_history_unavailable", null, List.of());
        Page<CertificationLearningGapRow> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(row));
        when(queryService.page(any(CertificationLearningGapFilter.class), eq(1L), eq(10L), eq(authentication)))
                .thenReturn(page);
        when(queryService.count(any(CertificationLearningGapFilter.class), eq(authentication))).thenReturn(1L);
        when(queryService.detail(eq(1L), any(CertificationLearningGapFilter.class), eq(authentication))).thenReturn(row);
        when(queryService.export(any(CertificationLearningGapFilter.class), eq(authentication))).thenReturn(List.of(row));

        ApiResult<Page<CertificationLearningGapRow>> list = controller.page(1, 10, null, null, null, null,
                null, null, null, null, authentication);
        ApiResult<Long> count = controller.count(null, null, null, null, null, null, null, null, authentication);
        ApiResult<CertificationLearningGapRow> detail = controller.detail(1L, null, null, null, null, null,
                null, null, authentication);
        ResponseEntity<byte[]> exported = controller.export(null, null, null, null, null, null, null, null,
                authentication);

        assertEquals(200, list.getCode());
        assertEquals(List.of(1L), list.getData().getRecords().stream().map(CertificationLearningGapRow::engineerId).toList());
        assertEquals(1L, count.getData());
        assertEquals(1L, detail.getData().engineerId());
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);
        assertTrue(csv.contains("\"要員ID\",\"要員名\",\"要員状態\",\"ライフサイクル\",\"資格数\",\"学習計画数\",\"ギャップ\",\"不足数\""));
        assertTrue(csv.contains("\"待機\"") && csv.contains("\"退職\""));
        assertTrue(csv.contains("履歴が不足しているため算出できません（要員のスキル履歴がありません）"));
        assertFalse(csv.contains("engineerId") || csv.contains("Bench") || csv.contains("RESIGNED")
                || csv.contains("historical_data_unavailable"));
        assertFalse(csv.contains("certificateNumber"));
        verify(queryService).page(any(CertificationLearningGapFilter.class), eq(1L), eq(10L), eq(authentication));
        verify(queryService).count(any(CertificationLearningGapFilter.class), eq(authentication));
        verify(queryService).detail(eq(1L), any(CertificationLearningGapFilter.class), eq(authentication));
        verify(queryService).export(any(CertificationLearningGapFilter.class), eq(authentication));
    }

    /** #1440: = + - @ で始まる要員名がCSVで数式として実行されないよう ' を前置する。 */
    @Test
    void exportは数式に見える要員名を無害化する() {
        List<CertificationLearningGapRow> rows = List.of(
                new CertificationLearningGapRow(74L, "=1+1", "Bench", "ACTIVE",
                        List.of(), List.of(), "OK", null, null, List.of()),
                new CertificationLearningGapRow(75L, "+SUM(A1:A2)", "Bench", "ACTIVE",
                        List.of(), List.of(), "OK", null, null, List.of()),
                new CertificationLearningGapRow(76L, " @cmd", "Bench", "ACTIVE",
                        List.of(), List.of(), "OK", null, null, List.of()),
                new CertificationLearningGapRow(77L, "通常 太郎", "Bench", "ACTIVE",
                        List.of(), List.of(), "OK", null, null, List.of()));
        when(queryService.export(any(CertificationLearningGapFilter.class), eq(authentication)))
                .thenReturn(rows);

        ResponseEntity<byte[]> exported = controller.export(null, null, null, null, null, null, null, null,
                authentication);
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);

        assertTrue(csv.contains("\"'=1+1\""), csv);
        assertTrue(csv.contains("\"'+SUM(A1:A2)\""), csv);
        assertTrue(csv.contains("\"' @cmd\""), csv);
        assertFalse(csv.contains("\"=1+1\""), csv);
        assertTrue(csv.contains("\"通常 太郎\""), csv);
    }
}
