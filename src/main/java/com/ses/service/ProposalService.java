package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.entity.Proposal;
import com.ses.dto.proposal.ProposalKanbanDto;

import java.util.List;

/**
 * 提案サービスインターフェース
 */
public interface ProposalService extends IService<Proposal> {

    /**
     * かんばんリスト取得
     *
     * @return 提案かんばんDTOリスト
     */
    List<ProposalKanbanDto> getKanbanList();
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<ProposalKanbanDto> getKanbanPage(String status, Long current, Long size, String keyword);

    /**
     * ステータス変更
     *
     * @param id        提案ID
     * @param newStatus 新ステータス
     */
    void changeStatus(Long id, String newStatus);

    /**
     * アクティブな重複提案を検索する
     *
     * @param engineerId 要員ID
     * @param customerId 顧客ID
     * @param excludeId 除外する提案ID
     * @return アクティブな重複提案のリスト
     */
    List<ProposalKanbanDto> findActiveDuplicates(Long engineerId, Long customerId, Long excludeId);

    /**
     * 案件の顧客に対する、要員のアクティブな重複提案を検索する。案件は社内で共有するため、
     * 顧客が閲覧者の範囲外でも、案件を見てよければ調べられる（#1505）。返すのは渡した要員の提案だけ。
     *
     * @param engineerId 要員ID
     * @param projectId 案件ID
     * @param excludeId 除外する提案ID
     * @return アクティブな重複提案のリスト
     */
    List<ProposalKanbanDto> findActiveDuplicatesForProject(Long engineerId, Long projectId, Long excludeId);

    /**
     * 要員の提案履歴を取得する
     *
     * @param engineerId 要員ID
     * @return 提案履歴のリスト
     */
    List<ProposalKanbanDto> getProposalHistory(Long engineerId);

    /**
     * スキルシートを生成して提案へ保存し、保存ファイル名を返す。
     *
     * @param proposalId 提案ID
     * @param anonymize  匿名化するか
     * @param template   テンプレート（任意）
     * @param format     PDF または EXCEL
     * @return 保存ファイル名
     */
    String exportAndSaveSkillSheet(Long proposalId, boolean anonymize, String template, String format);

    /** 年齢・性別・最寄駅の出力選択を含むスキルシート出力（#830）。 */
    String exportAndSaveSkillSheet(Long proposalId,
                                   com.ses.dto.skillsheet.SkillSheetOptions options, String format);

    /** 見送りの提案を削除する（#1753）。契約・見積・面談が参照しているものは断る。 */
    void deleteClosed(Long id);
}
