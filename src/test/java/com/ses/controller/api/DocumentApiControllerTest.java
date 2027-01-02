package com.ses.controller.api;

import com.ses.dto.document.DocumentDetailDTO;
import com.ses.dto.document.DocumentListDTO;
import com.ses.dto.document.DocumentVersionDTO;
import com.ses.service.DocumentService;
import com.ses.service.security.impl.FileScopeValidationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Task A1 DocumentApiController テスト。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class DocumentApiControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean DocumentService documentService;
    @MockitoBean FileScopeValidationService fileScopeValidationService;

    @BeforeEach
    void setUp() {
        var principal = User.withUsername("admin").password("").authorities("ROLE_管理者").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    /** #1820: 前後が逆の期間・金額は、0件ではなく理由を返す。 */
    @Test
    void list_reversedRange_returns400() throws Exception {
        mockMvc.perform(get("/api/documents").param("startDate", "2027-02-01").param("endDate", "2027-01-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("終了日は開始日以降を指定してください"));
        mockMvc.perform(get("/api/documents").param("minAmount", "1000").param("maxAmount", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("金額の上限は下限以上にしてください"));
        mockMvc.perform(get("/api/documents/export/zip").param("minAmount", "1000").param("maxAmount", "10"))
                .andExpect(status().isBadRequest());
        verify(documentService, org.mockito.Mockito.never()).searchDocuments(any());
    }

    @Test
    void list_returns200AndPageResult() throws Exception {
        DocumentListDTO dto = DocumentListDTO.builder()
                .id(1L)
                .title("テスト契約書")
                .documentType("CONTRACT")
                .status("CONFIRMED")
                .build();
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<DocumentListDTO> page =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20, 1);
        page.setRecords(List.of(dto));
        when(documentService.searchDocuments(any())).thenReturn(page);

        mockMvc.perform(get("/api/documents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].title").value("テスト契約書"));
    }

    @Test
    void detail_returns200AndDetailDTO() throws Exception {
        DocumentDetailDTO detail = DocumentDetailDTO.builder()
                .id(1L)
                .title("テスト請求書")
                .documentType("INVOICE_OUT")
                .status("DRAFT")
                .build();
        when(documentService.getDocumentDetail(eq(1L))).thenReturn(detail);

        mockMvc.perform(get("/api/documents/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.title").value("テスト請求書"));
    }

    @Test
    void disposalApprove_asNonAdmin_returns403() throws Exception {
        var principal = User.withUsername("salesUser").password("").authorities("ROLE_営業").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/documents/disposal/100/approve"))
                .andExpect(status().isForbidden());
    }

    @Test
    void disposalExecute_asNonAdmin_returns403() throws Exception {
        var principal = User.withUsername("salesUser").password("").authorities("ROLE_営業").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/documents/disposal/100/execute"))
                .andExpect(status().isForbidden());
    }

    @Test
    void download_usesDbStorageKeyForFileScope() throws Exception {
        DocumentDetailDTO detail = DocumentDetailDTO.builder()
                .id(1L)
                .title("領収書")
                .documentType("RECEIPT")
                .versions(List.of(DocumentVersionDTO.builder()
                        .versionNo(1)
                        .storageKey(null)
                        .originalName("receipt.pdf")
                        .build()))
                .build();
        when(documentService.getDocumentDetail(eq(1L))).thenReturn(detail);
        when(documentService.getVersionStorageKey(eq(1L), eq(1))).thenReturn("db-storage-key-receipt");
        when(documentService.download(eq(1L), eq(1))).thenReturn(new ByteArrayInputStream("pdf".getBytes()));

        mockMvc.perform(get("/api/documents/1/versions/1/download"))
                .andExpect(status().isOk());

        verify(fileScopeValidationService).assertDownloadAllowed("db-storage-key-receipt");
    }

}
