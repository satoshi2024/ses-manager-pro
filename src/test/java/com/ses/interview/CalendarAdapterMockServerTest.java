package com.ses.interview;

import com.ses.service.integration.CalendarProviderAdapter;
import com.ses.service.integration.impl.GoogleCalendarAdapter;
import com.ses.service.integration.impl.MicrosoftCalendarAdapter;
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
                    "https://www.example.com/calendar/v3", "https://oauth.example.com/revoke");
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

    /** 送信層を模擬応答へ差し替えたMicrosoft adapter。 */
    private static class FakeMicrosoftAdapter extends MicrosoftCalendarAdapter {
        private final Function<HttpRequest, RawResponse> handler;

        FakeMicrosoftAdapter(Function<HttpRequest, RawResponse> handler) {
            super(true, "client", "secret",
                    "https://example.com/integrations/calendar/microsoft/callback", "common",
                    "https://login.example.com", "https://graph.example.com/v1.0");
            this.handler = handler;
        }

        @Override
        protected RawResponse execute(HttpRequest request) {
            return handler.apply(request);
        }
    }

    @Test
    void microsoftの空き時間はtimezoneを指定しUTC応答も日本時間へ直す() {
        java.util.List<HttpRequest> requests = new java.util.ArrayList<>();
        FakeMicrosoftAdapter adapter = new FakeMicrosoftAdapter(request -> {
            requests.add(request);
            if (request.uri().getPath().endsWith("/me")) {
                return new FakeMicrosoftAdapter.RawResponse(200, "{\"mail\":\"a@example.com\"}");
            }
            // Preferが効かずUTCで返った場合でも9時間ずらさない
            return new FakeMicrosoftAdapter.RawResponse(200,
                    "{\"value\":[{\"scheduleItems\":[{\"start\":{\"dateTime\":\"2027-01-15T01:00:00\","
                            + "\"timeZone\":\"UTC\"},\"end\":{\"dateTime\":\"2027-01-15T02:00:00\","
                            + "\"timeZone\":\"UTC\"}}]}]}");
        });
        List<CalendarProviderAdapter.BusyInterval> busy = adapter.freeBusy("at",
                LocalDateTime.of(2027, 1, 15, 9, 0), LocalDateTime.of(2027, 1, 15, 12, 0));
        assertEquals(1, busy.size());
        assertEquals(LocalDateTime.of(2027, 1, 15, 10, 0), busy.get(0).startAt());
        assertEquals(LocalDateTime.of(2027, 1, 15, 11, 0), busy.get(0).endAt());
        HttpRequest schedule = requests.stream()
                .filter(r -> r.uri().getPath().endsWith("/getSchedule")).findFirst().orElseThrow();
        assertEquals("outlook.timezone=\"Asia/Tokyo\"",
                schedule.headers().firstValue("Prefer").orElse(null));
    }

    @Test
    void invalid_grantは再接続が必要になる() {
        FakeGoogleAdapter google = new FakeGoogleAdapter(request ->
                new FakeGoogleAdapter.RawResponse(400, "{\"error\":\"invalid_grant\"}"));
        CalendarProviderAdapter.CalendarProviderException googleError = assertThrows(
                CalendarProviderAdapter.CalendarProviderException.class, () -> google.refresh("rt"));
        assertTrue(googleError.reconnectRequired());
        assertEquals("INVALID_GRANT", googleError.kind());

        FakeMicrosoftAdapter microsoft = new FakeMicrosoftAdapter(request ->
                new FakeMicrosoftAdapter.RawResponse(400,
                        "{\"error\":\"invalid_grant\",\"error_description\":\"expired\"}"));
        CalendarProviderAdapter.CalendarProviderException microsoftError = assertThrows(
                CalendarProviderAdapter.CalendarProviderException.class, () -> microsoft.refresh("rt"));
        assertTrue(microsoftError.reconnectRequired());
        assertEquals("INVALID_GRANT", microsoftError.kind());

        // invalid_grant以外の400は再接続にしない
        FakeGoogleAdapter other = new FakeGoogleAdapter(request ->
                new FakeGoogleAdapter.RawResponse(400, "{\"error\":\"invalid_request\"}"));
        CalendarProviderAdapter.CalendarProviderException otherError = assertThrows(
                CalendarProviderAdapter.CalendarProviderException.class, () -> other.refresh("rt"));
        assertTrue(!otherError.reconnectRequired());
    }

    /** HttpRequestの本文を文字列で読む。 */
    private static String bodyOf(HttpRequest request) {
        StringBuilder sb = new StringBuilder();
        request.bodyPublisher().ifPresent(publisher -> publisher.subscribe(
                new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
                    public void onSubscribe(java.util.concurrent.Flow.Subscription sub) {
                        sub.request(Long.MAX_VALUE);
                    }
                    public void onNext(java.nio.ByteBuffer item) {
                        sb.append(java.nio.charset.StandardCharsets.UTF_8.decode(item));
                    }
                    public void onError(Throwable t) { }
                    public void onComplete() { }
                }));
        return sb.toString();
    }

    @Test
    void googleへ送る日時は秒まであり予定idは決定的で409は上書き成功になる() {
        java.util.List<HttpRequest> requests = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger posts = new java.util.concurrent.atomic.AtomicInteger();
        FakeGoogleAdapter adapter = new FakeGoogleAdapter(request -> {
            requests.add(request);
            if ("POST".equals(request.method()) && request.uri().getPath().contains("/events")) {
                // 1回目の作成が実は成功していた想定で409を返す（#1409）。
                return posts.incrementAndGet() == 1
                        ? new FakeGoogleAdapter.RawResponse(409, "{}")
                        : new FakeGoogleAdapter.RawResponse(200, "{\"id\":\"x\"}");
            }
            return new FakeGoogleAdapter.RawResponse(200, "{}");
        });
        String id = adapter.createEvent("at", "cal-1", event());
        assertTrue(id.startsWith("ses") && id.length() == 67, id);
        String createBody = bodyOf(requests.get(0));
        // #1411: 秒まで入るRFC 3339。#1409: こちらで決めたidを送る。
        assertTrue(createBody.contains("\"dateTime\":\"2027-01-15T10:00:00+09:00\""), createBody);
        assertTrue(createBody.contains("\"id\":\"" + id + "\""), createBody);
        // 中3（#1409）: 作成時はidだけを送り、iCalUIDを両方送らない。
        assertTrue(!createBody.contains("iCalUID"), createBody);
        // 409の後は同じidへ変更（PUT）して成功として扱う。2件目を作らない。
        assertEquals(2, requests.size());
        assertEquals("PUT", requests.get(1).method());
        assertTrue(requests.get(1).uri().getPath().endsWith("/events/" + id),
                requests.get(1).uri().toString());
        // 変更ではidを本文に入れず、iCalUIDを送る。
        String updateBody = bodyOf(requests.get(1));
        assertTrue(!updateBody.contains("\"id\""), updateBody);
        assertTrue(updateBody.contains("\"iCalUID\":\"uid\""), updateBody);
        // 空き時間のtimeMin/timeMaxも秒まで入る。
        FakeGoogleAdapter freeBusyAdapter = new FakeGoogleAdapter(request -> {
            requests.add(request);
            return new FakeGoogleAdapter.RawResponse(200, "{\"calendars\":{}}");
        });
        freeBusyAdapter.freeBusy("at", LocalDateTime.of(2027, 1, 15, 9, 0),
                LocalDateTime.of(2027, 1, 15, 12, 0));
        String freeBusyBody = bodyOf(requests.get(requests.size() - 1));
        assertTrue(freeBusyBody.contains("\"timeMin\":\"2027-01-15T09:00:00+09:00\""), freeBusyBody);
    }

    @Test
    void microsoftの許可にはUserReadが含まれる() {
        // #1423: 空き時間でGET /meを使うため。
        FakeMicrosoftAdapter adapter = new FakeMicrosoftAdapter(request ->
                new FakeMicrosoftAdapter.RawResponse(200, "{}"));
        String url = adapter.authorizationUrl("state-x", "challenge-y");
        assertTrue(url.contains("User.Read"), url);
        assertTrue(url.contains("Calendars.ReadWrite"), url);
    }

    private CalendarProviderAdapter.CalendarEvent event() {
        return new CalendarProviderAdapter.CalendarEvent("uid", 0, "面談", null, null,
                LocalDateTime.of(2027, 1, 15, 10, 0), LocalDateTime.of(2027, 1, 15, 11, 0), false);
    }
}
