package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 帳票発行履歴（t_form_issue_history、#858 項目4・5）。
 * 帳票ごとに発行回数・初回発行日時を持ち、2回目以降のPDFに
 * 「再発行（初回発行日）」を印字する判定に使う。担当者名と基本契約名・
 * 締結日は初回発行時点の snapshot で、再発行ではマスタ現在値でなく
 * この値を使う。snapshot_captured は「NULLで固定した」と「未取得」を分ける。
 */
@Data
@TableName("t_form_issue_history")
public class FormIssueHistory {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** テナントID。 */
    private String tenantId;

    /** 帳票種別（INVOICE/QUOTATION/SALES_ORDER/BP_ORDER/WORK_REPORT）。 */
    private String formType;

    /** 帳票ID（各帳票テーブルのid）。 */
    private Long formId;

    /** 発行回数（PDF生成・交付成功時のみ加算）。 */
    private Integer issueCount;

    /** 初回発行日時。 */
    private LocalDateTime firstIssuedAt;

    /** 直近発行日時。 */
    private LocalDateTime lastIssuedAt;

    /** 初回発行時点の担当者名。 */
    private String staffNameSnapshot;

    /** 初回発行時点の基本契約名。 */
    private String basicContractNameSnapshot;

    /** 初回発行時点の基本契約締結日。 */
    private LocalDate basicContractDateSnapshot;

    /** snapshot取得済み（1）。NULL値の固定と未取得を区別する。 */
    private Integer snapshotCaptured;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
