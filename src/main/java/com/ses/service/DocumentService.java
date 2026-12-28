package com.ses.service;

import com.ses.common.util.LikeEscape;

import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.document.IntegrityFinding;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;

import java.io.InputStream;
import java.util.List;

/**
 * 文書台帳サービス。
 *
 * <h3>設計上の不変条件（design §6.3）</h3>
 * <ul>
 *   <li>冪等キー {@code (source_type, business_key, version_discriminator)} で重複登録を防ぐ。</li>
 *   <li>Storage I/OはDB transaction外で行い、metadata commit失敗時は即時補償を試みる。
 *       残存orphanは {@code cleanup-safety-hours} 経過後のcleanupでも回収する。</li>
 *   <li>verifyIntegrity はread-onlyで、hash不一致時に自動修復・自動削除をしない。</li>
 *   <li>外部API（CloudSign等）はDB transaction外で呼ぶ（platform-invariants §3.3）。</li>
 * </ul>
 */
public interface DocumentService {

    /**
     * 生成文書（PDF等）をアーカイブに登録する。
     * 保存順: temp scan → quarantine put → promote → 短いDB metadata commit（design §2）。
     *
     * @param request   登録リクエスト
     * @param content   バイナリコンテンツ
     * @return 登録された文書エンティティ
     */
    Document registerGenerated(DocumentRegisterRequest request, InputStream content);

    /**
     * 同じ業務キーの生成文書を1つの文書にまとめて登録する。
     * 初回は {@link #registerGenerated} と同じ。2回目以降は、内容の指紋が最新版と違う時だけ版を追加し、
     * 台帳の検索項目（取引金額・取引年月日）も最新版に合わせる。
     *
     * @param request            登録リクエスト（businessKey必須。versionDiscriminatorは本メソッドが決める）
     * @param contentFingerprint 帳票の内容（金額・明細など）から作った指紋
     */
    default Document registerGeneratedRevision(DocumentRegisterRequest request, String contentFingerprint,
                                               InputStream content) {
        throw new UnsupportedOperationException();
    }

    /**
     * 受領文書をアーカイブに登録する。
     * {@link #registerGenerated} と同じフローで保存する。
     *
     * @param request   登録リクエスト
     * @param content   バイナリコンテンツ
     * @return 登録された文書エンティティ
     */
    Document registerReceived(DocumentRegisterRequest request, InputStream content);

    /**
     * bounded raw CSVをCLEAN scanしStorageへstageする。Document metadataは作らない。
     *
     * @param deadlineCheckpoint 呼出元ingressの総期限check。hash再検証・scanner・storage書込/検証の各境界と
     *                           read loop内で呼ばれ、超過時に例外を投げて中断させる（storage配置後なら自己削除する）。
     */
    com.ses.service.impl.StagedImportDocument stageReceivedForImport(DocumentRegisterRequest request,
            java.nio.file.Path boundedTempFile, long expectedSizeBytes, String expectedSha256,
            Runnable deadlineCheckpoint);

    /** commit失敗時に、当該requestが所有するstaging objectだけを削除する。 */
    void discardImportStage(com.ses.service.impl.StagedImportDocument staged);

    /**
     * 既存文書に新しい版を追加する（差替・訂正）。
     * 旧版は削除しない。CONFIRMED状態の文書に対して差替を行うと状態がAMENDEDに遷移する。
     *
     * @param documentId   文書ID
     * @param request      差替リクエスト（changeReason必須）
     * @param content      バイナリコンテンツ
     * @return 追加された文書版エンティティ
     */
    DocumentVersion addVersion(Long documentId, DocumentRegisterRequest request, InputStream content);

    /**
     * 文書と業務エンティティを関連付ける。
     *
     * @param documentId   文書ID
     * @param targetType   リンク先種別（CUSTOMER/CONTRACT/INVOICE等）
     * @param targetId     リンク先ID
     */
    void link(Long documentId, String targetType, Long targetId);

    /**
     * 文書に法的holdを設定または解除する。
     * hold中は廃棄申請を受け付けない（R4.2）。
     *
     * @param documentId   文書ID
     * @param hold         true=hold設定, false=hold解除
     * @param reason       操作理由（監査ログへ記録）
     */
    void placeLegalHold(Long documentId, boolean hold, String reason);

    /**
     * 廃棄申請を作成する。
     * legal_hold_flag=1の文書への申請は BusinessException で拒否する（R4.2）。
     * retention_until が NULL の文書への申請も拒否する（design §6.1）。
     * 廃棄承認は管理者固定（design §6.2の逸脱）。
     *
     * @param documentId 文書ID
     * @param reason     廃棄理由
     * @return 廃棄申請エンティティ
     */
    com.ses.entity.DocumentDisposalRequest requestDisposal(Long documentId, String reason);

    /**
     * 廃棄申請を承認する（申請者と異なる管理者のみ実行可能）。
     *
     * @param disposalRequestId 廃棄申請ID
     */
    void approveDisposal(Long disposalRequestId);

    /**
     * 廃棄申請を却下する。
     *
     * @param disposalRequestId 廃棄申請ID
     * @param reason            却下理由
     */
    void rejectDisposal(Long disposalRequestId, String reason);

