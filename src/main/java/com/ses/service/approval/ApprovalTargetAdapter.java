package com.ses.service.approval;

import com.ses.entity.ApprovalRequest;

import java.util.Map;
import java.util.Set;

/**
 * 対象業務(見積/契約/請求/BP支払/月次締め)ごとのadapter契約（design §2）。
 * requestType aliasを含むregistry経由で、5つの対象adapterがapplyApprovedを実装する。
 */
public interface ApprovalTargetAdapter {

    /** このadapterが扱う{@code request_type}。 */
    String requestType();

    /** 1 adapterが扱う業務操作。旧実装との互換のためrequestType単体を既定値とする。 */
    default Set<String> supportedRequestTypes() {
        return Set.of(requestType());
    }

    /** 受け付けるが画面の選択肢には出さない旧い別名。同じ申請が二重に並ぶのを防ぐ（#1760）。 */
    default Set<String> aliasRequestTypes() {
        return Set.of();
    }

    /** 対象entityの現在値からsnapshotを作る。呼出元(F2の申請API)が{@link ApprovalRequestCommand}を組み立てる際に使う。 */
    ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command);

    /** 最終承認直前に再取得する対象の楽観ロックversion。実装を省略してfail-openにしない。 */
    long currentVersion(Long targetId);

    /**
     * 申請作成時にも insert 直前に {@link #currentVersion(Long)} で対象の存在・version を
     * 同一transaction内で再検証するか。対象行ロックを取る currentVersion 実装を持つ adapter
     * （見積等、申請と削除の競合で削除済み対象に pending 申請が残り得るもの）が true を返す。
     */
    default boolean revalidateVersionOnRequest() {
        return false;
    }

    /**
     * 対象の編集のたびに新versionの申請が自動で作られ、旧versionの審査中申請は
     * 最終承認でもversion不一致でconflictになるだけの種別か（過配賦下書き等）。
     * trueの種別では、engineが新規申請の前に、同じ操作でtarget versionが厳密に
     * 古い審査中申請だけをconflictへ寄せる（最終承認まで待たせない前倒しで、
     * 終端状態は従来と同じ）。同version・より新しいversion・version不明の審査中が
     * あれば従来どおり409で止め、競合・差戻しからの再申請（resubmit）も対象外で
     * 審査中があれば409のままにする。
     *
     * <p>宣言できるのは、専用endpointが対象の編集権限を検査済みで、その編集自体が
     * 旧snapshotを無効化する種別だけ（旧申請者が別人でも、取下げではなく
     * version不一致のconflictとして終端する）。呼出元が対象行ロックを保持したまま
     * 申請行をロックし得るため、承認側が申請行ロックの後に対象行ロックを取る
     * adapter（{@link #currentVersion(Long)} 等がFOR UPDATEのもの）は宣言しないこと。</p>
     */
    default boolean supersedesActiveRequestOnNewVersion(String requestType) {
        return false;
    }

    /** 申請受付前の対象固有バリデーション（既存serviceの入力検証を再利用し、再実装しない）。 */
    void validateBeforeRequest(ApprovalSnapshot snapshot);

    /**
     * 対象versionは合っていても、時間の経過等で申請内容をもう適用できないか
     * （有効期限切れの見積など）。最終承認の適用前に呼ばれ、trueならversion競合と
     * 同じ conflict として終端させる。読取り専用とし、ここでは何も書かないこと
     * （適用途中の例外を捕まえて終端させると部分更新がcommitされ得るため）。
     */
    default boolean conflictBeforeApply(ApprovalRequest request) {
        return false;
    }

    /**
     * 最終承認transaction内で1回だけ呼ばれる。既存service単件methodへ委譲し、
     * 状態機械/金額検証/監査を再実装しない（design §3/§6.4、R2.2）。
     * 外部API/メール送信はここで行わず、outboxへ積んでcommit後に実行する（R2.3）。
     */
    void applyApproved(ApprovalRequest request);

    /**
     * 最終承認を実行した承認者ID付きの適用（#1661）。自動仕訳の起票者など
     * 「誰が確定したか」を記録するadapterだけがoverrideする。既定は従来の
     * {@link #applyApproved(ApprovalRequest)} へ委譲し、申請者IDで代用しない。
     */
    default void applyApproved(ApprovalRequest request, Long actingUserId) {
        applyApproved(request);
    }
}
