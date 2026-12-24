package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

class PwaAssetContractTest {

    private static final Path STATIC_ROOT = Path.of("src/main/resources/static");

    @Test
    void manifestは要員ポータルを起点にしpushを宣言しない() throws Exception {
        String manifest = read("manifest.webmanifest");

        assertThat(manifest).contains("\"start_url\": \"/my/timesheet\"");
        assertThat(manifest).contains("\"display\": \"standalone\"");
        assertThat(manifest).contains("\"src\": \"/favicon.svg\"");
        assertThat(manifest).doesNotContain("gcm_sender_id");
        assertThat(manifest).doesNotContain("push");
    }

    /**
     * #885: iOSホーム画面追加（apple-touch-icon 180・タイトル・theme-color）と
     * Androidインストール用PNGアイコン（192/512、any/maskable分離）を備える。
     * PNGはfavicon.svgと同じ図柄をPwaIconControllerが生成配信し、IHDRの実寸まで検証する。
     */
    @Test
    void manifestとshellはiOSメタとPNGアイコンを持つ() throws Exception {
        String manifest = read("manifest.webmanifest");
        assertThat(manifest).contains(
                "\"src\": \"/img/icon-192.png\"", "\"sizes\": \"192x192\"",
                "\"src\": \"/img/icon-512.png\"", "\"sizes\": \"512x512\"",
                "\"src\": \"/img/icon-maskable-192.png\"",
                "\"src\": \"/img/icon-maskable-512.png\"",
                "\"purpose\": \"any\"", "\"purpose\": \"maskable\"")
                .doesNotContain("\"purpose\": \"any maskable\"");
        assertPngSize("icon-192", com.ses.controller.PwaIconController.renderPng(192, false, false), 192);
        assertPngSize("icon-512", com.ses.controller.PwaIconController.renderPng(512, false, false), 512);
        assertPngSize("icon-maskable-192", com.ses.controller.PwaIconController.renderPng(192, true, true), 192);
        assertPngSize("icon-maskable-512", com.ses.controller.PwaIconController.renderPng(512, true, true), 512);
        assertPngSize("apple-touch-icon", com.ses.controller.PwaIconController.renderPng(180, true, false), 180);

        String layout = Files.readString(
                Path.of("src/main/resources/templates/layout/base.html"), StandardCharsets.UTF_8);
        // nf04有効時だけ出す（manifest linkと同じ条件）。
        assertThat(layout).contains(
                "rel=\"apple-touch-icon\" sizes=\"180x180\" href=\"/img/apple-touch-icon.png\"",
                "name=\"apple-mobile-web-app-title\" content=\"SESポータル\"",
                "name=\"apple-mobile-web-app-capable\" content=\"yes\"",
                "name=\"theme-color\" content=\"#0d1526\"");
        assertThat(layout.lines().filter(line -> line.contains("rel=\"apple-touch-icon\"")
                || line.contains("name=\"apple-mobile-web-app-title\"")
                || line.contains("name=\"apple-mobile-web-app-capable\"")
                || line.contains("name=\"theme-color\"")))
                .allMatch(line -> line.contains("th:unless")
                        && line.contains("disabledFeatures.contains('nf04')"));

        // offline.htmlも同じアイコン・タイトル・theme-colorで整合させる。
        assertThat(read("offline.html")).contains(
                "<link rel=\"apple-touch-icon\" sizes=\"180x180\" href=\"/img/apple-touch-icon.png\">",
                "<meta name=\"apple-mobile-web-app-title\" content=\"SESポータル\">",
                "<meta name=\"apple-mobile-web-app-capable\" content=\"yes\">",
                "<meta name=\"theme-color\" content=\"#0d1526\">");
    }

