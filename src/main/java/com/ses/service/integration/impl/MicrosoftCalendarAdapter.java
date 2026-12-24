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
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Microsoft 365 / Graph（#1256 段階3）。委任許可のみ。
 * 空き時間 Calendars.ReadBasic、書き込み Calendars.ReadWrite。
 * getSchedule は個人用アカウントでは使えないため、その場合は unknown として扱う。
 */
@Component
public class MicrosoftCalendarAdapter implements CalendarProviderAdapter {

    static final String SCOPES = "offline_access Calendars.ReadBasic Calendars.ReadWrite";

    private final boolean enabled;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String tenant;
    private final String authBaseUrl;
    private final String apiBaseUrl;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).build();

    public MicrosoftCalendarAdapter(
            @Value("${app.calendar.microsoft.enabled:false}") boolean enabled,
            @Value("${app.calendar.microsoft.client-id:}") String clientId,
            @Value("${app.calendar.microsoft.client-secret:}") String clientSecret,
            @Value("${app.calendar.microsoft.redirect-uri:}") String redirectUri,
            @Value("${app.calendar.microsoft.tenant:common}") String tenant,
            @Value("${app.calendar.microsoft.auth-base-url:https://login.microsoftonline.com}") String authBaseUrl,
            @Value("${app.calendar.microsoft.api-base-url:https://graph.microsoft.com/v1.0}") String apiBaseUrl) {
        this.enabled = enabled;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.tenant = tenant == null || tenant.isBlank() ? "common" : tenant;
        this.authBaseUrl = trimSlash(authBaseUrl);
        this.apiBaseUrl = trimSlash(apiBaseUrl);
    }

    @Override
    public String provider() {
        return "MICROSOFT";
    }

    @Override
    public boolean configured() {
        return enabled && notBlank(clientId) && notBlank(clientSecret) && notBlank(redirectUri);
    }

    @Override
    public String authorizationUrl(String state, String codeChallenge) {
        return authBaseUrl + "/" + enc(tenant) + "/oauth2/v2.0/authorize?client_id=" + enc(clientId)
                + "&response_type=code&redirect_uri=" + enc(redirectUri)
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
                "redirect_uri", redirectUri,
                "scope", SCOPES));
    }

    @Override
    public TokenSet refresh(String refreshToken) {
        TokenSet refreshed = tokenRequest(Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refreshToken,
                "scope", SCOPES));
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
        JsonNode json = send(HttpRequest.newBuilder(URI.create(
                        authBaseUrl + "/" + enc(tenant) + "/oauth2/v2.0/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString())));
        return new TokenSet(text(json, "access_token"), text(json, "refresh_token"),
                json.hasNonNull("expires_in") ? json.get("expires_in").asLong() : null,
                text(json, "scope"));
    }

    @Override
    public String createCalendar(String accessToken) {
        JsonNode json = send(jsonRequest(accessToken, apiBaseUrl + "/me/calendars", "POST",
                Map.of("name", "SES 面談")));
        return text(json, "id");
    }

    @Override
    public String createEvent(String accessToken, String calendarId, CalendarEvent event) {
        JsonNode json = send(jsonRequest(accessToken,
                apiBaseUrl + "/me/calendars/" + enc(calendarId) + "/events", "POST", eventBody(event)));
        return text(json, "id");
    }

    @Override
    public void updateEvent(String accessToken, String calendarId, String externalEventId, CalendarEvent event) {
        send(jsonRequest(accessToken,
                apiBaseUrl + "/me/calendars/" + enc(calendarId) + "/events/" + enc(externalEventId),
                "PATCH", eventBody(event)));
    }

    @Override
    public void cancelEvent(String accessToken, String calendarId, String externalEventId) {
        send(HttpRequest.newBuilder(URI.create(
                        apiBaseUrl + "/me/calendars/" + enc(calendarId) + "/events/" + enc(externalEventId)))
                .header("Authorization", "Bearer " + accessToken)
                .DELETE());
    }

    @Override
    public List<BusyInterval> freeBusy(String accessToken, LocalDateTime from, LocalDateTime to) {
        // getSchedule は本人のメールアドレスが要るため /me で解決する（保存しない）。
        JsonNode me = send(HttpRequest.newBuilder(URI.create(apiBaseUrl + "/me"))
                .header("Authorization", "Bearer " + accessToken).GET());
        String mail = text(me, "mail");
        if (mail == null) {
            mail = text(me, "userPrincipalName");
        }
        if (mail == null) {
            throw new CalendarProviderException("NO_MAILBOX", false);
        }
        JsonNode json = send(jsonRequest(accessToken, apiBaseUrl + "/me/calendar/getSchedule", "POST", Map.of(
                "schedules", List.of(mail),
                "startTime", Map.of("dateTime", iso(from), "timeZone", "Asia/Tokyo"),
                "endTime", Map.of("dateTime", iso(to), "timeZone", "Asia/Tokyo"),
                "availabilityViewInterval", 30)));
        List<BusyInterval> busy = new ArrayList<>();
        for (JsonNode schedule : json.path("value")) {
            for (JsonNode item : schedule.path("scheduleItems")) {
                busy.add(new BusyInterval(
                        LocalDateTime.parse(item.path("start").path("dateTime").asText()),
                        LocalDateTime.parse(item.path("end").path("dateTime").asText())));
            }
        }
        return busy;
    }

    @Override
    public void revoke(String token) {
        // Graph の委任token取消は管理者/本人ポータル側の操作。ここではDBから消すだけにする。
    }

    private Map<String, Object> eventBody(CalendarEvent event) {
        return Map.of(
                "subject", event.title(),
                "body", Map.of("contentType", "text",
                        "content", event.description() == null ? "" : event.description()),
                "location", Map.of("displayName", event.location() == null ? "" : event.location()),
                "start", Map.of("dateTime", iso(event.startAt()), "timeZone", "Asia/Tokyo"),
                "end", Map.of("dateTime", iso(event.endAt()), "timeZone", "Asia/Tokyo"),
                "transactionId", event.uid(),
                "isCancelled", event.cancelled());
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
        try {
            RawResponse response = execute(builder.timeout(Duration.ofSeconds(20)).build());
            int status = response.status();
            if (status >= 200 && status < 300) {
                return response.body() == null || response.body().isBlank()
                        ? objectMapper.createObjectNode() : objectMapper.readTree(response.body());
            }
            if (status == 401 || status == 403) {
                throw new CalendarProviderException("HTTP_" + status, true);
            }
            throw new CalendarProviderException("HTTP_" + status, false);
        } catch (CalendarProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new CalendarProviderException(
                    e instanceof java.net.http.HttpTimeoutException ? "TIMEOUT" : "NETWORK", false);
        }
    }

    static String iso(LocalDateTime tokyo) {
        return tokyo.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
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
