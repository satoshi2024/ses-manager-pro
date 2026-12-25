package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.compliance.ComplianceEvidencePickerDto;
import com.ses.dto.compliance.ComplianceMappingSourceInput;
import com.ses.entity.ComplianceExternalReviewerType;
import com.ses.entity.ComplianceMappingVersion;
import com.ses.service.ComplianceGateAdminService;
import com.ses.service.ComplianceMappingService;
import com.ses.service.compliance.ComplianceGateEvidenceResolver;
import com.ses.service.document.DocumentLinkCommandService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 結合テストR6 派遣コンプライアンス根拠文書の選択欄に健康の文書が出る
 * （#1439・致命的）の回帰。健康情報の担当でない管理者（このテストの
 * 利用者は健康groupを持たない）へ、健康の文書のファイル名・登録日・
 * SHA-256・番号を見せない。番号を直接指定して根拠に付ける経路も断る。
 * 架空のファイル名だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@WithMockUser(username = "1", roles = "管理者")
class ComplianceEvidenceHealthExclusionH2Test {

    private static final String SHA =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Autowired
    private ComplianceGateAdminService complianceGateAdminService;
    @Autowired
    private ComplianceMappingService complianceMappingService;
    @Autowired
    private ComplianceGateEvidenceResolver evidenceResolver;
    @Autowired
    private DocumentLinkCommandService documentLinkCommandService;
    @Autowired
    private JdbcTemplate jdbc;

    private int sequence;

    /** 文書とCLEANな版を1組作り、{documentId, versionId}を返す。 */
    private Long[] insertDocument(String tenantId, String documentType, String originalName,
                                  String businessKey, int deletedFlag) {
        jdbc.update("INSERT INTO t_document "
                        + "(tenant_id, document_type, title, direction, status, deleted_flag) "
                        + "VALUES (?, ?, ?, 'INTERNAL', 'CONFIRMED', ?)",
                tenantId, documentType, documentType, deletedFlag);
        Long documentId = jdbc.queryForObject("SELECT MAX(id) FROM t_document", Long.class);
        jdbc.update("INSERT INTO t_document_version "
                        + "(tenant_id, document_id, version_no, storage_key, original_name, "
                        + "content_type, size_bytes, sha256, source_type, business_key, "
                        + "version_discriminator, scan_status, created_by) "
                        + "VALUES (?, ?, 1, ?, ?, 'application/pdf', 10, ?, 'RECEIVED', ?, "
                        + "'v1', 'CLEAN', 1)",
                tenantId, documentId, "ev/health-exclusion-" + (++sequence), originalName,
                SHA, businessKey);
        Long versionId = jdbc.queryForObject(
                "SELECT id FROM t_document_version WHERE document_id = ?", Long.class, documentId);
        return new Long[]{documentId, versionId};
    }

    @Test
    void 選択欄に健康の文書が出ず検索でも見つからない() {
        // 健康の文書5種（個人票・医師報告書・集団分析・規程・方針）。
        insertDocument("default", "HEALTH_CHECKUP_RECORD", "IT33-kojin-N1.pdf",
                "HEALTH:HEALTH_CHECKUP_RECORD:fixture-1", 0);
        insertDocument("default", "HEALTH_DOCTOR_REPORT", "IT33-doctor-N1.pdf",
                "HEALTH:HEALTH_DOCTOR_REPORT:fixture-2", 0);
        insertDocument("default", "HEALTH_STRESS_GROUP", "IT33-kd-group.pdf",
                "HEALTH:HEALTH_STRESS_GROUP:fixture-3", 0);
        insertDocument("default", "HEALTH_STRESS_RULE", "IT33-kc-not.pdf",
                "HEALTH:HEALTH_STRESS_RULE:fixture-4", 0);
        insertDocument("default", "HEALTH_POLICY", "IT33-policy.pdf",
                "HEALTH:HEALTH_POLICY:fixture-5", 0);
        // 種別が書き換わっていても、版のbusiness_keyが健康の形なら出さない。
        insertDocument("default", "OTHER", "IT33-disguised.pdf",
                "HEALTH:HEALTH_CHECKUP_RECORD:fixture-6", 0);
        // 親文書が削除済みの版も出さない。
        insertDocument("default", "OTHER", "IT33-deleted-parent.pdf",
                "gate-ev-deleted-parent", 1);
        // 正規の根拠文書は従来どおり出る。
        Long[] normal = insertDocument("default", "OTHER", "gate-evidence-normal.pdf",
                "gate-ev-normal", 0);

        List<ComplianceEvidencePickerDto> all = complianceGateAdminService.searchEvidence(null);
        assertTrue(all.stream().anyMatch(dto -> normal[0].equals(dto.getDocumentId())),
                "正規の根拠文書は選択欄に出る");
        assertTrue(all.stream().noneMatch(dto -> dto.getOriginalName() != null
                        && dto.getOriginalName().startsWith("IT33-")),
                "健康の文書のファイル名が選択欄に出ない: " + all.stream()
                        .map(ComplianceEvidencePickerDto::getOriginalName).toList());

        // ファイル名の一部で検索しても見つからない。
        assertTrue(complianceGateAdminService.searchEvidence("IT33-kojin").isEmpty());
        assertTrue(complianceGateAdminService.searchEvidence("HEALTH:HEALTH_CHECKUP").isEmpty());
        // 正規の文書は検索でも見つかる。
        assertEquals(1, complianceGateAdminService.searchEvidence("gate-evidence-normal").size());
    }

