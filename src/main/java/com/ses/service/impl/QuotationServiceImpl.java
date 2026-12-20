package com.ses.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.Quotation;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.service.ContractService;
import com.ses.service.QuotationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;

/**
 * 見積サービス実装。
 */
@Slf4j
@Service
public class QuotationServiceImpl extends ServiceImpl<QuotationMapper, Quotation> implements QuotationService {

    // 状態遷移の唯一の権威。フロントの STATUS_TRANSITIONS(quotation.js)はこの複製であり、変更時は両方追随すること。
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "下書き", Set.of("提出済"),
            "提出済", Set.of("受注", "失注"),
            "受注", Set.of(),
            "失注", Set.of());

    // 受注/失注後は編集不可（備考のみ許可）。
    private static final Set<String> CLOSED = Set.of("受注", "失注");

    @Autowired
    private CustomerMapper customerMapper;

    /** 発行法人プロフィール（#823）。テストslice等で無い場合は凍結しない。 */
    @Autowired(required = false)
    private com.ses.service.IssuerProfileService issuerProfileService;

    @Autowired
    private ProjectMapper projectMapper;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private com.ses.mapper.ApprovalRequestMapper approvalRequestMapper;

    @Autowired
    private com.ses.mapper.ContractMapper contractMapper;

    @Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
            portalNotificationServiceProvider;

    // ContractServiceImpl も QuotationMapperではないがドラフトはContract側で生成。循環回避のため Lazy。
    @Autowired
    @Lazy
    private ContractService contractService;

    @Override
    public String generateQuotationNo(LocalDate baseDate) {
        String monthStr = baseDate.format(DateTimeFormatter.ofPattern("yyyyMM"));
        String prefix = "Q-" + monthStr + "-";
        String maxNo = baseMapper.selectMaxQuotationNoIncludingDeleted(prefix);
        if (maxNo == null) {
            return prefix + "0001";
        }
        int seq = Integer.parseInt(maxNo.substring(prefix.length()));
        return String.format("%s%04d", prefix, seq + 1);
    }

    private void validate(Quotation q) {
        Customer customer = customerMapper.selectById(q.getCustomerId());
        if (customer == null) {
            throw BusinessException.of("error.quotation.customerNotFound");
        }
        if (q.getProjectId() != null) {
            Project project = projectMapper.selectById(q.getProjectId());
            if (project == null) {
                throw BusinessException.of("error.quotation.projectNotFound");
            }
            if (!q.getCustomerId().equals(project.getCustomerId())) {
                throw BusinessException.of("error.quotation.projectCustomerMismatch");
            }
        }
        if (q.getUnitPrice() == null || q.getUnitPrice().signum() < 0) {
            throw BusinessException.of("error.quotation.unitPriceInvalid");
        }
        if (q.getSettlementHoursMin() != null && q.getSettlementHoursMax() != null
                && q.getSettlementHoursMin().compareTo(q.getSettlementHoursMax()) > 0) {
            throw BusinessException.of("error.quotation.settlementRangeInvalid");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveWithBusinessRules(Quotation q) {
        validate(q);
        // 全登録経路を下書き開始に固定する（内部経路からの受注等の状態注入を防ぐ / R3R-26）。
        q.setStatus("下書き");
        LocalDate baseDate = LocalDate.now();
        final int maxAttempts = 3;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            q.setQuotationNo(generateQuotationNo(baseDate));
            try {
                baseMapper.insert(q);
                return;
            } catch (DuplicateKeyException e) {
                // 同時採番の衝突。次のループで最新の最大値から再採番する。
            }
        }
        throw BusinessException.of("error.quotation.numberGenerateFailed");
    }

    /**
     * 承認待ち（requested/in_review）の申請がある見積は編集・削除・備考追記を拒否する（#325）。
     * 申請時snapshotの金額と見積の現在値が食い違ったまま承認されるのを防ぐ。
     * 差戻し・競合は修正して再申請する状態なので対象外。呼出元は見積行ロック内で呼ぶこと。
     */
    private void assertNotApprovalPending(Long id) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (approvalRequestMapper.countPendingByTarget(tenantId, "QUOTATION", id) > 0) {
            throw BusinessException.of(409, "error.quotation.approvalPending");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWithBusinessRules(Quotation q) {
        // 行ロックで状態遷移と直列化し、終端化後に金額等を上書きされないようにする（R3R-25）。
        Quotation current = this.baseMapper.selectByIdForUpdate(q.getId());
        if (current == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        // 受注/失注後は通常updateを拒否する（備考追記は専用APIへ / R3R-24）。
        if (CLOSED.contains(current.getStatus())) {
            throw BusinessException.of(400, "error.quotation.terminalUpdate");
        }
        assertNotApprovalPending(q.getId());
        // 未送信の任意項目は既存値を保持する（明示的に空にした項目だけ NULL 保存）。
        java.util.Set<String> present = q.getPresentAlwaysFields();
        if (q.getProjectId() == null && !present.contains("projectId")) q.setProjectId(current.getProjectId());
        if (q.getEngineerId() == null && !present.contains("engineerId")) q.setEngineerId(current.getEngineerId());
        if (q.getSettlementHoursMin() == null && !present.contains("settlementHoursMin")) q.setSettlementHoursMin(current.getSettlementHoursMin());
        if (q.getSettlementHoursMax() == null && !present.contains("settlementHoursMax")) q.setSettlementHoursMax(current.getSettlementHoursMax());
        if (q.getValidUntil() == null && !present.contains("validUntil")) q.setValidUntil(current.getValidUntil());
        if (q.getRemarks() == null && !present.contains("remarks")) q.setRemarks(current.getRemarks());
        validate(q);
        // 採番・ステータスは更新経路では変更しない。
        q.setQuotationNo(null);
        q.setStatus(null);
        // 行ロックで読んだversionを渡し、楽観ロックでversionを進める（#325）。
        // version未設定のまま更新すると承認engineの対象version再検証が
        // 編集を検知できず、申請時snapshotと食い違う値のまま承認が通ってしまう。
        q.setVersion(current.getVersion());
        this.updateById(q);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStatus(Long id, String newStatus) {
        // 行ロックで並行遷移を直列化する（提出済→受注/失注の同時要求を片方のみ成功させる / R3R-25）。
        Quotation q = this.baseMapper.selectByIdForUpdate(id);
        if (q == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        if (!ALLOWED.getOrDefault(q.getStatus(), Set.of()).contains(newStatus)) {
            throw BusinessException.of("error.quotation.statusTransitionInvalid", q.getStatus(), newStatus);
        }
        QuotationService.assertNotExpired(q, newStatus);
        // 提出時点で発行者snapshotを凍結する（#823）。下書きの間は最新プロフィールで出す。
        if ("提出済".equals(newStatus) && q.getIssuerSnapshotJson() == null
                && issuerProfileService != null) {
            Customer customer = customerMapper.selectById(q.getCustomerId());
            Long legalEntityId = customer != null ? customer.getLegalEntityId() : null;
            com.ses.dto.form.IssuerSnapshot issuer =
                    issuerProfileService.resolve(legalEntityId, "QUOTATION");
            if (issuer != null) {
                q.setIssuerSnapshotJson(issuerProfileService.toJson(issuer));
            }
        }
        if ("受注".equals(newStatus)) {
            if (q.getEngineerId() == null) {
                throw BusinessException.of(409, "error.quotation.engineerRequired");
            }
            if (q.getProjectId() == null) {
                throw BusinessException.of(409, "error.quotation.projectRequired");
            }
            if (engineerMapper.selectById(q.getEngineerId()) == null) {
                throw BusinessException.of(404, "error.engineer.notFound");
            }
            if (projectMapper.selectById(q.getProjectId()) == null) {
                throw BusinessException.of(404, "error.project.notFound");
            }
        }
        q.setStatus(newStatus);
        this.updateById(q);
        // R4.1: 見積の公開（提出済）を顧客portal組織へ通知（失敗は業務を妨げない）
        if ("提出済".equals(newStatus) && q.getCustomerId() != null) {
            com.ses.service.portal.PortalNotificationService notification =
                    portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
            if (notification != null) {
                try {
                    notification.notifyCustomerOrganization(q.getCustomerId(), "DOCUMENT_PUBLISHED_QUOTATION",
                            "portal.notification.documentPublishedQuotation.subject",
                            "portal.notification.documentPublishedQuotation.body",
                            new Object[]{q.getQuotationNo()}, "/portal/customer");
                } catch (RuntimeException e) {
                    log.warn("portal通知失敗: type=DOCUMENT_PUBLISHED_QUOTATION id={} error={}", id, e.getMessage());
                }
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void appendRemark(Long id, String additional) {
        // 行ロック内で最新値へ追記し、並行追記の後勝ちによる履歴喪失を防ぐ（R3R-24）。
        Quotation q = this.baseMapper.selectByIdForUpdate(id);
        if (q == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        // 備考追記もversionを進め承認を競合させるため、承認待ち中は拒否する（#325）。
        assertNotApprovalPending(id);
        String current = q.getRemarks();
        String merged = (current == null || current.isEmpty())
                ? additional : current + "\n" + additional;
        // 任意項目が updateStrategy=ALWAYS のため、idと備考だけの部分更新だと他項目をNULLで上書きしてしまう。
        // 行ロックで読み込んだ全行に対して備考だけを差し替えて更新する（#180）。
        q.setRemarks(merged);
        this.updateById(q);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(Serializable id) {
        // 行ロック内で状態・承認待ちを判定し、申請と削除の競合で対象が消えないようにする（#325）。
        Quotation q = id instanceof Long longId ? this.baseMapper.selectByIdForUpdate(longId) : this.getById(id);
        if (q != null && !"下書き".equals(q.getStatus())) {
            throw BusinessException.of("error.quotation.deleteNonDraft");
        }
        if (q != null) {
            assertNotApprovalPending(q.getId());
        }
        return super.removeById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Contract createDraftFromQuotation(Long quotationId) {
        Quotation q = this.baseMapper.selectByIdForUpdate(quotationId);
        if (q == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        if (!"受注".equals(q.getStatus())) {
            throw BusinessException.of(409, "error.quotation.notAccepted");
        }
        return contractService.createDraftFromQuotation(q);
    }

    @Override
    public java.util.Set<Long> quotationIdsWithContract(java.util.Collection<Long> quotationIds) {
        if (quotationIds == null || quotationIds.isEmpty()) {
            return java.util.Set.of();
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        return new java.util.HashSet<>(contractMapper.selectQuotationIdsWithContractForTenant(tenantId, quotationIds));
    }
}
