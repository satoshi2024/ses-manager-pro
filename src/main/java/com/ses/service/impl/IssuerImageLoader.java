package com.ses.service.impl;

import com.ses.dto.form.IssuerSnapshot;
import com.ses.service.DocumentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

import java.io.InputStream;

/**
 * 発行法人プロフィールのロゴ・角印画像（documentId）を帳票ヘッダ用の byte[] へ解決する（#823）。
 * 画像は既存の文書台帳（{@link DocumentService#downloadForForm}、snapshotの版・scan CLEAN 必須、
 * DOWNLOADアクセスログなし）に置き、
 * プロフィール／snapshot は ID だけを持つ。取得できない場合（未登録・scan 未完了・削除済み・
 * サイズ超過・台帳未配線）は null を返し、帳票生成そのものは止めない。
 */
@Slf4j
final class IssuerImageLoader {

    /** ロゴ・角印として読み込む上限。これを超える画像は描画を諦める（帳票は生成する）。 */
    static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;

    private IssuerImageLoader() {
    }

    /** snapshot の logoDocumentId / sealDocumentId を {logo, seal} の byte[] へ解決する。 */
    static byte[][] load(ObjectProvider<DocumentService> documentServiceProvider, IssuerSnapshot issuer) {
        if (issuer == null) {
            return new byte[][]{null, null};
        }
        return new byte[][]{
                loadOne(documentServiceProvider, issuer.logoDocumentId(), issuer.logoVersionNo()),
                loadOne(documentServiceProvider, issuer.sealDocumentId(), issuer.sealVersionNo())};
    }

    static byte[] loadOne(ObjectProvider<DocumentService> documentServiceProvider, Long documentId) {
        return loadOne(documentServiceProvider, documentId, null);
    }

    static byte[] loadOne(ObjectProvider<DocumentService> documentServiceProvider, Long documentId,
                          Integer versionNo) {
        if (documentId == null || documentServiceProvider == null) {
            return null;
        }
        try {
            DocumentService documentService = documentServiceProvider.getIfAvailable();
            if (documentService == null) {
                return null;
            }
            try (InputStream in = documentService.downloadForForm(documentId, versionNo)) {
                if (in == null) {
                    return null;
                }
                byte[] bytes = in.readNBytes(MAX_IMAGE_BYTES + 1);
                if (bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) {
                    log.warn("[帳票] 発行者画像を描画しません: documentId={} size={}", documentId, bytes.length);
                    return null;
                }
                return bytes;
            }
        } catch (Exception e) {
            // 画像が無くても帳票は成立する。生成を止めず、理由だけ残す。
            log.warn("[帳票] 発行者画像の取得に失敗しました（画像なしで生成）: documentId={} error={}",
                    documentId, e.getMessage());
            return null;
        }
    }
}