    private void assertPngSize(String name, byte[] png, int expected) {
        assertThat(png).as(name).hasSizeGreaterThan(24);
        // PNG署名とIHDR（幅・高さは16バイト目からbig-endian各4バイト）。
        assertThat(java.util.Arrays.copyOf(png, 8))
                .isEqualTo(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        assertThat(new String(png, 12, 4, StandardCharsets.US_ASCII)).isEqualTo("IHDR");
        assertThat(java.nio.ByteBuffer.wrap(png, 16, 4).getInt()).as(name + " width").isEqualTo(expected);
        assertThat(java.nio.ByteBuffer.wrap(png, 20, 4).getInt()).as(name + " height").isEqualTo(expected);
    }

    @Test
    void serviceWorkerはshellの明示allowlistだけをcacheする() throws Exception {
        String worker = read("service-worker.js");

        assertThat(worker).contains("const SHELL_ASSETS = [");
        // cache名は版+shell資産ハッシュ（MB-26。下のテストでハッシュを再計算して照合する）。
        assertThat(worker).containsPattern("const CACHE_NAME = CACHE_PREFIX \\+ 'v\\d+-[0-9a-f]{12}'");
        assertThat(worker).doesNotContain("isDynamicOrSensitive");
        assertThat(worker).contains("path === '/js/i18n.js'");
        assertThat(worker).contains("request.method === 'GET'");
        assertThat(worker).contains("cache.put(request, response.clone())");
        assertThat(worker).contains("!response.redirected", "response.type !== 'opaque'", "redirect: 'error'");
        assertThat(worker).contains("event.respondWith(fetch(request).catch(() => caches.match('/offline.html'))");
        // shell資産を1つでも取得できなければinstallを失敗させ、旧SW・旧cacheを残す。
        // 失敗を握り潰すとactivateが旧cacheを全て消し、資産の欠けた新cacheだけが残る。
        int install = worker.indexOf("self.addEventListener('install'");
        int activate = worker.indexOf("self.addEventListener('activate'");
        assertThat(worker.substring(install, activate))
                .contains("throw new Error('shell asset fetch failed: ' + asset)")
                .doesNotContain(".catch(");
        assertThat(worker).doesNotContain("caches.addAll([request])");
        assertThat(worker).doesNotContain("cache.put(request, await response");
        assertThat(worker).contains("'/js/pwa-queue.js'", "'/js/modules/my-timesheet.js'");
    }

    /**
     * MB-26: shell資産はcache優先で配られるため、資産を変えてcache名を変え忘れると
     * 古いJS/CSSを使い続ける。cache名末尾のハッシュ（SHELL_ASSETS全件について
     * 「パス\n内容\n」を順にSHA-256へ入れた先頭12桁）を再計算して照合し、
     * 資産だけ変えてハッシュを更新し忘れたらここで落とす。
     * ハッシュを更新すれば版番号を上げ忘れてもcache名が変わり旧shellは入れ替わる。
     */
    @Test
    void serviceWorkerのcache名ハッシュはshell資産の内容と一致する() throws Exception {
        String worker = read("service-worker.js");

        java.util.regex.Matcher nameMatcher = java.util.regex.Pattern
                .compile("const CACHE_NAME = CACHE_PREFIX \\+ 'v\\d+-([0-9a-f]{12})'")
                .matcher(worker);
        assertThat(nameMatcher.find()).as("cache名に版+ハッシュがある").isTrue();
        String declaredHash = nameMatcher.group(1);

        int assetsStart = worker.indexOf("const SHELL_ASSETS = [");
        int assetsEnd = worker.indexOf("];", assetsStart);
        assertThat(assetsStart).isGreaterThanOrEqualTo(0);
        assertThat(assetsEnd).isGreaterThan(assetsStart);
        java.util.regex.Matcher assetMatcher = java.util.regex.Pattern
                .compile("'(/[^']+)'")
                .matcher(worker.substring(assetsStart, assetsEnd));

        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        int assetCount = 0;
        while (assetMatcher.find()) {
            String asset = assetMatcher.group(1);
            Path file = STATIC_ROOT.resolve(asset.substring(1));
            assertThat(Files.exists(file)).as("shell資産が実在する: " + asset).isTrue();
            digest.update(asset.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) '\n');
            digest.update(Files.readAllBytes(file));
            digest.update((byte) '\n');
            assetCount++;
        }
        assertThat(assetCount).isGreaterThan(0);
        String actualHash = java.util.HexFormat.of().formatHex(digest.digest()).substring(0, 12);
        assertThat(declaredHash)
                .as("shell資産を変えたらservice-worker.jsのcache名ハッシュも更新すること")
                .isEqualTo(actualHash);
    }

