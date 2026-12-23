package com.ses.service;

import com.ses.entity.ComplianceExternalReviewerType;
import com.ses.entity.ComplianceMappingReviewRequirementGroup;
import com.ses.entity.ComplianceResponsibleAssignment;

import java.time.LocalDateTime;
import java.util.List;

/**
 * G2 gate admin service（Phase A step 3）。
 *  - reviewer type管理（m_compliance_external_reviewer_type: 資格label・必須・enabled）
 *  - COMPLIANCE_RESPONSIBLE assignment（t_compliance_responsible_assignment: 半開区間・active_slot単一）
 *  - review requirement group/type（m_compliance_mapping_review_requirement_group/_type: mapping別policy）
 */
public interface ComplianceGateAdminService {

    List<ComplianceExternalReviewerType> listReviewerTypes();

    ComplianceExternalReviewerType createReviewerType(String typeCode, String displayName, String description,
                                                      String credentialLabel, boolean credentialRequired);

    ComplianceExternalReviewerType updateReviewerType(Long typeId, String displayName, String description,
                                                      String credentialLabel, boolean credentialRequired);

    ComplianceExternalReviewerType setReviewerTypeEnabled(Long typeId, boolean enabled);

    // ===== R23-P1-01 §3.8/§8 dynamic policy（V102_3・P0-3） =====

    /** reviewer typeのdynamic設定を更新する（flags・source/method・max_age・effective period・§8 NULL=UNCONFIGURED）。 */
    ComplianceExternalReviewerType updateReviewerTypeDynamic(Long typeId, Integer qualificationVerificationRequired,
                                                             Integer activeStatusVerificationRequired,
                                                             Long verificationSourceId, Long verificationMethodId,
                                                             Integer maxAgeDays, java.time.LocalDate effectiveFrom,
                                                             java.time.LocalDate effectiveTo);

    List<com.ses.entity.ComplianceVerificationSource> listVerificationSources();

    com.ses.entity.ComplianceVerificationSource createVerificationSource(String sourceCode, String sourceName,
                                                                         String officialUrl, boolean enabled,
                                                                         java.time.LocalDate effectiveFrom,
                                                                         java.time.LocalDate effectiveTo);

    com.ses.entity.ComplianceVerificationSource updateVerificationSource(Long sourceId, String sourceName,
                                                                         String officialUrl, boolean enabled,
                                                                         java.time.LocalDate effectiveFrom,
                                                                         java.time.LocalDate effectiveTo);

    List<com.ses.entity.ComplianceVerificationMethod> listVerificationMethods();

    com.ses.entity.ComplianceVerificationMethod createVerificationMethod(String methodCode, String methodName,
                                                                         String description, boolean enabled,
                                                                         java.time.LocalDate effectiveFrom,
                                                                         java.time.LocalDate effectiveTo);

    com.ses.entity.ComplianceVerificationMethod updateVerificationMethod(Long methodId, String methodName,
                                                                         String description, boolean enabled,
                                                                         java.time.LocalDate effectiveFrom,
                                                                         java.time.LocalDate effectiveTo);

    /** R23-P1-01 §9（P0-4）: reviewer subject作成（person-stable正本・fingerprint計算）。 */
    com.ses.entity.ComplianceExternalReviewerSubject createSubject(String subjectCode, String displayName,
                                                                   String organizationName);

    /** R23-P1-01 §9（P0-4）: subject×資格association登録。 */
    com.ses.entity.ComplianceReviewerQualification addQualification(Long reviewerSubjectId, Long reviewerTypeId,
                                                                    String registrationIdentifierMaskedSnapshot,
                                                                    String registrationIdentifierLabel);

    List<com.ses.entity.ComplianceReviewerQualification> listQualifications(Long reviewerSubjectId);

    /** 現行open（active_slot=1）を終了し、新assignmentを開始する（同一workplaceのactive_slotは常に1つ）。 */
    ComplianceResponsibleAssignment createAssignment(Long workplaceId, Long userId, LocalDateTime effectiveFrom);

    ComplianceResponsibleAssignment endAssignment(Long assignmentId, String reason);

    /** 自テナントの担当割当一覧（就業場所名・担当者名付き。有効・終了済みの両方）。 */
    List<com.ses.dto.compliance.ComplianceAssignmentDto> listAssignments();

    /** 担当割当・内部承認の就業場所の選択肢（自テナントのみ。名前順。#517）。 */
    List<com.ses.dto.compliance.ComplianceWorkplaceOptionDto> listWorkplaceOptions();

    /** 審査要件グループを、配下の確認者種別つきで返す。 */
    List<com.ses.dto.compliance.ComplianceRequirementGroupDto> listRequirementGroups(Long mappingId);

    /** mappingにrequirement groupを追加し、policy変更をmapping versionのreview_policy_hashへ反映する。 */
    ComplianceMappingReviewRequirementGroup createRequirementGroup(Long mappingId, String groupCode,
                                                                   String displayName, int minimumDistinctReviewers);

    /** groupへreviewer typeを追加し（typeのcode/name/credentialをsnapshot）、policy hashを反映する。 */
    com.ses.entity.ComplianceMappingReviewRequirementType addRequirementType(Long groupId, Long reviewerTypeId);

    /** 外部資格保有者のReviewイベントをAES-256-GCM暗号化（§6.5）で記録する。 */
    com.ses.entity.ComplianceExternalReviewEvent recordExternalReview(Long mappingId, Long requirementGroupId, Long reviewerTypeId,
                                                                       String reviewerName, String organization, String credentialRaw,
                                                                       String action, LocalDateTime reviewedAt,
                                                                       LocalDateTime validUntil, Long evidenceDocumentId, String reason,
                                                                       Long targetEventId);

    List<com.ses.entity.ComplianceExternalReviewEvent> listExternalReviews(Long mappingId);

    /** 有効化で選ぶ承認イベント（APPROVE）の選択肢。自tenantに無いmappingは404（#517）。 */
    List<com.ses.dto.compliance.ComplianceApprovalEventOptionDto> listApprovalEvents(Long mappingId);

    /** R23-P1-01 §5: external reviewer subject一覧（person-stable正本・fingerprint masked表現）。 */
    List<com.ses.entity.ComplianceExternalReviewerSubject> listSubjects();

    /** R23-P1-01 §5: 指定mappingに属するverification event一覧（external review経由）。 */
    List<com.ses.entity.ComplianceExternalReviewerVerificationEvent> listVerificationsByMapping(Long mappingId);

    /** R23-P1-01 P0-5: exact CLEAN evidence picker（document/version allow-list・CLEANのみ）。 */
    List<com.ses.dto.compliance.ComplianceEvidencePickerDto> searchEvidence(String query);

    /**
     * イベント履歴（#1085）。状態変更（凍結・有効化など）・担当割当・外部確認・
     * 本人・資格・作成者確認・採用・内部承認を時系列で返す。
     * 自tenantに無いmappingは404。
     */
    List<com.ses.dto.compliance.ComplianceMappingHistoryEventDto> listMappingHistory(Long mappingId);

    /** R23-P1-01 P1-7: Phase B manifest用の完全hash/ID一覧（allow-list）。 */
    com.ses.dto.compliance.ComplianceManifestDto buildManifest(Long mappingId);
}
