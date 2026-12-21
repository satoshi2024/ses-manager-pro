package com.ses.controller.api;

import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.dto.file.StoredFile;
import com.ses.service.FileStorageService;
import com.ses.service.security.impl.FileScopeValidationService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 汎用の upload（{@code POST /api/files}）が、server 生成の種別を保存の前に拒否し、それ以外の種別を受けることを固定する（FE-A02。
 * .claude/rules/file-storage.md の server 生成の種別の (a)）。
 */
class FileApiControllerTest {

    private final FileStorageService storage = mock(FileStorageService.class);
    private final FileApiController controller = new FileApiController(storage, mock(FileScopeValidationService.class));
    private final MockMultipartFile pdf = new MockMultipartFile("file", "sheet.pdf", "application/pdf",
            "%PDF-1.7\n1 0 obj<<>>endobj\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));

    @Test
    void server生成の種別は汎用のuploadで403になり保存しない() {
        for (FileKind kind : Arrays.stream(FileKind.values()).filter(FileKind::isServerGeneratedOnly).toList()) {
            BusinessException rejected = catchThrowableOfType(() -> controller.upload(pdf, kind), BusinessException.class);
            assertThat(rejected).as(kind.name()).isNotNull();
            assertThat(rejected.getCode()).as(kind.name()).isEqualTo(403);
        }
        verify(storage, never()).store(any(org.springframework.web.multipart.MultipartFile.class), any());
    }

    @Test
    void server生成の種別でなければ全ての種別を汎用のuploadへ渡す() {
        StoredFile stored = new StoredFile("stored.pdf", "sheet.pdf", 10);
        for (FileKind kind : Arrays.stream(FileKind.values()).filter(kind -> !kind.isServerGeneratedOnly()).toList()) {
            when(storage.store(pdf, kind)).thenReturn(stored);
            assertThat(controller.upload(pdf, kind).getData()).as(kind.name()).isSameAs(stored);
        }
    }
}
