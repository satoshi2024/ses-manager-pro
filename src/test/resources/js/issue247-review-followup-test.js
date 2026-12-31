/*
 * #247 事後レビュー指摘の実行級回帰テスト（Node）。
 * 実行: node src/test/resources/js/issue247-review-followup-test.js
 *
 * 文字列の存在確認ではなく、実ファイルを vm で読み込んで関数を実行し、
 * Swal / Toast に渡る値を確認する。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const JS = (rel) => fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js', rel), 'utf8');

const failures = [];
async function check(name, fn) {
    try {
        await fn();
        console.log('  ok  - ' + name);
    } catch (e) {
        failures.push(name + ': ' + e.message);
        console.log('  FAIL - ' + name + ': ' + e.message);
    }
}
const tick = () => new Promise((resolve) => setImmediate(resolve));

// Toast スタブは実在するメソッドだけを持つ（fire / show を呼ぶと TypeError になる）。
function toastStub(calls) {
    return {
        success: (m) => calls.push(['success', m]),
        error: (m) => calls.push(['error', m]),
        warning: (m) => calls.push(['warning', m]),
        info: (m) => calls.push(['info', m])
    };
}

async function quotationTest() {
    const swalCalls = [];
    const fetchRoutes = (url) => {
        let data;
        if (url.startsWith('/api/quotations?')) {
            data = { code: 200, data: { records: [
                { id: 5, quotationNo: 'Q-2026-005', title: '基幹刷新', status: '下書き', unitPrice: 100 }
            ] } };
        } else if (url.startsWith('/api/customers/options')) {
            // 見積IDと同じIDの顧客（旧不具合ではこれで対象マップが上書きされた）
            data = { code: 200, data: [{ id: 5, name: '同ID顧客' }] };
        } else {
            data = { code: 200, data: [] };
        }
        return Promise.resolve({ json: () => Promise.resolve(data) });
    };
    const tbody = { innerHTML: '', appendChild: () => {} };
    const elements = {
        quotationKeyword: { value: '' },
        quotationStatusFilter: { value: '' }
    };
    const sandbox = {
        console, setTimeout, URLSearchParams,
        document: {
            addEventListener: () => {},
            getElementById: (id) => elements[id] || { value: '', addEventListener: () => {} },
            querySelector: () => tbody,
            createElement: () => ({ innerHTML: '', appendChild: () => {} })
        },
        location: { search: '' },
        fetch: fetchRoutes,
        $: () => ({ empty() { return this; }, addClass() { return this; },
                     removeClass() { return this; }, html() { return this; } }),
        SES: {
            i18n: { t: (key, a, b) => (typeof b === 'string' ? b : (typeof a === 'string' ? a : key)) },
            escapeHtml: (s) => String(s == null ? '' : s),
            toast: toastStub([]),
            csrf: { header: () => ({}) },
            // #1673: common.js の SES.errorText と同じ作法。
            errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
        },
        Swal: { fire: (opts) => { swalCalls.push(opts); return Promise.resolve({ isConfirmed: false }); } }
    };
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(JS('modules/quotation.js')
        + '\n;globalThis.__api = { loadQuotations, loadSelect, deleteQuotation };',
        sandbox, { filename: 'quotation.js' });

    // モーダルを一度も開かずに一覧から削除 → 対象（見積番号・件名）が表示される
    sandbox.__api.loadQuotations(1);
    await tick(); await tick();
    sandbox.__api.deleteQuotation(5);
    assert.strictEqual(swalCalls.length, 1);
    assert.ok(swalCalls[0].text.includes('Q-2026-005'), swalCalls[0].text);
    assert.ok(swalCalls[0].text.includes('基幹刷新'), swalCalls[0].text);

    // プルダウン読込（同IDの顧客）後も対象マップが上書きされない
    const sel = { innerHTML: '', appendChild: () => {} };
    await sandbox.__api.loadSelect('/api/customers/options', sel, 'id', (r) => r.name);
    sandbox.__api.deleteQuotation(5);
    assert.strictEqual(swalCalls.length, 2);
    assert.ok(swalCalls[1].text.includes('Q-2026-005'), swalCalls[1].text);
    assert.ok(swalCalls[1].text.includes('基幹刷新'), swalCalls[1].text);
}

function staffingTest() {
    const calls = [];
    const values = {
        '#sa-engineerId': '', '#sa-startDate': '2026-12-01', '#sa-endDate': '',
        '#sa-id': '', '#sa-type': '案件', '#sa-positionId': '',
        '#sa-percent': '100', '#sa-exceptionReason': ''
    };
    let engineerDataId = null;
    const ajaxCalls = [];
    const $ = (sel) => ({
        val: function (v) {
            if (v === undefined) return values[sel] || '';
            values[sel] = v; return this;
        },
        data: (key) => (key === 'engineer-id' ? engineerDataId : undefined),
        text() { return this; }, toggleClass() { return this; },
        empty() { return this; }, on() { return this; }
    });
    $.ajax = (opts) => { ajaxCalls.push(opts); opts.success({ code: 200 }); };
    const sandbox = {
        console, setTimeout,
        window: {},
        document: { getElementById: () => ({}) },
        $,
        SES: { i18n: { t: (key) => key }, escapeHtml: (s) => String(s) },
        Toast: toastStub(calls),
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        bootstrap: { Modal: { getInstance: () => ({ hide: () => {} }),
                              getOrCreateInstance: () => ({ show: () => {} }) } }
    };
    sandbox.window.SES = sandbox.SES;
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(JS('modules/staffing.js'), sandbox, { filename: 'staffing.js' });
    const staffing = sandbox.window.SES_staffing;
    assert.ok(staffing && staffing.saveAllocation, 'SES_staffing.saveAllocation');

    // 要員未指定: Toast.fire（未定義）ではなく Toast.error で通知される
    staffing.saveAllocation();
    assert.deepStrictEqual(calls, [['error', 'error.staffing.engineerRequired']]);

    // 案件配置でポジション未指定: 保存せず Toast.error で通知される
    engineerDataId = 7;
    staffing.saveAllocation();
    assert.strictEqual(ajaxCalls.length, 0);
    assert.deepStrictEqual(calls[1], ['error', 'error.staffing.positionRequired']);

    // 保存成功: 成功トーストが出て例外にならない（後続の再読込へ進める）
    values['#sa-positionId'] = '11';
    staffing.saveAllocation();
    assert.strictEqual(ajaxCalls.length, 1);
    assert.strictEqual(JSON.parse(ajaxCalls[0].data).positionId, 11);
    assert.deepStrictEqual(calls[2], ['success', 'staffing.msg.saved']);
}

function bpCompanyTest() {
    const calls = [];
    const values = { '#formLegalName': '' };
    const $ = (sel) => ({
        val: function (v) {
            if (v === undefined) return values[sel] || '';
            values[sel] = v; return this;
        },
        ready: () => {}, length: 0,
        empty() { return this; }, append() { return this; }, text() { return this; }
    });
    $.ajax = (opts) => {
        if (opts.type === 'POST') opts.success({ code: 200 });
        else opts.success({ code: 200, data: { records: [], total: 0, current: 1, pages: 1 } });
    };
    const sandbox = {
        console, setTimeout,
        window: {},
        document: { getElementById: () => ({}), cookie: '' },
        $,
        Toast: toastStub(calls),
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        bootstrap: { Modal: { getInstance: () => ({ hide: () => {} }) } }
    };
    sandbox.window.Toast = sandbox.Toast;
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(JS('modules/bp-company.js')
        + '\n;globalThis.__api = { saveBpCompany };', sandbox, { filename: 'bp-company.js' });

    // 正式名称未入力: Toast.show（未定義）ではなく Toast.warning
    sandbox.__api.saveBpCompany();
    assert.deepStrictEqual(calls, [['warning', '正式名称を入力してください']]);

    values['#formLegalName'] = 'テストBP株式会社';
    sandbox.__api.saveBpCompany();
    assert.deepStrictEqual(calls[1], ['success', 'BP会社を登録しました']);
}

function commonTest() {
    const swalCalls = [];
    const toastInserts = [];
    let ajaxSetup = null;
    let ajaxSendHandler = null;
    const jquery = function (arg) {
        if (typeof arg === 'function') { arg(); return { length: 0 }; }
        return { length: 0, on: () => {}, ajaxError: () => {},
                 // #1232: GET /api/** の開始を拾う $(document).ajaxSend 登録
                 ajaxSend: (cb) => { ajaxSendHandler = cb; },
                 val: () => '', find: () => ({ val: () => '' }) };
    };
    // a11y.init 等が動的生成の監視に使う（監視自体はこの検査の対象外）
    class MutationObserverStub {
        observe() {}
        disconnect() {}
        takeRecords() { return []; }
    }
    jquery.ajaxSetup = (opts) => { ajaxSetup = opts; };
    const container = { insertAdjacentHTML: (pos, html) => toastInserts.push(html) };
    const sandbox = {
        console, setTimeout, setInterval: () => {}, clearTimeout,
        MutationObserver: MutationObserverStub,
        window: {
            SES_MESSAGES: { 'common.ok': 'OK-JA', 'common.btn.cancel': 'キャンセルX' },
            MutationObserver: MutationObserverStub,
            addEventListener: () => {},
            Swal: { fire: (opts) => { swalCalls.push(opts); return Promise.resolve({ isConfirmed: true }); } }
        },
        document: {
            addEventListener: () => {},
            querySelectorAll: () => [],
            querySelector: () => null,
            getElementById: (id) => (id === 'toast-container' ? container
                : { addEventListener: () => {} })
        },
        navigator: {},
        bootstrap: { Toast: class { show() {} } },
        $: jquery, jQuery: jquery
    };
    sandbox.Swal = sandbox.window.Swal;
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(JS('common.js') + '\n;globalThis.__SES = SES;', sandbox, { filename: 'common.js' });
    const SES = sandbox.__SES;
    // ブラウザでは window.Toast 代入がグローバル Toast になる（vm では手で橋渡しする）
    sandbox.Toast = sandbox.window.Toast;

    assert.strictEqual(typeof ajaxSendHandler, 'function', 'ajaxSend handler registered');

    // 既定ボタン文言が i18n され、明示指定は上書きされない
    sandbox.window.Swal.fire({ title: '確認', showCancelButton: true });
    assert.strictEqual(swalCalls[0].confirmButtonText, 'OK-JA');
    assert.strictEqual(swalCalls[0].cancelButtonText, 'キャンセルX');
    sandbox.window.Swal.fire({ title: '削除', confirmButtonText: '削除する', cancelButtonText: '戻る' });
    assert.strictEqual(swalCalls[1].confirmButtonText, '削除する');
    assert.strictEqual(swalCalls[1].cancelButtonText, '戻る');
    // 位置引数形式にも既定文言が付く
    sandbox.window.Swal.fire('完了', '登録しました', 'success');
    assert.strictEqual(swalCalls[2].title, '完了');
    assert.strictEqual(swalCalls[2].confirmButtonText, 'OK-JA');

    // エラートースト抑止は文言一致のときだけ（別要求のエラー直後でも表示される）
    assert.ok(ajaxSetup && ajaxSetup.complete, 'ajaxSetup.complete captured');
    const complete = (message) => ajaxSetup.complete.call(
        { url: '/api/example' },
        { status: 500, responseJSON: { message },
          getResponseHeader: (h) => (h === 'Content-Type' ? 'application/json' : null) });
    SES.toast.error('別要求のエラー');
    assert.strictEqual(toastInserts.length, 1);
    complete('この要求のエラー');
    assert.strictEqual(toastInserts.length, 2, '別文言のエラーは抑止されない');
    assert.ok(toastInserts[1].includes('この要求のエラー'));
    complete('この要求のエラー');
    assert.strictEqual(toastInserts.length, 2, '同一文言の重複は抑止される');

    // #388: 理由の入力・直前の確認を求める応答は、画面が dialog で続きを求める正常な流れなのでToastを出さない
    const completeWith = (status, payload, errorCode) => ajaxSetup.complete.call(
        { url: '/api/users/2/permission-groups' },
        { status, responseJSON: payload,
          getResponseHeader: (h) => (h === 'Content-Type' ? 'application/json'
              : h === 'X-SES-Error-Code' ? errorCode : null) });
    const before = toastInserts.length;
    completeWith(400, { message: 'この操作には理由の入力が必要です', data: 'OPERATION_REASON_REQUIRED' },
        'OPERATION_REASON_REQUIRED');
    completeWith(400, { message: 'この操作には理由の入力が必要です', data: 'OPERATION_REASON_REQUIRED' }, null);
    completeWith(403, { message: '直前の確認が必要です', data: 'STEP_UP_REQUIRED' }, 'STEP_UP_REQUIRED');
    assert.strictEqual(toastInserts.length, before, '続きの入力を求める応答ではToastを出さない');
    completeWith(400, { message: '入力内容に誤りがあります。', data: null }, null);
    assert.strictEqual(toastInserts.length, before + 1, '通常の入力エラーは従来どおりToastを出す');
}

function salesPerformanceTest() {
    const calls = [];
    const loadErrorShows = [];
    let domReady = null;
    const ajaxByUrl = {};
    const elements = {
        monthFilter: { value: '', addEventListener: () => {} },
        performanceTableBody: { innerHTML: '' },
        ruleNoteText: { textContent: '' }
    };
    const $ = () => ({ length: 0 });
    $.ajax = (opts) => { ajaxByUrl[opts.url] = opts; };
    const sandbox = {
        console, setTimeout,
        document: {
            addEventListener: (ev, cb) => { if (ev === 'DOMContentLoaded') domReady = cb; },
            getElementById: (id) => elements[id] || { value: '', addEventListener: () => {} }
        },
        $,
        SES: {
            i18n: { t: (key) => key },
            // #1232: 失敗を表の所に残す共通表示。引数を記録して確認する
            listLoadError: { show: (tbody, colspan, retry) => loadErrorShows.push([tbody, colspan, retry]) },
            // #1238: 初期ページは URL の page（無ければ1）
            listState: { page: () => 1 }
        },
        Toast: toastStub(calls),
        Swal: { fire: () => Promise.resolve({}) },
        msgRuleNote: '{0} {1}'
    };
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(JS('sales-performance.js'), sandbox, { filename: 'sales-performance.js' });
    domReady();
    const perf = ajaxByUrl['/api/sales-performance'];
    assert.ok(perf && perf.error, 'performance ajax error handler');
    // 通信断（status 0）は networkError を通知する
    perf.error({ status: 0 });
    assert.deepStrictEqual(calls, [['error', 'common.msg.networkError']]);
    // HTTPエラーは共通ハンドラ側で出すため重ねない
    perf.error({ status: 500 });
    assert.strictEqual(calls.length, 1);
    // どちらの失敗でも表の所に失敗表示（再試行付き）が残る
    assert.strictEqual(loadErrorShows.length, 2);
    loadErrorShows.forEach(([tbody, colspan, retry]) => {
        assert.strictEqual(tbody, elements.performanceTableBody);
        assert.strictEqual(colspan, 8);
        assert.strictEqual(typeof retry, 'function');
    });
}

async function availabilityTest() {
    const calls = [];
    let domReady = null;
    let submitHandler = null;
    // #1175: 件数・空表示の切替で classList / setAttribute も使う
    const makeEl = () => {
        const classes = new Set();
        return {
            value: '', textContent: '', style: {}, attrs: {},
            appendChild: () => {},
            addEventListener: () => {},
            setAttribute(name, value) { this.attrs[name] = value; },
            classList: {
                add: (...names) => names.forEach((n) => classes.add(n)),
                remove: (...names) => names.forEach((n) => classes.delete(n)),
                toggle: (name, force) => {
                    if (force === undefined ? !classes.has(name) : force) classes.add(name);
                    else classes.delete(name);
                },
                contains: (name) => classes.has(name)
            }
        };
    };
    const elements = {
        fromMonth: makeEl(),
        toMonth: makeEl(),
        filterForm: Object.assign(makeEl(), {
            addEventListener: (ev, cb) => { if (ev === 'submit') submitHandler = cb; }
        }),
        filterEndingSoonBtn: makeEl(),
        skillId: makeEl(),
        salesUserId: makeEl(),
        timelineChart: Object.assign(makeEl(), { getContext: () => ({}) })
    };
    const sandbox = {
        console, setTimeout, URL,
        window: { location: { origin: 'http://localhost' } },
        document: {
            addEventListener: (ev, cb) => { if (ev === 'DOMContentLoaded') domReady = cb; },
            getElementById: (id) => elements[id] || (elements[id] = makeEl()),
            createElement: () => makeEl()
        },
        fetch: (url) => Promise.resolve({ json: () => Promise.resolve(
            String(url).includes('availability-timeline')
                ? { code: 200, data: { engineers: [] } }
                : { code: 200, data: [] }) }),
        SES: {
            i18n: { t: (key) => key },
            util: { getLocalDateString: (d) => d.getFullYear() + '-'
                + String(d.getMonth() + 1).padStart(2, '0') + '-'
                + String(d.getDate()).padStart(2, '0') }
        },
        Toast: toastStub(calls),
        Chart: class { destroy() {} }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(JS('modules/availability-calendar.js'), sandbox,
        { filename: 'availability-calendar.js' });
    domReady();
    await tick(); await tick();
    calls.length = 0;

    // 未入力は期間逆転ではなく年月形式の文言
    elements.fromMonth.value = '';
    elements.toMonth.value = '2026-12';
    submitHandler({ preventDefault: () => {} });
    assert.deepStrictEqual(calls, [['error', 'error.date.invalidYearMonth']]);

    // 期間逆転は従来文言
    elements.fromMonth.value = '2027-01';
    elements.toMonth.value = '2026-12';
    submitHandler({ preventDefault: () => {} });
    assert.deepStrictEqual(calls[1], ['error', 'error.availability.invalidPeriod']);
}

(async () => {
    console.log('#247 review follow-up');
    await check('quotation delete target survives dropdown load', quotationTest);
    await check('staffing Toast.error/success (no Toast.fire)', staffingTest);
    await check('bp-company Toast.warning/success (no Toast.show)', bpCompanyTest);
    await check('common Swal default buttons i18n + toast suppression by message', commonTest);
    await check('sales-performance status 0 networkError', salesPerformanceTest);
    await check('availability empty month vs invalid period message', availabilityTest);
    if (failures.length) {
        console.error('\n' + failures.length + ' failure(s)');
        process.exit(1);
    }
    console.log('\nall ok');
})();