    @Test
    void shellにofflineページとmanifestリンクが存在する() throws Exception {
        assertThat(Files.exists(STATIC_ROOT.resolve("offline.html"))).isTrue();
        String layout = Files.readString(Path.of("src/main/resources/templates/layout/base.html"), StandardCharsets.UTF_8);
        assertThat(layout).contains("rel=\"manifest\"");
        assertThat(layout).contains(
                "<div sec:authorize=\"hasRole('要員')\" id=\"pwa-queue-panel\"",
                "id=\"pwa-restore-link\" href=\"/offline.html\"",
                "<script sec:authorize=\"hasRole('要員')\" th:src=\"@{/js/pwa-queue.js}\"></script>");
    }

    @Test
    void offline下書きは端末の文言か日本語の既定文言で表示許可項目だけを使う() throws Exception {
        String offline = read("offline.html");

        // 文言はpwa-queue.jsが端末へ写したpwa.*（利用者の言語）を引き、無ければ日本語の既定文言にする（RB-I18N P3-N4-6）。
        assertThat(offline).contains("下書きはロックされています", "再認証", "下書きを復元する",
                "勤怠", "作業報告", "未送信", "競合確認が必要",
                "workDate: dateLabel", "clockIn: T('pwa.offline.field.clockIn', '出勤')", "expenseDate: dateLabel",
                "const dateLabel = T('pwa.offline.field.date', '日付')", "data-pwa-text=\"pwa.offline.heading\"",
                "element.textContent = T(element.getAttribute('data-pwa-text'), element.textContent)");
        assertThat(offline).contains("ses:pwa-revoked", "prepareRestore", "confirmRestore")
                .doesNotContain("getOfflineDrafts();\n            if (!drafts.length) return");
        // 下書きの読み出しは復元後（confirmRestore）と競合解決後の再読込だけ。初期表示では読まない
        assertThat(offline.indexOf("confirmRestore.addEventListener('click'"))
                .isLessThan(offline.lastIndexOf("refreshAvailability();"));
        assertThat(offline.split("getOfflineDrafts\\(\\);", -1)).hasSize(3);
        assertThat(offline).doesNotContain("JSON.stringify(draft.payload", "<pre>", "draft.screen} /", "draft.status}`");
    }

    /**
     * #883: 非競合の復元は自動同期（flush）で送信完了して端末から消えるため、その後の空読みで
     * 「復元できる下書きがありません。」と誤表示しない。confirmRestoreが送信完了・失敗件数を返し、
     * offline.htmlは成功メッセージを出し、競合等で残った分は従来の一覧・確認案内を維持する。
     */
    @Test
    void offline復元は送信完了件数を受け取り成功メッセージを表示する() throws Exception {
        String queue = read("js/pwa-queue.js");
        String offline = read("offline.html");

        // flushは送信完了（queued=false）とERRORとして残した分を数えて返す。
        // 集計はcountedIds（復元対象ID）で絞り、新規下書きの送信を「復元N件」に混ぜない。
        // 競合flushは先行分の完了を待ってから自分のpassを回し、0件を返さない。
        assertThat(queue).contains("const summary = { sent: 0, failed: 0 };",
                "async function flush(countedIds = null)",
                "const counted = record => !countedIds || countedIds.has(record.clientRequestId);",
                "if (result && result.queued === false) {",
                "if (counted(record)) summary.sent++;",
                "if (result && result.expired && counted(record)) summary.failed++;",
                "while (state.flushing && state.flushPromise)",
                "await state.flushPromise.catch(() => undefined);",
                "const summary = await flush(restorableIds);",
                "const remaining = (await Promise.all(restorable.map(readById))).filter(Boolean);",
                "const sent = Math.max(summary.sent, restorable.length - remaining.length);",
                "return { restored: restorable.length, sent, failed };");
        int confirm = queue.indexOf("confirmRestore: async () =>");
        assertThat(queue.indexOf("const summary = await flush(restorableIds);", confirm)).isGreaterThan(confirm);
        // offline.htmlは件数を受け取り、成功・失敗・残存（競合）の案内を組み立てる。
        assertThat(offline).contains("const result = await window.SES.pwaQueue.confirmRestore();",
                "pwa.offline.restoredSent", "下書き {0} 件を復元し、送信を完了しました。",
                "pwa.offline.restoredSendFailed",
                "if (drafts.length) messages.push(T('pwa.offline.restored', '復元した下書きを確認してください。'));",
                "else if (result && result.restored > 0 && !messages.length)",
                "messages.length ? messages.join(' ')");
        // 新しい文言は4言語bundleすべてにあり、{0}の件数プレースホルダを持つ（日本語残留なし）。
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            String text = Files.readString(Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            assertThat(text).as(bundle).contains("pwa.offline.restoredSent=", "pwa.offline.restoredSendFailed=");
            for (String key : new String[]{"pwa.offline.restoredSent=", "pwa.offline.restoredSendFailed="}) {
                String line = text.lines().filter(l -> l.startsWith(key)).findFirst().orElseThrow();
                assertThat(line).as(bundle + " " + key).contains("{0}");
            }
        }
    }

