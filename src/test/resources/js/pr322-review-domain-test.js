/*
 * PR #322 review 修正（サーベイ・取込・BP空き・資産領域）の Node 実行級回帰テスト。
 * 実JSを vm で読み込み、候補読込前/失敗時の確定・一時保存ガード（BP取込・案件取込）、
 * 同名BP会社複数一致時の自動選択禁止、資産履歴要約の内部コード表示名化を確認する。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');

function parseOptions(html) {
    const options = [];
    const re = /<option value="([^"]*)"[^>]*>([^<]*)<\/option>/g;
    let m;
    while ((m = re.exec(html)) !== null) {
        options.push({ value: m[1], textContent: m[2] });
    }
    return options;
}

/** 最小限の jQuery スタブ。selector ごとに value/options/text/append を保持する。 */
function createDom() {
    const state = {};
    const handlers = {};
    function el(sel) {
        if (!state[sel]) {
            state[sel] = { value: '', options: [], selected: '', text: '', appended: [] };
        }
        return state[sel];
    }
    function chain(sel) {
        const s = el(sel);
        const isSelect = sel.includes('bpCompanyId') || sel.includes('customerId');
        return {
            on(event, fn) { handlers[sel + '|' + event] = fn; return this; },
            val(v) {
                if (v === undefined) return isSelect ? s.selected : s.value;
                if (isSelect) {
                    s.selected = s.options.some(o => String(o.value) === String(v))
                        ? String(v) : null;
                } else {
                    s.value = v;
                }
                return this;
            },
            text(v) {
                if (v === undefined) return s.text;
                s.text = v;
                return this;
            },
            html() { return this; },
            empty() { s.options = []; s.selected = null; s.appended = []; return this; },
            append(x) {
                if (typeof x === 'string') {
                    const opts = parseOptions(x);
                    if (opts.length) {
                        opts.forEach(o => s.options.push(o));
                        if (s.selected == null) s.selected = s.options[0].value;
                    } else {
                        s.appended.push(x);
                    }
                } else if (x && typeof x === 'object') {
                    s.options.push({ value: String(x.value), textContent: x.textContent });
                }
                return this;
            },
            addClass() { return this; },
            removeClass() { return this; },
            prop() { return this; },
            attr() { return this; },
            each() { return this; },
            find() { return chain(sel + ' *'); },
            closest() { return chain(sel + ' ^'); },
            remove() { return this; },
            data() { return undefined; },
            get length() { return 1; }
        };
    }
    const $ = function (arg) {
        if (typeof arg === 'function') { arg(); return undefined; }
        if (typeof arg === 'string' && arg.endsWith('option:selected')) {
            const sel = arg.replace(' option:selected', '');
            const s = el(sel);
            const opt = s.options.find(o => String(o.value) === String(s.selected));
            return { text: () => (opt ? opt.textContent : '') };
        }
        if (arg && typeof arg === 'object' && arg.__data) {
            return { data: (k) => arg.__data[k] };
        }
        return chain(String(arg));
    };
    return { $, el, handlers, chain };
}

function loadModule(file, sandbox) {
    const code = fs.readFileSync(
        path.join(ROOT, 'src/main/resources/static/js/modules', file), 'utf8');
    vm.createContext(sandbox);
    vm.runInContext(code, sandbox);
}

/**
 * 本番の /js/i18n.js（I18nJsController）が配信する SES_MESSAGES と同じく、
 * 実 messages.properties（日本語）を読む。fallback 文字列を持たない呼出し
 * （#685 の asset.assigneeUnknown・asset.status.* 等）も本番どおり解決でき、
 * 文言keyの欠落はkey名のまま出て断言で落ちる。
 */
const SES_MESSAGES = {};
for (const line of fs.readFileSync(path.join(ROOT, 'src/main/resources/messages.properties'), 'utf8').split(/\r?\n/)) {
    const i = line.indexOf('=');
    if (i > 0 && !line.startsWith('#')) SES_MESSAGES[line.slice(0, i).trim()] = line.slice(i + 1);
}

