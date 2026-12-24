package com.ses.service.compliance;

import com.ses.common.exception.BusinessException;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 待遇まわりの受領ファイル（協定書PDF・派遣先情報・説明資料）を
 * 文書台帳へ登録する共通処理（#1026）。
 * 登録後に確定して保存期限（種別の保存年数×起算日）を固定し、
 * 保存名を返して各台帳の行へ持たせる
 * （FileReferenceProvider / FileScopeValidationService の照合用）。
 */
@Component
@RequiredArgsConstructor
public class TreatmentDocumentRegistrar {

    private final DocumentService documentService;
    private final DocumentVersionMapper documentVersionMapper;

    /** 登録結果（文書IDと保存名）。 */
    public record Registered(Long documentId, String fileName) {
    }

    /**
     * ファイルを文書台帳へ入れる。
     *
     * @param documentType    文書種別コード
     * @param direction       INTERNAL / INCOMING / OUTGOING（種別マスタと一致させる）
     * @param title           文書タイトル（日本語）
     * @param transactionDate 保存期限の起算日（協定書は有効期間の末日）
     * @param targetType      業務リンク先種別（CONTRACT / ENGINEER。無ければnull）
     * @param targetId        業務リンク先ID
     * @param file            アップロードファイル
     */
    public Registered register(String documentType, String direction, String title,
                               LocalDate transactionDate, String targetType, Long targetId,
                               MultipartFile file) {
        return register(documentType, direction, title, transactionDate, targetType, targetId,
                file, false);
    }

    /**
     * @param retentionPending 保存期間の起算日がまだ決まらない場合 true。保存期限を未設定のまま確定し、
     *                         廃棄候補にしない（決まったときに {@code extendRetention} で設定する）
     */
    public Registered register(String documentType, String direction, String title,
                               LocalDate transactionDate, String targetType, Long targetId,
                               MultipartFile file, boolean retentionPending) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "laborAgreement.error.fileRequired");
        }
        DocumentRegisterRequest request = DocumentRegisterRequest.builder()
                .documentType(documentType)
                .direction(direction)
                .title(title)
                .counterpartyType("INTERNAL")
                .transactionDate(transactionDate)
                .sourceType("RECEIVED")
                .businessKey(documentType + ":" + UUID.randomUUID())
                .versionDiscriminator("v1")
                .originalName(file.getOriginalFilename() == null ? "document.pdf" : file.getOriginalFilename())
                .contentType(file.getContentType() == null ? "application/pdf" : file.getContentType())
                .targetType(targetType)
                .targetId(targetId)
                .build();
        Document document;
        try {
            document = documentService.registerReceived(request, file.getInputStream());
        } catch (IOException e) {
            throw BusinessException.of(400, "laborAgreement.error.fileRequired");
        }
        // 確定して保存期限を固定する（保存期間内は廃棄申請が拒まれる）。
        if (retentionPending) {
            documentService.confirmWithRetentionUntil(document.getId(), null);
        } else {
            documentService.confirmIfDraft(document.getId());
        }
        // #1094: registerReceived は NOT_SUPPORTED＋REQUIRES_NEW で独立コミットされるため、
        // 呼出元の外枠transaction（REPEATABLE READ snapshot）内の通常SELECTでは
        // 新しい版行が見えず fileName が null になっていた。FOR UPDATE の
        // current read で読む（DocumentServiceImpl.confirm と同じ対処、#411）。
        DocumentVersion version = documentVersionMapper
                .findLatestByTenantAndDocumentIdForUpdate(document.getTenantId(), document.getId());
        if (version == null || version.getStorageKey() == null) {
            // 保存名が取れないまま成功扱いにすると台帳の参照が空になるため止める。
            throw BusinessException.of(500, "treatmentDocument.error.registerFailed");
        }
        return new Registered(document.getId(), version.getStorageKey());
    }
}