    /**
     * 承認済み廃棄申請に基づいてstorage削除・廃棄証跡記録を実行する。
     * storage削除失敗時はステータスをFAILEDとし、廃棄証跡に失敗理由を記録する（R4.3）。
     *
     * @param disposalRequestId 廃棄申請ID
     */
    void executeDisposal(Long disposalRequestId);

    /**
     * DBのhashとStorage実体のhashを比較して整合性を検証する（read-only）。
     * hash不一致時に自動修復・自動削除をしない（design §6.3）。
     *
     * @param documentId 検証対象文書ID
     * @return 整合性問題のfinding一覧（正常の場合は空リスト）
     */
    List<IntegrityFinding> verifyIntegrity(Long documentId);

    /**
     * 文書をDRAFTからCONFIRMEDに確定する。
     * 確定時に {@code retention_until} を算出・固定する。
     *
     * @param documentId 文書ID
     */
    void confirm(Long documentId);

    /**
     * 文書がDRAFTなら {@link #confirm} と同じく確定して保存期限を固定し、確定済み
     * （CONFIRMED・AMENDED）なら保存期限が未設定の場合だけ算出して補う冪等な確定。
     * 業務側の承認（資格証憑の確認等）から、文書が手動確定済みでも失敗しないよう使う（#759）。
     * CANCELLED・DISPOSED 等の確定できない状態は {@code error.document.notDraft} で拒否する。
     *
     * @param documentId 文書ID
     */
    void confirmIfDraft(Long documentId);

    /**
     * 保存期限job専用の確定・補完（#1470・#1471、PR #1486 review 高1）。
     * jobはログイン利用者もtenant contextも持たないため、文書行自身のtenantを
     * 引数で受け取り、そのtenantの文書だけを確定する。請求書（INVOICE_OUT）の
     * 法人照合はログイン利用者の法人ではなく文書行の法人を正とする。
     * 画面・業務経路からは使わないこと（tenant境界の照合を迂回するため）。
     */
    default void confirmIfDraftForRetentionJob(String tenantId, Long documentId) {
        confirmIfDraft(documentId);
    }

    /**
     * 契約の終了日が変わったときに、契約に紐付く契約書（CONTRACT）の保存期限を
     * 終了日＋保存年数へ延ばす（延ばす方向だけ。#1470、PR #1486 review 中1）。
     */
    default void extendContractDocumentRetention(String tenantId, Long contractId) {
    }

    /**
     * 文書を確定し、業務側で計算した保存期限を固定する（#1023 台帳）。
     * 保存期限は未設定なら設定し、設定済みなら遅い方へだけ延ばす（早めない）。
     * {@code retentionUntil} が null（派遣中・労働契約継続中で未確定）の場合は
     * 確定だけ行い、保存期限は未設定のままにして廃棄候補にしない。
     * 期限が来ても自動で消さない（廃棄は既存の申請・承認の流れ）。
     */
    default void confirmWithRetentionUntil(Long documentId, java.time.LocalDate retentionUntil) {
        confirmIfDraft(documentId);
    }

    /**
     * 起算日を {@code transactionDate} に改め、種別の保存年数から保存期限を計算し直して延ばす（#1026）。
     * 今の保存期限より短くなる場合と、廃棄済みなど確定済みでない文書は何も変えない。
     *
     * @param documentId      文書ID
     * @param transactionDate 新しい起算日
     */
    void extendRetention(Long documentId, java.time.LocalDate transactionDate);

    /**
     * 退職日（resignedAt）を入れた・直した・消したときに、労働条件通知書の
     * 保存期限を計算し直す（#1258）。在職中は期限を空に戻す。
     * 雇入れ時・派遣時の待遇明示書と待遇の説明資料も同じく退職の日から計算する（#1520。今の期限より早くはしない）。
     */
    default void refreshLaborNoticeRetention(Long engineerId, java.time.LocalDate resignedAt) {
    }

    /**
     * 健康記録の廃棄に合わせて、紐付いていた健康文書を DISPOSED にして実体を削除する（#1491）。
     * 健康の5種別以外は受け付けず、legal hold 中の文書は拒否する。
     */
    default void disposeHealthDocument(String tenantId, Long documentId, String expectedDocumentType) {
    }

    /**
     * 差し替え時に保全等の理由で廃棄を見送った健康文書へ、元の記録との対応印を付ける（#1513）。
     * 保全解除後に元の記録を廃棄する時や、廃棄候補一覧から後から片付ける時に追跡できるようにする。
     */
    default void markHealthDocumentSuperseded(String tenantId, Long documentId,
                                              String expectedDocumentType,
                                              String targetType, Long targetId) {
    }

