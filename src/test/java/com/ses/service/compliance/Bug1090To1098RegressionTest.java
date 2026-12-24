package com.ses.service.compliance;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.entity.LaborAgreement;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 結合テストR5 #1094・#1095・#1098 の回帰テスト（単体で確かめられる範囲）。
 */
class Bug1090To1098RegressionTest {

    /** #1094: 外枠transactionのsnapshotで見えない版を current read で読み、保存名を返す。 */
    @Test
    void 協定書登録はcurrentReadで版を読み保存名を返す() {
        DocumentService documentService = mock(DocumentService.class);
        DocumentVersionMapper versionMapper = mock(DocumentVersionMapper.class);
        Document document = new Document();
        document.setId(10L);
        document.setTenantId("default");
        when(documentService.registerReceived(any(), any())).thenReturn(document);
        DocumentVersion version = new DocumentVersion();
        version.setStorageKey("stored/agreement.pdf");
        when(versionMapper.findLatestByTenantAndDocumentIdForUpdate("default", 10L))
                .thenReturn(version);

        TreatmentDocumentRegistrar registrar =
                new TreatmentDocumentRegistrar(documentService, versionMapper);
        MockMultipartFile file = new MockMultipartFile(
                "file", "agreement.pdf", "application/pdf", new byte[]{1, 2, 3});
        TreatmentDocumentRegistrar.Registered registered = registrar.register(
                "LABOR_AGREEMENT", "INTERNAL", "労使協定書",
                LocalDate.now().plusYears(1), null, null, file);

        assertThat(registered.documentId()).isEqualTo(10L);
        assertThat(registered.fileName()).isEqualTo("stored/agreement.pdf");
    }

    /** #1094: 保存名が取れないときは成功扱いにせず止める。 */
    @Test
    void 協定書登録で版が読めなければ失敗にする() {
        DocumentService documentService = mock(DocumentService.class);
        DocumentVersionMapper versionMapper = mock(DocumentVersionMapper.class);
        Document document = new Document();
        document.setId(11L);
        document.setTenantId("default");
        when(documentService.registerReceived(any(), any())).thenReturn(document);
        when(versionMapper.findLatestByTenantAndDocumentIdForUpdate("default", 11L))
                .thenReturn(null);

        TreatmentDocumentRegistrar registrar =
                new TreatmentDocumentRegistrar(documentService, versionMapper);
        MockMultipartFile file = new MockMultipartFile(
                "file", "agreement.pdf", "application/pdf", new byte[]{1});
        assertThatThrownBy(() -> registrar.register(
                "LABOR_AGREEMENT", "INTERNAL", "労使協定書",
                LocalDate.now().plusYears(1), null, null, file))
                .isInstanceOf(BusinessException.class);
    }

    /** #1095: 必須項目が欠ける協定は未完成と判定する。 */
    @Test
    void 必須項目が欠ける労使協定は未完成() {
        LaborAgreement agreement = new LaborAgreement();
        agreement.setValidFrom(LocalDate.now());
        agreement.setValidTo(LocalDate.now().plusYears(2));
        agreement.setCounterpartyType(LaborAgreement.COUNTERPARTY_MAJORITY_REPRESENTATIVE);
        assertThat(agreement.isComplete()).isFalse();

        agreement.setTargetScope("派遣労働者全員");
        agreement.setCounterpartyName("代表者 山田");
        agreement.setConcludedDate(LocalDate.now());
        agreement.setNotifiedDate(LocalDate.now());
        agreement.setNotificationMethod("社内掲示");
        assertThat(agreement.isComplete()).isTrue();
    }

    /** #1098: 節の見出しだけがページ末尾に残らない（見出しは表と同じページ）。 */
    @Test
    void 節の見出しだけがページ末尾に残らない() throws Exception {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(
                new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));
        // 1ページ目をほぼ埋める行数にして、2つ目の節の見出しが末尾に来る形を作る。
        List<ComplianceDocumentGenerator.Row> filler = new ArrayList<>();
        for (int i = 0; i < 34; i++) {
            filler.add(new ComplianceDocumentGenerator.Row(
                    "項目" + i, "値".repeat(30), false));
        }
        ComplianceDocumentGenerator.Content content =
                new ComplianceDocumentGenerator.Content("就業条件明示書", List.of(
                        new ComplianceDocumentGenerator.Section("就業先", filler),
                        new ComplianceDocumentGenerator.Section("就業時間・休憩・時間外", List.of(
                                new ComplianceDocumentGenerator.Row("始業・終業", "9:00-18:00", false),
                                new ComplianceDocumentGenerator.Row("休憩", "60分", false)))));
        byte[] pdf = generator.toPdf(content, null);
        try (PdfReader reader = new PdfReader(new ByteArrayInputStream(pdf))) {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            boolean headingWithTable = false;
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                String text = extractor.getTextFromPage(page);
                if (text.contains("就業時間・休憩・時間外")) {
                    headingWithTable = text.contains("始業・終業");
                }
            }
            assertThat(headingWithTable).isTrue();
        }
    }
}
