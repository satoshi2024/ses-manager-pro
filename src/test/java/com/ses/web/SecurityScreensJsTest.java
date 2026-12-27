package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ENT-AUTH-D C・D: 認証アプリの画面の JS を、実物を Node.js で読み込んで確かめる（DOM・fetch は最小の替身）。
 * <ul>
 *   <li>403 の STEP_UP_REQUIRED では共通の dialog で確かめてから同じ操作をやり直し、誤った code では閉じず、取り消したら何も送らない。</li>
 *   <li>回復コードは、保管の確認（checkbox）が付くまで完了できず、完了すると画面から消える。</li>
 *   <li>手入力の key は4文字ずつ区切る。secret・回復コードを URL・title・storage に書かない。</li>
 *   <li>設定コードは URL の fragment から読んだらすぐに履歴から消し、要求の body だけで送り、終わったら画面から消す（ENT-AUTH-E A3）。</li>
 * </ul>
 */
class SecurityScreensJsTest {

    private static final Path MODULES = Path.of("src/main/resources/static/js/modules");
    private static final Path TEMPLATES = Path.of("src/main/resources/templates");

    @Test
    void stepUpは確かめてから同じ操作をやり直し回復コードは保管の確認まで完了できない() throws IOException, InterruptedException {
        requireNode();
        String common = Files.readString(MODULES.resolve("security-common.js"), StandardCharsets.UTF_8);
        String script = """
                const elements = {};
                function el(id) {
                    if (!elements[id]) {
                        const listeners = {};
                        elements[id] = { id: id, value: '', textContent: '', disabled: false, checked: false, children: [],
                            dataset: { msgNetwork: 'NETWORK', msgSignOutAll: 'SIGN OUT ALL?', done: 'COPIED' }, open: false,
                            classes: new Set(['d-none']),
                            addEventListener: (type, fn) => { listeners[type] = fn; },
                            removeEventListener: (type) => { delete listeners[type]; },
                            emit: (type) => listeners[type] && listeners[type]({ preventDefault: () => {} }),
                            appendChild(child) { this.children.push(child); },
                            showModal() { this.open = true; }, close() { this.open = false; },
                            focus: () => {}, select: () => {}, scrollIntoView: () => {} };
                        const classes = elements[id].classes;
                        elements[id].classList = { add: (c) => classes.add(c), remove: (c) => classes.delete(c) };
                        let text = '';
                        Object.defineProperty(elements[id], 'textContent', { get: () => text,
                            set: function (value) { text = value; if (value === '') { this.children.length = 0; } } });
                    }
                    return elements[id];
                }
                global.window = { print: () => {}, confirm: () => true, location: { href: '' } };
                global.document = { cookie: 'a=b; XSRF-TOKEN=token%2B1', getElementById: el,
                    createElement: (tag) => ({ tagName: tag, textContent: '' }) };
                const calls = [];
                let responses = [];
                global.fetch = (url, init) => {
                    calls.push({ url: url, init: init });
                    const next = responses.shift();
                    return next === 'DOWN' ? Promise.reject(new Error('down'))
                        : Promise.resolve({ status: next.code, headers: { get: (name) => (next.headers || {})[name] || null },
                            json: () => Promise.resolve(next) });
                };
                function fail(message) { console.error(message); process.exit(1); }
                function same(actual, expected, label) {
                    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
                        fail(label + ': ' + JSON.stringify(actual) + ' != ' + JSON.stringify(expected));
                    }
                }
                const tick = () => new Promise((resolve) => setImmediate(resolve));

                """ + common + """

                (async () => {
                    const api = window.SesSecurity;
                    const required = { code: 403, message: 'm', data: 'STEP_UP_REQUIRED' };
                    same(api.groupByFour('JBSWY3DPEHPK3PXP'), 'JBSW Y3DP EHPK 3PXP', 'groupByFour');
                    same(api.groupByFour('ABCDE'), 'ABCD E', 'groupByFour short');

                    // 1. 確かめてからやり直す（誤った code では閉じない）
                    const byCode = { code: 200, data: { method: 'TOTP' } };
                    responses = [required, byCode, { code: 401, message: 'wrong' }, { code: 200, data: true }, { code: 200, data: 'DONE' }];
                    const retried = api.callWithStepUp('POST', '/api/security/mfa/setup', { a: 1 });
                    await tick(); await tick();
                    const dialog = el('step-up-dialog');
                    same(dialog.open, true, 'dialog open');
                    same(el('step-up-no-authenticator').classes.has('d-none'), true, 'no way out for a code sign-in');
                    el('step-up-code').value = '000000';
                    el('step-up-form').emit('submit');
                    await tick(); await tick();
                    same(dialog.open, true, 'dialog stays open on wrong code');
                    same(el('step-up-message').textContent, 'wrong', 'message');
                    el('step-up-code').value = '123456';
                    el('step-up-form').emit('submit');
                    const result = await retried;
                    same(dialog.open, false, 'dialog closed');
                    same(result.data, 'DONE', 'retried result');
                    same(el('step-up-code').value, '', 'code cleared');
                    same(calls.map((c) => c.init.method + ' ' + c.url), ['POST /api/security/mfa/setup',
                        'GET /api/security/mfa/status', 'POST /api/security/step-up', 'POST /api/security/step-up', 'POST /api/security/mfa/setup'], 'calls');
                    same(JSON.parse(calls[3].init.body), { code: '123456' }, 'step-up body');
                    same(calls[0].init.headers['X-XSRF-TOKEN'], 'token+1', 'csrf header');
                    same(calls[0].init.cache, 'no-store', 'no-store');

                    // 2. 取り消したら送らない
                    calls.length = 0;
                    responses = [required, 'DOWN'];
                    const cancelled = api.callWithStepUp('POST', '/api/security/mfa/recovery-codes', {});
                    await tick(); await tick();
                    el('step-up-cancel').emit('click');
                    same(await cancelled, null, 'cancelled');
                    same(calls.map((c) => c.init.method), ['POST', 'GET'], 'no retry after cancel');
                    same(el('step-up-no-authenticator').classes.has('d-none'), true, 'no way out when unknown');

                    // 2b. 覚えた端末で入った session（#1527）は、全ての端末の省略を終えて login へ戻り、回復コードを使える
                    calls.length = 0;
                    const remembered = { code: 200, data: { method: 'REMEMBERED_DEVICE' } };
                    responses = [required, remembered];
                    api.callWithStepUp('POST', '/api/security/mfa/setup', {});
                    await tick(); await tick(); await tick();
                    same(el('step-up-no-authenticator').classes.has('d-none'), false, 'way out for a remembered device');
                    const asked = [];
                    window.confirm = (text) => { asked.push(text); return false; };
                    el('step-up-sign-out-all').emit('click');
                    await tick();
                    same([asked, calls.length], [['SIGN OUT ALL?'], 2], 'nothing is sent without the confirmation');
                    window.confirm = () => true;
                    responses = [{ code: 500, message: 'failed' }, { code: 200, data: true }];
                    el('step-up-sign-out-all').emit('click');
                    await tick(); await tick(); await tick();
                    same([el('step-up-message').textContent, window.location.href, el('step-up-sign-out-all').disabled],
                        ['failed', '', false], 'a failure stays on the screen');
                    el('step-up-sign-out-all').emit('click');
                    await tick(); await tick(); await tick();
                    same(window.location.href, '/login', 'back to the sign-in screen');
                    same(calls[3].init.method + ' ' + calls[3].url, 'POST /api/security/sessions/revoke-all', 'signs out everywhere');
                    window.location.href = '';
                    el('step-up-cancel').emit('click');

                    // 3. 対照: 直前の確認が要らない応答はそのまま返し、通信できない時は code 0
                    responses = [{ code: 403, message: 'denied', data: null }, 'DOWN'];
                    same((await api.callWithStepUp('POST', '/x', {})).message, 'denied', 'plain 403');
                    same((await api.call('GET', '/x')).code, 0, 'network');

                    // session が切れた 401 は login の画面へ戻し、確認コードの誤りの 401（上の 1）では戻さない
                    same(window.location.href, '', 'no redirect on wrong code');
                    responses = [{ code: 401, message: 'expired', headers: { 'X-SES-Error-Code': 'SESSION_EXPIRED' } }];
                    let settled = false;
                    api.call('POST', '/api/security/mfa/verify', { code: '123456' }).then(() => { settled = true; });
                    await tick(); await tick(); await tick();
                    same(window.location.href, '/login?sessionExpired', 'redirect to login');
                    same(settled, false, 'nothing is shown while leaving');

                    // 4. 回復コードは保管の確認まで完了できず、完了すると消える
                    let done = 0;
                    api.showRecoveryCodes(['AAAA-BBBB-CCCC-DDDD', 'EEEE-FFFF-GGGG-HHHH'], () => { done++; });
                    same(el('recovery-codes-list').children.map((c) => c.textContent),
                        ['AAAA-BBBB-CCCC-DDDD', 'EEEE-FFFF-GGGG-HHHH'], 'codes');
                    same(el('recovery-codes-done').disabled, true, 'done disabled first');
                    el('recovery-codes-saved').checked = true;
                    el('recovery-codes-saved').onchange();
                    same(el('recovery-codes-done').disabled, false, 'done enabled after confirm');
                    el('recovery-codes-saved').checked = false;
                    el('recovery-codes-saved').onchange();
                    same(el('recovery-codes-done').disabled, true, 'done disabled again');
                    el('recovery-codes-saved').checked = true;
                    el('recovery-codes-saved').onchange();
                    el('recovery-codes-done').onclick();
                    same(el('recovery-codes-list').children.length, 0, 'codes removed');
                    same(done, 1, 'callback');
                    console.log('OK');
                })().catch((error) => fail(String(error && error.stack || error)));
                """;
        runNode(script);
    }

