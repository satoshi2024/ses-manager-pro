package com.ses.service.attendance;

import com.ses.dto.attendance.sync.AttendanceMonthlyPayload;
import com.ses.dto.attendance.sync.ExternalAttendanceRecord;

import java.util.List;

/**
 * 雇用勤怠の外部provider境界（S11 B1）。
 *
 * <p>G6決定により本システムが雇用勤怠の正であり、freee等の外部はdownstream/照合先。
 * 本interfaceは「承認/締め済みデータの冪等送信（push）」と「外部updated_at cursorによる
 * 差分取得（pull・read-only照合）」をprovider非依存で扱う。</p>
 *
 * <p>実装の選択は {@code attendance.sync.provider}（mock=既定 / freee）で切り替える。</p>
 */
public interface AttendanceProvider {

    /**
     * 要員が外部の従業員と対応付けされていないことを表すmessage key。pushでこのkeyの例外を受けた要員は
     * エラーではなく対象外として数える（外部で給与計算しない要員まで失敗扱いにしない）。
     */
    String NOT_LINKED_KEY = "error.attendance.sync.freeeEmployeeNotLinked";

    /** provider識別子（"mock" / "freee"）。 */
    String source();

    /** providerが利用可能か（freee未接続・未設定時はfalse）。 */
    boolean available();

    /**
     * 承認/締め済みの月次勤怠を冪等送信する。
     *
     * @param payload        送信payload
     * @param idempotencyKey payload hashベースの冪等キー（同じpayloadの再送は外部1件）
     * @param correlationId 相関ID
     * @return 外部側で重複と判定された場合はfalse（外部1件の冪等を保証する）
     */
    boolean pushMonthly(AttendanceMonthlyPayload payload, String idempotencyKey, String correlationId);

    /**
     * 外部updated_at cursor以降の差分レコードを取得する（read-only照合）。
     *
     * @param cursor 前回取得時点のcursor（null=全件）
     * @return 外部レコード一覧
     */
    List<ExternalAttendanceRecord> fetchUpdatedSince(String cursor);

    /**
     * 対象月の外部レコードを取得する（read-only照合）。既定は {@link #fetchUpdatedSince(String)}。
     * 更新日時を返さない外部（freeeの日次勤怠等）は月単位の全件スナップショットを返し、
     * レコードの {@code updatedAt} をnullにする。
     */
    default List<ExternalAttendanceRecord> fetchForMonth(java.time.YearMonth month, String cursor) {
        return fetchUpdatedSince(cursor);
    }

    /**
     * pull対象の要員ID一覧（#1714）。人ごとに取得して結果を保存するため、取得前に
     * 対象者を列挙できるproviderはここで返す。nullの場合は {@link #fetchForMonth} の
     * 一括取得へ落とし、取得後に要員ごとに分けて保存する。
     */
    default List<Long> pullTargetEngineerIds() {
        return null;
    }

    /**
     * 要員1人分の外部レコードを取得する（#1714）。1人の失敗（500等）でほかの人の分を
     * 捨てないよう、同期serviceはこの単位で呼び、結果を人ごとに保存する。
     * 既定は一括取得からその要員の分だけを抜き出す。
     */
    default List<ExternalAttendanceRecord> fetchForMonthEngineer(java.time.YearMonth month, String cursor,
                                                                 Long engineerId) {
        return fetchForMonth(month, cursor).stream()
                .filter(r -> engineerId != null && engineerId.equals(r.getEngineerId()))
                .toList();
    }
}