    /**
     * RB-I18N P3-N4-6: offline.htmlは静的ページで /js/i18n.js（no-store・SW対象外）を読めないため、オンラインの画面で
     * pwa-queue.jsが pwa.* の文言と言語だけを端末へ写し、offline.htmlはそれを引く。オンラインの画面ではSES_MESSAGESを優先する。
     */
    @Test
    void offline用の画面文言はpwa接頭辞のkeyだけを端末へ写しSES_MESSAGESを優先する() throws Exception {
        String queue = read("js/pwa-queue.js");
        String offline = read("offline.html");

        assertThat(queue).contains("const UI_MESSAGES_KEY = 'ses_pwa_ui_messages'", "const UI_MESSAGE_PREFIX = 'pwa.'",
                "key.startsWith(UI_MESSAGE_PREFIX)", "lang: String(window.SES_LANG || 'ja')", "text: uiText",
                "language: uiLanguage");
        int init = queue.indexOf("function init()");
        assertThat(queue.indexOf("persistUiMessages();", init)).isGreaterThan(init)
                .isLessThan(queue.indexOf("bind();", init));
        int text = queue.indexOf("function uiText(key, fallback, ...args)");
        String uiText = queue.substring(text, queue.indexOf("function uiLanguage()", text));
        assertThat(uiText.indexOf("window.SES_MESSAGES")).isNotNegative()
                .isLessThan(uiText.indexOf("readStoredUiMessages()"));
        // 端末の文言はtextContentだけで描画する（innerHTMLへ入れない）。
        assertThat(offline).contains("SES.pwaQueue.language()", "document.documentElement.lang = language")
                .doesNotContain("innerHTML");
    }

    @Test
    void 共通shellはタッチ操作とキーボード操作の契約を持つ() throws Exception {
        String header = Files.readString(Path.of("src/main/resources/templates/layout/header.html"), StandardCharsets.UTF_8);
        String sidebar = Files.readString(Path.of("src/main/resources/templates/layout/sidebar.html"), StandardCharsets.UTF_8);
        String css = Files.readString(STATIC_ROOT.resolve("css/common.css"), StandardCharsets.UTF_8);

        assertThat(header).contains("id=\"pwa-status\"", "aria-live=\"polite\"", "aria-expanded=\"false\"");
        // #915: aria-label はメッセージキーで言語ごとに切り替わる（静的文言はフォールバック）
        assertThat(sidebar).contains("id=\"sidebar-close-btn\"",
                "th:attr=\"aria-label=#{header.menu.close}\"");
        assertThat(css).contains("min-height: 44px", ":focus-visible", ".pwa-status[data-state=\"offline\"]");
    }

    @Test
    void 同期キューパネルはサイドバーより下でbackdropより上に置く() throws Exception {
        // #745: パネルがサイドバーより上だと、スマホでドロワーを開いたとき
        // 未送信下書きのパネルが下端の「ログアウト」を覆って押せなくなる。
        String css = Files.readString(STATIC_ROOT.resolve("css/common.css"), StandardCharsets.UTF_8);
        int panel = zIndex(css, ".pwa-queue-panel {");
        int sidebar = zIndex(css, ".sidebar {");
        int backdrop = zIndex(css, ".sidebar-backdrop {");
        assertThat(panel).isLessThan(sidebar);
        assertThat(panel).isGreaterThan(backdrop);
    }