    /** ENT-AUTH-E A3: 設定の画面。 */
    @Test
    void 設定コードはfragmentから読んだらすぐに消しbodyだけで送り終わったら画面から消す() throws IOException, InterruptedException {
        requireNode();
        String common = Files.readString(MODULES.resolve("security-common.js"), StandardCharsets.UTF_8);
        String activation = Files.readString(MODULES.resolve("activation.js"), StandardCharsets.UTF_8);
        String script = """
                const elements = {};
                function el(id) {
                    if (!elements[id]) {
                        const listeners = {};
                        const classes = new Set(['d-none']);
                        elements[id] = { id: id, value: '', textContent: '', disabled: false, checked: false, children: [],
                            dataset: { msgNetwork: 'NETWORK', msgMismatch: 'MISMATCH', titleInitial: 'INITIAL' }, classes: classes,
                            addEventListener: (type, fn) => { listeners[type] = fn; },
                            emit: (type) => listeners[type] && listeners[type]({ preventDefault: () => {} }),
                            appendChild(child) { this.children.push(child); },
                            focus: () => {}, select: () => {}, scrollIntoView: () => {},
                            classList: { add: (c) => classes.add(c), remove: (c) => classes.delete(c),
                                toggle: (c, on) => { if (on) { classes.add(c); } else { classes.delete(c); } } } };
                    }
                    return elements[id];
                }
                const CODE = 'ABCD-EFGH-2345-6777-ABCD-EFGH-2345-6777';
                const replaced = [];
                global.window = { print: () => {}, location: { hash: '#' + CODE, pathname: '/activate', search: '?lang=ja' },
                    history: { replaceState: (a, b, url) => { replaced.push(url); window.location.hash = ''; } } };
                global.document = { cookie: 'XSRF-TOKEN=t', getElementById: el, importNode: (node) => node,
                    createElement: (tag) => ({ tagName: tag, textContent: '' }),
                    addEventListener: (type, fn) => { if (type === 'DOMContentLoaded') { setImmediate(fn); } } };
                global.DOMParser = function () { this.parseFromString = () => ({ documentElement: { nodeName: 'svg' } }); };
                const calls = [];
                let responses = [{ code: 200, data: { purpose: 'INITIAL', username: 'sales-01', needsCurrentPassword: false,
                        needsNewPassword: true, needsEnrollment: true, needsConfirmationCode: false } },
                    { code: 200, data: { secret: 'JBSWY3DPEHPK3PXP', qrSvg: '<svg/>' } }];
                global.fetch = (url, init) => {
                    calls.push({ url: url, init: init });
                    const next = responses.shift();
                    return Promise.resolve({ status: next.code, headers: { get: () => null }, json: () => Promise.resolve(next) });
                };
                function fail(message) { console.error(message); process.exit(1); }
                function same(actual, expected, label) {
                    if (JSON.stringify(actual) !== JSON.stringify(expected)) {
                        fail(label + ': ' + JSON.stringify(actual) + ' != ' + JSON.stringify(expected));
                    }
                }
                const tick = () => new Promise((resolve) => setTimeout(resolve, 5));

                """ + common + "\n" + activation + """

                (async () => {
                    await tick(); await tick();
                    same(replaced, ['/activate?lang=ja'], 'fragment is removed from the history at once');
                    same(calls.map((c) => c.init.method + ' ' + c.url),
                        ['POST /api/auth/activation/inspect', 'POST /api/auth/activation/authenticator'], 'calls');
                    calls.forEach((c) => same(JSON.parse(c.init.body), { code: CODE }, 'code only in the body'));
                    same(el('activation-code').value, '', 'code is not shown');
                    same(el('activation-account').textContent, 'sales-01', 'whose account it is');
                    same(el('activation-secret').textContent, 'JBSW Y3DP EHPK 3PXP', 'secret');
                    same(el('activation-form').classes.has('d-none'), false, 'form shown');
                    same(el('activation-current').classes.has('d-none'), true, 'current password hidden');
                    // 2回の入力が違えば送らない
                    el('activation-new-password').value = 'Correct-Horse-2026';
                    el('activation-new-password2').value = 'Correct-Horse-2027';
                    el('activation-form').emit('submit');
                    await tick();
                    same(calls.length, 2, 'not sent');
                    same(el('activation-message').textContent, 'MISMATCH', 'mismatch');
                    // server の断りでは入力を残す
                    el('activation-new-password2').value = 'Correct-Horse-2026';
                    el('activation-confirmation-code').value = '123456';
                    responses = [{ code: 400, message: 'wrong' }, { code: 200, data: { recoveryCodes: ['AAAA-BBBB'] } }];
                    el('activation-form').emit('submit');
                    await tick();
                    same(el('activation-message').textContent, 'wrong', 'refused');
                    same(el('activation-form').classes.has('d-none'), false, 'still shown');
                    el('activation-form').emit('submit');
                    await tick();
                    same(JSON.parse(calls[3].init.body), { code: CODE, currentPassword: null, newPassword: 'Correct-Horse-2026',
                        confirmationCode: '123456' }, 'complete body');
                    ['activation-code', 'activation-new-password', 'activation-new-password2', 'activation-confirmation-code']
                        .forEach((id) => same(el(id).value, '', id + ' cleared'));
                    same(el('activation-secret').textContent, '', 'secret cleared');
                    same(el('activation-form').classes.has('d-none'), true, 'form hidden');
                    same(el('recovery-codes-list').children.map((c) => c.textContent), ['AAAA-BBBB'], 'recovery codes');
                    same(calls.every((c) => c.url.indexOf(CODE) < 0), true, 'code never in a URL');
                    el('recovery-codes-saved').checked = true;
                    el('recovery-codes-saved').onchange();
                    el('recovery-codes-done').onclick();
                    same(el('activation-done').classes.has('d-none'), false, 'done');
                    console.log('OK');
                })().catch((error) => fail(String(error && error.stack || error)));
                """;
        runNode(script);
    }

