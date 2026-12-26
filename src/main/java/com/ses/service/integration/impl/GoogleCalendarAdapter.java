package com.ses.service.integration.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.service.integration.CalendarProviderAdapter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Google Calendar（#1256 段階2）。scopeは最小: 専用カレンダー作成/書込み
 * calendar.app.created と空き時間 calendar.events.freebusy のみ。
 * 予定の中身を読むscopeは求めない。
 */
@Component
public class GoogleCalendarAdapter implements CalendarProviderAdapter {

    static final String SCOPES = "https://www.googleapis.com/auth/calendar.app.created "
            + "https://www.googleapis.com/auth/calendar.events.freebusy";

    private final boolean enabled;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String authBaseUrl;
    private final String tokenUrl;
    private final String apiBaseUrl;
    private final String revokeUrl;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    public GoogleCalendarAdapter(
            @Value("${app.calendar.google.enabled:false}") boolean enabled,
            @Value("${app.calendar.google.client-id:}") String clientId,
            @Value("${app.calendar.google.client-secret:}") String clientSecret,
            @Value("${app.calendar.google.redirect-uri:}") String redirectUri,
            @Value("${app.calendar.google.auth-base-url:https://accounts.google.com}") String authBaseUrl,
            @Value("${app.calendar.google.token-url:https://oauth2.googleapis.com/token}") String tokenUrl,
            @Value("${app.calendar.google.api-base-url:https://www.googleapis.com/calendar/v3}") String apiBaseUrl,
            @Value("${app.calendar.google.revoke-url:https://oauth2.googleapis.com/revoke}") String revokeUrl) {
        this.enabled = enabled;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.authBaseUrl = trimSlash(authBaseUrl);
        this.tokenUrl = tokenUrl;
        this.apiBaseUrl = trimSlash(apiBaseUrl);
        this.revokeUrl = revokeUrl;
    }

    @Override
    public String provider() {
        return "GOOGLE";
    }

    @Override
    public boolean configured() {
        return enabled && notBlank(clientId) && notBlank(clientSecret) && notBlank(redirectUri);
    }

    @Override
    public String authorizationUrl(String state, String codeChallenge) {
        return authBaseUrl + "/o/oauth2/v2/auth?client_id=" + enc(clientId)
                + "&redirect_uri=" + enc(redirectUri)
                + "&response_type=code&access_type=offline&prompt=consent"
                + "&scope=" + enc(SCOPES)
                + "&state=" + enc(state)
                + "&code_challenge=" + enc(codeChallenge)
                + "&code_challenge_method=S256";
    }

    @Override
    public TokenSet exchangeCode(String code, String codeVerifier) {
        return tokenRequest(Map.of(
                "grant_type", "authorization_code",
                "code", code,
                "code_verifier", codeVerifier,
                "redirect_uri", redirectUri));
    }

