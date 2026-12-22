package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #504/#505: 貸与資産画面の状態・権限ラベルが i18n キー経由で描画され、
 * 英語ロケールでは内部コード（ACTIVE / MEMBER）や内部ID表示が残らないことを
 * 実物の my-assets.js で確かめる。
 */
class MyAssetsI18nIssue504JsTest {

    @Test
    void 英語ロケールでは状態と権限が英語ラベルで描画される() throws IOException, InterruptedException {
        boolean nodeAvailable = false;
        try {
            Process check = new ProcessBuilder("node", "-v").start();
            nodeAvailable = check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0;
        } catch (Exception ignored) {
            // Node.js が無い環境
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvailable, "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable, "Node.js が利用できないため skip します");
        }

        String script = """
                const assert = require('assert');
                const EN = {
                    'my.assets.accountStatus.ACTIVE': 'Active',
                    'my.assets.licenseStatus.ACTIVE': 'Active',
                    'my.assets.permission.MEMBER': 'Member',
                    'my.assets.assetStatus.ASSIGNED': 'Assigned',
                    'my.assets.category.PC': 'PC',
                    'common.label.other': 'Other'
                };
                const elements = {};
                function el(selector) {
                    if (!elements[selector]) {
                        elements[selector] = {
                            appended: [], htmlContent: '',
                            on: () => {}, empty: function () { this.appended = []; },
                            append: function (x) { this.appended.push(typeof x === 'string' ? x : x.html); },
                            html: function (x) { if (x !== undefined) this.htmlContent = x; return this.htmlContent; },
                            val: () => '', 0: { reset: () => {} }
                        };
                    }
                    return elements[selector];
                }
                let ready = null;
                global.$ = function (arg) {
                    if (typeof arg === 'function') { ready = arg; return; }
                    if (typeof arg === 'string' && arg.trim().startsWith('<')) return { html: arg };
                    return el(arg);
                };
                global.$.ajax = function (opts) {
                    opts.success({ code: 200, data: {
                        assets: [{ assetId: 1, assetTag: 'AST-1', assetName: 'Laptop', category: 'PC',
                            serialNo: 'SN1', startDate: '2026-12-01', expectedReturnDate: null, status: 'ASSIGNED' }],
                        accounts: [{ systemName: 'Example SaaS', accountIdentifier: 'user@example.com',
                            permissionLevel: 'MEMBER', status: 'ACTIVE' }],
                        licenses: [{ planName: 'Example Plan', assignedDate: '2026-12-01', status: 'ACTIVE' }]
                    }});
                };
                global.window = { location: { search: '' } };
                global.document = { getElementById: () => ({}) };
                global.bootstrap = { Modal: function () { return { show: () => {}, hide: () => {} }; } };
                global.SES = {
                    i18n: { t: (key, fallback) => EN[key] || (typeof fallback === 'string' ? fallback : key) },
                    toast: { success: () => {}, error: () => {}, warning: () => {} },
                    csrf: { header: () => ({}) }
                };
                global.Swal = { fire: () => Promise.resolve({ isConfirmed: false }) };
                eval(require('fs').readFileSync(process.argv[2], 'utf8'));
                ready();

                const accounts = el('#myAccountTableBody').appended.join('');
                assert.ok(accounts.includes('Example SaaS'), accounts);
                assert.ok(accounts.includes('Member'), accounts);
                assert.ok(accounts.includes('Active'), accounts);
                assert.ok(!accounts.includes('MEMBER'), accounts);
                assert.ok(!accounts.includes('System #'), accounts);
                const licenses = el('#myLicenseTableBody').appended.join('');
                assert.ok(licenses.includes('Example Plan'), licenses);
                assert.ok(!licenses.includes('Plan #'), licenses);
                const assets = el('#myAssetTableBody').appended.join('');
                assert.ok(assets.includes('Assigned'), assets);
                console.log('OK');
                """;
        Path scriptFile = Files.createTempFile("my-assets-504-", ".js");
        try {
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", scriptFile.toString(),
                    "src/main/resources/static/js/modules/my-assets.js")
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "node timeout: " + output);
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.contains("OK"), output);
        } finally {
            Files.deleteIfExists(scriptFile);
        }
    }
}