/** common.js の SES.i18n.t(key, ...args) と同じ解決（末尾文字列のfallback判定を含む）。 */
function i18nT(key, ...args) {
    let msg = SES_MESSAGES[key] ? SES_MESSAGES[key] : null;
    let fallback = null;
    if (args.length >= 2 && typeof args[args.length - 1] === 'string'
            && (Array.isArray(args[0]) || (args[0] !== null && typeof args[0] === 'object'))) {
        fallback = args.pop();
    } else if (args.length >= 1 && typeof args[args.length - 1] === 'string') {
        const hasPlaceholder = msg && /\{(\d+|[a-zA-Z_][a-zA-Z0-9_]*)\}/.test(msg);
        if (!hasPlaceholder) {
            fallback = args.pop();
        }
    }
    if (!msg) msg = fallback || key;
    if (args.length === 0) return msg;
    if (args.length === 1 && args[0] !== null && typeof args[0] === 'object' && !Array.isArray(args[0])) {
        Object.keys(args[0]).forEach(function (k) {
            const value = String(args[0][k]);
            msg = msg.replace(new RegExp('\\{' + k + '\\}', 'g'), function () { return value; });
        });
        return msg;
    }
    if (Array.isArray(args[0])) {
        args = args[0];
    }
    args.forEach(function (arg, i) {
        const value = String(arg);
        msg = msg.replace(new RegExp('\\{' + i + '\\}', 'g'), function () { return value; });
    });
    return msg;
}

function baseSandbox(dom, ajax) {
    dom.$.ajax = ajax;
    return {
        console,
        URLSearchParams,
        setTimeout, clearTimeout,
        setInterval: () => 0,
        JOB_ID: 5,
        document: {
            createElement: () => ({ value: '', textContent: '' }),
            getElementById: () => ({})
        },
        bootstrap: {
            Modal: class {
                show() {}
                static getInstance() { return { hide() {} }; }
            }
        },
        SES: {
            escapeHtml: (s) => String(s == null ? '' : s),
            csrf: { header: () => ({}) },
            i18n: { t: i18nT },
            toast: { success() {}, error() {} },
            util: { getLocalDateString: () => '2026-12-13' },
            // #1673: common.js の SES.errorText と同じ作法。
            errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
        },
        Toast: { success() {}, error() {} },
        Swal: { fire: () => Promise.resolve({ isConfirmed: true }) },
        location: { href: '', reload() {} },
        window: { location: { search: '' } },
        $: dom.$,
        jQuery: dom.$
    };
}

const tick = () => new Promise(resolve => setImmediate(resolve));

async function bpIngestionScenario() {
    const dom = createDom();
    const sent = [];
    let optionsCallbacks = null;
    const job = {
        id: 5,
        parsedJson: JSON.stringify({
            availability: { initialName: 'AB', bpCompany: '同名BP株式会社', bpCompanyId: null },
            warnings: []
        }),
        extractedText: '',
        fileExt: 'PASTE',
        reviewNote: ''
    };
    const sandbox = baseSandbox(dom, function (opts) {
        if (opts.url === '/api/bp-availability-ingestions/5') {
            opts.success({ code: 200, data: job });
        } else if (opts.url === '/api/bp-availabilities/bp-company-options') {
            optionsCallbacks = opts;
        } else if (opts.url.endsWith('/review') || opts.url.endsWith('/confirm')) {
            sent.push({ url: opts.url, data: JSON.parse(opts.data) });
            opts.success({ code: 200 });
        } else {
            throw new Error('未対応の ajax: ' + opts.url);
        }
    });
    loadModule('bp-availability-ingestion.js', sandbox);

    // 候補読込前: 一時保存・確定とも送信されない（所属BPが黙って消えない）
    dom.handlers['#btn-save-review|click']();
    dom.handlers['#btn-confirm|click']();
    await tick();
    assert.strictEqual(sent.length, 0, '候補読込前は一時保存・確定を送らないこと');

    // 候補読込失敗後も送信されない
    optionsCallbacks.error();
    dom.handlers['#btn-save-review|click']();
    assert.strictEqual(sent.length, 0, '候補読込失敗後は一時保存を送らないこと');

    // 同名BP会社が複数一致: 自動選択せずヒントを出す
    optionsCallbacks.success({
        code: 200,
        data: [
            { id: 11, name: '同名BP株式会社' },
            { id: 12, name: '同名BP株式会社' }
        ]
    });
    assert.strictEqual(dom.el('#rv-bpCompanyId').selected, '',
        '同名複数一致では自動選択しないこと');
    assert.ok(dom.el('#rv-bpCompanyHint').text.includes('複数'),
        '同名複数一致のヒントが出ること');

    // ユーザーが選んだ後は一時保存でき、選択した会社が送られる
    dom.chain('#rv-bpCompanyId').val('12');
    dom.handlers['#btn-save-review|click']();
    assert.strictEqual(sent.length, 1);
    assert.strictEqual(sent[0].data.bpCompanyId, 12);
    assert.strictEqual(sent[0].data.bpCompany, '同名BP株式会社');
}