    @Override
    public TokenSet refresh(String refreshToken) {
        TokenSet refreshed = tokenRequest(Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refreshToken));
        return new TokenSet(refreshed.accessToken(),
                refreshed.refreshToken() == null ? refreshToken : refreshed.refreshToken(),
                refreshed.expiresInSeconds(), refreshed.scopes());
    }

    private TokenSet tokenRequest(Map<String, String> params) {
        StringBuilder form = new StringBuilder();
        params.forEach((k, v) -> {
            if (!form.isEmpty()) form.append('&');
            form.append(enc(k)).append('=').append(enc(v));
        });
        form.append("&client_id=").append(enc(clientId))
                .append("&client_secret=").append(enc(clientSecret));
        JsonNode json = send(HttpRequest.newBuilder(URI.create(tokenUrl))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString())));
        return new TokenSet(text(json, "access_token"), text(json, "refresh_token"),
                json.hasNonNull("expires_in") ? json.get("expires_in").asLong() : null,
                text(json, "scope"));
    }

    @Override
    public String createCalendar(String accessToken) {
        JsonNode json = send(jsonRequest(accessToken, apiBaseUrl + "/calendars", "POST",
                Map.of("summary", "SES 面談", "timeZone", "Asia/Tokyo")));
        return text(json, "id");
    }

    @Override
    public String createEvent(String accessToken, String calendarId, CalendarEvent event) {
        // 予定のidをこちらで決める（#1409）。応答だけ時間切れになって再試行しても
        // 同じidで送るため、外部に同じ面談が2件できない。
        String eventId = deterministicEventId(event.uid());
        try {
            JsonNode json = send(jsonRequest(accessToken,
                    apiBaseUrl + "/calendars/" + enc(calendarId) + "/events", "POST",
                    eventBody(event, eventId)));
            String createdId = text(json, "id");
            return createdId == null ? eventId : createdId;
        } catch (CalendarProviderException e) {
            // 前回の作成が実は成功していた（409=同じidが既にある）なら、
            // 最新内容で上書きして成功として扱う。失敗として止めない。
            if (!"HTTP_409".equals(e.kind())) throw e;
            updateEvent(accessToken, calendarId, eventId, event);
            return eventId;
        }
    }

    /**
     * Googleの予定id（base32hex: 小文字a-vと数字、5〜1024文字）へ写す。
     * UIDのSHA-256を16進で表すと文字集合に収まる。
     */
    static String deterministicEventId(String uid) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((uid == null ? "" : uid).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("ses");
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void updateEvent(String accessToken, String calendarId, String externalEventId, CalendarEvent event) {
        // 変更ではidを本文に入れない（旧い予定の外部idと食い違うため）。
        send(jsonRequest(accessToken,
                apiBaseUrl + "/calendars/" + enc(calendarId) + "/events/" + enc(externalEventId),
                "PUT", eventBody(event, null)));
    }

    @Override
    public void cancelEvent(String accessToken, String calendarId, String externalEventId) {
        send(HttpRequest.newBuilder(URI.create(
                        apiBaseUrl + "/calendars/" + enc(calendarId) + "/events/" + enc(externalEventId)))
                .header("Authorization", "Bearer " + accessToken)
                .DELETE());
    }

    @Override
    public List<BusyInterval> freeBusy(String accessToken, LocalDateTime from, LocalDateTime to) {
        // 空き時間は画面表示用。長く待たせず「確認できない」へ落とす（#1410）。
        JsonNode json = send(jsonRequest(accessToken, apiBaseUrl + "/freeBusy", "POST", Map.of(
                "timeMin", rfc3339(from), "timeMax", rfc3339(to), "timeZone", "Asia/Tokyo",
                "items", List.of(Map.of("id", "primary")))), 5);
        List<BusyInterval> busy = new ArrayList<>();
        JsonNode calendars = json.path("calendars");
        calendars.fields().forEachRemaining(entry -> {
            for (JsonNode interval : entry.getValue().path("busy")) {
                busy.add(new BusyInterval(parse(interval.path("start").asText()),
                        parse(interval.path("end").asText())));
            }
        });
        return busy;
    }

    @Override
    public void revoke(String token) {
        try {
            send(HttpRequest.newBuilder(URI.create(revokeUrl))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("token=" + enc(token))), 5);
        } catch (CalendarProviderException ignored) {
            // 外部取消の失敗で接続解除を止めない（tokenはDBから消す）。
        }
    }

    private Map<String, Object> eventBody(CalendarEvent event, String eventId) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        if (eventId != null) body.put("id", eventId);
        body.putAll(Map.of(
                "summary", event.title(),
                "description", event.description() == null ? "" : event.description(),
                "location", event.location() == null ? "" : event.location(),
                "start", Map.of("dateTime", rfc3339(event.startAt()), "timeZone", "Asia/Tokyo"),
                "end", Map.of("dateTime", rfc3339(event.endAt()), "timeZone", "Asia/Tokyo"),
                "sequence", event.sequence(),
                "status", event.cancelled() ? "cancelled" : "confirmed"));
        // 作成時はidとiCalUIDを両方送らない（events.insertの指定。#1409）。
        // こちらで決めたidだけを送り、iCalUIDは変更（idを本文に入れない側）でのみ送る。
        if (eventId == null) body.put("iCalUID", event.uid());
        return body;
    }

    private HttpRequest.Builder jsonRequest(String accessToken, String url, String method, Object body) {
        try {
            return HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        } catch (Exception e) {
            throw new CalendarProviderException("SERIALIZE", false);
        }
    }

    /** 送信層。試験では模擬応答へ差し替える（実provider確認は別記録）。 */
    public record RawResponse(int status, String body) {
    }

    protected RawResponse execute(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return new RawResponse(response.statusCode(), response.body());
    }

    private JsonNode send(HttpRequest.Builder builder) {
        return send(builder, 10);
    }

    private JsonNode send(HttpRequest.Builder builder, int timeoutSeconds) {
        try {
            RawResponse response = execute(
                    builder.timeout(Duration.ofSeconds(timeoutSeconds)).build());
            int status = response.status();
            if (status >= 200 && status < 300) {
                return response.body() == null || response.body().isBlank()
                        ? objectMapper.createObjectNode() : objectMapper.readTree(response.body());
            }
            // refresh token の失効は 400 invalid_grant で返る（401/403だけでは再接続にならない）
            if (status == 401 || status == 403 || (status == 400 && isInvalidGrant(response.body()))) {
                throw new CalendarProviderException(
                        status == 400 ? "INVALID_GRANT" : "HTTP_" + status, true);
            }
            throw new CalendarProviderException("HTTP_" + status, false);
        } catch (CalendarProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new CalendarProviderException(
                    e instanceof java.net.http.HttpTimeoutException ? "TIMEOUT" : "NETWORK", false);
        }
    }

    static String rfc3339(LocalDateTime tokyo) {
        // OffsetDateTime.toString()は秒が0のとき秒を省き、RFC 3339の形にならない（#1411）。
        return tokyo.atZone(ZoneId.of("Asia/Tokyo")).toOffsetDateTime()
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    static LocalDateTime parse(String value) {
        return OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.of("Asia/Tokyo")).toLocalDateTime();
    }

    /** OAuth error応答が invalid_grant（許可の失効・取消）かどうか。 */
    private boolean isInvalidGrant(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        try {
            JsonNode error = objectMapper.readTree(body).path("error");
            return "invalid_grant".equals(error.isTextual() ? error.asText()
                    : error.path("code").asText(null));
        } catch (Exception e) {
            return body.contains("\"invalid_grant\"");
        }
    }

    private static String text(JsonNode json, String field) {
        return json.hasNonNull(field) ? json.get(field).asText() : null;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }
}
