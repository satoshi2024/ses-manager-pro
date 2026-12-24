package com.ses.interview;

import com.ses.service.integration.CalendarProviderAdapter;
import com.ses.service.integration.impl.GoogleCalendarAdapter;
import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部providerは模擬応答で成功・401・429を試す（実Google/Microsoft確認は別記録）。
 * 送信層だけを差し替えるため、TCPが使えない環境でもURL・本文・状態変換を検証できる。
 */
class CalendarAdapterMockServerTest {

    /** 送信層を模擬応答へ差し替えたGoogle adapter。 */
    private static class FakeGoogleAdapter extends GoogleCalendarAdapter {
        private final Function<HttpRequest, RawResponse> handler;

        FakeGoogleAdapter(Function<HttpRequest, RawResponse> handler) {
            super(true, "client", "secret",
                    "https://example.com/integrations/calendar/google/callback",
                    "https://accounts.example.com", "https://oauth.example.com/token",
                    "https://www.example.com/calendar/v3");
            this.handler = handler;
        }

        @Override
        protected RawResponse execute(HttpRequest request) {
            return handler.apply(request);
        }
    }

    @Test
    void googleの作成変更取消と空き時間が動く() {
        FakeGoogleAdapter adapter = new FakeGoogleAdapter(request -> {
            String path = request.uri().getPath();
            String json;
            if (path.endsWith("/token")) {
                json = "{\"access_token\":\"at\",\"refresh_token\":\"rt\",\"expires_in\":3600,"
                        + "\"scope\":\"calendar.app.created\"}";
            } else if (path.endsWith("/calendars")) {
                json = "{\"id\":\"cal-1\"}";
            } else if (path.endsWith("/freeBusy")) {
                json = "{\"calendars\":{\"primary\":{\"busy\":[{\"start\":\"2027-01-15T10:00:00+09:00\","
                        + "\"end\":\"2027-01-15T11:00:00+09:00\"}]}}}";
            } else if (path.contains("/events")) {
                json = "{\"id\":\"evt-1\"}";
            } else {
                json = "{}";
            }
            return new FakeGoogleAdapter.RawResponse(200, json);
        });
        assertTrue(adapter.configured());
        String url = adapter.authorizationUrl("state-x", "challenge-y");
        assertTrue(url.contains("calendar.app.created") && url.contains("calendar.events.freebusy"));
        assertTrue(url.contains("code_challenge_method=S256"));

        CalendarProviderAdapter.TokenSet tokens = adapter.exchangeCode("code", "verifier");
        assertEquals("at", tokens.accessToken());
        assertEquals("cal-1", adapter.createCalendar("at"));
        CalendarProviderAdapter.CalendarEvent event = new CalendarProviderAdapter.CalendarEvent(
                "uid-1", 0, "面談", null, "会議室",
                LocalDateTime.of(2027, 1, 15, 10, 0), LocalDateTime.of(2027, 1, 15, 11, 0), false);
        assertEquals("evt-1", adapter.createEvent("at", "cal-1", event));
        adapter.updateEvent("at", "cal-1", "evt-1", event);
        adapter.cancelEvent("at", "cal-1", "evt-1");
        List<CalendarProviderAdapter.BusyInterval> busy = adapter.freeBusy("at",
                LocalDateTime.of(2027, 1, 15, 9, 0), LocalDateTime.of(2027, 1, 15, 12, 0));
        assertEquals(1, busy.size());
        assertEquals(LocalDateTime.of(2027, 1, 15, 10, 0), busy.get(0).startAt());
    }

    @Test
    void googleの401は再接続429は再試行になる() {
        FakeGoogleAdapter adapter = new FakeGoogleAdapter(request ->
                new FakeGoogleAdapter.RawResponse(
                        request.uri().getPath().contains("401") ? 401 : 429, "{}"));
        CalendarProviderAdapter.CalendarProviderException unauthorized = assertThrows(
                CalendarProviderAdapter.CalendarProviderException.class,
                () -> adapter.createEvent("at", "401", event()));
        assertTrue(unauthorized.reconnectRequired());
        CalendarProviderAdapter.CalendarProviderException rateLimited = assertThrows(
                CalendarProviderAdapter.CalendarProviderException.class,
                () -> adapter.createEvent("at", "cal-1", event()));
        assertEquals("HTTP_429", rateLimited.kind());
        assertTrue(!rateLimited.reconnectRequired());
    }

    private CalendarProviderAdapter.CalendarEvent event() {
        return new CalendarProviderAdapter.CalendarEvent("uid", 0, "面談", null, null,
                LocalDateTime.of(2027, 1, 15, 10, 0), LocalDateTime.of(2027, 1, 15, 11, 0), false);
    }
}