async function bpIngestionSingleMatchScenario() {
    const dom = createDom();
    let optionsCallbacks = null;
    const job = {
        id: 5,
        parsedJson: JSON.stringify({
            availability: { initialName: 'AB', bpCompany: '一意BP株式会社', bpCompanyId: null },
            warnings: []
        }),
        extractedText: '',
        fileExt: 'PASTE',
        reviewNote: ''
    };
    const sandbox = baseSandbox(dom, function (opts) {
        if (opts.url === '/api/bp-availability-ingestions/5') {
            opts.success({ code: 200, data: job });
        } else if (opts.url === '/api/bp-availabilities/bp-company-options') {
            optionsCallbacks = opts;
        } else {
            throw new Error('未対応の ajax: ' + opts.url);
        }
    });
    loadModule('bp-availability-ingestion.js', sandbox);
    optionsCallbacks.success({
        code: 200,
        data: [{ id: 21, name: '一意BP株式会社' }, { id: 22, name: '別BP株式会社' }]
    });
    assert.strictEqual(dom.el('#rv-bpCompanyId').selected, '21',
        '一意に一致する場合は従来どおり自動選択すること');
}

async function projectIngestionScenario() {
    const dom = createDom();
    const sent = [];
    let optionsCallbacks = null;
    const job = {
        id: 5,
        parsedJson: JSON.stringify({
            project: { name: '検証案件', customerId: 31 },
            skills: [],
            warnings: []
        }),
        rawText: '',
        sourceType: 'PASTE',
        reviewNote: ''
    };
    const sandbox = baseSandbox(dom, function (opts) {
        if (opts.url === '/api/project-ingestions/5') {
            opts.success({ code: 200, data: job });
        } else if (opts.url === '/api/customers/options') {
            optionsCallbacks = opts;
        } else if (opts.url.endsWith('/review') || opts.url.endsWith('/confirm')) {
            sent.push({ url: opts.url, data: JSON.parse(opts.data) });
            opts.success({ code: 200, data: 99 });
        } else if (opts.url.startsWith('/api/ai/matching/')) {
            opts.success({ code: 200, data: [] });
        } else {
            throw new Error('未対応の ajax: ' + opts.url);
        }
    });
    loadModule('project-ingestion.js', sandbox);

    // 候補読込前: 一時保存・確定とも送信されない（customerId:null で上書きしない）
    dom.handlers['#btn-save-review|click']();
    dom.handlers['#btn-confirm|click']();
    await tick();
    assert.strictEqual(sent.length, 0, '候補読込前は一時保存・確定を送らないこと');

    // 候補読込失敗後も送信されない
    optionsCallbacks.error();
    dom.handlers['#btn-save-review|click']();
    assert.strictEqual(sent.length, 0, '候補読込失敗後は一時保存を送らないこと');

    // 読込完了後は保存済み顧客が復元され、そのまま一時保存できる
    optionsCallbacks.success({ code: 200, data: [{ id: 31, name: '検証顧客' }] });
    assert.strictEqual(dom.el('#rv-customerId').selected, '31');
    dom.handlers['#btn-save-review|click']();
    assert.strictEqual(sent.length, 1);
    assert.strictEqual(sent[0].data.project.customerId, 31);
}

