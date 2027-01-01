package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.ContractService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.EngineerStatusService;
import com.ses.service.security.ScopeChangeInvalidator;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import com.ses.entity.WorkRecord;

/**
 * 契約サービス実装
 */
@Service
@RequiredArgsConstructor
public class ContractServiceImpl extends ServiceImpl<ContractMapper, Contract> implements ContractService {

    /** 契約ID取得も必ず認証済みtenantのownership SQLを通す。 */
    @Override
    public Contract getById(java.io.Serializable id) {
        if (id == null) {
            return null;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return baseMapper.selectByIdForTenant(Long.valueOf(id.toString()), tenantId);
    }

    // 状態遷移の唯一の権威。フロントの STATUS_TRANSITIONS(contract.js)はこの複製であり、変更時は両方追随すること。
    private static final Map<String, Set<String>> ALLOWED_STATUS_TRANSITIONS = Map.of(
            "準備中", Set.of("稼動中", "解約"),
            "稼動中", Set.of("終了", "解約"),
            "終了", Set.of(),
            "解約", Set.of());

    /** BP要員に所属BPが無いことを示す finding code（#984）。 */
    private static final String MISSING_BP_AFFILIATION = "MISSING_BP_AFFILIATION";
    /** 所属はあるが判定日を覆っていないことを示す finding code（#1659 横掃）。 */
    private static final String BP_AFFILIATION_NOT_EFFECTIVE = "BP_AFFILIATION_NOT_EFFECTIVE";

    private final EngineerStatusService engineerStatusService;
    private final WorkRecordMapper workRecordMapper;
    private final ProjectMapper projectMapper;
    private final com.ses.mapper.CustomerMapper customerMapper;
    private final com.ses.mapper.EngineerMapper engineerMapper;
    private final com.ses.mapper.ProjectPositionMapper positionMapper;
    private final com.ses.service.EngineerSalesService engineerSalesService;
    private final com.ses.mapper.ContractPriceHistoryMapper priceHistoryMapper;
    private final com.ses.service.compliance.LaborComplianceService laborComplianceService;
    private final com.ses.service.AuditLogService auditLogService;
    private final com.ses.service.BpComplianceService bpComplianceService;
    private final com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService;
    private final com.ses.service.staffing.StaffingContractSyncService staffingSync;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** DataScope invalidation。既存テストスライス（手動構築）互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScopeChangeInvalidator scopeChangeInvalidator;

    /** 見積明細（#825 行ごとの契約生成）。無い場合は従来の単行経路で生成する。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;

    /** 休職中の新規契約除外（#1160）。未配線の単体テストでは判定を省く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.lifecycle.EngineerOnLeaveResolver onLeaveResolver;

    /** 派遣の記録（#1022）。記録のある契約の削除を止める。手動構築の試験互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.DispatchRecordService dispatchRecordService;

    /** 派遣先待遇情報の保存期限（#1026）。手動構築の試験互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.compliance.ClientTreatmentInfoRetentionService treatmentInfoRetentionService;

    /** 契約削除時に指摘を閉じる（#1223）。手動構築の試験互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ComplianceFindingMapper complianceFindingMapper;

    /** 契約書（CONTRACT）の保存期限延長（#1470）。相互参照を避けるため使うときに取り出す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    /** 契約の終了日を書き換えたら、受領済みの派遣先待遇情報と契約書の保存期限も延ばす。 */
    private void extendTreatmentInfoRetention(Long contractId, LocalDate endDate) {
        if (treatmentInfoRetentionService != null) {
            treatmentInfoRetentionService.extendForContractEnd(requireTenant(), contractId, endDate);
        }
        // 契約書の期限は契約終了日＋10年で確定するため、終了日の延長に追随させる
        // （延ばす方向だけ。PR #1486 review 中1）。
        if (documentServiceProvider != null) {
            com.ses.service.DocumentService documentService = documentServiceProvider.getIfAvailable();
            if (documentService != null) {
                documentService.extendContractDocumentRetention(requireTenant(), contractId);
            }
        }
    }

    /** generic saveも通常の契約作成境界へ束縛する。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Contract entity) {
        if (entity == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        validate(entity);
        boolean saved = super.save(entity);
        if (saved) {
            invalidateScope();
        }
        return saved;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(Contract entity) {
        if (entity == null || entity.getId() == null) {
            throw BusinessException.of(404, "error.contract.notFound");
        }
        Contract old = baseMapper.selectByIdForUpdate(entity.getId());
        if (old == null) throw BusinessException.of(404, "error.contract.notFound");
        validate(entity, old);
        boolean updated = super.updateById(entity);
        if (updated) {
            extendTreatmentInfoRetention(entity.getId(), entity.getEndDate());
        }
        return updated;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.ai.AiOutcomeService> aiOutcomeService;

    /** 契約の削除で残った申請を取り下げる（#1751）。承認側が契約を参照するため、使うときに取り出す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.approval.ApprovalEngineService> approvalEngineProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(Serializable id) {
        String tenantId = requireTenant();
        Long contractId = Long.valueOf(id.toString());
        // 終わっていない申請を一緒に取り下げる（#1751）。この後の検査で止まれば、取下げもまとめて戻る。
        com.ses.service.approval.ApprovalEngineService approvalEngine = approvalEngineProvider == null
                ? null : approvalEngineProvider.getIfAvailable();
        if (approvalEngine != null) {
            approvalEngine.withdrawForDeletedTarget("CONTRACT", contractId,
                    com.ses.common.util.SecurityUtils.currentUserId());
        }
        Contract target = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (target == null) return false;
        // 論理削除も法人境界を越えて実行できないよう、削除前に関連graphを再認可する。
        validateLegalEntityRelations(target, target);
        if ("稼動中".equals(target.getStatus())) {
            throw BusinessException.of("error.contract.activeDelete");
        }
        long workRecords = workRecordMapper.countByContractIdForTenant(contractId, tenantId);
        if (workRecords > 0) {
            throw BusinessException.of("error.contract.hasWorkRecord");
        }
        // 派遣の記録（苦情・教育訓練・相談・雇用安定措置）がある契約は消せない（#1022）。
        // 取消済みの行も数える。やめた派遣は「解約」にしてもらう。
        if (dispatchRecordService != null
                && dispatchRecordService.hasAnyRecordForContract(contractId, tenantId)) {
            throw BusinessException.of(409, "dispatchRecord.error.hasRecords");
        }
        int deleted = this.baseMapper.deleteByIdForTenant(contractId, tenantId, versionOf(target));
        if (deleted != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        boolean removed = true;
        // 削除した契約の指摘を閉じる（#1223）。残すと期限通知が開けない契約のお知らせを出し続ける。
        // 例外承認中も含め、解決済み以外をすべて閉じる。
        if (complianceFindingMapper != null) {
            complianceFindingMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.ses.entity.ComplianceFinding>()
                            // 契約IDはtenantを跨いで一意。finding側tenant表記の揺れで閉じ漏らさないよう契約IDだけで引く。
                            .eq(com.ses.entity.ComplianceFinding::getContractId, contractId)
                            .ne(com.ses.entity.ComplianceFinding::getStatus,
                                    com.ses.service.compliance.ComplianceFindingStore.STATUS_RESOLVED)
                            .set(com.ses.entity.ComplianceFinding::getStatus,
                                    com.ses.service.compliance.ComplianceFindingStore.STATUS_RESOLVED)
                            .set(com.ses.entity.ComplianceFinding::getResolutionNote,
                                    "契約が削除されたため自動解消"));
        }
        // 契約削除後、要員が稼働中契約を持たなくなった場合は Bench に戻す
        // （releaseIfIdle は承認済み・稼働中以外の契約も参照するため安全に呼べる。実際の判定はメソッド内）。
        if (removed && target.getEngineerId() != null) {
            engineerStatusService.releaseIfIdle(target.getEngineerId());
        }
        // staffing-capacity-planning: actual allocationを破棄する
        staffingSync.removeActual(contractId);
        return removed;
    }

    @Override
    public String generateContractNo(LocalDate baseDate) {
        // 契約は tenant の文脈でだけ作る（文脈の無い呼出しは従来通り拒む）。
        requireTenant();
        String prefix = "C-" + baseDate.format(DateTimeFormatter.ofPattern("yyyyMM")) + "-";
        // 契約番号の UNIQUE は DB 全体なので、最後の番号も tenant・論理削除・関連の削除を問わず全ての契約から引く
        // （ContractMapper#selectMaxContractNoIncludingDeleted の comment）。
        String maxNo = this.baseMapper.selectMaxContractNoIncludingDeleted(prefix);
        if (maxNo == null) {
            return prefix + "0001";
        }
        String seqStr = maxNo.substring(prefix.length());
        int nextSeq = Integer.parseInt(seqStr) + 1;
        return prefix + String.format("%04d", nextSeq);
    }

    /**
     * 採番の再試行で振る番号。最後の番号の読み（{@code selectMaxContractNoIncludingDeleted}）は REPEATABLE READ の snapshot なので、
     * 同じ tx の中では、他の tx が snapshot の後に確定した番号が見えず、同じ最後の番号を返し続ける（契約番号の一意は current で当たる）。
     * そのまま再試行すると毎回同じ番号で当たって尽きるので、読んだ番号が前に当たった番号より大きくなければ、当たった番号の次にする。
     * 錠は取らない（最後の番号を locking read で読むと、同じ月を採番する tx 同士が gap の錠で deadlock しうる）。
     */
    static String nextContractNoForAttempt(String generated, String lastTried) {
        if (lastTried == null) {
            return generated;
        }
        int split = lastTried.lastIndexOf('-') + 1;
        String prefix = lastTried.substring(0, split);
        int lastSeq = Integer.parseInt(lastTried.substring(split));
        if (generated.startsWith(prefix) && Integer.parseInt(generated.substring(split)) > lastSeq) {
            return generated;
        }
        return prefix + String.format("%04d", lastSeq + 1);
    }

    private void validate(Contract c) {
        validate(c, null, requireTenant());
    }

    /**
     * 業務検証。old が渡された更新経路では、担当営業(salesUserId)が変更されていない場合に限り
     * 在職チェックを免除する(帰属は成約時点の事実であり、退職後も保持する仕様。
     * `engineer-sales-commission` R3-2 と整合)。
     */
    private void validate(Contract c, Contract old) {
        validate(c, old, requireTenant());
    }

    private void validate(Contract c, Contract old, String tenantId) {
        // 検収不要理由（R3.3: false時は理由必須、trueへ戻す場合は理由をクリア。R09-P1-01対応）
        if (Boolean.FALSE.equals(c.getAcceptanceRequired())) {
            if (!org.springframework.util.StringUtils.hasText(c.getAcceptanceExemptionReason())) {
                throw BusinessException.of("error.contract.acceptanceExemptionReasonRequired");
            }
        } else if (Boolean.TRUE.equals(c.getAcceptanceRequired())) {
            c.setAcceptanceExemptionReason(null);
        }
        // 開始前に取りやめた解約契約（#1084）は実終了日が開始日より前になる。
        // その形のままの更新は通し、新規登録や日付を変える更新では逆転を認めない。
        boolean cancelledBeforeStart = old != null
                && "解約".equals(old.getStatus())
                && java.util.Objects.equals(old.getStartDate(), c.getStartDate())
                && java.util.Objects.equals(old.getEndDate(), c.getEndDate());
        if (!cancelledBeforeStart
                && c.getEndDate() != null && c.getStartDate() != null
                && c.getEndDate().isBefore(c.getStartDate())) {
            throw BusinessException.of("error.contract.endDateInvalid");
        }
        if (c.getSettlementHoursMax() != null && c.getSettlementHoursMin() != null
                && c.getSettlementHoursMax().compareTo(c.getSettlementHoursMin()) < 0) {
            // #535: 精算幅の逆転は単価の文言ではなく精算幅の文言で返す
            throw BusinessException.of(400, "error.contract.settlementRangeInvalid");
        }
        if ((c.getSettlementHoursMin() != null && c.getSettlementHoursMin().compareTo(BigDecimal.ZERO) < 0)
                || (c.getSettlementHoursMax() != null && c.getSettlementHoursMax().compareTo(BigDecimal.ZERO) < 0)) {
            throw BusinessException.of(400, "error.contract.settlementHoursInvalid");
        }
        validateSettlementMethod(c, old);
        if (c.getCommissionRate() != null && (c.getCommissionRate().compareTo(BigDecimal.ZERO) < 0 || c.getCommissionRate().compareTo(new BigDecimal("100")) > 0)) {
            throw BusinessException.of(400, "error.contract.commissionRateInvalid");
        }

        // 顧客・案件・要員のownershipは、保存直前に同一tenantの専用SQLで検証する。

        validateLegalEntityRelations(c, old);
        validateDispatchWorkerEmployment(c, old);

        // staffing-capacity-planning: ポジション紐付けは案件配下の実在ポジションに限定する
        if (c.getPositionId() != null) {
            com.ses.entity.ProjectPosition position = positionMapper.selectByIdForTenant(c.getPositionId(), tenantId);
            if (position == null) {
                throw BusinessException.of(404, "error.staffing.positionNotFound");
            }
            if (c.getProjectId() != null && !Objects.equals(position.getProjectId(), c.getProjectId())) {
                throw BusinessException.of(400, "error.staffing.positionProjectMismatch");
            }
        }

        boolean salesUserUnchanged = old != null && Objects.equals(old.getSalesUserId(), c.getSalesUserId());
        if (c.getSalesUserId() != null && !salesUserUnchanged) {
            // 在職判定は EngineerSalesService.isActiveSalesUser に一本化（二重定義を避ける）。
            if (!engineerSalesService.isActiveSalesUser(c.getSalesUserId())) {
                throw BusinessException.of("error.contract.salesUserInvalid");
            }
        }

        if (Boolean.FALSE.equals(c.getAcceptanceRequired())) {
            if (c.getAcceptanceExemptionReason() == null || c.getAcceptanceExemptionReason().isBlank()) {
                throw BusinessException.of(400, "error.contract.exemptionReasonRequired");
            }
        }
    }

    /**
     * 精算方式の検証と正規化（#858 項目2、#993）。
     * 未設定は更新時は旧値、新規は上下割。未知の方式は400。
     * 方式は売単価側の精算方式であり、直接指定は売単価側の超過・控除単価が
     * 両方必須・正値（未送信の更新は旧値を引き継ぐ）。
     * 原価側の直接指定単価は売単価側の方式とは独立に扱う（#993）: 両方指定すれば
     * 売上は上下割・中間割でも原価はその単価で精算し、片側だけの指定は400にする。
     * 両方未設定の原価精算は売単価側の方式（直接指定のときは上下割）で算出する。
     * 直接指定以外の売単価側の超過・控除単価は保持しない（見積・注文明細由来の
     * 算出単価が渡るため。方式を戻したら古い単価が残らないようにクリアする）。
     */
    private void validateSettlementMethod(Contract c, Contract old) {
        com.ses.service.billing.SettlementMethod method =
                com.ses.service.billing.SettlementMethod.parse(c.getSettlementMethod());
        if (method == null) {
            throw BusinessException.of(400, "error.contract.settlementMethodInvalid");
        }
        if ((c.getSettlementMethod() == null || c.getSettlementMethod().isBlank()) && old != null) {
            method = com.ses.service.billing.SettlementMethod.parseOrUpDown(old.getSettlementMethod());
        }
        c.setSettlementMethod(method.value());
        validateCostDirectUnitPrices(c);
        if (method != com.ses.service.billing.SettlementMethod.DIRECT) {
            // 売単価側は直接指定以外では送られた超過・控除単価を検証せず無視して落とす
            // （精算時に方式で算出する。単価0円の見積・注文明細から契約化すると
            // 算出結果0が渡るため、0で拒否しない）。原価側は上の検証で保持する。
            c.setOverUnitPrice(null);
            c.setUnderUnitPrice(null);
            return;
        }
        // 直接指定で送られた売単価側の単価は正値だけ受ける（負値・0を黙って捨てない）。
        for (BigDecimal price : new BigDecimal[]{c.getOverUnitPrice(), c.getUnderUnitPrice()}) {
            if (price != null && price.signum() <= 0) {
                throw BusinessException.of(400, "error.contract.directUnitPriceInvalid");
            }
        }
        if (c.getOverUnitPrice() == null && old != null) {
            c.setOverUnitPrice(old.getOverUnitPrice());
        }
        if (c.getUnderUnitPrice() == null && old != null) {
            c.setUnderUnitPrice(old.getUnderUnitPrice());
        }
        if (!com.ses.service.billing.SettlementCalculator.isValidDirectUnitPrice(c.getOverUnitPrice())
                || !com.ses.service.billing.SettlementCalculator.isValidDirectUnitPrice(c.getUnderUnitPrice())) {
            throw BusinessException.of(400, "error.contract.directUnitPriceRequired");
        }
    }

    /**
     * 原価側の直接指定単価の検証（#993）。売単価側の精算方式によらず、
     * 両方指定（正値）か両方未設定だけを受ける。片側だけ・負値・片側0は
     * 警告なしで捨てず400にする。両方0は単価0円の明細由来の算出結果として
     * 未設定へ正規化する（従来の再保存互換）。
     */
    private void validateCostDirectUnitPrices(Contract c) {
        BigDecimal costOver = c.getCostOverUnitPrice();
        BigDecimal costUnder = c.getCostUnderUnitPrice();
        if (costOver != null && costUnder != null
                && costOver.signum() == 0 && costUnder.signum() == 0) {
            c.setCostOverUnitPrice(null);
            c.setCostUnderUnitPrice(null);
            return;
        }
        if ((costOver == null) != (costUnder == null)) {
            throw BusinessException.of(400, "error.contract.costDirectUnitPricePair");
        }
        if (costOver != null && (costOver.signum() <= 0 || costUnder.signum() <= 0)) {
            throw BusinessException.of(400, "error.contract.directUnitPriceInvalid");
        }
    }

    /**
     * 派遣できるのは自社で雇用している人だけ（#1081）。BP所属の要員で
     * 契約形態「派遣」を新規登録・変更で作る場合は、派遣の雇用条件登録と
     * 同じ文言で拒否する。既にその形になっている既存契約は、解約や無関係な
     * 項目の修正まで止めないため、要員・契約形態を変えない更新は通し、
     * コンプライアンス指摘（BP_WORKER_DISPATCH）で知らせる。
     */
    private void validateDispatchWorkerEmployment(Contract c, Contract old) {
        if (!"派遣".equals(c.getContractType()) || c.getEngineerId() == null) {
            return;
        }
        boolean alreadyDispatchWithSameEngineer = old != null
                && "派遣".equals(old.getContractType())
                && Objects.equals(old.getEngineerId(), c.getEngineerId());
        if (alreadyDispatchWithSameEngineer) {
            return;
        }
        com.ses.entity.Engineer engineer = engineerMapper.selectById(c.getEngineerId());
        if (engineer != null && "BP".equals(engineer.getEmploymentType())) {
            throw BusinessException.of(400, "dispatchEmployment.error.bpNotAllowed");
        }
    }

    /** 契約自身・要員・案件・顧客を同一の権威法人へ束縛する。 */
    private void validateLegalEntityRelations(Contract contract, Contract old) {
        if (legalEntityContextService == null) {
            return;
        }
        Project project = contract.getProjectId() == null ? null : projectMapper.selectById(contract.getProjectId());
        com.ses.entity.Customer customer = contract.getCustomerId() == null ? null : customerMapper.selectById(contract.getCustomerId());
        com.ses.entity.Engineer engineer = contract.getEngineerId() == null ? null : engineerMapper.selectById(contract.getEngineerId());
        if (project == null || customer == null || engineer == null) {
            return;
        }
        if (project.getLegalEntityId() == null && customer.getLegalEntityId() == null && engineer.getLegalEntityId() == null) {
            return;
        }
        if (project.getLegalEntityId() == null || customer.getLegalEntityId() == null
                || engineer.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertSame(project.getLegalEntityId(), customer.getLegalEntityId());
        legalEntityContextService.assertSame(project.getLegalEntityId(), engineer.getLegalEntityId());
        if (old != null && old.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(old.getLegalEntityId(), project.getLegalEntityId());
            legalEntityContextService.assertCurrent(old.getLegalEntityId());
        } else {
            legalEntityContextService.assertCurrent(project.getLegalEntityId());
        }
        if (contract.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(contract.getLegalEntityId(), project.getLegalEntityId());
        }
        contract.setLegalEntityId(project.getLegalEntityId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<com.ses.dto.compliance.ComplianceFinding> saveWithBusinessRules(Contract contract) {
        String tenantId = requireTenant();
        bindTenantOwnership(contract, tenantId);
        validate(contract);
        validateReferencesForTenant(contract, tenantId);
        if (onLeaveResolver != null && contract.getEngineerId() != null
                && onLeaveResolver.isOnLeave(tenantId, contract.getEngineerId())) {
            throw BusinessException.of(400, "error.contract.engineerOnLeave");
        }
        if (!StringUtils.hasText(contract.getContractType())) {
            contract.setContractType("準委任");
        }
        contract.setStatus("準備中");
        // 手で入れた番号は全角・前後の空白を正規化し、採番の頭（C-）で始まるなら採番と同じ形だけを受ける。
        contract.setContractNo(normalizeContractNo(contract.getContractNo()));
        requireContractNoForm(contract.getContractNo());

        if (contract.getContractNo() == null || contract.getContractNo().isEmpty()) {
            LocalDate baseDate = contract.getStartDate() != null ? contract.getStartDate() : LocalDate.now();

            boolean success = false;
            String lastTried = null;
            for (int i = 0; i < 3; i++) {
                String no = nextContractNoForAttempt(generateContractNo(baseDate), lastTried);
                lastTried = no;
                contract.setContractNo(no);
                try {
                    this.baseMapper.insert(contract);
                    success = true;
                    break;
                } catch (DuplicateKeyException e) {
                    ContractUniqueKey violated = ContractUniqueKey.violatedBy(e);
                    if (contract.getOrderLineId() != null) {
                        // 注文明細の契約は、当たったと報告された制約に関わらず、先に勝者を current read（FOR UPDATE）で探す。
                        // 同じ注文明細を2つの tx が同時に契約化すると、両方が同じ snapshot から同じ番号も作るので、MySQL は
                        // uk_contract_order_line でなく契約番号の一意を報告しうる（1つの key だけを報告する）。勝者が見えれば
                        // 投げ直し、呼出元（buildAndSaveDraft）が同じ契約を返す（以前の通り）。
                        Contract winner = this.baseMapper.selectByOrderLineForUpdateForTenant(
                                contract.getOrderLineId(), tenantId);
                        if (winner != null) {
                            throw e;
                        }
                    }
                    // 再試行するのは、当たった一意の制約が契約番号の時（と、制約を取り出せない時＝以前の振る舞い）だけ。
                    // 提案・自動更新の元の契約・注文明細の一意は、番号を変えても同じ制約に当たるので再試行せず、原因ごとのエラーにする。
                    if (violated != ContractUniqueKey.CONTRACT_NO && violated != ContractUniqueKey.UNKNOWN) {
                        throw sourceAlreadyContracted(violated);
                    }
                    // 契約番号の競合なら、新しい番号で再試行する（次の番号は nextContractNoForAttempt）。
                    contract.setId(null);
                }
            }
            if (!success) {
                throw BusinessException.of("error.contract.numberGenerateFailed");
            }
        } else {
            try {
                this.baseMapper.insert(contract);
            } catch (DuplicateKeyException e) {
                // 手で入れた番号は再試行しない。
                throw duplicateOnManualNumber(e);
            }
        }

        if ("稼動中".equals(contract.getStatus())) {
            engineerStatusService.onContractActive(contract.getEngineerId());
        }
        // 新規契約の担当営業もDataScopeの母集団を変える（第十四次Review P1-3）。
        if (contract.getSalesUserId() != null) {
            invalidateScope();
        }

        // staffing-capacity-planning: 契約作成（準備中）をactual allocationへ同期する
        staffingSync.syncActual(contract.getId());

        return checkComplianceAndRecord(contract, "POST");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<com.ses.dto.compliance.ComplianceFinding> updateWithBusinessRules(Contract contract) {
        // 画面 DTO 経由でない呼び出し向け。SAVE_PAYLOAD 列は出現済み、positionId/renewalDecision は補完。
        return updateWithBusinessRules(contract, com.ses.dto.contract.ContractSaveDto.SAVE_PAYLOAD_ALWAYS_FIELDS);
    }

    /**
     * ALWAYS 列の部分更新安全版。{@code presentAlwaysFields} に含まれない ALWAYS フィールドは
     * 行ロック後の {@code old} から補完し、{@code updateById} による NULL 上書きを防ぐ。
     * payload で明示 null（クリア）したい列だけを {@code presentAlwaysFields} に含めること。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<com.ses.dto.compliance.ComplianceFinding> updateWithBusinessRules(
            Contract contract, Set<String> presentAlwaysFields) {
        String tenantId = requireTenant();
        if (contract == null || contract.getId() == null) {
            throw BusinessException.of(400, "error.contract.notFound");
        }
        if (contract.getVersion() == null) {
            throw BusinessException.of(400, "error.common.optimisticLock");
        }
        // 行ロックで単価同期/改定と直列化する（R3R-29）。
        Contract old = this.baseMapper.selectByIdForUpdateForTenant(contract.getId(), tenantId);
        if (old == null) {
            throw BusinessException.of("error.contract.notFound");
        }

        // CON-02: 画面更新は取得時のversionを必須とし、行ロック後の現行版と照合する。
        // 行ロックだけでは同時編集を直列化できても、後勝ち上書きを防げない。
        if (contract.getVersion() != null && !Objects.equals(contract.getVersion(), old.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        // 手で入れた番号は作成と同じく正規化して形を確かめる。今の番号のままなら確かめない（形の違う古い番号の契約も更新できる）。
        String requestedNo = normalizeContractNo(contract.getContractNo());
        if (requestedNo != null && !requestedNo.equals(old.getContractNo())) {
            requireContractNoForm(requestedNo);
        }
        contract.setContractNo(requestedNo);
        mergeAbsentRegularFields(contract, old);
        restoreAbsentAlwaysFields(contract, old, presentAlwaysFields);
        contract.setTenantId(tenantId);

        java.util.List<com.ses.entity.ContractPriceHistory> histories = priceHistoryMapper.selectByContractIdForTenant(
                contract.getId(), tenantId);
        // 改定履歴がある契約は単価を「単価改定」経由に一本化する。通常更新SQLからは単価列を除外し
        // （null化＝update-strategy:not_null によりUPDATE対象外）、同期後の新単価を旧値へ戻さない。
        if (!histories.isEmpty()) {
            contract.setSellingPrice(old.getSellingPrice());
            contract.setCostPrice(old.getCostPrice());
        }

        validateReferencesForTenant(contract, tenantId);
        validate(contract, old);
        // #723: 稼動中の編集は、必須明示事項に関わる項目の変更で新たに生じる
        // 発注コンプライアンス ERROR だけを止める。備考など無関係な項目の変更や、
        // 既存の不足を少しずつ埋める編集は止めない（不足の全件拒否は稼働開始側で行う）。
        assertNoNewBpComplianceErrorsOnActiveEdit(old, contract);
        int updated;
        try {
            updated = this.baseMapper.updateByIdForTenant(contract, tenantId, old.getVersion());
        } catch (DuplicateKeyException e) {
            throw duplicateOnManualNumber(e);
        }
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        contract.setVersion(versionOf(old) + 1);
        extendTreatmentInfoRetention(contract.getId(), contract.getEndDate());

        Long oldEngineerId = old.getEngineerId();
        Long newEngineerId = contract.getEngineerId() != null ? contract.getEngineerId() : oldEngineerId;
        String newStatus = contract.getStatus() != null ? contract.getStatus() : old.getStatus();
        boolean engineerChanged = !Objects.equals(oldEngineerId, newEngineerId);

        // 契約更新後に再計算し、releaseIfIdle が更新済みの関連を参照できるようにする。
        if (engineerChanged && oldEngineerId != null) {
            engineerStatusService.releaseIfIdle(oldEngineerId);
        }
        if ("稼動中".equals(newStatus)) {
            if (newEngineerId != null) {
                engineerStatusService.onContractActive(newEngineerId);
            }
        } else if (!engineerChanged && "稼動中".equals(old.getStatus()) && newEngineerId != null) {
            engineerStatusService.releaseIfIdle(newEngineerId);
        }

        // 担当営業(salesUserId)の変更はDataScope（担当契約/担当顧客の母集団）を変える。
        // 進めないと、変更直後もDashboardキャッシュのTTLが切れるまで旧担当のscopeで集計される
        // （第十四次Review P1-3）。
        if (!Objects.equals(old.getSalesUserId(), contract.getSalesUserId())) {
            invalidateScope();
        }

        // staffing-capacity-planning: 契約のperiod/position/status変化をactual allocationへ同期する
        staffingSync.syncActual(contract.getId());

        return checkComplianceAndRecord(contract, "PUT");
    }

    private void invalidateScope() {
        if (scopeChangeInvalidator != null) {
            scopeChangeInvalidator.invalidate();
        }
    }

    /**
     * payload に未出現の ALWAYS フィールドを行ロック後の旧値で補完する（CON-01）。
     * {@code presentAlwaysFields} に含まれる列は明示指定（null クリア含む）として触らない。
     */
    private void mergeAbsentRegularFields(Contract incoming, Contract old) {
        if (incoming.getContractNo() == null) incoming.setContractNo(old.getContractNo());
        if (incoming.getProposalId() == null) incoming.setProposalId(old.getProposalId());
        if (incoming.getEngineerId() == null) incoming.setEngineerId(old.getEngineerId());
        if (incoming.getProjectId() == null) incoming.setProjectId(old.getProjectId());
        if (incoming.getCustomerId() == null) incoming.setCustomerId(old.getCustomerId());
        if (incoming.getContractType() == null) incoming.setContractType(old.getContractType());
        if (incoming.getStartDate() == null) incoming.setStartDate(old.getStartDate());
        // 発注コンプライアンス必須明示事項の6項目は明示クリアを許可するため
        // restoreAbsentAlwaysFields 側で未出現キーだけ旧値補完する（#723）。
        if (incoming.getSellingPrice() == null) incoming.setSellingPrice(old.getSellingPrice());
        if (incoming.getCostPrice() == null) incoming.setCostPrice(old.getCostPrice());
        if (incoming.getCostCenterId() == null) incoming.setCostCenterId(old.getCostCenterId());
        if (incoming.getAutoRenew() == null) incoming.setAutoRenew(old.getAutoRenew());
        if (incoming.getRemarks() == null) incoming.setRemarks(old.getRemarks());
        if (incoming.getDirectCommandFlag() == null) incoming.setDirectCommandFlag(old.getDirectCommandFlag());
        if (incoming.getRenewedFromContractId() == null) incoming.setRenewedFromContractId(old.getRenewedFromContractId());
        if (incoming.getQuotationId() == null) incoming.setQuotationId(old.getQuotationId());
        if (incoming.getOrderLineId() == null) incoming.setOrderLineId(old.getOrderLineId());
        if (incoming.getQuotationLineId() == null) incoming.setQuotationLineId(old.getQuotationLineId());
        if (incoming.getAcceptanceRequired() == null) incoming.setAcceptanceRequired(old.getAcceptanceRequired());
        if (incoming.getSettlementMethod() == null) incoming.setSettlementMethod(old.getSettlementMethod());
        incoming.setStatus(old.getStatus());
    }

    private void restoreAbsentAlwaysFields(Contract incoming, Contract old, Set<String> presentAlwaysFields) {
        Set<String> present = presentAlwaysFields != null ? presentAlwaysFields : Set.of();
        if (!present.contains("positionId")) {
            incoming.setPositionId(old.getPositionId());
        }
        if (!present.contains("endDate")) {
            incoming.setEndDate(old.getEndDate());
        }
        if (!present.contains("settlementHoursMin")) {
            incoming.setSettlementHoursMin(old.getSettlementHoursMin());
        }
        if (!present.contains("settlementHoursMax")) {
            incoming.setSettlementHoursMax(old.getSettlementHoursMax());
        }
        if (!present.contains("settlementUnitMinutes")) {
            incoming.setSettlementUnitMinutes(old.getSettlementUnitMinutes());
        }
        // #858: 直接指定単価は未出現キーなら旧値を保つ（明示 null のクリアは方式検証側で判定）。
        if (!present.contains("overUnitPrice")) {
            incoming.setOverUnitPrice(old.getOverUnitPrice());
        }
        if (!present.contains("underUnitPrice")) {
            incoming.setUnderUnitPrice(old.getUnderUnitPrice());
        }
        if (!present.contains("costOverUnitPrice")) {
            incoming.setCostOverUnitPrice(old.getCostOverUnitPrice());
        }
        if (!present.contains("costUnderUnitPrice")) {
            incoming.setCostUnderUnitPrice(old.getCostUnderUnitPrice());
        }
        if (!present.contains("fractionRule")) {
            incoming.setFractionRule(old.getFractionRule());
        }
        if (!present.contains("salesUserId")) {
            incoming.setSalesUserId(old.getSalesUserId());
        }
        if (!present.contains("commissionBaseType")) {
            incoming.setCommissionBaseType(old.getCommissionBaseType());
        }
        if (!present.contains("commissionRate")) {
            incoming.setCommissionRate(old.getCommissionRate());
        }
        if (!present.contains("acceptanceExemptionReason")) {
            incoming.setAcceptanceExemptionReason(old.getAcceptanceExemptionReason());
        }
        if (!present.contains("renewalDecision")) {
            incoming.setRenewalDecision(old.getRenewalDecision());
        }
        // #723: 必須明示事項。画面が明示 null を送ればクリアでき、キー未出現なら旧値を保つ。
        if (!present.contains("contractDate")) {
            incoming.setContractDate(old.getContractDate());
        }
        if (!present.contains("jobDescription")) {
            incoming.setJobDescription(old.getJobDescription());
        }
        if (!present.contains("workLocation")) {
            incoming.setWorkLocation(old.getWorkLocation());
        }
        if (!present.contains("inspectionDueDate")) {
            incoming.setInspectionDueDate(old.getInspectionDueDate());
        }
        if (!present.contains("paymentDueDate")) {
            incoming.setPaymentDueDate(old.getPaymentDueDate());
        }
        if (!present.contains("paymentMethod")) {
            incoming.setPaymentMethod(old.getPaymentMethod());
        }
    }

    /**
     * BP所属のある要員の契約について、発注コンプライアンスの ERROR だけを返す。
     * 雇用形態がBP以外で所属も無い場合は空で、検査自体を実行しない（#723）。
     * 雇用形態がBPなのに所属が無い場合は、検査できないこと自体を ERROR にする（#984）。
     */
    private List<com.ses.dto.compliance.ProcurementComplianceFinding> bpComplianceErrors(Contract contract) {
        if (bpComplianceService == null || engineerBpAffiliationService == null
                || contract == null || contract.getEngineerId() == null) {
            return List.of();
        }
        // 所属の判定日は現在と契約開始日の遅い方。開始日が未来で所属もその頃から
        // 有効になる契約を、現在所属が無いという理由で素通りさせない。
        LocalDate today = LocalDate.now();
        LocalDate asOf = contract.getStartDate() != null && contract.getStartDate().isAfter(today)
                ? contract.getStartDate() : today;
        com.ses.entity.EngineerBpAffiliation affiliation =
                engineerBpAffiliationService.getActiveAffiliationAsOf(contract.getEngineerId(), asOf);
        if (affiliation == null || affiliation.getBpCompanyId() == null) {
            com.ses.entity.Engineer engineer = engineerMapper.selectById(contract.getEngineerId());
            if (engineer == null || !"BP".equals(engineer.getEmploymentType())) {
                return List.of();
            }
            // 所属そのものはあるが判定日を覆っていない場合は「未設定」と言わず、
            // 開始日・終了日の確認を案内する（#1659 横掃）。
            java.util.List<com.ses.entity.EngineerBpAffiliation> history =
                    engineerBpAffiliationService.getAffiliationHistory(contract.getEngineerId());
            boolean hasHistory = history != null && !history.isEmpty();
            return List.of(com.ses.dto.compliance.ProcurementComplianceFinding.builder()
                    .code(hasHistory ? BP_AFFILIATION_NOT_EFFECTIVE : MISSING_BP_AFFILIATION)
                    .severity("ERROR")
                    .message(hasHistory
                            ? "BP要員の所属BPが判定日時点で有効ではありません。所属の開始日・終了日を確認してください"
                            : "BP要員の所属BPが未設定です")
                    .build());
        }
        List<com.ses.dto.compliance.ProcurementComplianceFinding> findings =
                bpComplianceService.evaluateContractCompliance(affiliation.getBpCompanyId(), contract, null);
        if (findings == null) {
            return List.of();
        }
        return findings.stream()
                .filter(f -> "ERROR".equalsIgnoreCase(f.getSeverity()))
                .toList();
    }

    @Override
    public java.util.List<com.ses.dto.compliance.ProcurementComplianceFinding> bpCompliancePrecheck(
            Contract contract) {
        return bpComplianceErrors(contract);
    }

    @Override
    public boolean isBpAffiliationMissing(Contract contract) {
        return bpComplianceErrors(contract).stream()
                .anyMatch(f -> MISSING_BP_AFFILIATION.equals(f.getCode())
                        || BP_AFFILIATION_NOT_EFFECTIVE.equals(f.getCode()));
    }

    /**
     * 拒否文言は messages のキーで返し、不足項目は finding code の列で渡す。
     * 表示側（SafeErrorPolicy）が code を利用者の言語の項目名へ解決するため、
     * ここに日本語の finding message を埋め込まない（#723）。
     */
    private BusinessException bpComplianceException(
            String messageKey, List<com.ses.dto.compliance.ProcurementComplianceFinding> errors) {
        String codes = errors.stream()
                .map(com.ses.dto.compliance.ProcurementComplianceFinding::codeWithDetail)
                .filter(Objects::nonNull)
                .distinct()
                .collect(java.util.stream.Collectors.joining(","));
        return BusinessException.of(400, messageKey, codes);
    }

    /** 稼働開始（申請時・適用時共通）の発注コンプライアンス検査。ERROR があれば止める。 */
    private void assertBpComplianceForActivation(Contract contract) {
        List<com.ses.dto.compliance.ProcurementComplianceFinding> errors = bpComplianceErrors(contract);
        if (!errors.isEmpty()) {
            throw bpComplianceException("error.contract.bpComplianceFailed", errors);
        }
    }

    /**
     * 稼動中契約の編集（#723）。必須明示事項に関わる項目が変わった場合だけ、
     * 変更前には無かった ERROR が新たに生じる編集を止める。無関係な項目の変更、
     * 既存不足の解消・部分的な補完は通す。要員をBP所属の要員へ替える編集は
     * 変更前の ERROR が空のため、不足があればここで止まる。
     */
    private void assertNoNewBpComplianceErrorsOnActiveEdit(Contract old, Contract contract) {
        if (!"稼動中".equals(old.getStatus()) || !bpComplianceRelevantChanged(old, contract)) {
            return;
        }
        List<com.ses.dto.compliance.ProcurementComplianceFinding> newErrors = bpComplianceErrors(contract);
        if (newErrors.isEmpty()) {
            return;
        }
        Set<String> oldCodes = bpComplianceErrors(old).stream()
                .map(com.ses.dto.compliance.ProcurementComplianceFinding::getCode)
                .collect(java.util.stream.Collectors.toSet());
        List<com.ses.dto.compliance.ProcurementComplianceFinding> introduced = newErrors.stream()
                .filter(f -> !oldCodes.contains(f.getCode()))
                .toList();
        if (!introduced.isEmpty()) {
            throw bpComplianceException("error.contract.bpComplianceEditFailed", introduced);
        }
    }

    /** 発注コンプライアンス判定の入力になる契約項目（BpComplianceServiceImpl の参照項目）。 */
    private boolean bpComplianceRelevantChanged(Contract old, Contract contract) {
        return !Objects.equals(old.getEngineerId(), contract.getEngineerId())
                || !Objects.equals(old.getContractDate(), contract.getContractDate())
                || !Objects.equals(old.getJobDescription(), contract.getJobDescription())
                || !Objects.equals(old.getWorkLocation(), contract.getWorkLocation())
                || !Objects.equals(old.getInspectionDueDate(), contract.getInspectionDueDate())
                || !Objects.equals(old.getPaymentDueDate(), contract.getPaymentDueDate())
                || !Objects.equals(old.getPaymentMethod(), contract.getPaymentMethod())
                || !Objects.equals(old.getStartDate(), contract.getStartDate())
                || !Objects.equals(old.getEndDate(), contract.getEndDate())
                || !sameAmount(old.getCostPrice(), contract.getCostPrice());
    }

    private boolean sameAmount(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.compareTo(b) == 0;
    }

    /**
     * 労務コンプライアンスリスクチェック（LaborComplianceService）を実行し、該当があれば
     * 既存の t_audit_log に記録する（新規テーブル不要。design.md 2章）。ブロックはしない。
     */
    private List<com.ses.dto.compliance.ComplianceFinding> checkComplianceAndRecord(Contract contract, String httpMethod) {
        List<com.ses.dto.compliance.ComplianceFinding> findings = laborComplianceService.check(contract);
        if (!findings.isEmpty()) {
            String codes = findings.stream()
                    .map(com.ses.dto.compliance.ComplianceFinding::getCode)
                    .distinct()
                    .collect(java.util.stream.Collectors.joining(","));
            String applicationCode = "compliance:" + codes;
            if (applicationCode.length() > 64) {
                applicationCode = applicationCode.substring(0, 64);
            }
            auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), httpMethod,
                    "/api/contracts/" + contract.getId(), 200, applicationCode, false);
        }
        return findings;
    }

    /** 契約のownershipは呼出元の認証tenantだけで固定する。 */
    private void bindTenantOwnership(Contract contract, String currentTenant) {
        if (contract == null) {
            throw BusinessException.of(400, "error.contract.notFound");
        }
        if (org.springframework.util.StringUtils.hasText(contract.getTenantId())
                && !currentTenant.equals(contract.getTenantId())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        contract.setTenantId(currentTenant);
    }

    /** 契約を作成・更新する前に、顧客・案件・要員の三者を同一tenantで検証する。 */
    private void validateReferencesForTenant(Contract contract, String tenantId) {
        if (contract.getCustomerId() == null || contract.getProjectId() == null || contract.getEngineerId() == null
                || baseMapper.countOwnedReferencesForTenant(contract.getCustomerId(), contract.getProjectId(),
                contract.getEngineerId(), tenantId) != 1) {
            // 案件は見えているのに顧客だけが違う場合は、直す所が分かる文言にする（#1795）。
            Project project = contract.getProjectId() == null || contract.getCustomerId() == null ? null
                    : projectMapper.selectByIdForTenant(contract.getProjectId(), tenantId);
            if (project != null && project.getCustomerId() != null
                    && !project.getCustomerId().equals(contract.getCustomerId())) {
                throw BusinessException.of(400, "error.contract.projectCustomerMismatch");
            }
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    private String requireTenant() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }

    private int versionOf(Contract contract) {
        return contract == null || contract.getVersion() == null ? 0 : contract.getVersion();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStatus(Long contractId, String newStatus, LocalDate cancelDate) {
        String tenantId = requireTenant();
        Contract contract = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of(404, "error.contract.notFound");
        }
        // 状態変更も契約のwrite入口であり、通常更新と同じ法人・関連行を再検証する。
        validateLegalEntityRelations(contract, contract);
        // 申請時に検査済みでも、承認までの間に契約・実績が変わり得るため適用時に再検査する。
        validateStatusChange(contract, newStatus, cancelDate, tenantId);
        String oldStatus = contract.getStatus();
        LocalDate originalEndDate = contract.getEndDate();
        // 解約遷移では解約日(実質終了日)で end_date を上書きする。
        // 解約日以降の月は集計対象から自然に外れる(R2/R3)。
        // 終了遷移も同じく end_date を実終了日に寄せる（#768）。終了日より前に
        // 「終了」にした契約が将来の end_date を残すと、稼働判定・Bench・売上見込みの
        // どれもが終了後の月を数え続ける。判定側で終端状態だけを除外すると
        // end_date を読む他の集計と口径が割れるため、解約と同じく源頭で揃える。
        // 明示された日付（cancelDate）があればそれを実終了日とし、無ければ
        // 承認日（業務日）と元の終了日の早い方にする。ただし業務日と元の
        // 終了日が同月の間は元の終了日を残す（月末前に事務処理しただけで
        // end_date が前倒しされ、残りの日の日次入力が期間外で拒否されるのを
        // 防ぐ。画面は実終了日を明示入力させるが、未指定経路への防御）。
        // 満了後に「終了」へ変える通常の流れでは元の終了日がそのまま残る。
        if (StatusConstants.CONTRACT_CANCELLED.equals(newStatus)) {
            contract.setEndDate(cancelDate);
        } else if (StatusConstants.CONTRACT_ENDED.equals(newStatus)) {
            contract.setEndDate(effectiveEndDate(contract, cancelDate));
        }
        contract.setStatus(newStatus);
        int updated = this.baseMapper.updateStatusForTenant(contractId, tenantId, versionOf(contract),
                newStatus, contract.getEndDate());
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        contract.setVersion(versionOf(contract) + 1);
        extendTreatmentInfoRetention(contractId, contract.getEndDate());
        if (contract.getEngineerId() != null) {
            if ("稼動中".equals(newStatus)) {
                engineerStatusService.onContractActive(contract.getEngineerId());
            } else if ("稼動中".equals(oldStatus) || "終了".equals(newStatus)
                    || "解約".equals(newStatus)) {
                engineerStatusService.releaseIfIdle(contract.getEngineerId());
            }
        }
        // staffing-capacity-planning: 状態遷移をactual allocationへ同期する（終了/解約→破棄）
        staffingSync.syncActual(contract.getId());
        if (StatusConstants.CONTRACT_CANCELLED.equals(newStatus)) {
            recordAiOutcome(svc -> svc.onContractCancelled(contract, originalEndDate, cancelDate));
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void validateStatusChange(Long contractId, String newStatus, LocalDate cancelDate) {
        String tenantId = requireTenant();
        // 申請作成まで契約行ロックを保持し、検査した状態と申請snapshotの版を直列化する。
        Contract contract = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of(404, "error.contract.notFound");
        }
        validateStatusChange(contract, newStatus, cancelDate, tenantId);
    }

    @Override
    public List<Contract> findOverlappingActive(Long contractId) {
        String tenantId = requireTenant();
        Contract contract = this.baseMapper.selectByIdForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of(404, "error.contract.notFound");
        }
        if (contract.getEngineerId() == null || contract.getStartDate() == null) {
            return List.of();
        }
        return this.baseMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Contract>()
                        .eq(Contract::getTenantId, tenantId)
                        .eq(Contract::getEngineerId, contract.getEngineerId())
                        .eq(Contract::getStatus, StatusConstants.CONTRACT_ACTIVE)
                        .ne(Contract::getId, contractId)
                        .le(contract.getEndDate() != null, Contract::getStartDate, contract.getEndDate())
                        .and(w -> w.isNull(Contract::getEndDate)
                                .or().ge(Contract::getEndDate, contract.getStartDate()))
                        .orderByAsc(Contract::getStartDate));
    }

    /** 状態変更の業務検査の正本。申請時（#631）と承認時の両方から同じ内容で実行する。 */
    private void validateStatusChange(Contract contract, String newStatus, LocalDate cancelDate,
                                      String tenantId) {
        if (newStatus == null || !ALLOWED_STATUS_TRANSITIONS
                .getOrDefault(contract.getStatus(), Set.of()).contains(newStatus)) {
            throw BusinessException.of(409, "error.contract.statusTransitionInvalid",
                    contract.getStatus(), newStatus);
        }
        if ("稼動中".equals(newStatus)) {
            // #723: BP所属のある要員は必須明示事項が揃うまで稼働開始できない。
            // 申請時（validateBeforeRequest）と承認適用時（changeStatus）の両方が
            // この検査を通るため、承認待ちの間に項目が欠けても適用で止まる。
            assertBpComplianceForActivation(contract);
            return;
        }
        if (StatusConstants.CONTRACT_ENDED.equals(newStatus)) {
            // 終了も end_date を実終了日へ短縮し得るため、解約と同じ検査を通す（#768）。
            // 日付未指定の実終了日は申請時と承認時で業務日が変わり得るため、両方で
            // その時点の実終了日で検査する（承認までの間に確定した実績は承認側で止まる）。
            LocalDate effectiveEnd = effectiveEndDate(contract, cancelDate);
            if (contract.getStartDate() != null && effectiveEnd.isBefore(contract.getStartDate())) {
                throw BusinessException.of("error.contract.endEffectiveDateInvalid");
            }
            if (contract.getEndDate() != null && effectiveEnd.isAfter(contract.getEndDate())) {
                throw BusinessException.of("error.contract.endEffectiveDateAfterEnd");
            }
            // 短縮（または終了日の新規設定）で新たに期間外になる月だけを止める。
            // 満了どおりの終了（実終了日＝元の終了日）は既存の期間外実績を
            // 新たに作らないため、従来どおり通す。
            if (contract.getEndDate() == null || effectiveEnd.isBefore(contract.getEndDate())) {
                assertNoSettledMonthsAfter(contract, effectiveEnd, tenantId,
                        "error.contract.endHasSettledMonths");
            }
            return;
        }
        if (!StatusConstants.CONTRACT_CANCELLED.equals(newStatus)) {
            return;
        }
        if (cancelDate == null) {
            throw BusinessException.of("error.contract.cancelDateRequired");
        }
        // 始まる前に取りやめた契約は、準備中（まだ稼動していない）なら
        // 開始日より前の解約日で登録できる（#1084）。実終了日が開始日より
        // 前になる形が、抵触日の計算で「開始前解約は除く」対象になる。
        // 稼動中の契約は実際に派遣が始まっているため、開始日前は認めない。
        boolean cancelledBeforeStart = "準備中".equals(contract.getStatus());
        if (!cancelledBeforeStart
                && contract.getStartDate() != null && cancelDate.isBefore(contract.getStartDate())) {
            throw BusinessException.of("error.contract.cancelDateInvalid");
        }
        // 解約は前倒しの打ち切りであり、契約期間を延長するものではない。
        // 元の終了日より後の解約日は矛盾のため拒否する(計上月数の無警告な増加を防ぐ)。
        if (contract.getEndDate() != null && cancelDate.isAfter(contract.getEndDate())) {
            throw BusinessException.of("error.contract.cancelDateAfterEnd");
        }
        assertNoSettledMonthsAfter(contract, cancelDate, tenantId,
                "error.contract.cancelHasSettledMonths");
    }

    /**
     * 「終了」遷移で {@code end_date} に書く実終了日（#768）。
     * 明示された日付があればそれを尊重し、無ければ業務日と元の終了日の
     * 早い方（終了日が無い契約は業務日）にする。ただし未指定で業務日と
     * 元の終了日が同月の場合は元の終了日を残す。同月内の前倒し短縮は
     * 集計月を変えない一方、その月の残りの日の日次実績入力を期間外にして
     * しまうため（実終了日が月内の日なら画面で明示指定してもらう）。
     */
    private LocalDate effectiveEndDate(Contract contract, LocalDate cancelDate) {
        if (cancelDate != null) {
            return cancelDate;
        }
        LocalDate today = requireBusinessDate();
        LocalDate endDate = contract.getEndDate();
        if (endDate == null) {
            return today;
        }
        if (today.isBefore(endDate)
                && java.time.YearMonth.from(today).equals(java.time.YearMonth.from(endDate))) {
            return endDate;
        }
        return today.isBefore(endDate) ? today : endDate;
    }

    /**
     * 実終了日より後の月に確定・検収・請求済みの実績が残る短縮は通さない（#630）。
     * 通すと請求書だけが残り、契約期間外の請求を後から説明できなくなる。
     * 実終了日を含む月はその日までの稼動があり得るため対象にしない。
     */
    private void assertNoSettledMonthsAfter(Contract contract, LocalDate effectiveEnd,
                                            String tenantId, String errorKey) {
        List<String> settledMonths = workRecordMapper.selectSettledMonthsAfterForTenant(
                contract.getId(), java.time.YearMonth.from(effectiveEnd).toString(), tenantId);
        if (settledMonths != null && !settledMonths.isEmpty()) {
            throw BusinessException.of(errorKey, String.join(", ", settledMonths));
        }
    }

    @Override
    public boolean hasActiveContract(Long engineerId) {
        String tenantId = requireTenant();
        return this.baseMapper.countActiveByEngineerForTenant(engineerId, tenantId) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Contract createDraftFromProposal(Proposal proposal) {
        String tenantId = requireTenant();
        // 冪等性: 同一提案から生成済みの契約があればそれを返す
        Contract existing = this.baseMapper.selectByProposalForTenant(proposal.getId(), tenantId);
        if (existing != null) {
            // 冪等返却でも、現在の法人境界と関連行を再確認する。
            validateLegalEntityRelations(existing, null);
            return existing;
        }
        // 上の検索で見えない契約（tenant が違う・NULL、関連の顧客・案件・要員・担当営業が削除された）も、
        // uk_contract_active_proposal（論理削除していない行。DB 全体）と同じ範囲で数え、2つ目を作らない。
        if (this.baseMapper.countActiveByProposalIncludingHidden(proposal.getId()) > 0) {
            throw BusinessException.of(409, "error.contract.proposalAlreadyContracted");
        }

        Project project = projectMapper.selectByIdForTenant(proposal.getProjectId(), tenantId);
        if (project == null) {
            throw BusinessException.of("error.contract.proposalProjectNotFound");
        }

        DraftSource src = new DraftSource(
                proposal.getEngineerId(),
                proposal.getProjectId(),
                project.getCustomerId(),
                // 提案単価は案件提示額の参考値であるため、0(ドラフトの初期値)とはしない
                proposal.getProposedUnitPrice(),
                null, null,
                "提案#" + proposal.getId() + "の成約による自動生成",
                proposal.getId(),
                null,
                null,
                proposal.getPositionId(),
                null, null);
        Contract draft = buildAndSaveDraft(src);
        recordAiOutcome(svc -> svc.onContractPositionLinked(draft));
        return draft;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Contract createDraftFromQuotation(com.ses.entity.Quotation quotation) {
        String tenantId = requireTenant();
        Long projectId = quotation.getProjectId();
        Long customerId = quotation.getCustomerId();
        if (projectId != null) {
            Project project = projectMapper.selectByIdForTenant(projectId, tenantId);
            if (project != null) {
                customerId = project.getCustomerId();
            }
        }
        // #825: 明細がある見積は行ごとに契約を作る（既存契約がある行は冪等に再利用し、
        // 不足分だけ作る。戻り値は従来どおり先頭行の契約）。
        java.util.List<com.ses.entity.QuotationLine> lines = quotationLineMapper == null
                ? java.util.List.of() : quotationLineMapper.selectByQuotationId(quotation.getId());
        if (lines != null && !lines.isEmpty()) {
            return createDraftsFromQuotationLines(quotation, lines, projectId, customerId, tenantId);
        }
        // 明細が無い旧データ（商機変換等）は従来の単行経路。
        // 冪等性: 同一見積から生成済みの契約があればそれを返す
        Contract existing = this.baseMapper.selectByQuotationForTenant(quotation.getId(), tenantId);
        if (existing != null) {
            validateLegalEntityRelations(existing, existing);
            return existing;
        }
        // 見積の契約に一意の制約は無いが、冪等の範囲は提案と同じく論理削除していない全ての契約（tenant・関連の削除を問わない）にし、
        // 上の検索で見えない契約があるのに2つ目を作らない。
        if (this.baseMapper.countActiveByQuotationIncludingHidden(quotation.getId()) > 0) {
            throw BusinessException.of(409, "error.contract.quotationAlreadyContracted");
        }
        // 見積受注からのドラフト生成は要員必須（要員なしでは契約を作れない）。
        if (quotation.getEngineerId() == null) {
            throw BusinessException.of("error.quotation.engineerRequired");
        }
        DraftSource src = new DraftSource(
                quotation.getEngineerId(),
                projectId,
                customerId,
                quotation.getUnitPrice(),
                quotation.getSettlementHoursMin(),
                quotation.getSettlementHoursMax(),
                "見積#" + quotation.getQuotationNo() + "の受注により自動生成",
                null,
                quotation.getId(),
                null,
                null,
                quotation.getWorkPeriodFrom(), quotation.getWorkPeriodTo(),
                null, quotation.getSettlementUnitMinutes(),
                quotation.getSettlementMethod(), null, null);
        return buildAndSaveDraft(src);
    }

    /**
     * 見積明細ごと契約ドラフト生成（#825）。
     * 既存契約がある行は再利用し、不足分だけ作る。見積明細IDを持たない旧契約
     * （V233以前の生成・注文経由の再利用）は要員が一致する行の契約として再利用し、
     * 2つ目を作らない。見えない契約（別tenant・関連削除・論理削除）が行を
     * 占有している場合は UNIQUE に当たる前に原因を示して拒否する。
     */
    private Contract createDraftsFromQuotationLines(com.ses.entity.Quotation quotation,
                                                    java.util.List<com.ses.entity.QuotationLine> lines,
                                                    Long projectId, Long customerId, String tenantId) {
        // 全行の要員必須を先に判定し、途中まで作ってから失敗しないようにする。
        for (com.ses.entity.QuotationLine line : lines) {
            if (line.getEngineerId() == null) {
                throw BusinessException.of("error.quotation.engineerRequired");
            }
        }
        // 明細IDなしの旧契約（注文経由で先に作られた契約を含む）は全件取り、
        // 要員が一致する行へ1件ずつ割り当てて再利用する（使った契約は除外）。
        java.util.List<Contract> legacyContracts = new java.util.ArrayList<>();
        java.util.List<Contract> byQuotation =
                this.baseMapper.selectListByQuotationForTenant(quotation.getId(), tenantId);
        if (byQuotation != null) {
            for (Contract c : byQuotation) {
                if (c.getQuotationLineId() == null) {
                    legacyContracts.add(c);
                }
            }
        }
        if (legacyContracts.isEmpty()
                && this.baseMapper.countActiveByQuotationIncludingHidden(quotation.getId()) > 0
                && lines.stream().noneMatch(line -> line.getId() != null
                        && this.baseMapper.selectByQuotationLine(line.getId(), tenantId) != null)) {
            // 見える契約が1件も無いのに契約が存在する（別tenant・関連削除等）。
            // 冪等の範囲は提案と同じく全ての契約とし、2つ目を作らない。
            throw BusinessException.of(409, "error.contract.quotationAlreadyContracted");
        }
        Contract first = null;
        for (int i = 0; i < lines.size(); i++) {
            com.ses.entity.QuotationLine line = lines.get(i);
            Contract existing = line.getId() == null ? null
                    : this.baseMapper.selectByQuotationLine(line.getId(), tenantId);
            if (existing == null) {
                for (java.util.Iterator<Contract> it = legacyContracts.iterator(); it.hasNext();) {
                    Contract legacy = it.next();
                    if (Objects.equals(legacy.getEngineerId(), line.getEngineerId())) {
                        existing = legacy;
                        it.remove();
                        break;
                    }
                }
            }
            if (existing != null) {
                validateLegalEntityRelations(existing, existing);
                if (first == null) {
                    first = existing;
                }
                continue;
            }
            if (line.getId() != null
                    && this.baseMapper.countByQuotationLineIncludingHidden(line.getId()) > 0) {
                throw BusinessException.of(409, "error.contract.quotationLineAlreadyContracted");
            }
            DraftSource src = new DraftSource(
                    line.getEngineerId(),
                    projectId,
                    customerId,
                    line.getUnitPrice(),
                    line.getSettlementMin(),
                    line.getSettlementMax(),
                    "見積#" + quotation.getQuotationNo() + "明細" + line.getLineNo()
                            + "の受注により自動生成",
                    null,
                    quotation.getId(),
                    null,
                    null,
                    quotation.getWorkPeriodFrom(), quotation.getWorkPeriodTo(),
                    line.getId(), quotation.getSettlementUnitMinutes(),
                    quotation.getSettlementMethod(), line.getOverUnitPrice(), line.getUnderUnitPrice());
            Contract draft = buildAndSaveDraft(src);
            if (first == null) {
                first = draft;
            }
        }
        return first;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Contract createDraftFromSalesOrderLine(com.ses.entity.SalesOrderLine line,
                                                  com.ses.entity.SalesOrder order) {
        String tenantId = requireTenant();
        // 冪等: 同一注文明細から生成済みの契約があればそれを返す（order_line_id UNIQUEでも防御）。
        Contract existing = this.baseMapper.selectByOrderLineForTenant(line.getId(), tenantId);
        if (existing != null) {
            validateLegalEntityRelations(existing, existing);
            return existing;
        }
        // 上の検索で見えない契約（論理削除した契約を含む）も、uk_contract_order_line（DB 全体の全ての行）と同じ範囲で数える。
        // 以前は INSERT が UNIQUE に当たり、番号の衝突として3回再試行した後「採番に失敗」になっていた。
        if (this.baseMapper.countByOrderLineIncludingHidden(line.getId()) > 0) {
            throw BusinessException.of(409, "error.contract.orderLineAlreadyContracted");
        }
        if (line.getEngineerId() == null) {
            throw BusinessException.of("error.order.engineerRequired");
        }
        Long projectId = line.getProjectId();
        Long customerId = order.getCustomerId();
        if (projectId != null) {
            Project project = projectMapper.selectByIdForTenant(projectId, tenantId);
            if (project != null) {
                customerId = project.getCustomerId();
            }
        }
        // t_contract.project_id はNOT NULLのため、案件が解決できない契約化は明確なエラーで拒否する
        if (projectId == null) {
            throw BusinessException.of(400, "error.order.projectRequired");
        }
        // #762: 見積受注時に作った未結付の契約ドラフトがあれば、新規作成せず注文明細へ
        // 結び付けて再利用する（同じ見積の「準備中」が2件並ぶ重複を防ぐ）。
        if (order.getQuotationId() != null) {
            Contract reused = reuseUnlinkedQuotationContract(line, order, projectId, customerId, tenantId);
            if (reused != null) {
                return reused;
            }
        }
        DraftSource src = new DraftSource(
                line.getEngineerId(),
                projectId,
                customerId != null ? customerId : order.getCustomerId(),
                line.getUnitPrice(),
                line.getSettlementMin(),
                line.getSettlementMax(),
                "注文#" + order.getOrderNo() + "明細" + line.getLineNo() + "の契約化により自動生成",
                null,
                order.getQuotationId(),
                line.getId(),
                null,
                // #285: 注文の期間を契約ドラフトへ引き継ぐ
                order.getStartDate(),
                order.getEndDate(),
                // #865: 精算単位も注文から引き継ぐ（見積経路と揃える。13引数版はnull固定だった）
                null, order.getSettlementUnitMinutes(),
                order.getSettlementMethod(), line.getOverUnitPrice(), line.getUnderUnitPrice());
        return buildAndSaveDraft(src);
    }

    /**
     * #762: 同じ見積由来で注文明細へ未結付の契約があれば、この明細の契約として再利用する。
     *
     * <p>再利用の条件と条件差異の扱い:
     * <ul>
     *   <li>候補は {@code quotation_id} が同じで {@code order_line_id} が未設定の契約。
     *       要員・案件・顧客がこの明細と違う契約はこの明細のドラフトではないため触らず、
     *       通常どおり新規作成する（複数明細の注文で他明細分のドラフトを奪わない）。</li>
     *   <li>「準備中」は再利用し、注文を正として売単価・精算幅・精算単位・期間を注文明細／注文へ同期する。
     *       原価・契約形態・担当営業・備考などドラフト側で編集した項目は保持する。
     *       ただし単価改定履歴がある契約の売単価は改定経由に一本化されているため、
     *       注文単価と違う場合は上書きせず理由を示して拒否する。</li>
     *   <li>「稼動中」は、売単価・精算幅・精算単位・期間が注文条件と一致する場合だけ結び付けのみ行い、
   *       精算単位が未設定（NULL）の契約は注文の単位を引き継いで結び付ける（明示設定が違う場合だけ不一致）。
     *       条件は書き換えない。一致しない稼動中・終了・解約の契約は、同じ要員・案件の契約を
     *       もう1件作ると重複稼働の恐れがあるため、新規作成もせず契約番号と状態を示して拒否する。
     *       利用者はその契約の条件を注文に合わせるか、解約・削除してから再実行する。</li>
     * </ul>
     * 候補が無ければ {@code null} を返し、呼出元が通常のドラフト生成へ進む。
     */
    private Contract reuseUnlinkedQuotationContract(com.ses.entity.SalesOrderLine line,
                                                    com.ses.entity.SalesOrder order,
                                                    Long projectId, Long customerId, String tenantId) {
        List<Contract> candidates = this.baseMapper.selectUnlinkedByQuotationForUpdateForTenant(
                order.getQuotationId(), tenantId);
        List<Contract> matching = candidates.stream()
                .filter(c -> Objects.equals(c.getEngineerId(), line.getEngineerId())
                        && Objects.equals(c.getProjectId(), projectId)
                        && Objects.equals(c.getCustomerId(), customerId))
                .toList();
        if (matching.isEmpty()) {
            return null;
        }
        for (Contract candidate : matching) {
            boolean preparing = StatusConstants.CONTRACT_PREPARING.equals(candidate.getStatus());
            boolean activeWithSameConditions = StatusConstants.CONTRACT_ACTIVE.equals(candidate.getStatus())
                    && orderConditionsMatch(candidate, line, order);
            if (preparing || activeWithSameConditions) {
                return linkQuotationContractToOrderLine(candidate, line, order, tenantId, preparing);
            }
        }
        Contract first = matching.get(0);
        throw BusinessException.of(409, "error.contract.quotationDraftNotReusable",
                first.getContractNo() == null ? String.valueOf(first.getId()) : first.getContractNo(),
                first.getStatus() == null ? "" : first.getStatus());
    }

    /** 稼動中契約を書き換えずに結び付けてよいか（注文側で未設定の条件は比較しない）。 */
    private boolean orderConditionsMatch(Contract contract, com.ses.entity.SalesOrderLine line,
                                         com.ses.entity.SalesOrder order) {
        return (line.getUnitPrice() == null || sameAmount(contract.getSellingPrice(), line.getUnitPrice()))
                && (line.getSettlementMin() == null || sameAmount(contract.getSettlementHoursMin(), line.getSettlementMin()))
                && (line.getSettlementMax() == null || sameAmount(contract.getSettlementHoursMax(), line.getSettlementMax()))
                // 契約側NULLは「未設定」として扱い従来どおり結付け可（結付け時に注文の単位を引き継ぐ）。
                // 明示的に設定された単位が注文と違う場合だけ不一致にする。
                && (order.getSettlementUnitMinutes() == null
                        || contract.getSettlementUnitMinutes() == null
                        || Objects.equals(contract.getSettlementUnitMinutes(), order.getSettlementUnitMinutes()))
                // #858: 精算方式・直接指定単価も注文条件と一致する場合だけ書き換えずに結び付ける。
                && (order.getSettlementMethod() == null
                        || Objects.equals(com.ses.service.billing.SettlementMethod
                                .parseOrUpDown(contract.getSettlementMethod()).value(),
                                com.ses.service.billing.SettlementMethod
                                        .parseOrUpDown(order.getSettlementMethod()).value()))
                && (line.getOverUnitPrice() == null
                        || com.ses.service.billing.SettlementMethod.DIRECT
                                != com.ses.service.billing.SettlementMethod
                                        .parseOrUpDown(order.getSettlementMethod())
                        || sameAmount(contract.getOverUnitPrice(), line.getOverUnitPrice()))
                && (line.getUnderUnitPrice() == null
                        || com.ses.service.billing.SettlementMethod.DIRECT
                                != com.ses.service.billing.SettlementMethod
                                        .parseOrUpDown(order.getSettlementMethod())
                        || sameAmount(contract.getUnderUnitPrice(), line.getUnderUnitPrice()))
                && (order.getStartDate() == null || Objects.equals(contract.getStartDate(), order.getStartDate()))
                && (order.getEndDate() == null || Objects.equals(contract.getEndDate(), order.getEndDate()));
    }

    /**
     * 既存契約を注文明細へ結び付ける。{@code syncOrderConditions} のとき（準備中）は
     * 売単価・精算幅・精算単位・期間を注文条件へ同期し、それ以外の編集済み項目は保持する。
     */
    private Contract linkQuotationContractToOrderLine(Contract candidate,
                                                      com.ses.entity.SalesOrderLine line,
                                                      com.ses.entity.SalesOrder order,
                                                      String tenantId, boolean syncOrderConditions) {
        Integer expectedVersion = candidate.getVersion();
        if (syncOrderConditions) {
            if (line.getUnitPrice() != null && !sameAmount(candidate.getSellingPrice(), line.getUnitPrice())
                    && !priceHistoryMapper.selectByContractIdForTenant(candidate.getId(), tenantId).isEmpty()) {
                throw BusinessException.of(409, "error.contract.quotationDraftPriceHistory",
                        candidate.getContractNo() == null ? String.valueOf(candidate.getId()) : candidate.getContractNo());
            }
            if (line.getUnitPrice() != null) {
                candidate.setSellingPrice(line.getUnitPrice());
            }
            if (line.getSettlementMin() != null) {
                candidate.setSettlementHoursMin(line.getSettlementMin());
            }
            if (line.getSettlementMax() != null) {
                candidate.setSettlementHoursMax(line.getSettlementMax());
            }
            // #865: 精算単位も注文を正として同期する（見積由来の値のまま丸めがずれないように）
            if (order.getSettlementUnitMinutes() != null) {
                candidate.setSettlementUnitMinutes(order.getSettlementUnitMinutes());
            }
            // #858: 精算方式・直接指定単価も注文を正として同期する。
            if (order.getSettlementMethod() != null) {
                candidate.setSettlementMethod(order.getSettlementMethod());
                candidate.setOverUnitPrice(line.getOverUnitPrice());
                candidate.setUnderUnitPrice(line.getUnderUnitPrice());
            }
            if (order.getStartDate() != null) {
                candidate.setStartDate(order.getStartDate());
            }
            if (order.getEndDate() != null) {
                candidate.setEndDate(order.getEndDate());
            } else if (candidate.getEndDate() != null && candidate.getStartDate() != null
                    && candidate.getEndDate().isBefore(candidate.getStartDate())) {
                // 注文に終了日が無く、開始日だけ後ろへずれて期間が逆転する場合は終了日を未設定へ戻す。
                candidate.setEndDate(null);
            }
        }
        if (!syncOrderConditions && candidate.getSettlementUnitMinutes() == null
                && order.getSettlementUnitMinutes() != null) {
            // 稼動中契約の精算単位が未設定（NULL）なら注文の単位を引き継ぐ。
            candidate.setSettlementUnitMinutes(order.getSettlementUnitMinutes());
        }
        candidate.setOrderLineId(line.getId());
        String linkNote = "注文#" + order.getOrderNo() + "明細" + line.getLineNo() + "の契約化により紐付け";
        if (candidate.getRemarks() == null || candidate.getRemarks().isBlank()) {
            candidate.setRemarks(linkNote);
        } else if (!candidate.getRemarks().contains(linkNote)) {
            candidate.setRemarks(candidate.getRemarks() + "\n" + linkNote);
        }
        validateReferencesForTenant(candidate, tenantId);
        validate(candidate, candidate);
        int updated;
        try {
            updated = this.baseMapper.updateByIdForTenant(candidate, tenantId, expectedVersion);
        } catch (DuplicateKeyException e) {
            // 同じ明細を並行して契約化した勝者がいれば、その契約を返す（新規作成経路と同じ冪等化）。
            Contract winner = this.baseMapper.selectByOrderLineForUpdateForTenant(line.getId(), tenantId);
            if (winner != null) {
                return winner;
            }
            throw e;
        }
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        candidate.setVersion(versionOf(candidate) + 1);
        extendTreatmentInfoRetention(candidate.getId(), candidate.getEndDate());
        staffingSync.syncActual(candidate.getId());
        checkComplianceAndRecord(candidate, "PUT");
        return candidate;
    }

    /**
     * 契約ドラフト生成の既定値規約を一箇所に集約する（提案経由・見積経由の共通合流点）。
     * 既定値: 原価0・契約形態=準委任・開始=生成元の期間開始（無ければ翌月1日）・終了=生成元の期間終了・ステータス=準備中・
     * 主担当営業フォールバック（退職済みなら未帰属NULL）。採番・検証は saveWithBusinessRules で再利用。
     */
    private Contract buildAndSaveDraft(DraftSource src) {
        Contract contract = new Contract();
        contract.setProposalId(src.proposalId());
        contract.setQuotationId(src.quotationId());
        contract.setOrderLineId(src.orderLineId());
        contract.setQuotationLineId(src.quotationLineId());
        contract.setPositionId(src.positionId());
        contract.setEngineerId(src.engineerId());
        contract.setProjectId(src.projectId());
        contract.setCustomerId(src.customerId());
        contract.setContractType("準委任");
        // NOT NULL制約のため NULL 単価は0(ドラフトのため後で編集)。
        contract.setSellingPrice(src.sellingPrice() != null ? src.sellingPrice() : BigDecimal.ZERO);
        // 原価単価はドラフト段階では未確定のため0を仮置き。
        contract.setCostPrice(BigDecimal.ZERO);
        contract.setSettlementHoursMin(src.settlementMin());
        contract.setSettlementHoursMax(src.settlementMax());
        // 精算単位（#828）も見積から引き継ぐ（#825 の残留対応）。
        contract.setSettlementUnitMinutes(src.settlementUnitMinutes());
        // 精算方式と直接指定単価（#858）も生成元から引き継ぐ。直接指定以外は検証側で単価を落とす。
        contract.setSettlementMethod(src.settlementMethod());
        contract.setOverUnitPrice(src.overUnitPrice());
        contract.setUnderUnitPrice(src.underUnitPrice());
        // 生成元に期間があれば引き継ぎ、無ければ従来どおり翌月1日開始・終了日未設定
        contract.setStartDate(src.startDate() != null
                ? src.startDate()
                : requireBusinessDate().plusMonths(1).withDayOfMonth(1));
        contract.setEndDate(src.endDate());
        contract.setStatus("準備中");
        contract.setRemarks(src.remarks());
        // 主担当営業を引き継ぐ。退職済み(無効/削除)なら未帰属(NULL)でドラフト生成し後続の担当設定に委ねる。
        Long primaryId = engineerSalesService.findPrimarySalesUserId(src.engineerId());
        if (primaryId != null && !engineerSalesService.isActiveSalesUser(primaryId)) {
            primaryId = null;
        }
        contract.setSalesUserId(primaryId);

        try {
            saveWithBusinessRules(contract);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            if (src.orderLineId() != null) {
                Contract existing = baseMapper.selectByOrderLineForUpdateForTenant(
                        src.orderLineId(), requireTenant());
                if (existing != null) {
                    return existing;
                }
            }
            if (src.quotationLineId() != null) {
                Contract existing = baseMapper.selectByQuotationLineForUpdateForTenant(
                        src.quotationLineId(), requireTenant());
                if (existing != null) {
                    return existing;
                }
            }
            throw e;
        }
        return contract;
    }

    /**
     * 手で入れた番号の作成・更新が一意の制約に当たった時の例外。当たった制約が分かれば原因ごとのエラー（409）にし、分からなければ
     * 以前の通りそのまま投げる。
     */
    private static RuntimeException duplicateOnManualNumber(DuplicateKeyException e) {
        ContractUniqueKey violated = ContractUniqueKey.violatedBy(e);
        if (violated == ContractUniqueKey.CONTRACT_NO) {
            return BusinessException.of(409, "error.contract.numberDuplicate");
        }
        if (violated != ContractUniqueKey.UNKNOWN) {
            return sourceAlreadyContracted(violated);
        }
        return e;
    }

    /** 採番が振る契約番号の形（{@link #generateContractNo}。数字は ASCII だけ）。 */
    private static final java.util.regex.Pattern CONTRACT_NO_FORM = java.util.regex.Pattern.compile("C-[0-9]{6}-[0-9]{4}");

    /**
     * 手で入れた契約番号を NFKC で正規化し、前後の空白を取る（空なら {@code null}＝採番に任せる）。{@code contract_no} の照合順序
     * （{@code utf8mb4_unicode_ci}）は全角と半角を等しく比べるので、全角の数字の番号は採番の番号と UNIQUE で当たる一方、採番の最後の
     * 番号（4 桁の ASCII の数字だけを数える）には数えられず、その月の採番が止まり続ける（ENT-CONTRACT-NO review F2）。
     */
    static String normalizeContractNo(String contractNo) {
        if (contractNo == null) {
            return null;
        }
        String normalized = java.text.Normalizer.normalize(contractNo, java.text.Normalizer.Form.NFKC).strip();
        return normalized.isEmpty() ? null : normalized;
    }

    /**
     * 採番の頭（{@code C-}。照合順序が大文字小文字を同一視するので {@code c-} も）で始まる番号は、採番と同じ形
     * （{@code C-yyyyMM-NNNN}、ASCII）だけを受け、それ以外は 400 で拒む。小文字の {@code c-} や照合順序で無視されうる文字を含む番号は
     * 採番の番号と UNIQUE で等しくなりうるのに最後の番号に数えられず、桁や文字の違う番号は採番の頭の番号の形を崩すため。
     * {@code C-} で始まらない番号（{@code MANUAL-001} など）はそのまま受ける。
     */
    static void requireContractNoForm(String normalized) {
        if (normalized != null && normalized.regionMatches(true, 0, "C-", 0, 2)
                && !CONTRACT_NO_FORM.matcher(normalized).matches()) {
            throw BusinessException.of(400, "error.contract.numberFormatInvalid");
        }
    }

    /**
     * 契約番号以外の一意の制約（同じ提案・同じ自動更新の元の契約・同じ注文明細の契約が既にある）に当たった時のエラー。番号を変えても
     * 同じ制約に当たるので、採番の失敗（再試行してください）とは分ける。
     */
    private static BusinessException sourceAlreadyContracted(ContractUniqueKey violated) {
        return switch (violated) {
            case ACTIVE_PROPOSAL -> BusinessException.of(409, "error.contract.proposalAlreadyContracted");
            case ACTIVE_RENEWAL_SOURCE -> BusinessException.of(409, "error.contract.renewalAlreadyCreated");
            case ORDER_LINE -> BusinessException.of(409, "error.contract.orderLineAlreadyContracted");
            default -> throw new IllegalArgumentException(violated.name());
        };
    }

    /** write時の会計日付は、現在tenantの会計timezoneでclock snapshotを解釈する。 */
    private LocalDate requireBusinessDate() {
        if (legalEntityContextService == null) {
            return LocalDate.now();
        }
        try {
            return legalEntityContextService.requireCurrentDate();
        } catch (Exception e) {
            return LocalDate.now();
        }
    }

    // ===== 契約単価の改定履歴（contract-price-history / P6） =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void validatePriceRevision(Long contractId, String applyFromMonth, BigDecimal selling,
                                      BigDecimal cost) {
        String tenantId = requireTenant();
        // 申請作成まで契約行ロックを保持し、検査した状態と申請snapshotの版を直列化する。
        Contract contract = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of("error.contract.notFound");
        }
        validatePriceRevision(contract, applyFromMonth, selling, cost);
    }

    /** 単価改定の業務検査の正本。申請時（#631）と承認時の両方から同じ内容で実行する。 */
    private java.time.YearMonth validatePriceRevision(Contract contract, String applyFromMonth,
                                                      BigDecimal selling, BigDecimal cost) {
        if (selling == null || selling.signum() <= 0 || cost == null || cost.signum() < 0) {
            throw BusinessException.of("error.contract.priceRevision.invalidAmount");
        }
        java.time.YearMonth applyFrom;
        try {
            applyFrom = java.time.YearMonth.parse(applyFromMonth);
        } catch (Exception e) {
            throw BusinessException.of("error.contract.priceRevision.invalidMonth");
        }
        if (contract.getStartDate() != null
                && applyFrom.isBefore(java.time.YearMonth.from(contract.getStartDate()))) {
            throw BusinessException.of("error.contract.priceRevision.beforeStart");
        }
        return applyFrom;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean revisePrice(Long contractId, String applyFromMonth, BigDecimal selling,
                               BigDecimal cost, String reason) {
        String tenantId = requireTenant();
        // 行ロックで同月改定同士・通常更新・同期と直列化する（R3R-29）。
        Contract contract = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of("error.contract.notFound");
        }
        validateLegalEntityRelations(contract, contract);
        // 申請時に検査済みでも、承認までの間に契約が変わり得るため適用時に再検査する。
        java.time.YearMonth applyFrom = validatePriceRevision(contract, applyFromMonth, selling, cost);

        List<com.ses.entity.ContractPriceHistory> histories = priceHistoryMapper.selectByContractIdForTenant(
                contractId, tenantId);

        // 初回改定なら契約開始月・現行単価の初期履歴を自動補完（R1-3）。
        if (histories.isEmpty() && contract.getStartDate() != null) {
            String startMonth = java.time.YearMonth.from(contract.getStartDate()).toString();
            if (!startMonth.equals(applyFromMonth)) {
                com.ses.entity.ContractPriceHistory initial = new com.ses.entity.ContractPriceHistory();
                initial.setContractId(contractId);
                initial.setApplyFromMonth(startMonth);
                initial.setSellingPrice(contract.getSellingPrice());
                initial.setCostPrice(contract.getCostPrice());
                initial.setReason("初期単価(自動補完)");
                priceHistoryMapper.insert(initial);
                histories.add(initial);
            }
        }

        // upsert（contract_id + apply_from_month 一意）。
        com.ses.entity.ContractPriceHistory existing = histories.stream()
                .filter(h -> applyFromMonth.equals(h.getApplyFromMonth()))
                .findFirst().orElse(null);
        if (existing != null) {
            existing.setSellingPrice(selling);
            existing.setCostPrice(cost);
            existing.setReason(reason);
            if (priceHistoryMapper.updateByIdForContractTenant(existing, contractId, tenantId) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } else {
            com.ses.entity.ContractPriceHistory rev = new com.ses.entity.ContractPriceHistory();
            rev.setContractId(contractId);
            rev.setApplyFromMonth(applyFromMonth);
            rev.setSellingPrice(selling);
            rev.setCostPrice(cost);
            rev.setReason(reason);
            priceHistoryMapper.insert(rev);
            histories.add(rev);
        }

        // t_contract の現在単価を「当月時点で有効な履歴」で再計算（新履歴そのものではなくリゾルバで解決）。
        List<com.ses.entity.ContractPriceHistory> fresh = priceHistoryMapper.selectByContractIdForTenant(
                contractId, tenantId);
        com.ses.service.billing.ContractPriceResolver.ResolvedPrice current =
                com.ses.service.billing.ContractPriceResolver.resolveFrom(
                        contract, java.time.YearMonth.from(requireBusinessDate()), fresh);
        // 単価列だけを部分UPDATEし、他項目を巻き戻さない（R3R-29）。
        if (this.baseMapper.updatePriceOnlyForTenant(contractId, tenantId, versionOf(contract),
                current.getSellingPrice(), current.getCostPrice()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        // 未確定の既存勤怠（applyFromMonth以降）の金額を再計算
        List<WorkRecord> unconfirmedRecords = workRecordMapper.selectUnconfirmedByContractIdForTenant(
                contractId, applyFromMonth, tenantId);
        for (WorkRecord wr : unconfirmedRecords) {
            if (wr.getActualHours() != null) {
                java.time.YearMonth ym = java.time.YearMonth.parse(wr.getWorkMonth());
                com.ses.service.billing.ContractPriceResolver.ResolvedPrice rp =
                        com.ses.service.billing.ContractPriceResolver.resolveFrom(contract, ym, fresh);
                // 単価改定で金額を再計算したら精算内訳も追随させる（#824）。
                // 精算単位の丸め（#828）も実績保存時と同じく適用する。
                java.math.BigDecimal settlementHours = com.ses.service.billing.SettlementCalculator
                        .roundToUnit(wr.getActualHours(), contract.getSettlementUnitMinutes());
                com.ses.service.billing.SettlementMethod method =
                        com.ses.service.billing.SettlementMethod.parseOrUpDown(contract.getSettlementMethod());
                com.ses.service.billing.SettlementCalculator.Breakdown breakdown =
                        com.ses.service.billing.SettlementCalculator.breakdown(
                                rp.getSellingPrice(),
                                contract.getSettlementHoursMin(),
                                contract.getSettlementHoursMax(),
                                settlementHours, method,
                                contract.getOverUnitPrice(), contract.getUnderUnitPrice());
                BigDecimal bAmt = breakdown.amount();
                BigDecimal pAmt = rp.getCostPrice() != null ? com.ses.service.billing.SettlementCalculator.calc(
                        rp.getCostPrice(),
                        contract.getSettlementHoursMin(),
                        contract.getSettlementHoursMax(),
                        settlementHours,
                        com.ses.service.billing.SettlementCalculator.costMethod(method,
                                contract.getCostOverUnitPrice(), contract.getCostUnderUnitPrice()),
                        contract.getCostOverUnitPrice(), contract.getCostUnderUnitPrice()) : null;
                int updated = workRecordMapper.updateBillingAndPayment(
                        wr.getId(), wr.getActualHours(), bAmt, rp.getSellingPrice(), pAmt,
                        breakdown.overHours(), breakdown.underHours(),
                        breakdown.overUnitPrice(), breakdown.underUnitPrice(),
                        wr.getVersion(), tenantId);
                if (updated != 1) {
                    throw BusinessException.of(409, "error.common.optimisticLock");
                }
            }
        }

        // 過去遡及かつ確定済み実績があれば警告。
        boolean retroactive = applyFrom.isBefore(java.time.YearMonth.now());
        if (retroactive) {
            long confirmed = workRecordMapper.countConfirmedByContractIdForTenant(contractId, applyFromMonth, tenantId);
            return confirmed > 0;
        }
        return false;
    }

    @Override
    public List<com.ses.entity.ContractPriceHistory> priceHistory(Long contractId) {
        return priceHistoryMapper.selectByContractIdForTenant(contractId, requireTenant());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteFuturePriceRevision(Long contractId, String applyFromMonth) {
        java.time.YearMonth applyFrom;
        try {
            applyFrom = java.time.YearMonth.parse(applyFromMonth);
        } catch (Exception e) {
            throw BusinessException.of("error.contract.priceRevision.invalidMonth");
        }
        // 将来予約（当月より後）のみ削除可。当月以前は精算に使われている可能性があるためロック。
        if (!applyFrom.isAfter(java.time.YearMonth.from(requireBusinessDate()))) {
            throw BusinessException.of("error.contract.priceRevision.pastLocked");
        }
        String tenantId = requireTenant();
        Contract contract = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract != null) {
            validateLegalEntityRelations(contract, contract);
        }
        priceHistoryMapper.deleteByContractAndMonthForTenant(contractId, applyFromMonth, tenantId);
    }

    @Override
    public void updateRenewalDecision(Long contractId, String decision) {
        String tenantId = requireTenant();
        if (decision != null
                && !com.ses.common.constant.RenewalState.DECISION_CONTINUE.equals(decision)
                && !com.ses.common.constant.RenewalState.DECISION_END.equals(decision)) {
            throw BusinessException.of(400, "error.contract.invalidRenewalDecision");
        }
        Contract contract = this.baseMapper.selectByIdForUpdateForTenant(contractId, tenantId);
        if (contract == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        validateLegalEntityRelations(contract, contract);
        // updateById(エンティティ) は使えない。Contract には renewalDecision の他にも
        // salesUserId / commissionBaseType / commissionRate が @TableField(updateStrategy = ALWAYS)
        // で定義されており、空の patch エンティティを渡すとそれらも SET 句に含まれて NULL 上書き
        // されてしまう（担当営業とインセンティブ個別設定が消える）。ALWAYS は「全項目を送る単一経路」
        // 前提の指定のため、部分更新はカラムを明示する UpdateWrapper で行う。
        if (this.baseMapper.updateRenewalDecisionForTenant(contractId, tenantId, versionOf(contract), decision) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (com.ses.common.constant.RenewalState.DECISION_CONTINUE.equals(decision)) {
            Contract updated = this.baseMapper.selectByIdForTenant(contractId, tenantId);
            recordAiOutcome(svc -> svc.onContractRenewalContinued(updated != null ? updated : contract));
        }
    }

    private void recordAiOutcome(java.util.function.Consumer<com.ses.service.ai.AiOutcomeService> action) {
        if (aiOutcomeService == null) {
            return;
        }
        com.ses.service.ai.AiOutcomeService svc = aiOutcomeService.getIfAvailable();
        if (svc != null) {
            action.accept(svc);
        }
    }

    /**
     * ドラフト生成の入力値オブジェクト（提案・見積の両方から渡される）。
     */
    private record DraftSource(
            Long engineerId,
            Long projectId,
            Long customerId,
            BigDecimal sellingPrice,
            BigDecimal settlementMin,
            BigDecimal settlementMax,
            String remarks,
            Long proposalId,
            Long quotationId,
            Long orderLineId,
            Long positionId,
            java.time.LocalDate startDate,
            java.time.LocalDate endDate,
            Long quotationLineId,
            Integer settlementUnitMinutes,
            String settlementMethod,
            BigDecimal overUnitPrice,
            BigDecimal underUnitPrice) {

        /** 見積明細結び付きが無い生成元（提案・注文・明細なし見積）用。 */
        DraftSource(Long engineerId, Long projectId, Long customerId, BigDecimal sellingPrice,
                    BigDecimal settlementMin, BigDecimal settlementMax, String remarks,
                    Long proposalId, Long quotationId, Long orderLineId, Long positionId,
                    java.time.LocalDate startDate, java.time.LocalDate endDate) {
            this(engineerId, projectId, customerId, sellingPrice, settlementMin, settlementMax,
                    remarks, proposalId, quotationId, orderLineId, positionId, startDate, endDate,
                    null, null, null, null, null);
        }
    }
}
