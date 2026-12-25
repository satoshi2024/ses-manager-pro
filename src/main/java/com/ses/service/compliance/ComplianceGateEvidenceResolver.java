package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * R23-P1-01 §4-5/6/7: exact evidenceのserver-side解決。
 *
 * <p>document ID＋exact version IDをserver-sideで解決し、以下を検証して
 * イベントへID/version/hashを全てsnapshotする:
 * <ul>
 *   <li>tenant一致（cross-tenant参照拒否）</li>
 *   <li>document/version対応（document_id一致）</li>
 *   <li>親文書が同tenantに存在し、健康の文書（HEALTH_*）でないこと（#1439）</li>
 *   <li>file scope（deleted_flag=0・存在）</li>
 *   <li>scan=CLEAN（fail-closed・PENDING/INFECTED等は拒否）</li>
 *   <li>SHA-256値の形式（64 hex）</li>
 * </ul>
 *
 * <p>gate判定には{@code findLatestByDocumentId()}を使用しない（§4-6）。
 * evidence NULL・version不存在・document不一致・non-CLEAN・hash不一致は全て拒否する。
 * 健康の文書は、選択欄（evidence picker）に出さないだけでなく、番号を直接
 * 指定されても根拠文書として受け付けない。受け付けると、承認・確認・採用の
 * イベントやmanifestへ文書番号とSHA-256が写り、健康情報の担当者でない
 * 管理者へ健康の文書の存在が伝わるためである。拒否は不存在と同じ応答にし、
 * 健康の文書があること自体を示さない。
 */
@Component
public class ComplianceGateEvidenceResolver {

    private final DocumentVersionMapper documentVersionMapper;
    private final DocumentMapper documentMapper;

    public ComplianceGateEvidenceResolver(DocumentVersionMapper documentVersionMapper,
                                          DocumentMapper documentMapper) {
        this.documentVersionMapper = documentVersionMapper;
        this.documentMapper = documentMapper;
    }

    /**
     * document ID＋exact version IDを解決し、exact version/hash/CLEANを検証する。
     *
     * @return 解決済みのDocumentVersion（検証済み）
     * @throws BusinessException evidence NULL・不存在・tenant不一致・document不一致・non-CLEAN・hash不正で拒否
     */
    public DocumentVersion resolve(String tenantId, Long documentId, Long documentVersionId) {
        if (documentId == null || documentVersionId == null) {
            throw BusinessException.of(400, "compliance.gate.evidenceRequired");
        }
        DocumentVersion version = documentVersionMapper.selectById(documentVersionId);
        if (version == null) {
            throw BusinessException.of(400, "compliance.gate.evidenceVersionNotFound");
        }
        if (StringUtils.hasText(tenantId) && !tenantId.equals(version.getTenantId())) {
            throw BusinessException.of(403, "compliance.gate.evidenceTenantMismatch");
        }
        if (!documentId.equals(version.getDocumentId())) {
            throw BusinessException.of(400, "compliance.gate.evidenceDocumentMismatch");
        }
        // 親文書も確かめる（#1439）。版だけでは文書の種類が分からないため、
        // 健康の文書・他tenant・削除済み・種別不明の文書の版は使わせない。
        // 版のbusiness_keyが健康の形のものも、親文書の種別が書き換わって
        // いても使わせない。いずれも不存在と同じ応答で断る。
        Document document = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(StringUtils.hasText(tenantId), Document::getTenantId, tenantId));
        if (document == null || !java.util.Objects.equals(document.getTenantId(), version.getTenantId())
                || document.getDocumentType() == null
                || document.getDocumentType().startsWith("HEALTH")
                || (version.getBusinessKey() != null
                        && version.getBusinessKey().startsWith("HEALTH:"))) {
            throw BusinessException.of(400, "compliance.gate.evidenceVersionNotFound");
        }
        if (!"CLEAN".equalsIgnoreCase(version.getScanStatus())) {
            throw BusinessException.of(400, "compliance.gate.evidenceNotClean");
        }
        if (!StringUtils.hasText(version.getSha256()) || version.getSha256().length() != 64) {
            throw BusinessException.of(400, "compliance.gate.evidenceHashInvalid");
        }
        return version;
    }
}