    /**
     * ENT-AUTH-E2 P2-1・P3-8: 理由の入力は、開いている modal の中に出す（Bootstrap の focus の枠が、modal の外の入力欄から focus を奪う）。
     * 発行を待つ間に別の利用者へ切り替えたら、コードを出さない。
     */
    @Test
    void 理由の入力は開いているmodalの中に出し別の利用者へ切り替えたらコードを出さない() throws IOException, InterruptedException {
        requireNode();
        String source = Files.readString(MODULES.resolve("user-security.js"), StandardCharsets.UTF_8);
        String script = """
                const state = {};
                function $(selector) {
                    if (typeof selector === 'function') { setImmediate(selector); return; }
                    const key = selector;
                    const node = state[key] = state[key] || { text: '', value: '', handlers: {} };
                    const api = {
                        text(value) { if (value === undefined) { return node.text; } node.text = value; return api; },
                        val(value) { if (value === undefined) { return node.value; } node.value = value; return api; },
                        addClass() { return api; }, removeClass() { return api; }, empty() { return api; }, append() { return api; },
                        appendTo() { return api; }, prop() { return api; },
                        on(type, fn) { node.handlers[type] = fn; return api; } };
                    return api;
                }
                $.trim = (value) => String(value || '').trim();
                global.$ = $;
                const modal = { id: 'userModal' };
                let openModal = modal;
                global.document = { getElementById: () => ({}), body: { id: 'body' },
                    querySelector: (selector) => selector === '.modal.show' ? openModal : null };
                global.bootstrap = { Modal: { getOrCreateInstance: () => ({ show: () => {} }) } };
                global.SES = { i18n: { t: (key) => key } };
                global.Toast = { success: () => {} };
                const fired = [];
                global.Swal = { fire: (options) => { fired.push(options); return Promise.resolve({ isConfirmed: true, value: ' because ' }); } };
                global.window = global;
                window.location = { origin: 'https://ses.example' };
                let pending = [];
                window.SesSecurity = { call: () => Promise.resolve({ ok: true, data: { managed: true, enrolled: false, activations: [] } }),
                    callWithStepUp: () => new Promise((resolve) => { pending.push(resolve); }), copy: () => {}, stepUp: () => Promise.resolve(true) };
                function fail(message) { console.error(message); process.exit(1); }
                function same(actual, expected, label) {
                    if (JSON.stringify(actual) !== JSON.stringify(expected)) { fail(label + ': ' + JSON.stringify(actual) + ' != ' + JSON.stringify(expected)); }
                }
                const tick = () => new Promise((resolve) => setTimeout(resolve, 5));

                """ + source + """

                (async () => {
                    const sent = [];
                    await tick();
                    await window.adminOperation((reason) => { sent.push(reason);
                        return reason ? Promise.resolve({ code: 200 }) : Promise.reject({ responseJSON: { data: 'OPERATION_REASON_REQUIRED' } }); });
                    same(sent, [null, 'because'], 'retried with the reason');
                    same(fired.length, 1, 'asked once');
                    if (fired[0].target !== modal) { fail('the prompt must be inside the open modal'); }
                    openModal = null;
                    await window.adminOperation((reason) => reason ? Promise.resolve({ code: 200 })
                        : Promise.reject({ responseJSON: { data: 'OPERATION_REASON_REQUIRED' } }));
                    if (fired[1].target !== global.document.body) { fail('without a modal the prompt belongs to the body'); }

                    // 発行を待つ間に別の利用者を開いたら、前の利用者のコードを出さない
                    window.openAccountSecurity(1, 'first');
                    await tick();
                    state['#account-security-issue-INITIAL'].handlers.click();
                    await tick();
                    window.openAccountSecurity(2, 'second');
                    pending.shift()({ ok: true, data: { code: 'CODE-OF-FIRST', path: '/activate#CODE-OF-FIRST' } });
                    await tick();
                    same(state['#account-security-code'] ? state['#account-security-code'].text : '', '', 'no code under another name');
                    state['#account-security-issue-INITIAL'].handlers.click();
                    await tick();
                    pending.shift()({ ok: true, data: { code: 'CODE-OF-SECOND', path: '/activate#CODE-OF-SECOND' } });
                    await tick();
                    same(state['#account-security-code'].text, 'CODE-OF-SECOND', 'own code is shown');
                    console.log('OK');
                })().catch((error) => fail(String(error && error.stack || error)));
                """;
        runNode(script);
    }

