package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.dto.WorkRecordGridDto;
import com.ses.dto.workrecord.PendingApprovalSummaryDto;
import com.ses.entity.WorkRecord;
import com.ses.entity.WorkRecordDaily;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface WorkRecordService extends IService<WorkRecord> {
    List<WorkRecordGridDto> monthlyGrid(String workMonth);
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<WorkRecordGridDto> monthlyGridPage(String workMonth, Long current, Long size, String keyword, String status);
    /** 対象月の提出済（未承認）滞留サマリ。SQL で提出済のみをページングする（全件 monthlyGrid は使わない）。 */
    PendingApprovalSummaryDto pendingApprovalSummary(String workMonth, Long current, Long size);
    WorkRecord saveHours(Long contractId, String workMonth, BigDecimal actualHours, String remarks);

    /**
     * 工数保存（楽観ロック付き）。既存行の更新時は expectedVersion 必須。
     */
    WorkRecord saveHours(Long contractId, String workMonth, BigDecimal actualHours, String remarks,
                         Integer expectedVersion);
    void confirmMonth(String workMonth);
    /** 月次確定の解除（#1111）。理由は必須で、解除と同じトランザクションで監査ログへ残す。 */
    void reopenMonth(String workMonth, String reason);
    /** 確定済み実績1件だけの確定解除（#1111）。理由必須・監査記録は月次解除と同じ。 */
    void reopenOne(Long workRecordId, String workMonth, String reason);

    // ===== 要員セルフサービス勤怠（engineer-self-service-timesheet / P1） =====
    /** 日次勤怠を保存(upsert)し、月次合計を再計算して既存精算ロジックへ連動する。 */
    WorkRecord saveDaily(Long contractId, String workMonth, WorkRecordDaily daily);
    /** 日次勤怠を削除し、月次合計を再計算する。 */
    void deleteDaily(Long contractId, String workMonth, LocalDate workDate);
    /** 実績の日次明細を取得する。 */
    List<WorkRecordDaily> listDaily(Long workRecordId);
    /** ID直指定の勤怠を現在ユーザーが参照可能か、DB取得前提で検証する。 */
    void assertAllowed(Long workRecordId);
    /** 入力中/差戻し→提出済（承認者へ通知）。 */
    void submit(Long workRecordId);
    /** ログイン紐付けの無い要員の代理提出（#733。管理者・営業・マネージャー用）。 */
    void submitOnBehalf(Long workRecordId);
    void submitByMonth(Long contractId, String workMonth);
    /** 提出済→確定（confirmMonth と同じBP生成後続処理を単契約分）。 */
    void approve(Long workRecordId);
    /** 提出済→差戻し（要員へコメント付き通知）。 */
    void reject(Long workRecordId, String comment);
}
