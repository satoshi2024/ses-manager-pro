package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.entity.Contract;
import com.ses.entity.Proposal;

import java.time.LocalDate;

/**
 * 契約サービスインターフェース
 */
public interface ContractService extends IService<Contract> {

    /**
     * 契約番号採番
     * @param baseDate 基準日
     * @return 契約番号 (C-YYYYMM-NNNN)
     */
    String generateContractNo(LocalDate baseDate);

    /**
     * 業務ルール付き保存（採番＋検証＋要員連動＋労務コンプライアンスチェック）
     * @param contract 契約情報
     * @return 労務コンプライアンスリスクfindings（該当なしは空リスト。ブロックはしない）
     */
    java.util.List<com.ses.dto.compliance.ComplianceFinding> saveWithBusinessRules(Contract contract);

    /** 雇用形態がBPなのに所属BPが無く、発注コンプライアンスを検査できない契約か（#984）。 */
    boolean isBpAffiliationMissing(Contract contract);

    /**
     * 稼働開始前の発注コンプライアンス事前確認（#1532）。
     * BP会社画面の権限が無い役割（HR等）でも契約画面から確認できるよう、
     * サーバー側の稼働開始検査と同じ ERROR 一覧を返す。状態は変えない。
     */
    java.util.List<com.ses.dto.compliance.ProcurementComplianceFinding> bpCompliancePrecheck(Contract contract);

    /**
     * 業務ルール付き更新（検証＋要員連動＋労務コンプライアンスチェック）。
     * 画面 DTO 経由でない呼び出し向け。ALWAYS 列は {@link com.ses.dto.contract.ContractSaveDto#SAVE_PAYLOAD_ALWAYS_FIELDS}
     * を「出現済み」とみなす（DTO に無い positionId / renewalDecision は old から補完）。
     * @param contract 契約情報
     * @return 労務コンプライアンスリスクfindings（該当なしは空リスト。ブロックはしない）
     */
    java.util.List<com.ses.dto.compliance.ComplianceFinding> updateWithBusinessRules(Contract contract);

    /**
     * ALWAYS 列の部分更新安全版。JSON に未出現のキーは {@code presentAlwaysFields} に入れず、
     * 行ロック後の旧値で補完する。明示 null（クリア）したい列だけを含めること（CON-01）。
     * @param contract 契約情報
     * @param presentAlwaysFields JSON に出現した ALWAYS フィールド名
     * @return 労務コンプライアンスリスクfindings（該当なしは空リスト。ブロックはしない）
     */
    java.util.List<com.ses.dto.compliance.ComplianceFinding> updateWithBusinessRules(
            Contract contract, java.util.Set<String> presentAlwaysFields);

    /**
     * 契約状態を許可された遷移だけ変更する。
     * 解約遷移のときは cancelDate(解約日=実質終了日)が必須で、end_date を当該日で上書きする。
     * 終了遷移でも end_date を実終了日に寄せる（#768）: cancelDate があればそれを実終了日とし、
     * 無ければ承認日（業務日）と元の終了日の早い方にする（同月内は元の終了日を残す）。
     * 終了日より前に終えた契約が
     * 将来の end_date を残して終了後の月を稼働・売上に数え続けるのを防ぐため。
     * 稼動開始遷移では cancelDate は無視される。
     * @param contractId 契約ID
     * @param newStatus 新ステータス
     * @param cancelDate 解約日(解約遷移時のみ必須。終了遷移では任意の実終了日)
     */
    void changeStatus(Long contractId, String newStatus, LocalDate cancelDate);

    /**
     * 状態変更が現在の契約に対して成立するかだけを検査する（遷移可否・解約日の必須と
     * 契約期間内・実終了日より後に確定／検収／請求済みの月が無いこと。終了遷移の
     * 短縮も同じ検査を通す。#768）。
     * 承認申請の受付時に同じ検査をして、条件を満たさない申請を作らないため（#631）。
     * 承認時の {@link #changeStatus} も同じ検査を再実行する。契約行ロックを取るため、
     * 呼出側の transaction 内で使うこと。
     */
    void validateStatusChange(Long contractId, String newStatus, LocalDate cancelDate);

    /**
     * 稼動中の契約があるか確認
     * @param engineerId エンジニアID
     * @return 稼働中の契約があればtrue
     */
    boolean hasActiveContract(Long engineerId);

    /**
     * 成約した提案から契約ドラフト（準備中）を生成する。
     * 既に同一提案から生成済みの契約があれば何もせず既存契約を返す（冪等）。
     * @param proposal 成約した提案
     * @return 生成（または既存）の契約
     */
    Contract createDraftFromProposal(Proposal proposal);

    /**
     * 受注した見積から契約ドラフト（準備中）を生成する。
     * 既に同一見積から生成済みの契約があれば既存契約を返す（冪等）。要員未設定は拒否する。
     * @param quotation 受注した見積
     * @return 生成（または既存）の契約
     */
    Contract createDraftFromQuotation(com.ses.entity.Quotation quotation);

    /**
     * 注文明細から契約ドラフト（準備中）を生成する（order-acceptance-workflow / R2.2）。
     * t_contract.order_line_id のUNIQUEで1明細→1契約を保証する（二重clickでも1件、R5）。
     * 同じ見積由来の未結付ドラフト（要員・案件・顧客が一致）があれば新規作成せず、
     * その契約を明細へ結び付けて再利用する（#762。再利用できない状態・条件では理由を示して拒否）。
     * @param line   注文明細
     * @param order  注文
     * @return 生成（または既存）の契約
     */
    Contract createDraftFromSalesOrderLine(com.ses.entity.SalesOrderLine line, com.ses.entity.SalesOrder order);

    // ===== 契約単価の改定履歴（contract-price-history / P6） =====
    /**
     * 単価改定を登録する。初回改定なら契約開始月・現行単価の初期履歴を自動補完し、
     * 契約の現在単価を「当月時点で有効な履歴」で再計算する。
     * @return 過去遡及かつ確定済み実績がある場合 true（警告）。
     */
    boolean revisePrice(Long contractId, String applyFromMonth, java.math.BigDecimal selling,
                        java.math.BigDecimal cost, String reason);

    /**
     * 単価改定の入力が現在の契約に対して成立するかだけを検査する（単価・原価が0以上、
     * 適用開始月の形式、契約開始月以降）。承認申請の受付時に同じ検査をして、
     * 条件を満たさない申請を作らないため（#631）。承認時の {@link #revisePrice} も
     * 同じ検査を再実行する。契約行ロックを取るため、呼出側の transaction 内で使うこと。
     */
    void validatePriceRevision(Long contractId, String applyFromMonth, java.math.BigDecimal selling,
                               java.math.BigDecimal cost);

    /** 契約の単価改定履歴を適用開始月昇順で返す。 */
    java.util.List<com.ses.entity.ContractPriceHistory> priceHistory(Long contractId);

    /** 将来予約（当月より後）の改定のみ削除する。 */
    void deleteFuturePriceRevision(Long contractId, String applyFromMonth);

    /**
     * 更新判断（継続確定/更新不要）を設定・解除する（FR-06 契約更新カレンダー）。
     * @param contractId 契約ID
     * @param decision "CONTINUE"（継続確定）/"END"（更新不要）/null（未定に戻す）
     */
    void updateRenewalDecision(Long contractId, String decision);

    /** 同じ要員の稼働中の契約のうち、指定した契約と期間が重なるもの（自分自身を除く。#1274）。 */
    java.util.List<com.ses.entity.Contract> findOverlappingActive(Long contractId);
}
