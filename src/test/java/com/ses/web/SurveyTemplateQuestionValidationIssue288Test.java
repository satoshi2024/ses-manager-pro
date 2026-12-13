package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * サーベイテンプレート作成で、key と質問文の片方だけ入力された質問行が
 * 警告なく捨てられて作成される問題（#288）の実行級回帰テスト。
 * 部分入力行がある場合は API を呼ばずエラートーストを出し、
 * 完全な行だけの場合は従来どおり作成できることを Node.js 上で検証する。
 */
class SurveyTemplateQuestionValidationIssue288Test {

    @Test
    void 部分入力の質問行があると作成せずエラーになる() throws IOException, InterruptedException {
        boolean nodeAvail = false;
        try {
            Process checkP = new ProcessBuilder("node", "-v").start();
            nodeAvail = checkP.waitFor(5, TimeUnit.SECONDS) && checkP.exitValue() == 0;
        } catch (Exception ignored) {
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvail, "CI環境では Node.js が必須です");
        } else if (!nodeAvail) {
            assumeTrue(false, "Node.js が利用できないため skip します");
        }

        Path jsPath = Paths.get("src/main/resources/static/js/modules/survey-management.js");
        assertTrue(Files.exists(jsPath), "survey-management.js が存在しません: " + jsPath);
        String jsCode = Files.readString(jsPath);

        String script = """
            const posts = [];
            const errors = [];
            const successes = [];
            let rows = [];
            function makeRow(key, text) {
                const fields = {
                    '.q-key': { value: key, focus: () => {} },
                    '.q-text': { value: text, focus: () => {} },
                    '.q-type': { value: 'SCALE1_5' },
                    '.q-conf': { checked: false }
                };
                return { querySelector: (sel) => fields[sel] };
            }
            global.document = {
                addEventListener: () => {},
                getElementById: (id) => ({ value: id === 'template-key' ? 'k1' : 'タイトル' }),
                querySelectorAll: (sel) => sel === '#question-rows .question-row' ? rows : []
            };
            global.SES = {
                i18n: { t: (key, fallback) => fallback || key },
                escapeHtml: (s) => String(s == null ? '' : s),
                toast: { error: (m) => errors.push(m), success: (m) => successes.push(m) },
                api: {
                    get: () => Promise.resolve({ records: [] }),
                    post: (url, body) => { posts.push({ url, body }); return Promise.resolve({}); }
                }
            };
            global.bootstrap = { Modal: { getInstance: () => ({ hide: () => {} }) } };
            """ + jsCode + """
            (async () => {
                // 1行目は完全、2行目は key のみ（質問文が空）→ 作成せずエラー
                rows = [makeRow('q1', '質問1'), makeRow('q2', '')];
                await createTemplate();
                if (posts.length !== 0) throw new Error('部分入力行があるのに作成APIが呼ばれた: ' + JSON.stringify(posts));
                if (errors.length !== 1) throw new Error('エラートーストが1件出ていない: ' + JSON.stringify(errors));

                // 質問文のみ（key が空）でも同様
                rows = [makeRow('', '質問だけ')];
                await createTemplate();
                if (posts.length !== 0) throw new Error('key空の行で作成APIが呼ばれた');
                if (errors.length !== 2) throw new Error('エラートーストが追加されていない: ' + JSON.stringify(errors));

                // 完全な行＋両方空の行 → 空行は無視して作成でき、成功トーストが出る
                rows = [makeRow('q1', '質問1'), makeRow('', '')];
                await createTemplate();
                if (posts.length !== 1) throw new Error('完全な行で作成APIが呼ばれていない');
                if (posts[0].body.questions.length !== 1 || posts[0].body.questions[0].key !== 'q1') {
                    throw new Error('送信された質問が不正: ' + JSON.stringify(posts[0].body));
                }
                if (successes.length !== 1) throw new Error('成功トーストが出ていない: ' + JSON.stringify(successes));
                console.log('OK');
            })().catch(e => { console.error(e.message); process.exit(1); });
            """;

        Path tmp = Files.createTempFile("survey-issue288-", ".js");
        try {
            Files.writeString(tmp, script);
            Process p = new ProcessBuilder("node", tmp.toString()).redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes());
            assertTrue(p.waitFor(30, TimeUnit.SECONDS), "node 実行がタイムアウトしました");
            assertEquals(0, p.exitValue(), "node 実行が失敗しました: " + output);
            assertTrue(output.contains("OK"), output);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