    /**
     * 登録済み文書を取り消す（DRAFT・CONFIRMED・AMENDED → CANCELLED）。
     *
     * <p>台帳登録は業務transactionの外で独立にcommitされるため、登録後の
     * 業務処理が失敗すると台帳に孤児文書が残る（#858 項目12）。呼出元は
     * 業務transactionのrollback完了後に本メソッドで補償取消し、孤児を
     * 確定文書のまま残さない。独立transactionで確定させるため、呼出元の
     * transactionがrollbackしても取消は残る。既にCANCELLEDなら何もしない
     * （冪等）。法的hold中・DISPOSED等の取消できない状態は拒否する。
     * 文書行と版は削除しない（取消の証跡として台帳に残す）。</p>
     *
     * @param documentId 文書ID
     */
    default void cancelRegistration(Long documentId) {
        throw new UnsupportedOperationException("cancelRegistration is not implemented");
    }

    /**
     * 条件付き文書台帳検索（ページネーション・認可母集団適用）。
     */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.document.DocumentListDTO> searchDocuments(com.ses.dto.document.DocumentSearchQuery query);

    /**
     * 文書詳細取得（版履歴・リンク一覧を含む）。
     */
    com.ses.dto.document.DocumentDetailDTO getDocumentDetail(Long documentId);

    /**
     * 文書の閲覧ACL。詳細取得と版のdownload（{@code DocumentApiController} は詳細取得を通してからdownloadする）と同じ判定
     * （法人境界・専用種別・HRの除外種別・link先のdata scope）を現在の認証で行い、許されなければ {@code BusinessException}
     * （403・404）を投げる。tenant内に限ることは呼出側が先に確かめる。他の画面から文書の情報を返す前にも同じ判定を通す
     * （NF01 W3-02 P2-2: ライフサイクルの証跡版一覧）。
     */
    void assertDocumentAccessAllowed(com.ses.entity.Document document);

    /**
     * 指定した文書IDのうち、現在の利用者が閲覧できる文書IDをまとめて返す（#1525 review 低1）。
     * 通知一覧でリンクの件数に比例して SQL が増えないよう一括で判定する。
     */
    default java.util.Set<Long> findAccessibleDocumentIds(java.util.Collection<Long> documentIds) {
        return java.util.Set.of();
    }

    /**
     * 最新または指定版のファイルをダウンロード用ストリームとして開く。
     *
     * @param documentId 文書ID
     * @param versionNo  版番号（nullの場合は最新版）
     * @return 入力ストリーム
     */
    InputStream download(Long documentId, Integer versionNo);

    /**
     * 帳票生成（ロゴ・角印）用の内部読み出し。利用者の閲覧ではないため
     * DOWNLOADアクセスログを残さない。scan CLEAN必須は download と同じ。
     */
    default InputStream downloadForForm(Long documentId, Integer versionNo) {
        return download(documentId, versionNo);
    }

    /** 最新版の版番号（無ければ null）。発行時点snapshotへ画像の版を固定するために使う。 */
    default Integer latestVersionNo(Long documentId) {
        return null;
    }

    /**
     * 指定版の storage_key を DB から返す（APIレスポンスでは null 化するが、
     * FileScope の assertDownloadAllowed には実キーが必要）。
     *
     * @return 版が無ければ null
     */
    String getVersionStorageKey(Long documentId, Integer versionNo);

    /** 最新版の元ファイル名（download時の拡張子付与等）。無ければ null。 */
    default String getLatestOriginalName(Long documentId) {
        return null;
    }

    /**
     * 文書の廃棄申請の一覧（管理者だけ。#986）。
     *
     * @param status    状態での絞り込み（null・空なら全件）
     * @param requestId 1件だけ表示するときの申請ID（文書の詳細からのリンク用）
     */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.document.DocumentDisposalListDTO>
            searchDisposalRequests(String status, Long requestId, Long page, Long pageSize);

    /**
     * DataScope フィルタをクエリラッパーに適用する。
     */
    void applyDataScopeFilter(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.Document> wrapper);

    /**
     * 取引先名称の検索条件を適用する（#310）。
     * snapshot の部分一致に加え、snapshot が空の既存文書も取引先IDから解決して
     * 検索できるようにする（電子帳簿保存法の取引先検索要件）。
     */
    default void applyCounterpartyNameFilter(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.Document> wrapper,
            String counterpartyName, String tenantId) {
        wrapper.like(com.ses.entity.Document::getCounterpartyNameSnapshot, LikeEscape.escape(counterpartyName.trim()));
    }

    /**
     * 表示用の取引先名を返す（#310）。snapshot があればそれを、無ければ
     * 取引先IDから現在の名称を解決する。解決できない場合は snapshot（null可）のまま。
     */
    default String resolveCounterpartyNameSnapshot(com.ses.entity.Document doc) {
        return doc == null ? null : doc.getCounterpartyNameSnapshot();
    }

    /**
     * 一覧・エクスポート用の批量版（文書ID → 表示用取引先名）。
     * snapshot 空の文書ごとに取引先を1件ずつ引く N+1 を避ける。
     */
    default java.util.Map<Long, String> resolveCounterpartyNameSnapshots(
            java.util.Collection<com.ses.entity.Document> docs) {
        java.util.Map<Long, String> names = new java.util.HashMap<>();
        if (docs != null) {
            for (com.ses.entity.Document doc : docs) {
                if (doc != null && doc.getId() != null) {
                    names.put(doc.getId(), resolveCounterpartyNameSnapshot(doc));
                }
            }
        }
        return names;
    }
}
