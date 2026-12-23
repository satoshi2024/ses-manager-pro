package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Quotation;
import com.ses.mapper.QuotationMapper;
import com.ses.service.QuotationService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

/** 見積提出/受注を承認engineへ接続するadapter。確定処理は既存QuotationServiceへ一度だけ委譲する。 */
@Component
public class QuotationApprovalAdapter implements ApprovalTargetAdapter {
    private final QuotationMapper mapper;
    private final QuotationService service;
    private final ObjectMapper objectMapper;
    private final ApprovalOrganizationResolver organizationResolver;

    public QuotationApprovalAdapter(QuotationMapper mapper, QuotationService service, ObjectMapper objectMapper,
                                    ApprovalOrganizationResolver organizationResolver) {
        this.mapper = mapper;
        this.service = service;
        this.objectMapper = objectMapper;
        this.organizationResolver = organizationResolver;
    }

    /** 見積明細（#825 金額snapshotは明細合計）。無い場合は親単価を使う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;

    @Override public String requestType() { return "quotation.submit"; }
    @Override public Set<String> supportedRequestTypes() { return Set.of("quotation.submit", "quotation.accept", "quotation.status"); }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        Quotation q = require(targetId);
        String status = ApprovalPayloads.text(command, "status");
        // 期限切れ（#634）・案件/要員未指定・遷移不可（#994）は申請の時点で止める。
        // 承認時に初めて失敗すると申請が承認待ちのまま残り、見積も編集できなくなる。
        QuotationService.assertNotExpired(q, status);
        service.validateStatusChange(targetId, status, Boolean.TRUE.equals(command.get("createDraft")));
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("operation", command.getOrDefault("operation", "status"));
        payload.put("status", status == null ? "" : status);
        payload.put("createDraft", Boolean.TRUE.equals(command.get("createDraft")));
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("status", Map.of("label", "見積ステータス", "before", q.getStatus() == null ? "" : q.getStatus(), "after", status == null ? "" : status));
        // 金額帯は月額税抜の明細合計を正とする（#825。明細が無い旧データは親単価）。
        BigDecimal amount = q.getUnitPrice();
        if (quotationLineMapper != null) {
            java.util.List<com.ses.entity.QuotationLine> lines =
                    quotationLineMapper.selectByQuotationId(q.getId());
            if (lines != null && !lines.isEmpty()) {
                amount = lines.stream()
                        .map(line -> line.getUnitPrice() == null
                                ? BigDecimal.ZERO : line.getUnitPrice())
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
            }
        }
        return new ApprovalSnapshot(version(q.getVersion()), amount, organizationResolver.forQuotation(q), payload, diff);
    }

    @Override
    public long currentVersion(Long targetId) {
        Quotation q = targetId == null ? null : mapper.selectByIdForUpdate(targetId);
        if (q == null) throw BusinessException.of(404, "error.scope.notFound");
        return version(q.getVersion());
    }

    @Override public void validateBeforeRequest(ApprovalSnapshot snapshot) { }

    // 申請作成と見積削除の競合で削除済み見積に pending 申請が残らないよう、
    // engine の insert 直前再検証（見積行ロック＋存在・version確認）を有効にする（#325 review）。
    @Override public boolean revalidateVersionOnRequest() { return true; }

    /**
     * 申請後に有効期限を過ぎた見積（#634）や、案件・要員が消えた見積（#994）。
     * versionは進まないため競合検知に掛からず、そのまま適用すると409で審査中のまま残る。
     * 適用前に conflict として終端させ、申請者が直して再申請できるようにする。
     * 失注は期限切れでも適用する。申請受付時点で検証済みの通常経路ではここに掛からない。
     */
    @Override
    public boolean conflictBeforeApply(ApprovalRequest request) {
        Quotation q = request == null || request.getTargetId() == null ? null
                : mapper.selectByIdForUpdate(request.getTargetId());
        if (q == null) {
            return false; // 存在確認は currentVersion 側で404にしている。
        }
        Map<String, Object> payload = ApprovalPayloads.read(objectMapper, request.getPayloadJson());
        String status = ApprovalPayloads.text(payload, "status");
        try {
            QuotationService.assertNotExpired(q, status);
            service.validateStatusChange(request.getTargetId(), status,
                    Boolean.TRUE.equals(payload.get("createDraft")));
            return false;
        } catch (BusinessException e) {
            return true;
        }
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        Map<String, Object> p = ApprovalPayloads.read(objectMapper, request.getPayloadJson());
        Long id = request.getTargetId();
        String status = ApprovalPayloads.text(p, "status");
        if (status != null && !status.isBlank()) service.changeStatus(id, status);
        if (Boolean.TRUE.equals(p.get("createDraft"))) service.createDraftFromQuotation(id);
    }

    private Quotation require(Long id) {
        // snapshot 時点で見積行ロックを取る。呼出元（ApprovalTargetAdapterRegistry）の
        // transaction 内で申請 insert まで保持されるため、削除側（見積行ロック→承認待ち確認）と
        // 直列化され、削除済み見積に pending 申請が残らない（#325 review）。
        // lock順は 見積行 → approval_request insert で、削除側の 見積行 → 承認待ち件数確認と同順。
        Quotation q = id == null ? null : mapper.selectByIdForUpdate(id);
        if (q == null) throw BusinessException.of(404, "error.scope.notFound");
        return q;
    }

    private long version(Integer version) { return version == null ? 0L : version.longValue(); }
}
