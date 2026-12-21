package com.ses.service;

import com.ses.dto.bporder.BpOrderDto;
import com.ses.dto.bporder.BpOrderIssueRequest;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * BP注文書（#827）。
 *
 * <p>発行は発注コンプライアンス検査を通す。未定事項（理由+決定予定日）で補える
 * ERROR は書面に明示して発行でき、60日超過・手数料受注者負担・宛先不正・
 * 契約欠落は未定でも発行できない。補充版は同番号・版+1で旧版を置き換える。
 * PDF正本は文書台帳に置き、download は台帳から返す。</p>
 */
public interface BpOrderService {

    /** 注文書を発行する（既存版があれば補充版）。検査WARNINGは応答の warnings に出す。 */
    BpOrderDto issue(Long contractId, BpOrderIssueRequest request);

    /** 契約の注文書一覧（版降順）。 */
    List<BpOrderDto> listByContract(Long contractId);

    /** 注文書PDF（台帳正本）。DOWNLOAD交付で未交付なら交付日時を記録する。 */
    byte[] downloadPdf(Long orderId);

    /** BPポータル向け一覧（自社の最新版のみ）。 */
    List<BpOrderDto> portalList(Long bpCompanyId);

    /** BPポータル向けPDF。他BPの注文書は404。 */
    byte[] portalDownloadPdf(Long orderId, Long bpCompanyId);

    /** ポータル受領（最新版のみ。受領済みへの再受領は冪等に既存を返す）。 */
    BpOrderDto acknowledge(Long orderId, Long bpCompanyId, Long portalUserId);

    /** 注文請書PDF uploadによる受領（台帳INCOMING登録。受領済みは409）。 */
    BpOrderDto uploadAcknowledgement(Long orderId, Long bpCompanyId, Long portalUserId, MultipartFile file);

    /** 最新版の受領日時（契約詳細表示用。未発行・未受領は空）。 */
    Optional<LocalDateTime> latestAcknowledgedAt(Long contractId);
}
