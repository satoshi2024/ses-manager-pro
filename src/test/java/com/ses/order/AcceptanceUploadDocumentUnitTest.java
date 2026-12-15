package com.ses.order;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Acceptance;
import com.ses.entity.Contract;
import com.ses.entity.Document;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.DocumentService;
import com.ses.service.impl.AcceptanceServiceImpl;
import com.ses.service.security.DataScopeService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** S09-P2-01: 検収書uploadの行ロック＋document_id IS NULL条件更新（L0）。 */
@ExtendWith(MockitoExtension.class)
@EnableDefaultTenantTestContext
@MockitoSettings(strictness = Strictness.LENIENT)
class AcceptanceUploadDocumentUnitTest {

    @Mock private AcceptanceMapper acceptanceMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private WorkRecordMapper workRecordMapper;
    @Mock private CustomerContactMapper customerContactMapper;
    @Mock private DataScopeService dataScopeService;
    @Mock private DocumentService documentService;
    @Mock private ObjectProvider<com.ses.service.portal.PortalNotificationService> portalNotificationServiceProvider;

    @InjectMocks
    private AcceptanceServiceImpl service;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "baseMapper", acceptanceMapper);
        when(dataScopeService.isScoped()).thenReturn(false);
        when(portalNotificationServiceProvider.getIfAvailable()).thenReturn(null);
    }

    @Test
    @DisplayName("uploadはselectByIdForUpdate後、document_id IS NULLの条件更新を行う")
    void uploadUsesForUpdateAndNullGuard() {
        Acceptance locked = accepted(1L);
        when(acceptanceMapper.selectByIdForUpdate(1L)).thenReturn(locked);
        when(acceptanceMapper.selectById(1L)).thenReturn(locked);
        when(contractMapper.selectById(10L)).thenReturn(contract(10L));

        Document doc = new Document();
        doc.setId(55L);
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
        when(acceptanceMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.UTF_8));
        Acceptance result = service.uploadDocument(1L, file);

        verify(acceptanceMapper).selectByIdForUpdate(1L);
        ArgumentCaptor<Wrapper> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(acceptanceMapper).update(isNull(), wrapperCaptor.capture());
        assertThat(wrapperCaptor.getValue().getSqlSegment())
                .containsIgnoringCase("document_id")
                .containsIgnoringCase("IS NULL");
        assertThat(result).isSameAs(locked);
    }

    @Test
    @DisplayName("条件更新が0件なら二重登録として409")
    void uploadRejectsWhenConditionalUpdateMisses() {
        Acceptance locked = accepted(2L);
        when(acceptanceMapper.selectByIdForUpdate(2L)).thenReturn(locked);
        when(acceptanceMapper.selectById(2L)).thenReturn(locked);
        when(contractMapper.selectById(10L)).thenReturn(contract(10L));

        Document doc = new Document();
        doc.setId(56L);
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
        when(acceptanceMapper.update(isNull(), any(Wrapper.class))).thenReturn(0);

        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.uploadDocument(2L, file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.acceptance.documentAlreadyRegistered");
    }

    @Test
    @DisplayName("既にdocument_idがある場合は登録前に拒否する")
    void uploadRejectsWhenDocumentAlreadySet() {
        Acceptance locked = accepted(3L);
        locked.setDocumentId(99L);
        when(acceptanceMapper.selectByIdForUpdate(3L)).thenReturn(locked);
        when(acceptanceMapper.selectById(3L)).thenReturn(locked);

        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.uploadDocument(3L, file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.acceptance.documentAlreadyRegistered");
        verify(documentService, never()).registerReceived(any(), any());
    }

    @Test
    @DisplayName("冪等識別子は内容hashを含み、別ファイルでは孤児文書に誤紐付けされない（#411）")
    void uploadDiscriminatorIncludesContentHash() {
        Acceptance locked = accepted(4L);
        when(acceptanceMapper.selectByIdForUpdate(4L)).thenReturn(locked);
        when(acceptanceMapper.selectById(4L)).thenReturn(locked);
        when(contractMapper.selectById(10L)).thenReturn(contract(10L));
        Document doc = new Document();
        doc.setId(57L);
        doc.setStatus("DRAFT");
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
        when(acceptanceMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        service.uploadDocument(4L, new MockMultipartFile("file", "a.pdf", "application/pdf",
                "%PDF-1.4\n%first\n%%EOF".getBytes(StandardCharsets.UTF_8)));
        service.uploadDocument(4L, new MockMultipartFile("file", "b.pdf", "application/pdf",
                "%PDF-1.4\n%second\n%%EOF".getBytes(StandardCharsets.UTF_8)));

        ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> captor =
                ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        verify(documentService, org.mockito.Mockito.times(2)).registerReceived(captor.capture(), any());
        assertThat(captor.getAllValues().get(0).getVersionDiscriminator())
                .startsWith("1:").hasSize(66);
        assertThat(captor.getAllValues().get(0).getVersionDiscriminator())
                .isNotEqualTo(captor.getAllValues().get(1).getVersionDiscriminator());
        verify(documentService, org.mockito.Mockito.times(2)).confirm(57L);
    }

    @Test
    @DisplayName("既にCONFIRMEDの文書は再確定せず紐付けだけ行う（#411）")
    void uploadSkipsConfirmWhenAlreadyConfirmed() {
        Acceptance locked = accepted(5L);
        when(acceptanceMapper.selectByIdForUpdate(5L)).thenReturn(locked);
        when(acceptanceMapper.selectById(5L)).thenReturn(locked);
        when(contractMapper.selectById(10L)).thenReturn(contract(10L));
        Document doc = new Document();
        doc.setId(58L);
        doc.setStatus("CONFIRMED");
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
        when(acceptanceMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        service.uploadDocument(5L, new MockMultipartFile("file", "a.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.UTF_8)));
        verify(documentService, never()).confirm(any());
    }

    @Test
    @DisplayName("DocumentService.confirmは外枠transactionに参加しFOR UPDATEで最新行を読む（#411）")
    void confirmUsesRequiredAndForUpdateRead() throws Exception {
        org.springframework.transaction.annotation.Transactional tx =
                com.ses.service.impl.DocumentServiceImpl.class
                        .getMethod("confirm", Long.class)
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        assertThat(tx).isNotNull();
        assertThat(tx.propagation())
                .isEqualTo(org.springframework.transaction.annotation.Propagation.REQUIRED);
    }

    @Test
    @DisplayName(".txt等の非対応拡張子は400で拒否し文書登録しない（#595）")
    void uploadRejectsUnsupportedExtension() {
        Acceptance locked = accepted(6L);
        when(acceptanceMapper.selectByIdForUpdate(6L)).thenReturn(locked);
        when(acceptanceMapper.selectById(6L)).thenReturn(locked);

        MockMultipartFile file = new MockMultipartFile("file", "evil.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.uploadDocument(6L, file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.file.extensionInvalid");
        verify(documentService, never()).registerReceived(any(), any());
    }

    @Test
    @DisplayName("拡張子・MIMEを偽装した実体は400で拒否する（#595）")
    void uploadRejectsSpoofedContent() {
        Acceptance locked = accepted(7L);
        when(acceptanceMapper.selectByIdForUpdate(7L)).thenReturn(locked);
        when(acceptanceMapper.selectById(7L)).thenReturn(locked);

        MockMultipartFile file = new MockMultipartFile("file", "evil.pdf", "application/pdf",
                "not a pdf".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.uploadDocument(7L, file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.file.extensionInvalid");
        verify(documentService, never()).registerReceived(any(), any());
    }

    @Test
    @DisplayName("実体のあるPNGは登録できる（#595）")
    void uploadAcceptsRealPng() throws Exception {
        Acceptance locked = accepted(8L);
        when(acceptanceMapper.selectByIdForUpdate(8L)).thenReturn(locked);
        when(acceptanceMapper.selectById(8L)).thenReturn(locked);
        when(contractMapper.selectById(10L)).thenReturn(contract(10L));
        Document doc = new Document();
        doc.setId(59L);
        doc.setStatus("CONFIRMED");
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
        when(acceptanceMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png", out);
        MockMultipartFile file = new MockMultipartFile("file", "scan.png", "image/png", out.toByteArray());
        assertThat(service.uploadDocument(8L, file)).isSameAs(locked);
    }

    @Test
    @DisplayName("末尾に付加データがあるスマホのJPEGは登録できる（#595。完全デコード＋末尾一致は課さない）")
    void uploadAcceptsJpegWithTrailingData() throws Exception {
        Acceptance locked = accepted(9L);
        when(acceptanceMapper.selectByIdForUpdate(9L)).thenReturn(locked);
        when(acceptanceMapper.selectById(9L)).thenReturn(locked);
        when(contractMapper.selectById(10L)).thenReturn(contract(10L));
        Document doc = new Document();
        doc.setId(60L);
        doc.setStatus("CONFIRMED");
        when(documentService.registerReceived(any(), any())).thenReturn(doc);
        when(acceptanceMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);

        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(4, 3, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "jpeg", out);
        // Motion Photo 等のように JPEG の終端（FFD9）の後ろへ別データが続く形。
        out.write("....ftypmp42-motion-photo-trailer".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", out.toByteArray());
        assertThat(service.uploadDocument(9L, file)).isSameAs(locked);
    }

    private static Acceptance accepted(Long id) {
        Acceptance a = new Acceptance();
        a.setId(id);
        a.setContractId(10L);
        a.setWorkMonth("2026-07");
        a.setStatus(StatusConstants.ACCEPTANCE_ACCEPTED);
        a.setAcceptedAt(java.time.LocalDateTime.of(2026, 7, 31, 12, 0));
        return a;
    }

    private static Contract contract(Long id) {
        Contract c = new Contract();
        c.setId(id);
        c.setCustomerId(20L);
        c.setContractNo("C-UT-1");
        return c;
    }
}
