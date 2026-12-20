package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.service.DocumentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ロゴ・角印の documentId → byte[] 解決（#823）。取得失敗で帳票生成を止めないことを固定する。
 */
class IssuerImageLoaderTest {

    @SuppressWarnings("unchecked")
    private ObjectProvider<DocumentService> provider(DocumentService service) {
        ObjectProvider<DocumentService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(service);
        return provider;
    }

    private IssuerSnapshot issuer(Long logoId, Long sealId) {
        return new IssuerSnapshot(1L, "株式会社自社", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, logoId, sealId, null, null);
    }

    @Test
    void documentIdから画像バイト列を取得する() {
        DocumentService documentService = mock(DocumentService.class);
        when(documentService.downloadForForm(10L, null))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        when(documentService.downloadForForm(11L, null))
                .thenReturn(new ByteArrayInputStream(new byte[]{4, 5}));

        byte[][] images = IssuerImageLoader.load(provider(documentService), issuer(10L, 11L));

        assertArrayEquals(new byte[]{1, 2, 3}, images[0]);
        assertArrayEquals(new byte[]{4, 5}, images[1]);
    }

    @Test
    void 取得失敗や未設定でもnullで生成を止めない() {
        DocumentService documentService = mock(DocumentService.class);
        when(documentService.downloadForForm(10L, null))
                .thenThrow(BusinessException.of(403, "error.file.scanNotReady"));

        byte[][] images = IssuerImageLoader.load(provider(documentService), issuer(10L, null));

        assertNull(images[0]);
        assertNull(images[1]);
        assertNull(IssuerImageLoader.load(provider(null), issuer(10L, 11L))[0]);
        assertNull(IssuerImageLoader.load(null, issuer(10L, 11L))[0]);
        assertNull(IssuerImageLoader.load(provider(documentService), null)[0]);
    }

    @Test
    void 上限を超える画像は描画しない() {
        DocumentService documentService = mock(DocumentService.class);
        when(documentService.downloadForForm(10L, null)).thenReturn(new ByteArrayInputStream(
                new byte[IssuerImageLoader.MAX_IMAGE_BYTES + 1]));

        assertNull(IssuerImageLoader.loadOne(provider(documentService), 10L));
    }

    @Test
    void snapshotの版番号で取得する() {
        DocumentService documentService = mock(DocumentService.class);
        when(documentService.downloadForForm(10L, 3))
                .thenReturn(new ByteArrayInputStream(new byte[]{9}));
        IssuerSnapshot issuer = new IssuerSnapshot(1L, "株式会社自社", null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, 10L, null, null, null,
                3, null);

        byte[][] images = IssuerImageLoader.load(provider(documentService), issuer);

        assertArrayEquals(new byte[]{9}, images[0]);
    }
}