    /**
     * ENT-AUTH-F2 review P3-3: 外部 ID の登録の modal は、管理者を選んだ時だけ理由の欄を出して求める。管理者以外を選んだ時は欄を隠し、
     * 前に入れた理由が残っていても送らない（server は管理者の登録の理由だけを口座の記録に残すため、入れた理由が黙って捨てられない）。
     */
    @Test
    void 外部IDの登録は管理者を選んだ時だけ理由の欄を出して求め管理者以外では理由を送らない() throws IOException, InterruptedException {
        requireNode();
        String source = Files.readString(MODULES.resolve("user-sso.js"), StandardCharsets.UTF_8);
        String script = """
                const state = {};
                const created = [];
                function node(key) {
                    const data = { key: key, text: '', value: '', hidden: false, handlers: {} };
                    const methods = {
                        text(value) { if (value === undefined) { return data.text; } data.text = String(value); return proxy; },
                        val(value) { if (value === undefined) { return data.value; } data.value = value; return proxy; },
                        on(type, fn) { data.handlers[type] = fn; return proxy; },
                        toggleClass(name, on) { if (String(name).split(' ').includes('d-none')) { data.hidden = !!on; } return proxy; },
                        addClass(name) { if (String(name || '').split(' ').includes('d-none')) { data.hidden = true; } return proxy; },
                        removeClass(name) { if (String(name || '').split(' ').includes('d-none')) { data.hidden = false; } return proxy; }
                    };
                    const proxy = new Proxy({}, { get(target, name) {
                        if (name === 'data') { return data; }
                        if (name === 'then') { return undefined; }
                        return methods[name] || (() => proxy);
                    } });
                    return proxy;
                }
                function $(selector) {
                    if (typeof selector === 'function') { setImmediate(selector); return; }
                    if (typeof selector === 'string' && selector.startsWith('<')) { const made = node(selector); created.push(made); return made; }
                    const key = String(selector);
                    return state[key] = state[key] || node(key);
                }
                $.trim = (value) => String(value || '').trim();
                global.$ = $;
                global.jQuery = $;
                global.window = global;
                global.document = { getElementById: () => ({}) };
                global.bootstrap = { Modal: { getOrCreateInstance: () => ({ show: () => {}, hide: () => {} }) } };
                global.SES = { i18n: { t: (key) => key, e: (type, value) => value }, pagination: { render: () => {} } };
                global.Toast = { success: () => {}, error: () => {} };
                const posted = [];
                window.SesSecurity = {
                    call: (method, url) => {
                        if (url === '/api/identity-providers') {
                            return Promise.resolve({ ok: true, data: [{ id: 10, providerType: 'OIDC', issuerUri: 'https://idp.example.test',
                                clientId: 'client', enabled: 1 }] });
                        }
                        if (url.includes('/candidates')) {
                            return Promise.resolve({ ok: true, data: [{ id: 20, username: 'sales', realName: 'Sales', role: '営業' },
                                { id: 21, username: 'boss', realName: 'Boss', role: '管理者' }] });
                        }
                        return Promise.resolve({ ok: true, data: { records: [], total: 0, current: 1 } });
                    },
                    callWithStepUp: (method, url, body) => { posted.push(body); return Promise.resolve({ ok: true }); }
                };
                function fail(message) { console.error(message); process.exit(1); }
                function same(actual, expected, label) {
                    if (JSON.stringify(actual) !== JSON.stringify(expected)) { fail(label + ': ' + JSON.stringify(actual) + ' != ' + JSON.stringify(expected)); }
                }
                const tick = () => new Promise((resolve) => setTimeout(resolve, 5));
                function candidate(prefix) {
                    const found = created.filter((item) => item.data.text.startsWith(prefix) && item.data.handlers.click);
                    if (!found.length) { fail('no candidate ' + prefix); }
                    return found[found.length - 1];
                }
                const group = () => state['#sso-link-reason-group'].data;

                """ + source + """

                (async () => {
                    await tick();
                    state['#sso-tab'].data.handlers['shown.bs.tab']();
                    await tick();
                    state['#sso-links-add'].data.handlers.click();
                    await tick();
                    same(group().hidden, true, 'hidden before a user is chosen');

                    // 管理者以外: 欄を隠し、残っている理由も送らない
                    candidate('Sales (sales)').data.handlers.click();
                    same(group().hidden, true, 'hidden for a user who is not an administrator');
                    $('#sso-link-subject').val('subject-1');
                    $('#sso-link-reason').val('stale reason');
                    await state['#sso-link-submit'].data.handlers.click();
                    await tick();
                    same(posted.length, 1, 'registered without a reason');
                    same(posted[0], { userId: 20, subject: 'subject-1', emailSnapshot: null, operationReason: null }, 'no reason is sent');

                    // 管理者: 欄を出し、理由が無ければ送らない
                    candidate('Boss (boss)').data.handlers.click();
                    same(group().hidden, false, 'shown for an administrator');
                    $('#sso-link-reason').val('  ');
                    await state['#sso-link-submit'].data.handlers.click();
                    await tick();
                    same(posted.length, 1, 'not sent without a reason');
                    same(state['#sso-link-message'].data.text, 'error.adminOperation.reasonRequired', 'asks for the reason');
                    $('#sso-link-reason').val(' ticket-1 ');
                    await state['#sso-link-submit'].data.handlers.click();
                    await tick();
                    same(posted.length, 2, 'sent with the reason');
                    same(posted[1].operationReason, 'ticket-1', 'the reason is sent for an administrator');
                    same(posted[1].userId, 21, 'the administrator is the target');

                    // 管理者以外へ選び直したら、また隠す
                    candidate('Sales (sales)').data.handlers.click();
                    same(group().hidden, true, 'hidden again');
                    console.log('OK');
                })().catch((error) => fail(String(error && error.stack || error)));
                """;
        runNode(script);
    }

