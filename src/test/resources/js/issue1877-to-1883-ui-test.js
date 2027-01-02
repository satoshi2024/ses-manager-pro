/*
 * #1877 下書きの復元、#1878 カメラで撮る領収書、#1881 通信の失敗の表示、#1883 ボタンの読み上げ名。
 * 実物の画面の script を読み込み、画面・通信は代用品に差し替える。
 */
'use strict';
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const S = 'src/main/resources/static/';
const read = p => fs.readFileSync(p, 'utf8');
const tick = () => new Promise(r => setImmediate(r));

function element(id) {
    const classes = new Set();
    return {
        id, textContent: '', innerHTML: '', value: '', disabled: false, files: [], dataset: {}, style: {}, children: [], on: {},
        classList: {
            add: (...c) => c.forEach(x => classes.add(x)), remove: (...c) => c.forEach(x => classes.delete(x)),
            contains: c => classes.has(c),
            toggle: (c, f) => { const v = f === undefined ? !classes.has(c) : f; v ? classes.add(c) : classes.delete(c); return v; }
        },
        appendChild(c) { this.children.push(c); }, setAttribute() {}, removeAttribute() {}, getAttribute: () => null,
        addEventListener(type, fn) { (this.on[type] = this.on[type] || []).push(fn); },
        fire(type) { (this.on[type] || []).forEach(fn => fn({ target: this, preventDefault() {} })); },
        click() { this.clicked = (this.clicked || 0) + 1; },
        querySelector: () => null, querySelectorAll: () => []
    };
}
function dom() {
    const els = {};
    const get = id => els[id] || (els[id] = element(id));
    return { els, get, document: {
        getElementById: get, createElement: () => element(''), addEventListener() {},
        querySelector: () => null, querySelectorAll: () => [], visibilityState: 'visible'
    } };
}

async function offlineStatus() {
    const html = read(S + 'offline.html');
    const from = html.indexOf('let restoreAvailability = null;');
    const to = html.indexOf('if (restoreAvailability === null && navigator.onLine) {', from);
    const code = html.slice(from, to) + '}\n;globalThis.api = { updateNetwork, refreshAvailability };';
    const status = element('status');
    const sb = {
        navigator: { onLine: true }, status, heading: element('heading'), T: (k, d) => d,
        window: { SES: { pwaQueue: { checkRestoreAvailability: async () => true } } }, setTimeout
    };
    sb.document = new Proxy(dom().document, {});
    const declared = name => new RegExp('(const|let) ' + name + '\\b').test(code);
    if (declared('status')) delete sb.status;
    for (const m of html.slice(0, from).matchAll(/const (\w+) = document\.getElementById/g)) if (!sb[m[1]]) sb[m[1]] = element(m[1]);
    vm.createContext(sb);
    vm.runInContext(code, sb);
    const pending = sb.api.refreshAvailability();
    assert(status.textContent.includes('確認しています'), status.textContent);
    await pending;
    assert.strictEqual(status.textContent, '', '確認が終わったら案内を消す');
    sb.navigator.onLine = false; sb.api.updateNetwork();
    assert(status.textContent.includes('通信が必要'), status.textContent);
    sb.navigator.onLine = true; sb.api.updateNetwork();
    assert.strictEqual(status.textContent, '', '通信が戻ったらオフラインの案内を消す');
    status.textContent = '再認証できませんでした'; sb.api.updateNetwork();
    assert.strictEqual(status.textContent, '再認証できませんでした', '別の案内は消さない');
}

async function monthlyClosing() {
    const d = dom();
    const shown = [];
    let reply;
    const sb = {
        console: { error() {} }, document: d.document, window: {}, fetch: () => reply(), encodeURIComponent,
        SES: { toast: { error() {} }, i18n: { t: k => k }, escapeHtml: String, menu: { can: () => true },
            listLoadError: { show: (sel, n, retry, reason) => shown.push({ sel, retry, reason }) } }
    };
    vm.createContext(sb);
    vm.runInContext(read(S + 'js/modules/monthly-closing.js') + '\n;globalThis.load = loadClosing; globalThis.summary = () => closingSummary;', sb);
    for (const id of ['closingMonth', 'targetMonth', 'month', 'closing-month']) d.get(id).value = '2026-12';
    const ids = [...read(S + 'js/modules/monthly-closing.js').matchAll(/getElementById\('(\w+)'\)\.value/g)].map(m => m[1]);
    ids.forEach(id => { d.get(id).value = '2026-12'; });
    d.get('btnConfirmClosing').disabled = false;
    d.get('closingDetail').innerHTML = '前の月の明細';
    reply = () => Promise.reject(new TypeError('Failed to fetch'));
    sb.load(); await tick(); await tick();
    assert.strictEqual(shown.length, 1);
    assert.strictEqual(shown[0].sel, '#closingCards');
    assert.strictEqual(typeof shown[0].retry, 'function');
    assert.strictEqual(d.get('btnConfirmClosing').disabled, true, '読めていない間は締めさせない');
    assert.strictEqual(d.get('closingDetail').innerHTML, '');
    assert.strictEqual(sb.summary(), null);
    reply = () => Promise.resolve({ json: () => Promise.resolve({ code: 500, message: '失敗' }) });
    shown[0].retry(); await tick(); await tick(); await tick();
    assert.strictEqual(shown.length, 2);
    assert.strictEqual(shown[1].reason, '失敗');
}

