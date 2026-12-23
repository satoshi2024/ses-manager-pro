package com.ses.service;

import com.ses.dto.dispatch.DispatchAnnualReportDtos;
import com.ses.entity.DispatchAnnualReportSnapshot;

import java.time.LocalDate;
import java.util.List;

/**
 * 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限（#1028）。
 * 管理者・HRだけが読み書きできる。様式PDFへ直接は書かず、
 * 面・欄番号付きの書き写し用Excelを出す。提出は会社が行う。
 */
public interface DispatchAnnualReportService {

    /** 派遣元事業所×事業年度の集計（面ごとの表・元の一覧・不足一覧・期限）。 */
    DispatchAnnualReportDtos.Summary summary(Long officeId, int fiscalYear);

    /** 手入力欄と手修正（理由付き）の下書きを保存し、集計し直して返す。 */
    DispatchAnnualReportDtos.Summary saveDraft(DispatchAnnualReportDtos.SaveRequest request);

    /** 確定snapshotを作る（版を付ける）。不足が残る間は確定できない。 */
    DispatchAnnualReportDtos.Snapshot confirm(DispatchAnnualReportDtos.SaveRequest request);

    /** 確定snapshotの一覧（確定後の変更の知らせ付き）。 */
    List<DispatchAnnualReportDtos.Snapshot> listSnapshots(Long officeId, Integer fiscalYear);

    /** Excel出力用に確定snapshotを取る。出力は監査ログに残す（金額は書かない）。 */
    DispatchAnnualReportSnapshot requireSnapshotForExport(Long snapshotId);

    /** 提出記録を付ける。提出済みは人が日付と受付番号を入れる。 */
    DispatchAnnualReportDtos.Deadline recordSubmission(DispatchAnnualReportDtos.SubmissionRequest request);

    /** 提出記録を取り消す（人の操作）。 */
    void deleteSubmission(Long officeId, int fiscalYear, String reportKind);

    /** 顧客の関係派遣先の印を付け替える。 */
    void setRelatedFlag(Long customerId, boolean related);

    /** 業務分類の選択肢と、分類の無い派遣契約の一覧。 */
    DispatchAnnualReportDtos.ClassificationOptions classificationOptions(Long officeId, int fiscalYear);

    /**
     * 年3報告の期限の60・30・7日前に管理者とHRへ知らせる。提出済みは止める。
     * 定期実行から呼ぶ。知らせた件数を返す。
     */
    int notifyReportDeadlines();

    /** 期限通知（日付指定。試験用）。 */
    int notifyReportDeadlines(LocalDate today);
}