    /**
     * 認証アプリの登録の解除: 緊急用の管理者の最後の1名（解除すると server が必ず拒む）では、先に「解除できない」と示して理由・確認・送信を
     * 止め、登録し直しへ案内する。続けて別の利用者を開けば、入力も送信も元に戻る（独立 review P3-1）。
     */
    @Test
    void 緊急用の管理者の最後の1名の解除は先に解除できないと示して送信できない() throws IOException, InterruptedException {
        requireNode();
        String source = Files.readString(MODULES.resolve("user.js"), StandardCharsets.UTF_8);
        String script = """
                const state = {};
                function node(key) {
                    const data = { key: key, text: '', value: '', hidden: false, checked: false, props: {}, handlers: {} };
                    const methods = {
                        text(value) { if (value === undefined) { return data.text; } data.text = String(value); return proxy; },
                        val(value) { if (value === undefined) { return data.value; } data.value = value; return proxy; },
                        prop(name, value) { if (value === undefined) { return data.props[name]; } data.props[name] = value; return proxy; },
                        is(selector) { return selector === ':checked' ? data.checked : false; },
                        on(type, fn) { data.handlers[type] = fn; return proxy; },
                        toggleClass(name, on) { if (String(name).split(' ').includes('d-none')) { data.hidden = !!on; } return proxy; },
                        addClass(name) { if (String(name || '').split(' ').includes('d-none')) { data.hidden = true; } return proxy; },
                        removeClass(name) { if (String(name || '').split(' ').includes('d-none')) { data.hidden = false; } return proxy; }
                    };
                    const proxy = new Proxy({}, { get(target, name) {
                        if (name === 'data') { return data; }
                        if (name === 'then') { return undefined; }
                        if (name === '0') { return { reset() { data.reset = true; } }; }
                        return methods[name] || (() => proxy);
                    } });
                    return proxy;
                }
                function $(selector) {
                    if (typeof selector === 'function') { return; }
                    const key = String(selector);
                    return state[key] = state[key] || node(key);
                }
                $.trim = (value) => String(value || '').trim();
                let impact = null;
                const posted = [];
                $.ajax = (options) => {
                    if (options.method === 'GET') { options.success({ code: 200, data: impact }); return; }
                    posted.push(options);
                    return Promise.resolve({ code: 200 });
                };
                global.$ = $;
                global.jQuery = $;
                global.window = global;
                global.document = { getElementById: () => ({}) };
                global.bootstrap = { Modal: { getOrCreateInstance: () => ({ show: () => {}, hide: () => {} }) } };
                global.SES = { i18n: { t: (key) => key }, pagination: { render: () => {} } };
                global.Toast = { success: () => {}, error: () => {} };
                global.Swal = { fire: () => Promise.resolve({ isConfirmed: false }) };
                function fail(message) { console.error(message); process.exit(1); }
                function same(actual, expected, label) {
                    if (JSON.stringify(actual) !== JSON.stringify(expected)) { fail(label + ': ' + JSON.stringify(actual) + ' != ' + JSON.stringify(expected)); }
                }
                const d = (selector) => state[selector].data;
                function fillAndCheck() {
                    $('#mfa-reset-reason').val('端末の紛失');
                    d('#mfa-reset-confirm').checked = true;
                    updateMfaResetSubmit();
                }
                const lastOne = { userId: 5, configured: true, administrator: true, breakGlass: true, evaluated: true,
                    before: 1, after: 0, required: 1, blocksStartup: true, unverifiable: false };
                const ordinary = { userId: 6, configured: true, administrator: true, breakGlass: false, evaluated: true,
                    before: 1, after: 1, required: 1, blocksStartup: false, unverifiable: false };

                """ + source + """

                (async () => {
                    // 最後の1名: 解除できないと示し、残りの数の欄は出さず、理由・確認・送信を止める
                    impact = lastOne;
                    openMfaReset(5, 'bg-01');
                    same(d('#mfa-reset-impact').text, 'user.mfaReset.lastBreakGlassBlocked', 'tells that it cannot be removed');
                    same(d('#mfa-reset-impact').hidden, false, 'the message is shown');
                    same(d('#mfa-reset-remaining-group').hidden, true, 'no remaining count is asked');
                    same(d('#mfa-reset-reason').props.disabled, true, 'reason is disabled');
                    same(d('#mfa-reset-confirm').props.disabled, true, 'confirmation is disabled');
                    fillAndCheck();
                    same(d('#mfa-reset-submit').props.disabled, true, 'submit stays disabled even when filled in');
                    submitMfaReset();
                    same(posted.length, 0, 'nothing is sent');

                    // 別の利用者（起動の条件に関わらない）: 入力と送信が戻る
                    impact = ordinary;
                    openMfaReset(6, 'ops-a');
                    same(d('#mfa-reset-impact').text, 'user.mfaReset.impactNone', 'ordinary impact');
                    same(d('#mfa-reset-reason').props.disabled, false, 'reason is enabled again');
                    same(d('#mfa-reset-confirm').props.disabled, false, 'confirmation is enabled again');
                    fillAndCheck();
                    same(d('#mfa-reset-submit').props.disabled, false, 'submit is enabled when filled in');
                    console.log('OK');
                })().catch((error) => fail(String(error && error.stack || error)));
                """;
        runNode(script);
    }