function bpAvailability() {
    const src = read(S + 'js/modules/bp-availability.js');
    const body = src.slice(src.indexOf('function loadList('), src.indexOf('function renderTable('));
    assert(/error: function \(\) \{ showListError\(page\); \}/.test(body), body);
    assert(/listLoadError\.show\('#bpa-table-body', 6/.test(body), body);
}

async function receiptCamera() {
    const d = dom();
    const sent = [];
    const errors = [];
    const load = coarse => {
        const sb = {
            console, document: d.document, window: { matchMedia: () => ({ matches: coarse }) }, encodeURIComponent,
            bootstrap: { Modal: Object.assign(function () { return { show() {} }; }, { getInstance: () => ({ hide() {} }) }) },
            FormData: function () { this.append = (k, f) => sent.push(f); },
            fetch: () => new Promise(() => {}),
            SES: { toast: { error: m => errors.push(m) }, i18n: { t: (k, f) => f || k }, csrf: { header: () => ({}) }, escapeHtml: String }
        };
        vm.createContext(sb);
        vm.runInContext(read(S + 'js/modules/my-expenses.js')
            + '\n;globalThis.api = { initReceiptInputs, openReceiptCamera, openReceiptModal, uploadReceipt };', sb);
        sb.api.initReceiptInputs();
        return sb.api;
    };
    load(false);
    assert(d.get('receipt-camera-area').classList.contains('d-none'), 'パソコンでは今までどおり');
    Object.values(d.els).forEach(e => { e.on = {}; });
    const api = load(true);
    assert(!d.get('receipt-camera-area').classList.contains('d-none'));
    const file = d.get('receipt-file');
    const camera = d.get('receipt-camera');
    // 本物の input は value を空にすると選んだファイルも消える
    for (const input of [file, camera]) Object.defineProperty(input, 'value', { set() { this.files = []; }, get: () => '' });
    api.openReceiptModal(7);
    api.openReceiptCamera();
    assert.strictEqual(camera.clicked, 1, 'ボタン一つでカメラを開く');

    const photo = { name: 'image.jpg', type: 'image/jpeg', size: 3000000 };
    file.files = [{ name: 'old.pdf', type: 'application/pdf', size: 10 }];
    camera.files = [photo]; camera.fire('change');
    assert.strictEqual(file.files.length, 0);
    assert(!d.get('receipt-photo-ready').classList.contains('d-none'));
    api.uploadReceipt();
    assert.deepStrictEqual(sent, [photo]);

    camera.files = [{ name: 'image.jpg', type: 'image/jpeg', size: 11 * 1024 * 1024 }];
    api.uploadReceipt();
    assert.strictEqual(sent.length, 1, '10MBを超える写真は送らない');
    assert(errors[0].includes('10MB'));

    const pdf = { name: 'r.pdf', type: 'application/pdf', size: 10 };
    file.files = [pdf]; file.fire('change');
    assert.strictEqual(camera.files.length, 0);
    assert(d.get('receipt-photo-ready').classList.contains('d-none'));
    api.uploadReceipt();
    assert.strictEqual(sent[1], pdf, '今までのファイルの選び方も使える');

    api.openReceiptModal(8);
    assert.strictEqual(file.files.length, 0, '別の経費へ前のファイルを持ち越さない');

    const html = read('src/main/resources/templates/my-expenses/index.html');
    assert(/id="receipt-camera"[^>]*accept="image\/\*" capture="environment"/.test(html));
    assert(/id="receipt-file"[^>]*accept="\.pdf,\.png,\.jpg,\.jpeg"/.test(html));
    assert(!/id="receipt-file"[^>]*capture/.test(html));
}

function labels() {
    const portal = read(S + 'js/modules/portal-admin.js');
    for (const k of ['orgs.showUsers', 'orgs.changeStatus', 'users.changeStatus', 'users.mfaResetTitle',
        'users.passwordResetTitle', 'engineerLink.manage']) {
        assert(!portal.includes("aria-label=\"' + esc(t('portalAdmin." + k), k + ': 見えている文字と違う読み上げ名を付けない');
    }
}

(async () => {
    await offlineStatus();
    await monthlyClosing();
    bpAvailability();
    await receiptCamera();
    labels();
    console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
