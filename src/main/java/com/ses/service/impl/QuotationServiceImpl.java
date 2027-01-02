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

    /** 見積明細（#825）。テストslice等で無い場合は明細を永続化しない。 */
    @Autowired(required = false)
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;

    /** 宛名担当者（#825）。テストslice等で無い場合は存在・顧客一致の検証を省略する。 */
    @Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;

    /** 担当営業の在職・ロール判定（契約と同じ基準）。テストslice等で無い場合は省略する。 */
    @Autowired(required = false)
    private com.ses.service.EngineerSalesService engineerSalesService;

    /** 自社担当者（#825）。テストslice等で無い場合は存在検証を省略する。 */
    @Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
            portalNotificationServiceProvider;

    // ContractServiceImpl も QuotationMapperではないがドラフトはContract側で生成。循環回避のため Lazy。
    @Autowired
    @Lazy
    private ContractService contractService;

    /** 番号の採番（#1854）。テストslice等で無い場合は登録済みの最大値の次を使う。 */
    @Autowired(required = false)
    private DocumentNumberSequence documentNumberSequence;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String generateQuotationNo(LocalDate baseDate) {
        String monthStr = baseDate.format(DateTimeFormatter.ofPattern("yyyyMM"));
        String prefix = "Q-" + monthStr + "-";
        String maxNo = baseMapper.selectMaxQuotationNoIncludingDeleted(prefix);
        long max = maxNo == null ? 0 : Long.parseLong(maxNo.substring(prefix.length()));
        // #1854: 同時の登録でも番号が重ならないよう、月ごとの採番の行から受け取る
        long next = documentNumberSequence == null ? max + 1
                : documentNumberSequence.next(DocumentNumberSequence.QUOTATION, monthStr, max);
        return String.format("%s%04d", prefix, next);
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
        // ===== #825 取引条件・宛名・担当の検証 =====
        if (q.getContactId() != null && customerContactMapper != null) {
            com.ses.entity.CustomerContact contact = customerContactMapper.selectById(q.getContactId());
            if (contact == null) {
                throw BusinessException.of("error.quotation.contactNotFound");
            }
            if (!q.getCustomerId().equals(contact.getCustomerId())) {
                throw BusinessException.of("error.quotation.contactCustomerMismatch");
            }
        }
        if (q.getSalesUserId() != null && sysUserMapper != null
                && sysUserMapper.selectById(q.getSalesUserId()) == null) {
            throw BusinessException.of("error.quotation.salesUserNotFound");
        }
        if (q.getWorkPeriodFrom() != null && q.getWorkPeriodTo() != null
                && q.getWorkPeriodFrom().isAfter(q.getWorkPeriodTo())) {
            throw BusinessException.of("error.quotation.workPeriodInvalid");
        }
        if (q.getSettlementUnitMinutes() != null
                && (q.getSettlementUnitMinutes() < 1 || q.getSettlementUnitMinutes() > 1440)) {
            throw BusinessException.of("error.quotation.settlementUnitMinutesInvalid");
        }
        // 精算方式（#858 項目2）: 上下割・中間割・直接指定。未設定は上下割で保存し、未知値は400。
        com.ses.service.billing.SettlementMethod settlementMethod =
                com.ses.service.billing.SettlementMethod.parse(q.getSettlementMethod());
        if (settlementMethod == null) {
            throw BusinessException.of("error.quotation.settlementMethodInvalid");
        }
        q.setSettlementMethod(settlementMethod.value());
        q.setShowAgeGender(Integer.valueOf(1).equals(q.getShowAgeGender()) ? 1 : 0);
        q.setShowPeriodTotal(Integer.valueOf(1).equals(q.getShowPeriodTotal()) ? 1 : 0);
        q.setContractType(trimToNull(q.getContractType()));
        q.setRenewalNote(trimToNull(q.getRenewalNote()));
        q.setWorkLocation(trimToNull(q.getWorkLocation()));
        q.setRemoteNote(trimToNull(q.getRemoteNote()));
        q.setPaymentTerms(trimToNull(q.getPaymentTerms()));
        // 明細を正規化し、親項目を先頭行の写しにする（明細未送信は親から1行）。
        normalizeLines(q);
        if (q.getUnitPrice() == null || q.getUnitPrice().signum() < 0) {
            throw BusinessException.of("error.quotation.unitPriceInvalid");
        }
        if (q.getSettlementHoursMin() != null && q.getSettlementHoursMax() != null
                && q.getSettlementHoursMin().compareTo(q.getSettlementHoursMax()) > 0) {
            throw BusinessException.of("error.quotation.settlementRangeInvalid");
        }
    }

    private void assertSalesUserActive(Long salesUserId) {
        if (salesUserId != null && engineerSalesService != null
                && !engineerSalesService.isActiveSalesUser(salesUserId)) {
            throw BusinessException.of("error.quotation.salesUserNotFound");
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 明細の検証と正規化（#825）。
     * lines 送信時は明細が正（1件以上・単価0以上・精算下限<=上限・要員存在）で、
     * 親の engineerId/unitPrice/settlementHoursMin/Max は先頭行の写しにする。
     * lines 未送信（null）の旧クライアントは親項目から1行を再生成する。
     * 超過・控除単価は精算方式で算出して保存する（#858）。直接指定は手入力値が
     * 両方必須・正値で、そのまま保存する。他方式の手入力値は自動算出で上書きする。
     */
    private void normalizeLines(Quotation q) {
        java.util.List<com.ses.entity.QuotationLine> lines = q.getLines();
        if (lines == null) {
            com.ses.entity.QuotationLine line = new com.ses.entity.QuotationLine();
            line.setEngineerId(q.getEngineerId());
            line.setWorkDescription(q.getTitle());
            line.setUnitPrice(q.getUnitPrice());
            line.setSettlementMin(q.getSettlementHoursMin());
            line.setSettlementMax(q.getSettlementHoursMax());
            lines = new java.util.ArrayList<>(java.util.List.of(line));
            q.setLines(lines);
        }
        if (lines.isEmpty()) {
            throw BusinessException.of("error.quotation.lineRequired");
        }
        int lineNo = 1;
        for (com.ses.entity.QuotationLine line : lines) {
            if (line == null || line.getUnitPrice() == null || line.getUnitPrice().signum() < 0) {
                throw BusinessException.of("error.quotation.lineUnitPriceInvalid");
            }
            if ((line.getSettlementMin() != null && line.getSettlementMin().signum() < 0)
                    || (line.getSettlementMax() != null && line.getSettlementMax().signum() < 0)
                    || (line.getSettlementMin() != null && line.getSettlementMax() != null
                        && line.getSettlementMin().compareTo(line.getSettlementMax()) > 0)) {
                throw BusinessException.of("error.quotation.settlementRangeInvalid");
            }
            if (line.getEngineerId() != null && engineerMapper != null
                    && engineerMapper.selectById(line.getEngineerId()) == null) {
                throw BusinessException.of(404, "error.engineer.notFound");
            }
            line.setId(null);
            line.setQuotationId(q.getId());
            line.setLineNo(lineNo++);
            line.setWorkDescription(trimToNull(line.getWorkDescription()));
            line.setSkillSummary(trimToNull(line.getSkillSummary()));
            com.ses.service.billing.SettlementMethod method =
                    com.ses.service.billing.SettlementMethod.parseOrUpDown(q.getSettlementMethod());
            if (method == com.ses.service.billing.SettlementMethod.DIRECT) {
                if (!com.ses.service.billing.SettlementCalculator
                            .isValidDirectUnitPrice(line.getOverUnitPrice())
                        || !com.ses.service.billing.SettlementCalculator
                            .isValidDirectUnitPrice(line.getUnderUnitPrice())) {
                    throw BusinessException.of("error.quotation.directUnitPriceRequired");
                }
                // 直接指定値はそのまま保存する（見積・契約・請求で単価を一致させる）。
            } else {
                // 直接指定以外は送られた超過・控除単価を検証せず無視し、方式で算出し直す。
                // 単価0円明細は算出結果0を保存するため、再保存で保存値0が送られても拒否しない。
                line.setOverUnitPrice(com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                        line.getUnitPrice(), line.getSettlementMin(), line.getSettlementMax(),
                        method, null));
                line.setUnderUnitPrice(com.ses.service.billing.SettlementCalculator.underUnitPriceYen(
                        line.getUnitPrice(), line.getSettlementMin(), line.getSettlementMax(),
                        method, null));
            }
        }
        com.ses.entity.QuotationLine first = lines.get(0);
        q.setEngineerId(first.getEngineerId());
        q.setUnitPrice(first.getUnitPrice());
        q.setSettlementHoursMin(first.getSettlementMin());
        q.setSettlementHoursMax(first.getSettlementMax());
    }

    /** 明細を物理削除→再作成で差し替える（注文明細と同じ方式 / #825）。 */
    private void replaceLines(Quotation q) {
        if (quotationLineMapper == null || q.getId() == null || q.getLines() == null) {
            return;
        }
        quotationLineMapper.deletePhysicalByQuotationId(q.getId());
        for (com.ses.entity.QuotationLine line : q.getLines()) {
            line.setId(null);
            line.setQuotationId(q.getId());
            quotationLineMapper.insert(line);
        }
    }

    @Override
    public java.util.List<com.ses.entity.QuotationLine> listLines(Long quotationId) {
        if (quotationLineMapper == null || quotationId == null) {
            return java.util.List.of();
        }
        java.util.List<com.ses.entity.QuotationLine> lines =
                quotationLineMapper.selectByQuotationId(quotationId);
        return lines == null ? java.util.List.of() : lines;
    }

    @Override
    public java.util.Map<Long, java.math.BigDecimal> monthlyTotals(
            java.util.Collection<Long> quotationIds) {
        if (quotationLineMapper == null || quotationIds == null || quotationIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<Long, java.math.BigDecimal> totals = new java.util.HashMap<>();
        java.util.List<java.util.Map<String, Object>> rows =
                quotationLineMapper.selectTotalsByQuotationIds(quotationIds);
        if (rows != null) {
            for (java.util.Map<String, Object> row : rows) {
                // H2はaliasを大文字化するためキー名は大小を問わず読む。
                Object id = null;
                Object total = null;
                for (java.util.Map.Entry<String, Object> entry : row.entrySet()) {
                    if ("quotationId".equalsIgnoreCase(entry.getKey())) {
                        id = entry.getValue();
                    } else if ("total".equalsIgnoreCase(entry.getKey())) {
                        total = entry.getValue();
                    }
                }
                if (id instanceof Number number && total instanceof Number amount) {
                    totals.put(number.longValue(),
                            new java.math.BigDecimal(amount.toString()));
                }
            }
        }
        return totals;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveWithBusinessRules(Quotation q) {
        assertSalesUserActive(q.getSalesUserId());
        validate(q);
        // 全登録経路を下書き開始に固定する（内部経路からの受注等の状態注入を防ぐ / R3R-26）。
        q.setStatus("下書き");
        // 版はDB既定から始める（作成payloadのversion注入を受け付けない / #1691）。
        q.setVersion(null);
        // 発行日・宛名snapshotは提出済遷移／PDF生成で固定する項目。作成時の注入は受け付けない（#825）。
        q.setIssuedDate(null);
        q.setCustomerContactSnapshotJson(null);
        LocalDate baseDate = LocalDate.now();
        final int maxAttempts = 3;
        boolean inserted = false;
        for (int attempt = 0; attempt < maxAttempts && !inserted; attempt++) {
            q.setQuotationNo(generateQuotationNo(baseDate));
            try {
                baseMapper.insert(q);
                inserted = true;
            } catch (DuplicateKeyException e) {
                // 同時採番の衝突。次のループで最新の最大値から再採番する。
            }
        }
        if (!inserted) {
            throw BusinessException.of("error.quotation.numberGenerateFailed");
        }
        replaceLines(q);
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

    /**
     * 契約化済み明細の消失防止（#858 項目13）。
     * 明細差し替え（物理削除→再作成）で contract.quotation_line_id が
     * 削除済み明細を指す状態を作らないため、契約が結び付いた見積は
     * 明細を含む更新・削除を理由付き409で拒否する。論理削除した契約も
     * UNIQUE を占有し続けるため数える。テストslice等で mapper が無い場合は省略する。
     */
    private void assertNoContractedLines(Long quotationId) {
        if (contractMapper == null || quotationId == null) {
            return;
        }
        if (contractMapper.countByQuotationOrQuotationLine(quotationId) > 0) {
            throw BusinessException.of(409, "error.quotation.contractedLineImmutable");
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
        // 契約化済み明細がある見積は明細差し替えで参照先が消えるため先に理由付きで拒否する（#858 項目13）。
        assertNoContractedLines(q.getId());
        // 受注/失注後は通常updateを拒否する（備考追記は専用APIへ / R3R-24）。
        if (CLOSED.contains(current.getStatus())) {
            throw BusinessException.of(400, "error.quotation.terminalUpdate");
        }
        assertNotApprovalPending(q.getId());
        // #1691: 編集開始時の版を必須とし、行ロックの中で現在の版と照合する。
        // 明細は物理削除→再作成のため、古い画面の保存をここで止めないと
        // 先に保存した人の明細と見出しが黙って消える。
        if (q.getVersion() == null) {
            throw BusinessException.of(400, "error.common.optimisticLock");
        }
        if (!java.util.Objects.equals(q.getVersion(), current.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // 未送信の任意項目は既存値を保持する（明示的に空にした項目だけ NULL 保存）。
        java.util.Set<String> present = q.getPresentAlwaysFields();
        if (q.getProjectId() == null && !present.contains("projectId")) q.setProjectId(current.getProjectId());
        if (q.getEngineerId() == null && !present.contains("engineerId")) q.setEngineerId(current.getEngineerId());
        if (q.getSettlementHoursMin() == null && !present.contains("settlementHoursMin")) q.setSettlementHoursMin(current.getSettlementHoursMin());
        if (q.getSettlementHoursMax() == null && !present.contains("settlementHoursMax")) q.setSettlementHoursMax(current.getSettlementHoursMax());
        if (q.getValidUntil() == null && !present.contains("validUntil")) q.setValidUntil(current.getValidUntil());
        if (q.getRemarks() == null && !present.contains("remarks")) q.setRemarks(current.getRemarks());
        // #825 任意項目も未送信は既存値を保持する（明示 null だけ NULL 保存）。
        if (q.getContactId() == null && !present.contains("contactId")) q.setContactId(current.getContactId());
        if (q.getContractType() == null && !present.contains("contractType")) q.setContractType(current.getContractType());
        if (q.getWorkPeriodFrom() == null && !present.contains("workPeriodFrom")) q.setWorkPeriodFrom(current.getWorkPeriodFrom());
        if (q.getWorkPeriodTo() == null && !present.contains("workPeriodTo")) q.setWorkPeriodTo(current.getWorkPeriodTo());
        if (q.getRenewalNote() == null && !present.contains("renewalNote")) q.setRenewalNote(current.getRenewalNote());
        if (q.getWorkLocation() == null && !present.contains("workLocation")) q.setWorkLocation(current.getWorkLocation());
        if (q.getRemoteNote() == null && !present.contains("remoteNote")) q.setRemoteNote(current.getRemoteNote());
        if (q.getPaymentTerms() == null && !present.contains("paymentTerms")) q.setPaymentTerms(current.getPaymentTerms());
        if (q.getSettlementUnitMinutes() == null && !present.contains("settlementUnitMinutes")) q.setSettlementUnitMinutes(current.getSettlementUnitMinutes());
        if (q.getSalesUserId() == null && !present.contains("salesUserId")) q.setSalesUserId(current.getSalesUserId());
        // 明細未送信の更新では既存明細を保持する（親項目から1行へ潰さない）。
        // 親の要員・単価・精算幅が送られていれば先頭行だけ同期する。
        if (q.getLines() == null) {
            java.util.List<com.ses.entity.QuotationLine> existing = listLines(q.getId());
            if (!existing.isEmpty()) {
                com.ses.entity.QuotationLine first = existing.get(0);
                if (q.getEngineerId() != null) first.setEngineerId(q.getEngineerId());
                if (q.getUnitPrice() != null) first.setUnitPrice(q.getUnitPrice());
                if (present.contains("settlementHoursMin")) first.setSettlementMin(q.getSettlementHoursMin());
                if (present.contains("settlementHoursMax")) first.setSettlementMax(q.getSettlementHoursMax());
                q.setLines(existing);
            }
        }
        if (!java.util.Objects.equals(current.getSalesUserId(), q.getSalesUserId())) {
            assertSalesUserActive(q.getSalesUserId());
        }
        // 精算方式・印字フラグは未送信（null）なら既存値を保持する。
        if (q.getSettlementMethod() == null) q.setSettlementMethod(current.getSettlementMethod());
        if (q.getShowAgeGender() == null) q.setShowAgeGender(current.getShowAgeGender());
        if (q.getShowPeriodTotal() == null) q.setShowPeriodTotal(current.getShowPeriodTotal());
        validate(q);
        // 採番・ステータスは更新経路では変更しない。
        q.setQuotationNo(null);
        q.setStatus(null);
        // 発行日・宛名snapshotは固定後に編集しない（#825）。既存値をそのまま書き戻す。
        q.setIssuedDate(current.getIssuedDate());
        q.setCustomerContactSnapshotJson(current.getCustomerContactSnapshotJson());
        // 照合済みの版（=行ロックで読んだ現在の版）で楽観ロックを進める（#325/#1691）。
        // version未設定のまま更新すると承認engineの対象version再検証が
        // 編集を検知できず、申請時snapshotと食い違う値のまま承認が通ってしまう。
        q.setVersion(current.getVersion());
        if (!this.updateById(q)) {
            // 明細に触る前に止める（見出しだけ旧・明細だけ新の混在を作らない）。
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // 明細は物理削除→再作成で差し替える（#825。未送信時は親項目から再生成した1行）。
        replaceLines(q);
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
        if ("提出済".equals(newStatus)) {
            // 発行日は提出時点で固定する（未設定なら当日。以後不変 / #825）。
            if (q.getIssuedDate() == null) {
                q.setIssuedDate(LocalDate.now());
            }
            // 宛名snapshotを凍結する（contact優先、無ければ会社名+御中 / #825）。
            if (q.getCustomerContactSnapshotJson() == null && q.getCustomerId() != null) {
                Customer customer = customerMapper.selectById(q.getCustomerId());
                if (customer != null) {
                    q.setCustomerContactSnapshotJson(toJson(resolveAddressee(q, customer)));
                }
            }
        }
        if ("受注".equals(newStatus)) {
            assertAcceptable(q);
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

    /**
     * 受注の前提（全明細行の要員・案件の指定と実在）。承認適用時（changeStatus）と
     * 申請受付時（validateStatusChange）で同じ判定を使う（#994）。
     */
    private void assertAcceptable(Quotation q) {
        // 要員必須は明細行単位（#825）。明細が無い旧データは親の要員で判定する。
        java.util.List<com.ses.entity.QuotationLine> lines = listLines(q.getId());
        if (lines.isEmpty()) {
            if (q.getEngineerId() == null) {
                throw BusinessException.of(409, "error.quotation.engineerRequired");
            }
            if (engineerMapper != null && engineerMapper.selectById(q.getEngineerId()) == null) {
                throw BusinessException.of(404, "error.engineer.notFound");
            }
        } else {
            for (com.ses.entity.QuotationLine line : lines) {
                if (line.getEngineerId() == null) {
                    throw BusinessException.of(409, "error.quotation.engineerRequired");
                }
                if (engineerMapper != null
                        && engineerMapper.selectById(line.getEngineerId()) == null) {
                    throw BusinessException.of(404, "error.engineer.notFound");
                }
            }
        }
        if (q.getProjectId() == null) {
            throw BusinessException.of(409, "error.quotation.projectRequired");
        }
        if (projectMapper.selectById(q.getProjectId()) == null) {
            throw BusinessException.of(404, "error.project.notFound");
        }
    }

    @Override
    public void validateStatusChange(Long id, String newStatus, boolean createDraft) {
        // 申請受付は snapshot の見積行ロック内で呼ばれる。ここでも行ロックで読み、
        // 承認適用時と同じ前提（遷移可否・期限・受注の要員/案件）を先に検証する（#994）。
        Quotation q = this.baseMapper.selectByIdForUpdate(id);
        if (q == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        boolean statusChange = newStatus != null && !newStatus.isBlank();
        if (statusChange) {
            if (!ALLOWED.getOrDefault(q.getStatus(), Set.of()).contains(newStatus)) {
                throw BusinessException.of("error.quotation.statusTransitionInvalid", q.getStatus(), newStatus);
            }
            QuotationService.assertNotExpired(q, newStatus);
            if ("受注".equals(newStatus)) {
                assertAcceptable(q);
            }
        }
        if (createDraft) {
            // ドラフト生成は受注済みか、同じ申請で受注へ遷移する場合だけ受け付ける。
            // それ以外は承認適用時に notAccepted で止まり申請が残るため、受付時点で拒否する。
            if (!statusChange && !"受注".equals(q.getStatus())) {
                throw BusinessException.of(409, "error.quotation.notAccepted");
            }
            if (statusChange && !"受注".equals(newStatus)) {
                throw BusinessException.of(409, "error.quotation.notAccepted");
            }
            if (!statusChange) {
                assertAcceptable(q);
            }
        }
    }

    /** 宛名snapshotの組み立て（#825。contact優先、無ければ会社名のみ＝御中）。 */
    private com.ses.dto.form.AddresseeSnapshot resolveAddressee(Quotation q, Customer customer) {
        if (q.getContactId() != null && customerContactMapper != null) {
            com.ses.entity.CustomerContact contact = customerContactMapper.selectById(q.getContactId());
            if (contact != null && q.getCustomerId() != null
                    && q.getCustomerId().equals(contact.getCustomerId())
                    && contact.getName() != null && !contact.getName().isBlank()) {
                return new com.ses.dto.form.AddresseeSnapshot(customer.getCompanyName(),
                        contact.getDepartment(), contact.getName(), null, customer.getAddress());
            }
        }
        return new com.ses.dto.form.AddresseeSnapshot(customer.getCompanyName(),
                null, null, null, customer.getAddress());
    }

    private static String toJson(Object value) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("snapshotのJSON化に失敗しました", e);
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
        if (q != null) {
            // 契約化済み明細がある見積は削除不可（#858 項目13）。
            assertNoContractedLines(q.getId());
        }
        if (q != null && !"下書き".equals(q.getStatus())) {
            throw BusinessException.of("error.quotation.deleteNonDraft");
        }
        if (q != null) {
            assertNotApprovalPending(q.getId());
            // 明細も一緒に消す（物理削除。見積自体は論理削除 / #825）。
            if (quotationLineMapper != null) {
                quotationLineMapper.deletePhysicalByQuotationId(q.getId());
            }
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
