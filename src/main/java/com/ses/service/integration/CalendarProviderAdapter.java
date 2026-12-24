package com.ses.service.integration;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 外部カレンダー連携の境界（#1256）。作成・変更・取消・空き時間の4つ。
 * 正は常にこのシステムで、カレンダー側の変更は読み戻さない。
 * 接続先未設定時も業務トランザクションを外部APIへ依存させない（同期job経由）。
 */
public interface CalendarProviderAdapter {

    String provider();

    boolean configured();

    String authorizationUrl(String state, String codeChallenge);

    TokenSet exchangeCode(String code, String codeVerifier);

    TokenSet refresh(String refreshToken);

    String createCalendar(String accessToken);

    String createEvent(String accessToken, String calendarId, CalendarEvent event);

    void updateEvent(String accessToken, String calendarId, String externalEventId, CalendarEvent event);

    void cancelEvent(String accessToken, String calendarId, String externalEventId);

    List<BusyInterval> freeBusy(String accessToken, LocalDateTime from, LocalDateTime to);

    void revoke(String token);

    record TokenSet(String accessToken, String refreshToken, Long expiresInSeconds, String scopes) {
    }

    record CalendarEvent(String uid, int sequence, String title, String description, String location,
                         LocalDateTime startAt, LocalDateTime endAt, boolean cancelled) {
    }

    record BusyInterval(LocalDateTime startAt, LocalDateTime endAt) {
    }

    class CalendarProviderException extends RuntimeException {
        private final String kind;
        private final boolean reconnectRequired;

        public CalendarProviderException(String kind, boolean reconnectRequired) {
            super(kind);
            this.kind = kind;
            this.reconnectRequired = reconnectRequired;
        }

        public String kind() {
            return kind;
        }

        public boolean reconnectRequired() {
            return reconnectRequired;
        }
    }
}
