package com.ses.dto.bporder;

import com.ses.dto.form.IssuerSnapshot;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * BP注文書の発行時点snapshot（#827）。t_bp_order.content_snapshot_json にJSONで固定し、
 * PDFはこの内容だけから描く。顧客名・売単価・粗利は一切入れない。
 *
 * @param contractDate       委託日（未定ならNULLで、未定事項として印字する。見出しの
 *                           発行日（orderDate）とは別項目として書面に明示する）
 * @param paymentRuleText    支払期日の文（例: 作業月の1か月後の30日（例: 2026年5月分 → 2026年6月30日））。
 *                           支払条件が未定の場合はNULLで、未定事項として印字する
 * @param firstPaymentDueDate 最初の作業月に対する具体的な支払期日（支払条件が未定ならNULL）
 * @param inspectionRuleText 検査完了期日の文（具体日。未定ならNULL）
 * @param overUnitPrice      超過単価（委託料÷精算上限、円未満切捨て。精算幅が無ければNULL）
 * @param underUnitPrice     控除単価（委託料÷精算下限、円未満切捨て。精算幅が無ければNULL）
 * @param basicContractText  基本契約の明示（BP会社の基本契約名・締結日から発行時点で
 *                           組み立てて固定する「○年○月○日付 ○○に基づく」。未登録はNULL）
 */
public record BpOrderSnapshot(
        String orderNo,
        Integer versionNo,
        LocalDate orderDate,
        LocalDate contractDate,
        String bpCompanyName,
        String bpRepresentative,
        String bpAddress,
        String engineerName,
        String jobDescription,
        String workLocation,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal monthlyAmount,
        BigDecimal settlementMin,
        BigDecimal settlementMax,
        BigDecimal overUnitPrice,
        BigDecimal underUnitPrice,
        String fractionRule,
        LocalDate inspectionDueDate,
        String inspectionRuleText,
        String paymentRuleText,
        LocalDate firstPaymentDueDate,
        String paymentMethodText,
        String feeBearerText,
        String contractType,
        String basicContractText,
        String remarks,
        List<BpOrderIssueRequest.UndecidedItem> undecidedItems,
        IssuerSnapshot issuer) {
}
