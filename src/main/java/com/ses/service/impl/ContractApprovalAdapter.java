package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ContractService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.billing.ContractPriceResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

/** 契約稼動化/単価改定を承認engineへ接続するadapter。 */
@Component
public class ContractApprovalAdapter implements ApprovalTargetAdapter {
    private final ContractMapper mapper;
    private final ContractService service;
    private final ObjectMapper objectMapper;
    private final ApprovalOrganizationResolver organizationResolver;
    private final ContractPriceResolver priceResolver;

    @Autowired
    public ContractApprovalAdapter(ContractMapper mapper, ContractService service, ObjectMapper objectMapper,
                                   ApprovalOrganizationResolver organizationResolver,
                                   ContractPriceResolver priceResolver) {
        this.mapper = mapper;
        this.service = service;
        this.objectMapper = objectMapper;
        this.organizationResolver = organizationResolver;
        this.priceResolver = priceResolver;
    }

    /** 既存の直接テストconstructorを維持する（単価履歴未配線sliceでは現在単価を使う）。 */
    public ContractApprovalAdapter(ContractMapper mapper, ContractService service, ObjectMapper objectMapper,
                                   ApprovalOrganizationResolver organizationResolver) {
        this(mapper, service, objectMapper, organizationResolver, null);
    }
    @Override public String requestType() { return "contract.activate"; }
    @Override public Set<String> supportedRequestTypes() { return Set.of("contract.activate", "contract.revisePrice", "contract.status"); }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        Contract c = require(targetId);
        String operation = String.valueOf(command.getOrDefault("operation", "status"));
        BigDecimal amount = c.getSellingPrice();
        if ("revisePrice".equals(operation)) {
            BigDecimal next = ApprovalPayloads.decimal(command, "sellingPrice");
            BigDecimal before = priceBeforeRevision(c, command).getSellingPrice();
            amount = next == null || before == null ? null : next.subtract(before).abs();
        }
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        // ApprovalSnapshot は対象IDを持たないため、validateBeforeRequest が契約を
        // 引けるよう snapshot 生成時点の対象IDを載せる（クライアント指定値は使わない）。
        payload.put("contractId", targetId);
        payload.put("operation", operation); payload.put("status", command.getOrDefault("status", ""));
        payload.put("sellingPrice", command.getOrDefault("sellingPrice", "")); payload.put("costPrice", command.getOrDefault("costPrice", ""));
        payload.put("applyFromMonth", command.getOrDefault("applyFromMonth", "")); payload.put("reason", command.getOrDefault("reason", ""));
        payload.put("cancelDate", command.getOrDefault("cancelDate", ""));
        // 対象が後で消えても一覧・詳細で契約番号を出せるよう申請時の番号を残す（#617）。
        payload.put("contractNo", c.getContractNo() == null ? "" : c.getContractNo());
        return new ApprovalSnapshot(version(c.getVersion()), amount, organizationResolver.forContract(c), payload,
                diff(c, operation, command));
    }

    /**
     * 承認者が申請内容そのものを見て判断できる差分（#615）。
     * 以前は操作名（{@code status}/{@code revisePrice}）を変更後に出していたため、
     * 新しい状態・単価・解約日がpayloadにしか無く画面に出なかった。
     * 単価改定の変更前は適用開始月に有効な単価（同月・それ以前の既存改定履歴を含む）。
     * 契約の現在単価で出すと、未来の改定が既にある月の再改定で差分が実際と食い違う。原価は表示側の
     * field masking（{@code cost}）で原価閲覧権限が無い承認者には値が出ない。
     */
    private Map<String, Object> diff(Contract c, String operation, Map<String, Object> command) {
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        if ("revisePrice".equals(operation)) {
            ContractPriceResolver.ResolvedPrice before = priceBeforeRevision(c, command);
            diff.put("sellingPrice", ApprovalPayloads.diff("売上単価", before.getSellingPrice(),
                    ApprovalPayloads.decimalOrNull(command, "sellingPrice")));
            diff.put("costPrice", ApprovalPayloads.diff("原価単価", before.getCostPrice(),
                    ApprovalPayloads.decimalOrNull(command, "costPrice")));
            diff.put("applyFromMonth", ApprovalPayloads.diff("適用開始月", "",
                    ApprovalPayloads.displayText(command, "applyFromMonth")));
            String reason = ApprovalPayloads.displayText(command, "reason");
            if (!reason.isEmpty()) {
                diff.put("reason", ApprovalPayloads.diff("理由", "", reason));
            }
            return diff;
        }
        String nextStatus = ApprovalPayloads.displayText(command, "status");
        diff.put("status", ApprovalPayloads.diff("契約状態", c.getStatus(), nextStatus));
        String cancelDate = ApprovalPayloads.displayText(command, "cancelDate");
        // 適用側（ContractServiceImpl.changeStatus）は解約で解約日を、終了で
        // 実終了日（明示日、無ければ承認日と元の終了日の早い方）を end_date へ
        // 書く（#768）。稼動開始に日付が付いてきても終了日は変わらないため出さない。
        // 満了どおりの終了（元の終了日が既に過ぎ、日付未指定）は終了日が
        // 変わらないため、変わるかのように差分へ出さない。
        if ("解約".equals(nextStatus) && !cancelDate.isEmpty()) {
            diff.put("cancelDate", ApprovalPayloads.diff("解約日",
                    c.getEndDate() == null ? "" : c.getEndDate().toString(), cancelDate));
        } else if ("終了".equals(nextStatus)
                && (!cancelDate.isEmpty()
                        ? c.getEndDate() == null || !cancelDate.equals(c.getEndDate().toString())
                        : c.getEndDate() == null
                                || c.getEndDate().isAfter(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"))))) {
            // 未指定の終了は承認日（業務日）と元の終了日の早い方が終了日になる。
            diff.put("cancelDate", ApprovalPayloads.diff("終了日",
                    c.getEndDate() == null ? "" : c.getEndDate().toString(),
                    cancelDate.isEmpty() ? ApprovalPayloads.UNSPECIFIED_APPROVAL_DATE : cancelDate));
        }
        return diff;
    }

    /**
     * 適用開始月に有効な単価。同月の既存改定履歴があればその行、それ以前の履歴が
     * あれば直近の行、無ければ契約の現在単価（{@link ContractPriceResolver}）。
     * 適用開始月が読めない入力は業務検査（validateBeforeRequest）が拒否するため、
     * ここでは現在単価で差分だけ組み立てて落とさない。
     */
    private ContractPriceResolver.ResolvedPrice priceBeforeRevision(Contract c, Map<String, Object> command) {
        String month = ApprovalPayloads.displayText(command, "applyFromMonth");
        if (priceResolver != null && !month.isEmpty()) {
            try {
                return priceResolver.resolve(c, java.time.YearMonth.parse(month));
            } catch (java.time.format.DateTimeParseException e) {
                // 形式不正は申請の業務検査で拒否される。
            }
        }
        return new ContractPriceResolver.ResolvedPrice(c.getSellingPrice(), c.getCostPrice(), false);
    }

    @Override
    public long currentVersion(Long targetId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Contract c = targetId == null ? null : mapper.selectByIdForUpdateForTenant(targetId, tenantId);
        if (c == null) throw BusinessException.of(404, "error.scope.notFound");
        return version(c.getVersion());
    }
    /**
     * 適用時と同じ業務検査を申請受付時に行う（#631）。条件を満たさない単価改定・解約は
     * その場でエラーにして申請を作らない。承認時の applyApproved も既存service経由で
     * 同じ検査を再実行するため、承認までの間の変更はそちらで弾かれる。
     */
    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        Map<String, Object> p = snapshot == null || snapshot.payload() == null ? Map.of() : snapshot.payload();
        Long contractId = ApprovalPayloads.longValue(p, "contractId");
        if (contractId == null) {
            throw BusinessException.of(409, "error.approval.invalidState");
        }
        if ("revisePrice".equals(ApprovalPayloads.text(p, "operation"))) {
            service.validatePriceRevision(contractId, ApprovalPayloads.text(p, "applyFromMonth"),
                    ApprovalPayloads.decimal(p, "sellingPrice"), ApprovalPayloads.decimal(p, "costPrice"));
            return;
        }
        service.validateStatusChange(contractId, ApprovalPayloads.text(p, "status"),
                parseDate(ApprovalPayloads.text(p, "cancelDate")));
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (request == null || request.getTargetId() == null
                || request.getTenantId() == null || !tenantId.equals(request.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        if (mapper.selectByIdForTenant(request.getTargetId(), tenantId) == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Map<String, Object> p = ApprovalPayloads.read(objectMapper, request.getPayloadJson());
        String op = ApprovalPayloads.text(p, "operation");
        if ("revisePrice".equals(op)) {
            service.revisePrice(request.getTargetId(), ApprovalPayloads.text(p, "applyFromMonth"),
                    ApprovalPayloads.decimal(p, "sellingPrice"), ApprovalPayloads.decimal(p, "costPrice"), ApprovalPayloads.text(p, "reason"));
            return;
        }
        service.changeStatus(request.getTargetId(), ApprovalPayloads.text(p, "status"),
                parseDate(ApprovalPayloads.text(p, "cancelDate")));
    }
    private Contract require(Long id) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // snapshot 時点で契約行ロックを取り、申請作成（呼出側 transaction の commit）まで
        // 保持する。版の取得・業務検査・申請 insert の間に契約が変わって、検査した状態と
        // snapshot の版がずれる競合を防ぐ（見積 adapter と同じ方針）。
        Contract c = id == null ? null : mapper.selectByIdForUpdateForTenant(id, tenantId);
        if (c == null) throw BusinessException.of(404, "error.scope.notFound");
        return c;
    }
    private java.time.LocalDate parseDate(String value) { return value == null || value.isBlank() ? null : java.time.LocalDate.parse(value); }
    private long version(Integer version) { return version == null ? 0L : version.longValue(); }
}
