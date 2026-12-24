package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.BpBankAccount;
import com.ses.entity.BpCompany;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.BpCompanyService;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * BP口座変更を承認engineへ接続するadapter（external-customer-bp-portal design §3・R3.4）。
 * - 申請: BP portalがPENDING口座を作成し、本adapter経由で承認申請する。
 * - 承認適用: {@link BpCompanyService#updateBankAccountApproval}（PENDING→APPROVED）を呼ぶ。
 *   承認前は口座はPENDINGのまま（支払先として未反映: R3.4）。
 */
@Component
public class BpBankAccountChangeAdapter implements ApprovalTargetAdapter {

    private final BpBankAccountMapper bankAccountMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final BpCompanyService bpCompanyService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public BpBankAccountChangeAdapter(BpBankAccountMapper bankAccountMapper,
                                      BpCompanyMapper bpCompanyMapper,
                                      BpCompanyService bpCompanyService,
                                      com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.bankAccountMapper = bankAccountMapper;
        this.bpCompanyMapper = bpCompanyMapper;
        this.bpCompanyService = bpCompanyService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String requestType() {
        return "bp_bank_account.change";
    }

    @Override
    public Set<String> supportedRequestTypes() {
        return Set.of("bp_bank_account.change");
    }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        BpBankAccount account = require(targetId);
        BpCompany company = account.getBpCompanyId() == null ? null
                : bpCompanyMapper.selectById(account.getBpCompanyId());
        BpBankAccount previous = previousApprovedAccount(account);
        boolean fromPortal = command != null && "BP_PORTAL".equals(String.valueOf(command.get("source")));

        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("bankAccountId", account.getId());
        payload.put("bpCompanyId", account.getBpCompanyId());
        payload.put("bpCompanyName", company == null ? "" : company.getLegalName());
        payload.put("maskedLabel", account.getMaskedLabel());
        payload.put("bankName", account.getBankName());
        payload.put("branchName", account.getBranchName());
        payload.put("accountType", account.getAccountType());
        payload.put("accountHolder", account.getAccountHolder());
        payload.put("previousBankAccountId", previous == null ? "" : previous.getId());
        payload.put("source", fromPortal ? "BP_PORTAL" : "");

        // 差分は画面が読む {項目: {label, before, after}} 形で保存する（#1201）。
        // 口座番号は下4桁のmaskedLabelだけを出し、全文は出さない。
        // 項目名に bank/account を含め、既存の口座閲覧権限マスクをそのまま効かせる。
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("bpCompanyName", ApprovalPayloads.diff("BP会社",
                company == null ? "" : company.getLegalName(),
                company == null ? "" : company.getLegalName()));
        if (fromPortal) {
            diff.put("requestSource", ApprovalPayloads.diff("申請経路", "",
                    "approval.diffValue.bpPortal"));
        }
        diff.put("bankAccount", ApprovalPayloads.diff("振込先口座",
                describe(previous), describe(account)));
        diff.put("bankAccountHolder", ApprovalPayloads.diff("口座名義",
                previous == null ? "" : previous.getAccountHolder(),
                account.getAccountHolder()));
        diff.put("bankAccountValidFrom", ApprovalPayloads.diff("新しい口座の有効開始日",
                previous == null || previous.getValidFrom() == null ? "" : previous.getValidFrom().toString(),
                account.getValidFrom() == null ? "" : account.getValidFrom().toString()));
        return new ApprovalSnapshot(1L, null, null, payload, diff);
    }

    /** 現在有効な承認済み口座（変更前の振込先）。無ければnull。 */
    private BpBankAccount previousApprovedAccount(BpBankAccount account) {
        if (account.getBpCompanyId() == null) {
            return null;
        }
        LambdaQueryWrapper<BpBankAccount> wrapper = new LambdaQueryWrapper<BpBankAccount>()
                .eq(BpBankAccount::getBpCompanyId, account.getBpCompanyId())
                .eq(BpBankAccount::getApprovalStatus, "APPROVED")
                .ne(BpBankAccount::getId, account.getId())
                .orderByDesc(BpBankAccount::getValidFrom)
                .orderByDesc(BpBankAccount::getId);
        if (account.getValidFrom() != null) {
            wrapper.and(w -> w.isNull(BpBankAccount::getValidTo)
                    .or().ge(BpBankAccount::getValidTo, account.getValidFrom()));
        }
        java.util.List<BpBankAccount> candidates = bankAccountMapper.selectList(wrapper);
        return candidates == null || candidates.isEmpty() ? null : candidates.get(0);
    }

    /** 銀行・支店・種別・下4桁だけの表示（口座番号全文は出さない）。 */
    private static String describe(BpBankAccount account) {
        if (account == null) {
            return "";
        }
        String type = "CURRENT".equals(account.getAccountType()) ? "当座" : "普通";
        return String.join(" ",
                account.getBankName() == null ? "" : account.getBankName(),
                account.getBranchName() == null ? "" : account.getBranchName(),
                type,
                account.getMaskedLabel() == null ? "" : account.getMaskedLabel()).trim();
    }

    @Override
    public long currentVersion(Long targetId) {
        // 口座行には楽観ロックversionがないため固定1（適用時のPENDING CASが排他を担う）
        return 1L;
    }

    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        Object bankAccountId = snapshot.payload().get("bankAccountId");
        if (bankAccountId == null) {
            throw BusinessException.of(400, "error.portal.bp.accountInvalid");
        }
        com.ses.entity.BpBankAccount account = bankAccountMapper.selectById(Long.valueOf(bankAccountId.toString()));
        if (account == null) {
            throw BusinessException.of(400, "error.portal.bp.accountInvalid");
        }
        if (!"PENDING".equals(account.getApprovalStatus())) {
            throw BusinessException.of(409, "error.portal.bp.accountNotPending");
        }
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        Map<String, Object> payload = com.ses.service.approval.ApprovalPayloads.read(objectMapper,
                request.getPayloadJson());
        Object bankAccountId = payload == null ? null : payload.get("bankAccountId");
        if (bankAccountId == null) {
            throw new IllegalStateException("口座変更のpayloadにbankAccountIdがありません");
        }
        // PENDING→APPROVEDのCAS。申請者（BP担当営業）を承認操作者として記録する
        bpCompanyService.updateBankAccountApproval(Long.valueOf(bankAccountId.toString()),
                "APPROVED", request.getApplicantId());
    }

    private com.ses.entity.BpBankAccount require(Long targetId) {
        com.ses.entity.BpBankAccount account = targetId == null ? null : bankAccountMapper.selectById(targetId);
        if (account == null) {
            throw BusinessException.of(404, "error.portal.bp.accountInvalid");
        }
        return account;
    }
}