    @Test
    void 健康の文書は番号を直接指定しても根拠に付けられない() {
        Long[] health = insertDocument("default", "HEALTH_CHECKUP_RECORD", "IT33-kojin-N2.pdf",
                "HEALTH:HEALTH_CHECKUP_RECORD:fixture-7", 0);
        Long[] disguised = insertDocument("default", "OTHER", "IT33-disguised2.pdf",
                "HEALTH:HEALTH_DOCTOR_REPORT:fixture-8", 0);
        Long[] normal = insertDocument("default", "OTHER", "gate-evidence-ok.pdf",
                "gate-ev-ok", 0);

        // 承認・本人確認・採用が共通で使う解決経路。不存在と同じ応答で断る。
        BusinessException healthRejected = assertThrows(BusinessException.class,
                () -> evidenceResolver.resolve("default", health[0], health[1]));
        assertEquals(400, healthRejected.getCode());
        assertEquals("compliance.gate.evidenceVersionNotFound", healthRejected.getMessageKey());
        assertThrows(BusinessException.class,
                () -> evidenceResolver.resolve("default", disguised[0], disguised[1]));
        assertEquals(normal[1],
                evidenceResolver.resolve("default", normal[0], normal[1]).getId());

        // 資産の証跡など、文書IDだけを受け取るlink経路も不存在と同じ404で断る。
        BusinessException linkRejected = assertThrows(BusinessException.class,
                () -> documentLinkCommandService.linkExistingDocument(
                        health[0], "ASSET_ASSIGNMENT", 1L));
        assertEquals(404, linkRejected.getCode());
        assertEquals("error.document.notFound", linkRejected.getMessageKey());
    }

    @Test
    void 外部レビューの根拠にも健康の文書を付けられない() {
        Long[] health = insertDocument("default", "HEALTH_STRESS_GROUP", "IT33-kd-group2.pdf",
                "HEALTH:HEALTH_STRESS_GROUP:fixture-9", 0);
        Long[] normal = insertDocument("default", "OTHER", "gate-evidence-ext.pdf",
                "gate-ev-ext", 0);

        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-HEALTH-EXCLUSION",
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 9, 30), sources());
        var group = complianceGateAdminService.createRequirementGroup(
                version.getId(), "GRP-HEALTH", "グループ", 1);
        ComplianceExternalReviewerType type = complianceGateAdminService.createReviewerType(
                "HEALTH_EXCLUSION_REVIEWER", "専門家", "確認者", "登録番号", false);
        complianceGateAdminService.addRequirementType(group.getId(), type.getId());

        BusinessException rejected = assertThrows(BusinessException.class,
                () -> complianceGateAdminService.recordExternalReview(
                        version.getId(), group.getId(), type.getId(),
                        "架空専門家", "架空事務所", null,
                        "SUBMITTED", LocalDateTime.now(), LocalDateTime.now().plusYears(1),
                        health[0], "確認", null));
        assertEquals(400, rejected.getCode());
        assertEquals("compliance.gate.evidenceVersionNotFound", rejected.getMessageKey());
        assertTrue(complianceGateAdminService.listExternalReviews(version.getId()).isEmpty());

        // 正規の文書なら従来どおり記録できる。
        var event = complianceGateAdminService.recordExternalReview(
                version.getId(), group.getId(), type.getId(),
                "架空専門家", "架空事務所", null,
                "SUBMITTED", LocalDateTime.now(), LocalDateTime.now().plusYears(1),
                normal[0], "確認", null);
        assertEquals(normal[0], event.getEvidenceDocumentId());
    }

    private List<ComplianceMappingSourceInput> sources() {
        ComplianceMappingSourceInput input = new ComplianceMappingSourceInput();
        input.setSourceCode("SRC-HEALTH-EXCLUSION");
        input.setSourceUrl("https://example/src-health-exclusion");
        input.setSourceVersion("2026-07");
        input.setConfirmedOn(LocalDate.of(2026, 8, 9));
        input.setEffectiveFrom(LocalDate.of(2026, 7, 1));
        input.setEffectiveTo(LocalDate.of(2026, 9, 30));
        return List.of(input);
    }
}
