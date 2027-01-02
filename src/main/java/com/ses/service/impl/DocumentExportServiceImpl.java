package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.document.DocumentSearchQuery;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentExportService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.storage.DocumentStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 税務調査用一括エクスポートサービス実装（T026）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentExportServiceImpl implements DocumentExportService {

    private final DocumentMapper documentMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final DocumentStorage documentStorage;
    private final com.ses.service.DocumentService documentService;

    /**
     * 台帳経由では管理者・HRだけに渡す文書種別（#1227）。
     *
     * <p>法定帳票4種（派遣元管理台帳・派遣先通知書・就業条件明示書・個別契約書）は全項目・伏せ字・限定の
     * 区分版が同一台帳に並ぶため、台帳経由は管理者・HRだけ（#1106。営業・マネージャーは契約画面の区分版）。
     * 待遇まわり（協定書・派遣先情報・説明資料・明示書2種）も管理者・HRだけ（#1026）。
     * 一覧（{@code DocumentServiceImpl#searchDocuments}）・詳細・版download（同
     * {@code assertDocumentAccessAllowed} / {@code FileScopeValidationService}）と同じ集合を、
     * 税務ZIPでも母集団から外す。明示書の本人向け入口は別経路であり、ZIPでは本人にも出さない。
     */
    private static final java.util.Set<String> ADMIN_OR_HR_ONLY_DOCUMENT_TYPES = java.util.Set.of(
            "LABOR_AGREEMENT", "CLIENT_TREATMENT_INFO", "TREATMENT_EXPLANATION_MATERIAL",
            "DISPATCH_LEDGER", "DISPATCH_NOTICE", "EMPLOYMENT_CONDITIONS_STATEMENT", "INDIVIDUAL_CONTRACT",
            "HIRING_TREATMENT_STATEMENT", "DISPATCH_TREATMENT_STATEMENT");

    /** 管理者・HRか（未知のrole・未認証は false = fail-closed）。 */
    private static boolean isAdminOrHr() {
        String role = com.ses.common.util.SecurityUtils.currentRole();
        return "管理者".equals(role) || "HR".equals(role);
    }

    @Override
    public void exportTaxZip(DocumentSearchQuery query, OutputStream os) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        LambdaQueryWrapper<Document> wrapper = new LambdaQueryWrapper<Document>()
                .eq(Document::getTenantId, tenantId);

        documentService.applyDataScopeFilter(wrapper);

        // #1227: 一覧で隠している種別をZIPでまとめて渡さない。検索条件でその種別を
        // 明示されても母集団から外れるため、結果は空のZIP（manifestのみ）になる。
        boolean adminOrHr = isAdminOrHr();
        if (!adminOrHr) {
            wrapper.notIn(Document::getDocumentType, ADMIN_OR_HR_ONLY_DOCUMENT_TYPES);
        }

        if (query.getDocumentType() != null && !query.getDocumentType().isBlank()) {
            wrapper.eq(Document::getDocumentType, query.getDocumentType());
        }
        if (query.getCounterpartyName() != null && !query.getCounterpartyName().isBlank()) {
            // 一覧検索と同じくsnapshot空の既存文書も取引先ID経由で拾う（#310）
            documentService.applyCounterpartyNameFilter(wrapper, query.getCounterpartyName(), tenantId);
        }
        if (query.getStartDate() != null) {
            wrapper.ge(Document::getTransactionDate, query.getStartDate());
        }
        if (query.getEndDate() != null) {
            wrapper.le(Document::getTransactionDate, query.getEndDate());
        }
        if (query.getMinAmount() != null) {
            wrapper.ge(Document::getAmount, query.getMinAmount());
        }
        if (query.getMaxAmount() != null) {
            wrapper.le(Document::getAmount, query.getMaxAmount());
        }
        if (query.getDirection() != null && !query.getDirection().isBlank()) {
            wrapper.eq(Document::getDirection, query.getDirection());
        }
        if (query.getStatus() != null && !query.getStatus().isBlank()) {
            wrapper.eq(Document::getStatus, query.getStatus());
        }
        // 一覧検索と同じく法的ホールド条件も反映する（#309。画面の検索条件でそのまま出力するため）
        if (query.getLegalHoldFlag() != null) {
            wrapper.eq(Document::getLegalHoldFlag, query.getLegalHoldFlag());
        }

        wrapper.orderByAsc(Document::getId);

        List<Document> documents = documentMapper.selectList(wrapper);

        // 件数上限チェック (10,000件超過時は明示エラー)
        if (documents.size() > 10000) {
            throw BusinessException.of(400, "error.export.limitExceeded");
        }

        try (ZipOutputStream zos = new ZipOutputStream(os)) {
            // 取引先名は全件分をまとめて解決する（文書ごとのN+1回避）。
            java.util.Map<Long, String> counterpartyNames =
                    documentService.resolveCounterpartyNameSnapshots(documents);
            StringBuilder csvBuilder = new StringBuilder();
            csvBuilder.append("document_id,version_no,document_type,document_no,title,counterparty_name,transaction_date,amount,currency,direction,sha256,hash_verification_result,filename\n");

            // #1014: manifest の hash_verification_result は実際に読み取った内容で判定するため、
            // ファイルを先に書き、判定結果を集めてから manifest.csv を最後に書く。
            // 従来は CLEAN であることだけで MATCH と書き、廃棄済・読めないファイルが
            // 0バイトのエントリとして入りながら MATCH になっていた。
            for (Document doc : documents) {
                // #1227: SQLの除外が何らかの理由で効かなくても、実体もmanifest行も出さない（二重のfail-closed）。
                if (!adminOrHr && ADMIN_OR_HR_ONLY_DOCUMENT_TYPES.contains(doc.getDocumentType())) {
                    continue;
                }
                List<DocumentVersion> versions = documentVersionMapper.findByTenantAndDocumentId(tenantId, doc.getId());
                if (versions == null || versions.isEmpty()) {
                    continue;
                }
                for (DocumentVersion ver : versions) {
                    String sha256 = ver.getSha256() != null ? ver.getSha256() : "";
                    Integer versionNo = ver.getVersionNo() != null ? ver.getVersionNo() : 1;
                    String sanitizedOriginal = sanitizeFileName(ver.getOriginalName());
                    String filename = doc.getId() + "_v" + versionNo + "_" + (sanitizedOriginal != null ? sanitizedOriginal : "document.pdf");

                    String result;
                    String manifestFilename = "";
                    if ("DISPOSED".equals(doc.getStatus())) {
                        // 廃棄済の実体は物理削除済み。万一残っていても税務ZIPへ出さない。
                        result = "DISPOSED";
                    } else if (!"CLEAN".equals(ver.getScanStatus())) {
                        result = "SKIPPED";
                    } else if (ver.getStorageKey() == null || ver.getStorageKey().isBlank()) {
                        result = "UNREADABLE";
                        log.warn("[税務Export] storageKeyが無いためファイルを追加できません: documentId={} versionNo={}",
                                doc.getId(), versionNo);
                    } else {
                        byte[] content = readContent(doc, versionNo, ver.getStorageKey());
                        if (content == null) {
                            result = "UNREADABLE";
                        } else {
                            // 内容が読めた版は、不一致でも実体を入れて manifest で分かるようにする。
                            result = sha256Matches(sha256, content) ? "MATCH" : "MISMATCH";
                            manifestFilename = filename;
                            zos.putNextEntry(new ZipEntry("files/" + filename));
                            zos.write(content);
                            zos.closeEntry();
                        }
                    }

                    csvBuilder.append(doc.getId()).append(",")
                            .append(versionNo).append(",")
                            .append(csvEscape(doc.getDocumentType())).append(",")
                            .append(csvEscape(doc.getDocumentNo())).append(",")
                            .append(csvEscape(doc.getTitle())).append(",")
                            .append(csvEscape(counterpartyNames.get(doc.getId()))).append(",")
                            .append(doc.getTransactionDate() != null ? doc.getTransactionDate().toString() : "").append(",")
                            .append(doc.getAmount() != null ? doc.getAmount().toString() : "").append(",")
                            .append(csvEscape(doc.getCurrency())).append(",")
                            .append(csvEscape(doc.getDirection())).append(",")
                            .append(sha256).append(",")
                            .append(result).append(",")
                            .append(csvEscape(manifestFilename)).append("\n");
                }
            }

            // manifest.csv エントリの作成 (UTF-8 BOM付き)
            zos.putNextEntry(new ZipEntry("manifest.csv"));
            // UTF-8 BOM (0xEF, 0xBB, 0xBF)
            byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
            zos.write(bom);
            zos.write(csvBuilder.toString().getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.finish();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            // 受け取る側が切断しただけなら失敗として記録しない（GlobalExceptionHandler が応答も書かない。#1889）。
            if (com.ses.common.util.ClientDisconnects.isClientDisconnect(e)) {
                throw new java.io.UncheckedIOException(new java.io.IOException("client disconnected", e));
            }
            log.error("[税務Export] ZIP作成中にエラーが発生しました: {}", e.getMessage(), e);
            throw BusinessException.of(500, "error.export.zipFailed");
        }
    }

    /**
     * 版の実体を読み切る。読めない場合は警告ログを残して null を返し、呼び出し元が
     * manifest に UNREADABLE と書く（0バイトのエントリは作らない。#1014）。
     * 判定した内容そのものをZIPへ書くため、1版分だけをメモリに保持する。
     */
    private byte[] readContent(Document doc, Integer versionNo, String storageKey) {
        try (InputStream is = documentStorage.open(storageKey)) {
            if (is == null) {
                log.warn("[税務Export] ファイルを開けませんでした: documentId={} versionNo={}",
                        doc.getId(), versionNo);
                return null;
            }
            return is.readAllBytes();
        } catch (Exception e) {
            log.warn("[税務Export] ファイル追加失敗: documentId={} versionNo={} error={}",
                    doc.getId(), versionNo, e.getMessage());
            return null;
        }
    }

    /** 記録済みSHA-256（hex）と実際に読み取った内容のSHA-256が一致するか。記録が無い・不正なら不一致。 */
    private boolean sha256Matches(String recordedSha256, byte[] content) {
        if (recordedSha256 == null || recordedSha256.isBlank()) {
            return false;
        }
        try {
            String actual = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
            return actual.equals(recordedSha256.trim().toLowerCase(Locale.ROOT));
        } catch (java.security.NoSuchAlgorithmException e) {
            // SHA-256 は JDK 必須アルゴリズムのため到達しない。
            throw new IllegalStateException("SHA-256を利用できません", e);
        }
    }

    private String sanitizeFileName(String name) {
        if (name == null) return null;
        // Zip Slip 対策: パス区切り文字および相対パスシーケンスを除去
        return name.replaceAll("[/\\\\:]", "_").replaceAll("\\.\\.", "_");
    }

    private String csvEscape(String val) {
        if (val == null) return "";
        // CSV 式注入対策: 先頭が =, +, @ または数値以外の - の場合にエスケープ
        if (val.startsWith("=") || val.startsWith("+") || val.startsWith("@") ||
                (val.startsWith("-") && !val.matches("^-[0-9]+(\\.[0-9]+)?$"))) {
            val = "'" + val;
        }
        if (val.contains(",") || val.contains("\"") || val.contains("\n") || val.contains("\r")) {
            return "\"" + val.replace("\"", "\"\"") + "\"";
        }
        return val;
    }
}