    /** secret・回復コードを、URL・title・storage・log に書く code が無い。画面は layout/base を使わず、外部の host を参照しない。 */
    @Test
    void secretと回復コードをURLやtitleやstorageに書かない() throws IOException {
        for (String name : List.of("security-common.js", "mfa.js", "security-settings.js")) {
            String source = Files.readString(MODULES.resolve(name), StandardCharsets.UTF_8);
            assertThat(source).as(name).doesNotContain("localStorage").doesNotContain("sessionStorage")
                    .doesNotContain("document.title").doesNotContain("console.").doesNotContain("history.")
                    .doesNotContain("innerHTML").doesNotContain("otpauth").doesNotContain("eval(");
        }
        String mfa = Files.readString(MODULES.resolve("mfa.js"), StandardCharsets.UTF_8);
        assertThat(mfa.lines().filter(line -> line.contains("location")).toList())
                .as("画面の遷移先は固定の path だけ").hasSize(2)
                .allSatisfy(line -> assertThat(line).contains("window.location.href =").doesNotContain("secret")
                        .doesNotContain("code.value").doesNotContain("+"));
        for (String template : List.of("mfa/setup.html", "mfa/challenge.html", "security/settings.html",
                "security/fragments.html")) {
            String html = Files.readString(TEMPLATES.resolve(template), StandardCharsets.UTF_8);
            assertThat(html).as(template).doesNotContain("layout:decorate").doesNotContain("/js/common.js")
                    .doesNotContain("https://").doesNotContain("otpauth");
        }
    }

