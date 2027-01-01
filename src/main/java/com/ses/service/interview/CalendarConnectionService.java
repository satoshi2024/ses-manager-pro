package com.ses.service.interview;

import java.time.LocalDateTime;
import java.util.List;

/** 購読URL・Google/Microsoft接続・同期job（#1256）。自分の分だけを扱う。 */
public interface CalendarConnectionService {

    SubscriptionDto subscription();

    /** 発行/作り直し。平文URLはこの応答でのみ返す（DBはhashのみ）。 */
    IssuedSubscription issueSubscription(boolean includeCustomerName, boolean includeEngineerName,
                                       boolean includeMeetingUrl);

    SubscriptionDto updateSubscriptionOptions(boolean includeCustomerName, boolean includeEngineerName,
                                              boolean includeMeetingUrl);

    void disableSubscription();

    /** 購読feed本文。token不一致/停止/無効利用者は null（呼び出し側で一律404）。 */
    String feed(String token);

    List<ConnectionDto> connections();

    /** provider設定（enabled+client id等）が揃っているか。無ければ画面にボタンを出さない。 */
    boolean providerConfigured(String provider);

    String authorizationUrl(String provider, String state, String codeChallenge);

    ConnectionDto completeAuthorization(String provider, String code, String codeVerifier);

    void disconnect(String provider);

    /** 管理者: 接続の有無と失敗だけ（token・予定の中身は返さない）。 */
    List<AdminConnectionDto> adminOverview();

    /** 確定/変更/取消を同期jobへ積む（業務transaction内では行だけ書き、送信は外）。 */
    void enqueueSync(Long scheduleId, boolean cancelled);

    /** その面談に、外部カレンダーへまだ送っていない仕事が残っているか。 */
    boolean hasPendingSync(Long scheduleId);

    /** due jobを送る。処理件数を返す（定期実行と試験用）。 */
    int processSyncJobs(LocalDateTime nowTokyo);

    /** 接続済み社内参加者の空き時間。取れない場合は unknown=true（空いているとは出さない）。 */
    FreeBusyResult freeBusy(List<Long> userIds, LocalDateTime from, LocalDateTime to);

    record SubscriptionDto(boolean enabled, boolean includeCustomerName, boolean includeEngineerName,
                           boolean includeMeetingUrl) {
    }

    record IssuedSubscription(String url, SubscriptionDto subscription) {
    }

    record ConnectionDto(String provider, boolean configured, String status, String lastErrorKind,
                         LocalDateTime expiresAt, boolean hasCalendar) {
    }

    record AdminConnectionDto(Long userId, String provider, String status, String lastErrorKind) {
    }

    record BusyInterval(LocalDateTime startAt, LocalDateTime endAt) {
    }

    record FreeBusyResult(List<BusyInterval> busy, boolean unknown) {
    }
}