    private int zIndex(String css, String selector) {
        int start = css.indexOf(selector);
        assertThat(start).as(selector).isNotNegative();
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("z-index:\\s*(\\d+)")
                .matcher(css.substring(start, css.indexOf('}', start)));
        assertThat(matcher.find()).as(selector + " の z-index").isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    @Test
    void offlineQueueは最小commandのscopeと保持期限を持つ() throws Exception {
        String queue = read("js/pwa-queue.js");

        assertThat(queue).contains("indexedDB", "clientRequestId", "payloadHash", "baseVersion",
                "userScope", "createdAt", "operationFor", "MAX_AGE_MS = 30 * 24 * 60 * 60 * 1000");
        assertThat(queue).contains("X-Client-Request-Id", "X-Client-Payload-Hash", "X-Client-Base-Version",
                "X-Client-Created-At", "X-User-Scope", "cache: 'no-store'");
        assertThat(queue).contains("const contextHeaders", "contextHeaders['X-User-Scope'] = oldScope");
        assertThat(queue).contains("prepareRestore", "confirmRestore", "documentNonce: newDocumentNonce()",
                "newRequestIds", "restoredRequestIds", "rebindScope(oldScope, newScope", "deleteScope(oldScope)",
                "record.status === 'ERROR'", "refreshedFields", "serverRefreshAt");
        int bootstrapStart = queue.indexOf("async function bootstrapScope()");
        int bootstrapEnd = queue.indexOf("async function cleanupExpired()", bootstrapStart);
        assertThat(queue.substring(bootstrapStart, bootstrapEnd)).doesNotContain("rebindScope")
                .doesNotContain("readAll(")
                .contains("preserveQueue", "deleteScope(oldScope)");
        assertThat(queue).contains("function validMethod", "path === '/api/my/pwa/expenses/drafts'",
                "return method === 'PUT'", "URL IDとpayload.idが一致しません", "row.days", "row.dailies");
        assertThat(queue).contains("QUEUE_EXPIRED", "error.pwa.queueExpired");
        // #466/#495: オンライン即時送信の入力エラー（400/422）はERRORとして残さず呼び出し元へ通知する。
        assertThat(queue).contains("options && options.immediate && (response.status === 400 || response.status === 422)",
                "inputError.inputError = true");
        assertThat(queue).contains("sanitizeConflict", "REVOCATION_KEY", "SCOPE_EPOCH_KEY",
                "BroadcastChannel", "claimAggregate", "revocationEpoch", "getOfflineDrafts", "clearDraftDom");
        assertThat(queue).contains("const DB_VERSION = 2", "const META_STORE = 'meta'",
                "DB_VERSION", "record.conflict", "record.payload = null");
        assertThat(queue).contains("state.paused = true", "response.redirected", "text/html");
        // #1241: 競合表示は内部用語（server版・端末版・clientRequestId・JSON）を出さない。
        assertThat(queue).contains("status === 'CONFLICT'", "サーバー（現在）", "端末（あなたの入力）",
                "サーバーの内容を残す", "端末の内容で送り直す");
        assertThat(queue).doesNotContain("clientRequestId: ${", "resource: ${");
        assertThat(queue).contains("FORBIDDEN_KEY", "MAX_PAYLOAD_BYTES", "validatePayload", "ArrayBuffer.isView");
        assertThat(queue).doesNotContain("record.password", "record.bankAccount", "record.receiptBlob");
        assertThat(queue).contains("/api/my/pwa/attendance/daily", "/api/my/pwa/timesheet/daily",
                "expenses\\/drafts", "/api/my/pwa/change-requests/drafts",
                "data-pwa-refresh", "data-pwa-reapply", "serverRefreshAt");
    }

    @Test
    void serviceWorker判定より前にlogout時の確認とscope削除を結び付ける() throws Exception {
        String common = read("js/common.js");
        String sessionApi = Files.readString(Path.of(
                "src/main/java/com/ses/controller/api/PwaSessionApiController.java"), StandardCharsets.UTF_8);

        // R1 P3-N4-1: serviceWorker非対応環境（非secure context・一部WebView）でreturnする前にlogoutを結び付ける。
        int pwaStart = common.indexOf("SES.pwa = {");
        int initStart = common.indexOf("init: function()", pwaStart);
        int bind = common.indexOf("this.bindLogout();", initStart);
        int swGuard = common.indexOf("if (!('serviceWorker' in navigator)) return;", initStart);
        int initEnd = common.indexOf("shellDisabled: function()", initStart);
        assertThat(pwaStart).isNotNegative();
        assertThat(bind).isGreaterThan(initStart).isLessThan(swGuard);
        assertThat(swGuard).isLessThan(initEnd);
        assertThat(common.substring(swGuard, initEnd)).doesNotContain("this.bindLogout();");
        assertThat(common).contains("'serviceWorker' in navigator && navigator.serviceWorker.controller");
        // logoutは未送信・ロック中の下書きがあるときだけ確認し、取消時は削除もlogoutもしない。
        int bindLogout = common.indexOf("bindLogout: function()");
        String logout = common.substring(bindLogout, common.indexOf("};", bindLogout));
        assertThat(logout).contains("self.confirmDraftLoss().then(function(proceed)", "if (!proceed) return;",
                "self.clearUserScope()");
        assertThat(logout.indexOf("confirmDraftLoss")).isLessThan(logout.indexOf("clearUserScope"));
        // 件数はIndexedDBから数え（他tab・隔離後の下書きを含む）、応答が無ければ画面の件数で判断する（W3-09 P3-4）。
        assertThat(common).contains("draftLossSummary", "draftLossCount", "pwa.logout.draftLossConfirm",
                "pwa.logout.draftLossConfirmUnknown");
        // SW更新の確認は「下書きは維持される」と約束しない（W3-09 P3-6）。
        int promptStart = common.indexOf("promptUpdate: function(worker)");
        String prompt = common.substring(promptStart, common.indexOf("clearUserScope: function()", promptStart));
        assertThat(prompt).contains("pwa.update.text", "pwa.update.confirmPlain")
                .doesNotContain("保存済みの下書きは維持されます");
        // 復元の入口の表示は、復元の API（PwaRestoreAuthorizationService#restoreAvailable）と同じく、prod の LOCAL の方式なら
        // 認証アプリで確かめた session だけを数える（ENT-AUTH-F1 裁定7）
        assertThat(sessionApi).contains("@RequestHeader(value = \"X-User-Scope\", required = false)",
                "resolve(presentedScope)", "preserveQueue", "\"restoreAvailable\"",
                "supportsPasswordReauthentication(", "authentication, request.getSession(false), requireTotp())",
                "policy != null && policy.localProduction()");
    }

    @Test
    void 復元できないsessionでは復元入口を隠し離脱前に確認する() throws Exception {
        String queue = read("js/pwa-queue.js");
        String offline = read("offline.html");

        assertThat(queue).contains("state.restoreAvailable = result.data.restoreAvailable === true",
                "restoreLink.hidden = state.lockedDraftCount === 0 || state.restoreAvailable !== true",
                "pwa.queue.lockedUnavailable", "pwa.queue.unsentLeaveWarning", "pwa.restore.unavailable",
                "PWA_RESTORE_REAUTH_UNSUPPORTED", "checkRestoreAvailability", "draftLossSummary");
        // beforeunloadは必要な間だけ登録し、復元可能なsession（true）では出さない。
        assertThat(queue).contains("state.restoreAvailable !== true && currentUnsentCount() > 0",
                "window.addEventListener('beforeunload', onBeforeUnload)",
                "window.removeEventListener('beforeunload', onBeforeUnload)",
                "'visibilitychange'", "'pagehide', flushBeforeLeaving");
        // 送信中（fetch未完了）の新規recordも、送信を始める前に未送信として数える（W3-09 P2-W309-1）。
        int requestStart = queue.indexOf("async function request(spec)");
        String request = queue.substring(requestStart, queue.indexOf("async function flush(countedIds = null)", requestStart));
        assertThat(request.indexOf("markSending(record)"))
                .isNotNegative()
                .isLessThan(request.indexOf("return await sendRecord(record, { immediate: true })"));
        assertThat(request).contains("unmarkSending(record)", "SENDING_NOTICE_DELAY_MS", "clearTimeout(sendingNotice)");
        // 応答が遅い送信は同期パネルに「送信中」と出し、flushは送信中のaggregateを待たない（R2-P2-1、R2-P3-5）。
        assertThat(queue).contains("const SENDING_NOTICE_DELAY_MS = 1000", "pwa.queue.sendingLeaveWarning", "pwa.queue.sending",
                "if (state.sendingResourceKeys.has(record.resourceKey)) {");
        // session有効時間を超えると復元できなくなることを画面で示す（W3-09 P1-W309-1 (a)）。
        assertThat(queue).contains("サーバーとの通信が無い状態がログインの有効時間（30分。端末のスリープ中を含む。画面での入力だけでは延長されません）");
        // パスワードを送る前に復元可否を確かめる。
        String prepare = queue.substring(queue.indexOf("prepareRestore: async password =>"),
                queue.indexOf("confirmRestore: async () =>"));
        assertThat(prepare.indexOf("checkRestoreAvailability()"))
                .isNotNegative()
                .isLessThan(prepare.indexOf("/api/my/pwa/restore/reauthenticate"));
        // 応答喪失・5xxのrecordより後の同aggregateは同じflushで送らない（PRD-NF04-002）。
        assertThat(queue).contains("if (result && (result.conflict || result.queued)) blocked.add(record.resourceKey);");
        // offline.htmlは復元可否を確認するまでパスワード欄を使わせず、不可ならパスワード欄を隠す。
        assertThat(offline).contains("id=\"offline-restore-auth\"", "id=\"offline-restore-unavailable\"",
                "この下書きは復元できません", "checkRestoreAvailability()", "restoreAvailability === true",
                "error.restoreUnavailable", "window.addEventListener('online', refreshAvailability)",
                "window.addEventListener('focus', refreshAvailability)", "availabilityRetries < 5");
    }

    @Test
    void 撤回epochのcookieは照合済みの同じ値だけで期限を延ばしhttpsではSecureを付ける() throws Exception {
        String queue = read("js/pwa-queue.js");

        int refresh = queue.indexOf("function refreshRevocationEpochCookie(epoch)");
        assertThat(refresh).isNotNegative();
        String refreshBody = queue.substring(refresh, queue.indexOf("function scopeTicket()", refresh));
        assertThat(refreshBody).contains("readRevocationEpoch() !== epoch", "writeRevocationCookie(epoch)")
                .doesNotContain("localStorage.setItem");
        assertThat(queue).contains("location.protocol === 'https:' ? '; Secure' : ''",
                "Max-Age=31536000; Path=/; SameSite=Strict${secure}");
        int bootstrapStart = queue.indexOf("async function bootstrapScope()");
        String bootstrap = queue.substring(bootstrapStart, queue.indexOf("async function cleanupExpired()", bootstrapStart));
        assertThat(bootstrap).contains("refreshRevocationEpochCookie(bootstrapEpoch)");
    }

    @Test
    void server側retentionと監視はpayloadやuser識別子をtagへ出さない() throws Exception {
        String scheduler = Files.readString(Path.of(
                "src/main/java/com/ses/service/pwa/PwaClientMutationCleanupScheduler.java"), StandardCharsets.UTF_8);
        String metrics = Files.readString(Path.of(
                "src/main/java/com/ses/service/pwa/PwaMutationMetrics.java"), StandardCharsets.UTF_8);

        assertThat(scheduler).contains("queue-retention-days", "deleteOlderThan", "PWA mutation ledger cleanup completed");
        assertThat(metrics).contains("ses.pwa.mutations", "outcome", "screen");
        assertThat(metrics).doesNotContain("userId", "payload", "userScope");
    }

    private String read(String name) throws Exception {
        return Files.readString(STATIC_ROOT.resolve(name), StandardCharsets.UTF_8);
    }
}