    /** ENT-AUTH-E: 設定の画面と、利用者管理の口座の安全。コードを置くのは画面の text と要求の body だけ。 */
    @Test
    void 設定コードをURLやtitleやstorageに書かない() throws IOException {
        // user-sso.js（ENT-AUTH-F2）も、IdP の利用者IDと理由を要求の body と画面の text にだけ置く。user-break-glass.js
        // （ENT-BREAKGLASS-UI）も、承認で発行した緊急の口座の設定コードを画面の要素の text にだけ置く
        for (String name : List.of("activation.js", "user-security.js", "user-sso.js", "user-break-glass.js")) {
            String source = Files.readString(MODULES.resolve(name), StandardCharsets.UTF_8);
            assertThat(source).as(name).doesNotContain("localStorage").doesNotContain("sessionStorage")
                    .doesNotContain("document.title").doesNotContain("console.").doesNotContain("innerHTML")
                    .doesNotContain(".html(").doesNotContain("otpauth").doesNotContain("eval(").doesNotContain("location.href")
                    .doesNotContain("pushState").doesNotContain("$.ajax");
        }
        String activation = Files.readString(MODULES.resolve("activation.js"), StandardCharsets.UTF_8);
        assertThat(activation.lines().filter(line -> line.contains("history.")).toList())
                .containsExactly("        window.history.replaceState(null, '', window.location.pathname + window.location.search);");
        String html = Files.readString(TEMPLATES.resolve("activation/activate.html"), StandardCharsets.UTF_8);
        assertThat(html).doesNotContain("layout:decorate").doesNotContain("/js/common.js").doesNotContain("https://")
                .doesNotContain("otpauth").doesNotContain("action=");
        String list = Files.readString(TEMPLATES.resolve("user/list.html"), StandardCharsets.UTF_8);
        assertThat(list).as("発行したコードは、画面の要素の text だけに置く").contains("id=\"account-security-code\"")
                .doesNotContain("th:text=\"${code").doesNotContain("otpauth");
    }

    private static void runNode(String script) throws IOException, InterruptedException {
        Path file = Files.createTempFile("security-screens-", ".js");
        try {
            Files.writeString(file, script, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", file.toString()).redirectErrorStream(true).start();
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as(output).isZero();
            assertThat(output).contains("OK");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void requireNode() {
        boolean available = false;
        try {
            Process check = new ProcessBuilder("node", "-v").start();
            available = check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0;
        } catch (Exception ignored) {
            // Node.js が無い環境
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(available, "CI環境では Node.js が必須です");
        } else {
            assumeTrue(available, "Node.js が利用できないため skip します");
        }
    }
}
