package com.ses.service;

import com.ses.dto.compliance.ComplianceDocumentDeliveryDto;
import com.ses.dto.compliance.ComplianceDocumentGenerateRequest;

import java.util.List;

/**
 * 法定帳票の生成・交付・受領確認・ダウンロード（T064 B1）。
 *  - 生成はprofile→snapshot（append-only・CAS）→帳票PDF→document archive登録→交付記録の順。
 *  - 冪等キーは(contract_id, document_type, template_version, snapshot_hash)。
 *    同じsnapshotからの再生成は2件目を作らない（design §5.4）。
 *  - confirmed_at IS NULL は「受領未確認」（未交付ではない、design §5.1）。
 *  - export/download/PDFは画面と同じfield permission（R4.2）。営業は生成・交付・ダウンロード不可。
 */
public interface ComplianceDocumentService {

    List<ComplianceDocumentDeliveryDto> list(Long contractId);

    /**
     * 派遣管理「台帳」タブの一覧（#1023、#1243）。
     * 派遣元事業所・無期／有期・派遣先・期間・キーワード（要員名・契約番号・派遣先名）で
     * 絞り、ページ送りで返す（sizeは最大100）。管理者・HRだけ。本文は含めない。
     */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<
            com.ses.dto.compliance.DispatchLedgerListDto> listLedgers(
            Long dispatchOfficeId, String employmentTermType, Long customerId,
            java.time.LocalDate from, java.time.LocalDate to, String keyword,
            long current, long size);

    ComplianceDocumentDeliveryDto generate(Long contractId, ComplianceDocumentGenerateRequest request);

    /** プレビューPDFを返す（透かし付き・DB保存なし・§9.6）。 */
    byte[] preview(Long contractId, ComplianceDocumentGenerateRequest request);

    ComplianceDocumentDeliveryDto confirm(Long contractId, Long deliveryId, String note,
                                          java.time.LocalDate receivedDate);

    /** 生成済みPDFを返す（scanStatus CLEAN確認・アクセスログ記録済み）。 */
    byte[] download(Long contractId, Long deliveryId);

    // ===== 雇入れ時の待遇明示書（#1026。契約なしで要員だけで作る） =====

    java.util.List<ComplianceDocumentDeliveryDto> listHiringTreatmentStatements(Long engineerId);

    ComplianceDocumentDeliveryDto generateHiringTreatmentStatement(
            Long engineerId, ComplianceDocumentGenerateRequest request);

    ComplianceDocumentDeliveryDto confirmHiringTreatmentStatement(
            Long engineerId, Long deliveryId, String note, java.time.LocalDate receivedDate);

    /** 本人に交付された明示書の一覧（#1091。本人だけ、管理者・HRは全件）。 */
    java.util.List<ComplianceDocumentDeliveryDto> listMyDocuments(Long engineerId);

    /** 本人の明示書PDF（#1091）。他人の交付行・本人向けでない種別は404。 */
    byte[] downloadMyDocument(Long engineerId, Long deliveryId);

    /** 本人の明示書は本人だけ（管理者・HRは全件）。 */
    byte[] downloadHiringTreatmentStatement(Long engineerId, Long deliveryId);
}