function assetHistoryScenario() {
    const dom = createDom();
    const sandbox = baseSandbox(dom, function (opts) {
        if (opts.url === '/api/assets') {
            opts.success({
                code: 200,
                data: {
                    records: [{
                        id: 1, assetTag: 'AST-001', assetName: '検証端末', category: 'PC',
                        serialNo: 'SN1', status: 'ASSIGNED', location: '東京',
                        purchaseDate: null, purchasePrice: null, note: ''
                    }],
                    total: 1, current: 1, pages: 1
                }
            });
        } else if (opts.url === '/api/assets/1/events') {
            opts.success({
                code: 200,
                data: [
                    {
                        eventTime: '2026-12-01T10:00:00', eventType: 'ASSIGNED',
                        fromStatus: 'IN_STOCK', toStatus: 'ASSIGNED',
                        assigneeType: 'ENGINEER', assigneeId: 123, assigneeName: null,
                        eventSummary: 'ENGINEER#123 へ貸与しました'
                    },
                    {
                        eventTime: '2026-12-02T10:00:00', eventType: 'STATUS_CHANGED',
                        fromStatus: 'IN_STOCK', toStatus: 'ASSIGNED',
                        assigneeType: null, assigneeId: null, assigneeName: null,
                        eventSummary: 'ステータスを変更しました: IN_STOCK -> ASSIGNED'
                    },
                    {
                        eventTime: '2026-12-02T11:00:00', eventType: 'CREATED',
                        fromStatus: null, toStatus: 'IN_STOCK',
                        assigneeType: null, assigneeId: null, assigneeName: null,
                        eventSummary: '資産を新規登録しました（タグ: IT29-PC-LOST, 名称: ASSIGNED端末）'
                    },
                    {
                        eventTime: '2026-12-02T12:00:00', eventType: 'STATUS_CHANGED',
                        fromStatus: 'ASSIGNED', toStatus: 'LOST',
                        assigneeType: null, assigneeId: null, assigneeName: null,
                        eventSummary: 'ステータスを変更しました: ASSIGNED -> LOST (タグ IT29-PC-LOST の確認)'
                    },
                    {
                        eventTime: '2026-12-03T10:00:00', eventType: 'UPDATED',
                        fromStatus: 'UNKNOWN_CODE', toStatus: null,
                        assigneeType: 'USER', assigneeId: 45, assigneeName: '山田太郎',
                        eventSummary: 'USER#45 が更新しました'
                    }
                ]
            });
        } else if (opts.url === '/api/assets/1/assignments') {
            opts.success({ code: 200, data: [] });
        } else {
            throw new Error('未対応の ajax: ' + opts.url);
        }
    });
    loadModule('asset.js', sandbox);

    const historyHandler = dom.handlers['.btn-history|click'];
    assert.ok(historyHandler, '履歴ボタンのハンドラが登録されていること');
    historyHandler.call({ __data: { id: 1, tag: 'AST-001' } });

    const html = dom.el('#historyEventsBody').appended.join('\n');
    assert.ok(!html.includes('ENGINEER#123'), '解決不可の貸与先内部コードを出さないこと: ' + html);
    assert.ok(html.includes('要員（名称不明）'), '貸与先は表示名フォールバックになること');
    assert.ok(!html.includes('IN_STOCK') && !html.includes('ASSIGNED ->') && !html.includes('-> LOST'),
        '状態変更要約の定型部分の内部コードを出さないこと: ' + html);
    assert.ok(html.includes('タグ: IT29-PC-LOST') && html.includes('名称: ASSIGNED端末'),
        '資産番号・名称中の状態コードと同じ綴りは置き換えないこと (#1005): ' + html);
    assert.ok(html.includes('(タグ IT29-PC-LOST の確認)'),
        '理由中の状態コードと同じ綴りは置き換えないこと (#1005): ' + html);
    assert.ok(html.includes('保管中 (貸出可)') && html.includes('貸与中'),
        '状態は表示名になること');
    assert.ok(!html.includes('UNKNOWN_CODE'), '未知ステータスの生値を出さないこと');
    assert.ok(html.includes('その他'), '未知ステータスはフォールバック文言になること');
    assert.ok(html.includes('山田太郎'), '解決できた貸与先名は表示されること');
}

(async function main() {
    await bpIngestionScenario();
    await bpIngestionSingleMatchScenario();
    await projectIngestionScenario();
    assetHistoryScenario();
    console.log('pr322-review-domain-test: OK');
})().catch(function (e) {
    console.error(e);
    process.exit(1);
});
