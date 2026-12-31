package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 提案エンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_proposal")
public class Proposal extends BaseEntity {

    /**
     * t_proposal には created_at 列が存在しない（作成日時は proposed_at 列で管理）ため、
     * BaseEntity 由来の共通「作成日時」カラムはマッピング対象外にする。
     * これを無効化しないと INSERT 時に「Unknown column 'created_at'」で保存に失敗する。
     */
    @TableField(exist = false)
    private LocalDateTime createdAt;

    /** エンジニアID */
    @NotNull(message = "error.proposal.validation.engineerRequired")
    private Long engineerId;

    /** 案件ID */
    @NotNull(message = "error.proposal.validation.projectRequired")
    private Long projectId;

    /** ポジションID（staffing-capacity-planning。NULL=ポジション未紐付き） */
    private Long positionId;

    /** 提案単価。t_proposal.proposed_unit_price は DECIMAL(10,0) のため桁あふれも500にせず400で返す（#527）。 */
    @PositiveOrZero(message = "error.proposal.validation.unitPriceNegative")
    @Digits(integer = 10, fraction = 0, message = "error.proposal.validation.unitPriceDigits")
    private BigDecimal proposedUnitPrice;

    /**
     * ステータス
     * '書類選考中', '一次面接', '二次面接', '結果待ち', '成約', '見送り'
     */
    private String status;

    /** スキルシートパス */
    private String skillSheetPath;

    /** 提案メールテキスト */
    private String proposalEmailText;

    /**
     * 規則マッチスコア（#724 AI-02）。提案時点の要員×案件でサーバーが計算して保存する値で、
     * 画面・AI応答の値は使わない。要員・案件の組が変わらない更新（状態変更等）では
     * 提案時点の値を保ち、組が変わった時だけ再計算する。
     */
    private BigDecimal aiMatchScore;

    /** マッチング理由 */
    private String matchReason;

    /** 備考 */
    private String remarks;

    /** 提案者ID */
    private Long proposedBy;

    /** 商機を起点とする提案の場合の重複計上防止リンク。 */
    private Long sourceOpportunityId;

    /** 提案日時 */
    private LocalDateTime proposedAt;

    /** クローズ日時 */
    private LocalDateTime closedAt;

    /** AI推薦のtrace */
    private String aiTraceId;

    /** AI推薦item */
    private Long aiItemId;

    /** 楽観ロック（#1696）。編集画面が開いた時の版を送り、古ければ409にする。 */
    @Version
    private Integer version;
}
