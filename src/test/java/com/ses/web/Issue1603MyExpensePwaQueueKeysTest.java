package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1603: マイ経費の保存がオンライン時も「expenseの項目がoffline許可外です」で
 * 弾かれた問題の守衛。my-expenses.js（saveExpense）が送る項目へ
 * counterpartyName・hasInvoiceReg・invoiceRegNo が追加されたのに、
 * pwa-queue.js（validatePayload）の expense 許可リストが追随しておらず、
 * オンライン即時送信でも同じ検証を通るため下書きを作成・編集できなかった。
 *
 * <p>送信側・許可リスト・サーバー側（PwaMutationApiController.expenseCommand）の
 * 項目集合を実ファイルから読み取って突き合わせる。どれか一方だけを変えると
 * （送信項目の追加・許可項目の削除・サーバー受付項目の削除）このテストが落ちる。</p>
 *
 * <p>許可リストには、画面が送らないがサーバーが受ける任意項目
 * customerId・projectId が含まれる（既存の任意項目。差分はこの2件だけに固定し、
 * 許可リストへ項目を足したらここも更新を迫る）。PUT は POST の項目に
 * id が加わる形でなければならない。</p>
 */
class Issue1603MyExpensePwaQueueKeysTest {

    private static final Path STATIC = Path.of("src/main/resources/static");

    private static String readStatic(String relative) throws IOException {
        return Files.readString(STATIC.resolve(relative), StandardCharsets.UTF_8);
    }

    /** my-expenses.js の saveExpense が組み立てる body のキー（PUT時は id が加わる）。 */
    private static Set<String> sentKeys(String js) {
        int save = js.indexOf("function saveExpense()");
        assertThat(save).as("saveExpense が存在すること").isGreaterThanOrEqualTo(0);
        int bodyStart = js.indexOf("const body = {", save);
        assertThat(bodyStart).as("saveExpense の body 組み立てが存在すること").isGreaterThan(save);
        int bodyEnd = js.indexOf("\n    };", bodyStart);
        assertThat(bodyEnd).isGreaterThan(bodyStart);
        Set<String> keys = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("(?m)^ {8}([A-Za-z][A-Za-z0-9]*):")
                .matcher(js.substring(bodyStart, bodyEnd));
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        assertThat(keys).as("body のキーを読み取れること").isNotEmpty();
        // PUT時は Object.assign で id が加わる。その形が変わったら読み取り方法も見直す。
        assertThat(js.substring(bodyEnd, js.indexOf("SES.pwaQueue.request", bodyEnd)))
                .contains("id ? { id: Number(id) } : {}");
        return keys;
    }

    /** pwa-queue.js の expense 許可リスト（POST / PUT の順）。 */
    private static Set<String> allowedKeys(String queue, boolean put) {
        int branch = queue.indexOf("spec.screen === 'expense'");
        assertThat(branch).as("expense の validatePayload 分岐が存在すること").isGreaterThanOrEqualTo(0);
        Matcher arrays = Pattern.compile("\\[((?:'[^']+',?\\s*)+)]")
                .matcher(queue.substring(branch, queue.indexOf("'expense')", branch)));
        Set<String> post = null;
        Set<String> putKeys = null;
        while (arrays.find()) {
            Set<String> keys = new LinkedHashSet<>();
            Matcher quoted = Pattern.compile("'([^']+)'").matcher(arrays.group(1));
            while (quoted.find()) {
                keys.add(quoted.group(1));
            }
            if (post == null) {
                post = keys;
            } else {
                putKeys = keys;
            }
        }
        assertThat(post).as("POST の許可リストを読み取れること").isNotNull();
        assertThat(putKeys).as("PUT の許可リストを読み取れること").isNotNull();
        return put ? putKeys : post;
    }

    /** サーバー側 expenseCommand が payload から読むキー。 */
    private static Set<String> serverKeys() throws IOException {
        String controller = Files.readString(Path.of(
                "src/main/java/com/ses/controller/api/PwaMutationApiController.java"),
                StandardCharsets.UTF_8);
        int start = controller.indexOf("private ExpenseRequestService.ExpenseDraftCommand expenseCommand");
        assertThat(start).as("expenseCommand が存在すること").isGreaterThanOrEqualTo(0);
        String body = controller.substring(start, controller.indexOf("\n    }", start));
        Set<String> keys = new LinkedHashSet<>();
        // text(payload, "x", ...) / requiredText(payload, "x") / nullableLong(payload, "x") と
        // read(payload.path("amount"), ...) の両形式を読む。
        Matcher matcher = Pattern.compile(
                "(?:\\(payload, |payload\\.path\\()\"([A-Za-z][A-Za-z0-9]*)\"").matcher(body);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        assertThat(keys).as("expenseCommand の読み取りキーを読み取れること").isNotEmpty();
        return keys;
    }

    @Test
    void マイ経費の送信項目とoffline許可リストとサーバー受付項目が一致する_1603() throws IOException {
        Set<String> sent = sentKeys(readStatic("js/modules/my-expenses.js"));
        String queue = readStatic("js/pwa-queue.js");
        Set<String> allowedPost = allowedKeys(queue, false);
        Set<String> allowedPut = allowedKeys(queue, true);

        // 画面が送る項目はすべて許可リストに入っていること（#1603の再発防止）。
        assertThat(allowedPost)
                .as("POST: my-expenses.jsが送る項目はすべてpwa-queue.jsの許可リストにあること")
                .containsAll(sent);
        // PUTはPOSTの項目+idちょうどであること。
        Set<String> expectedPut = new LinkedHashSet<>(allowedPost);
        expectedPut.add("id");
        assertThat(allowedPut)
                .as("PUT: 許可リストはPOSTの項目にidを加えたものと一致すること")
                .isEqualTo(expectedPut);
        // 許可リストのうち画面が送らないのは、サーバーが受ける任意項目の2件だけ。
        // 許可リストへ項目を足す・任意項目を消す変更はここで気付く。
        Set<String> allowedOnly = new LinkedHashSet<>(allowedPost);
        allowedOnly.removeAll(sent);
        assertThat(allowedOnly)
                .as("許可リストだけにある項目は任意項目customerId・projectIdだけであること")
                .containsExactlyInAnyOrder("customerId", "projectId");
        // 許可した項目はすべてサーバーが受け付けること（idはURLとpayloadの照合用）。
        Set<String> server = serverKeys();
        Set<String> notAccepted = new LinkedHashSet<>(allowedPost);
        notAccepted.removeAll(server);
        assertThat(notAccepted)
                .as("許可リストの項目はすべてPwaMutationApiController.expenseCommandが読むこと")
                .isEmpty();
    }
}
