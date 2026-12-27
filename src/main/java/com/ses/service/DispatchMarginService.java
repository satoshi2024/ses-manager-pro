package com.ses.service;

import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.entity.DispatchMarginSnapshot;

import java.util.List;

/**
 * マージン率等の情報提供（#1027、派遣法23条5項）。
 * 管理者・HRだけが読み書きできる。公開ページは作らず、
 * 貼り付けHTML・PDF・CSVの出力だけを出す。
 */
public interface DispatchMarginService {

    /** 賃金月次の一覧。監査ログに残す（金額は書かない）。 */
    List<DispatchMarginDtos.WageDto> listWages(String targetMonth, Long engineerId);

    DispatchMarginDtos.WageDto createWage(DispatchMarginDtos.WageSaveRequest request);

    DispatchMarginDtos.WageDto updateWage(Long id, DispatchMarginDtos.WageSaveRequest request);

    void deleteWage(Long id);

    /** CSV取込の見本（ヘッダーと書き方の例）。 */
    String wageCsvTemplate();

    /**
     * CSV取込。行ごとの誤りを出し、1行でも誤りがあれば全部入れない。
     * 同じファイルの再取込では2倍にならない。監査ログに残す（金額は書かない）。
     */
    DispatchMarginDtos.CsvImportResult importWagesCsv(byte[] content);

    /** 事業所×事業年度の集計と確定可否。 */
    DispatchMarginDtos.SummaryDto summary(Long officeId, int fiscalYear, String workerCountBasis);

    /** 確定snapshotを作る（版を付ける）。賃金なし・未確定が残る間は確定できない。 */
    DispatchMarginDtos.SnapshotDto confirm(DispatchMarginDtos.ConfirmRequest request);

    /** 確定snapshotの一覧（確定後の変更・出し直しの知らせ付き）。 */
    List<DispatchMarginDtos.SnapshotDto> listSnapshots(Long officeId, Integer fiscalYear);

    /** 公開の記録を足す（#1523）。1つの確定snapshotに何件でも付けられる。 */
    DispatchMarginDtos.SnapshotDto addPublication(Long snapshotId,
                                                  DispatchMarginDtos.PublicationRequest request);

    /** 公開の記録を1件直す。ほかの記録は変えない。 */
    DispatchMarginDtos.SnapshotDto updatePublication(Long snapshotId, Long publicationId,
                                                     DispatchMarginDtos.PublicationRequest request);

    /** 公開の記録を1件消す（論理削除）。versionは確定snapshotの版。 */
    DispatchMarginDtos.SnapshotDto deletePublication(Long snapshotId, Long publicationId,
                                                     Integer version);

    /** 出力用に確定snapshotを取る（個人名・派遣先名・個人の賃金は含まない）。 */
    DispatchMarginSnapshot requireSnapshot(Long snapshotId);

    /**
     * 事業年度の終わりから設定月数を過ぎても未確定の事業所をHRに知らせる。
     * 定期実行から呼ぶ。知らせた件数を返す。
     */
    int notifyOverdueUnconfirmed();
}
