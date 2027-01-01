package com.ses.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.bpcompany.BpBankAccountDto;
import com.ses.dto.bpcompany.BpCompanyDto;
import com.ses.dto.bpcompany.BpDuplicateCandidateDto;
import com.ses.dto.bpcompany.BpTermsDto;
import com.ses.entity.BpBankAccount;
import com.ses.entity.BpCompany;
import com.ses.entity.BpTerms;

import java.time.LocalDate;
import java.util.List;

public interface BpCompanyService extends IService<BpCompany> {

    Page<BpCompanyDto> searchBpCompanies(String keyword, String entityType, String status, long current, long size);

    /** 指定したBP会社だけの一覧（担当範囲の絞り込みは通常の検索と同じ。空なら0件）。 */
    Page<BpCompanyDto> searchBpCompaniesByIds(java.util.Collection<Long> ids, long current, long size);

    /**
     * tenant条件をSQL側で適用する検索。候補取得のように取得件数上限がある経路では、
     * 全tenant分を取得してから絞り込むと自tenantの候補が上限で打ち切られるため、
     * tenantId（BP会社の数値tenant_id）を検索条件として渡す。営業データスコープは
     * 通常検索と同じく適用される。tenantId が null の場合は通常検索と同じ。
     */
    Page<BpCompanyDto> searchBpCompanies(String keyword, String entityType, String status, long current, long size,
                                         Long tenantId);

    BpCompanyDto getBpCompanyDetail(Long id);

    /**
     * 子リソース操作の前提としてBP会社の存在を確認し、営業データ範囲が
     * 有効なときは担当外も含めて404にする。範囲OFFでも不存在は404
     * （孤児の子行を作らせない）。
     */
    BpCompany requireAccessibleBpCompany(Long id);

    BpCompany createBpCompany(BpCompany bpCompany);

    /**
     * 重複候補の検索（#317、R1.5）。同一テナント内で正規化名称・法人番号・
     * 適格請求書登録番号のいずれかが一致する会社を返す。警告用で、登録は拒否しない。
     */
    List<BpDuplicateCandidateDto> findDuplicateCandidates(String legalName, String corporateNumber,
                                                          String invoiceRegistrationNumber, Long excludeId);

    BpCompany updateBpCompany(BpCompany bpCompany);

    /**
     * 基本情報編集用の更新（#315）。
     * {@code presentFields} に出現し値が空の任意項目だけを NULL クリアし、
     * 未送信の項目は既存値を保持する。
     */
    BpCompany updateBpCompany(BpCompany bpCompany, java.util.Set<String> presentFields);

    void updateComplianceApplicability(Long id, String applicability, String note, Long operatorUserId);

    // 口座管理
    BpBankAccountDto addBankAccount(Long bpCompanyId, String bankName, String branchName, String accountType, String accountNumber, String accountHolder, LocalDate validFrom, LocalDate validTo);

    List<BpBankAccountDto> getBankAccounts(Long bpCompanyId);

    /** 口座申請の承認/却下。PENDING以外からの遷移は状態CASで拒否する。 */
    void updateBankAccountApproval(Long bankAccountId, String approvalStatus, Long operatorUserId);

    // 条件管理
    BpTerms addTerms(Long bpCompanyId, BpTerms terms);

    BpTermsDto getActiveTermsAsOf(Long bpCompanyId, LocalDate targetDate);

    /** 取引の記録が無いBP会社を削除する（#1753）。記録があれば内訳を添えて断る。 */
    void deleteUnreferenced(Long id);
}
