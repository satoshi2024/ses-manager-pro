package com.ses.service;

import com.ses.common.enums.FileKind;
import com.ses.dto.file.StoredFile;
import com.ses.service.security.FileScanResult;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

/**
 * ファイル保存サービス。
 */
public interface FileStorageService {

    /**
     * ファイルを検証して保存する。拡張子・サイズ・Content-Typeが不正な場合は BusinessException。
     */
    StoredFile store(MultipartFile file, FileKind kind);

    /**
     * バイト配列からファイルを検証して保存する。
     */
    StoredFile store(byte[] data, String originalName, FileKind kind);

    /**
     * 保存済みファイルを読み込む。パストラバーサルは拒否する。
     */
    Resource load(String storedName);

    /**
     * server が生成した種別（{@link FileKind#isServerGeneratedOnly()}。DSAR の開示 package 等）の file を、その種別の専用経路から
     * 読む。汎用の {@link #load} はこれらの種別を開かない。既定は {@link #load} と同じ（metadata を持たない実装向け）。
     */
    default Resource loadServerGenerated(String storedName, FileKind kind) {
        return load(storedName);
    }

    /** 保持期限到達等の認可済み処理で、現在tenantの保存実体を消去する。 */
    void delete(String storedName);

    /** quarantine中のファイルを再scanし、CLEANなら公開領域へ移す。 */
    boolean rescan(String storedName);

    /**
     * {@link #rescan} と同じ再scanの、今回のscanの結果（CLEAN は公開した時だけ）。行の状態は今回の結果と違うことがある（検査できなかった
     * 時は、感染の判定のある行を変えない）ため、画面は行ではなくこの結果を使う。
     */
    default FileScanResult rescanWithResult(String storedName) {
        return rescan(storedName) ? FileScanResult.clean(null) : FileScanResult.unavailable(null);
    }
}
