'use strict';
// #1720 #1724〜#1728: 会計の画面を実物の JS・bundle で動かし、内部の記号が出ないこと、
// 前提が無いときに押せないこと・誤った依頼を送らないことを確かめる。
const assert = require('assert');
const fs = require('fs');
const vm = require('vm');
const RES = 'src/main/resources/';
const MODULES = RES + 'static/js/modules/';
const KANA = /[\u3040-\u30ff]/;

function bundle(name) {
    const map = {};
    fs.readFileSync(RES + name, 'utf8').split('\n').forEach(l => {
        const i = l.indexOf('=');
        if (i > 0 && l[0] !== '#') map[l.slice(0, i).trim()] = l.slice(i + 1).trim();
    });
    return map;
}
const BUNDLES = { ja: bundle('messages.properties'), en: bundle('messages_en.properties'), ko: bundle('messages_ko.properties'), zh: bundle('messages_zh_CN.properties') };

// 会計の画面JSにある message key は、変数に入れて使うものも含めて4言語にあること
fs.readdirSync(MODULES).filter(f => /^gl-.*\.js$/.test(f)).forEach(file => {
    const source = fs.readFileSync(MODULES + file, 'utf8');
    for (const m of source.matchAll(/'((?:gl|bpCompany)\.[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)'/g)) {
        Object.keys(BUNDLES).forEach(lang => assert.ok(BUNDLES[lang][m[1]], `${file}: ${lang} に ${m[1]} が無い`));
        ['en', 'ko', 'zh'].forEach(lang => assert.ok(!KANA.test(BUNDLES[lang][m[1]]), `${lang} ${m[1]} に日本語が残る`));
    }
});

/** 同期で解決する Promise 風（then の戻りが次へ渡る）。 */
function sync(v) {
    if (v && v.isSync) return v;
    const p = { isSync: true, then(f) { const r = f(v); return r && r.isSync ? r : sync(r); }, done(f) { f(v); return p; }, fail() { return p; }, catch() { return p; }, always(f) { f(); return p; }, resolve() { return p; }, promise() { return p; } };
    return p;
}

function load(files, lang, answers, menus, values) {
    const nodes = {}, calls = [], delegated = {}, out = [];
    function make(key) {
        const n = { key, _html: '', _text: '', props: {}, classes: new Set(), handlers: {}, length: 1, rows: [], kids: {} };
        const many = fn => { if (key.includes(',')) key.split(',').forEach(k => fn(el(k.trim()))); };
        Object.assign(n, {
            val(v) { if (v === undefined) return values && key in values ? values[key] : (n._val == null ? '' : n._val); n._val = v; return n; },
            html(v) { if (v === undefined) return n._html; n._html = v; out.push(v); return n; },
            text(v) { if (v === undefined) return n._text; n._text = v; out.push(v); return n; },
            append(v) { if (typeof v === 'string') { n._html += v; out.push(v); } else n.rows.push(v); return n; },
            empty() { n._html = ''; n._text = ''; n.rows = []; return n; },
            prop(k, v) { if (v === undefined) return n.props[k]; n.props[k] = v; many(x => x.prop(k, v)); return n; },
            attr(k, v) { if (v === undefined) return n.props[k]; n.props[k] = v; return n; },
            toggleClass(c, on) { c.split(' ').forEach(x => on ? n.classes.add(x) : n.classes.delete(x)); return n; },
            addClass(c) { return n.toggleClass(c, true); }, removeClass(c) { return n.toggleClass(c, false); },
            on(ev, a, b) { if (b) delegated[ev + ' ' + a] = b; else ev.split(' ').forEach(e => { n.handlers[e] = a; }); return n; },
            find(s) { return n.kids[s] || (n.kids[s] = make(key + ' ' + s)); },
            each(f) { (key === '#enLinesBody tr' ? el('#enLinesBody').rows : n.rows).forEach((r, i) => f.call(r, i, r)); return n; },
            is() { return false; }, filter() { return make('filtered'); }, trigger() { return n; }, off() { return n; }, hide() { return n; },
            show() { return n; }, remove() { return n; }, closest() { return n; }, data() { return undefined; }, parent() { return n; }, hasClass() { return false; }
        });
        n[0] = n;
        return n;
    }
    const el = k => nodes[k] || (nodes[k] = make(k));
    const $ = arg => typeof arg === 'function' ? arg() : typeof arg === 'string' ? (arg[0] === '<' ? make('new') : el(arg)) : arg && arg.on ? arg : make('doc');
    $.Deferred = () => sync(undefined);
    $.when = (...a) => { const vals = a.map(p => { let r; p.then(v => { r = v; }); return r; }); return { done(f) { f(...vals); return sync(); }, then(f) { f(...vals); return sync(); }, fail() { return this; } }; };
    const messages = BUNDLES[lang];
    const t = (key, args, fallback) => {
        const list = Array.isArray(args) ? args : [];
        const text = messages[key] || fallback || (typeof args === 'string' ? args : key);
        return text.replace(/\{(\d+)\}/g, (m, i) => i in list ? list[i] : m);
    };
    const sandbox = { console, $, URLSearchParams, encodeURIComponent, setTimeout,
        document: { getElementById: () => ({}), addEventListener() {}, body: { dataset: {} } },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } },
        SES: { i18n: { t }, autocomplete: { attach() {} }, menu: { can: k => menus.includes(k) } } };
    sandbox.window = sandbox;
    sandbox.location = { search: '' };
    sandbox.sessionStorage = { getItem: () => null, setItem() {} };
    sandbox.addEventListener = () => {};
    vm.createContext(sandbox);
    vm.runInContext(fs.readFileSync(MODULES + 'gl-common.js', 'utf8'), sandbox);
    sandbox.GL.api = (url, o) => { calls.push(url); return sync(answers(url, o)); };
    sandbox.GL.loadLegalEntities = () => sync(1);
    sandbox.GL.currentEntityId = () => 1;
    sandbox.GL.notifyError = e => { throw e instanceof Error ? e : new Error(JSON.stringify(e)); };
    files.forEach(f => vm.runInContext(fs.readFileSync(MODULES + f, 'utf8'), sandbox, { filename: f }));
    return { el, calls, out, sandbox, delegated };
}
const ALL = ['general-ledger', 'system-config', 'monthly-closing', 'invoice'];
const PERIOD = { id: 1, name: 'P1', status: 'OPEN', startDate: '2026-04-01', endDate: '2027-03-31' };

// #1720/#1724 仕訳: 下書きのボタンとページ送りが選んだ言語で出る。未入力は赤にせず、確定できない理由を出す
['en', 'ko', 'zh', 'ja'].forEach(lang => {
    const page = load(['gl-entries.js'], lang, url => {
        if (url.includes('/drafts?')) return [{ id: 1, transactionDate: '2027-01-01', entryType: 'NORMAL', summary: 's', totalDebit: 1, totalCredit: 1, difference: 0 }];
        if (url.includes('/journal')) return { items: [{ id: 1, entryNumber: 1, entryType: 'NORMAL', summary: 's' }], total: 60, page: 1, size: 50 };
        if (url.includes('/tax-codes')) return [{ code: 'SALE_10', name: 'Tax name' }];
        return [];
    }, ALL);
    if (lang !== 'ja') page.out.forEach(x => assert.ok(!KANA.test(x) && !/[編確削前次]/.test(lang === 'zh' ? '' : x), `${lang}: 日本語が残る: ${x}`));
    page.el('#btnNewEntry').handlers.click();
    const rows = page.el('#enLinesBody').rows;
    assert.strictEqual(rows.length, 2);
    assert.ok(rows[0]._html.includes('Tax name (SALE_10)'), '税区分は名前を先に出す');
    const ids = rows.flatMap(r => [...r._html.matchAll(/ id="([^"]+)"/g)].map(m => m[1]));
    assert.strictEqual(new Set(ids).size, ids.length, '明細の id は重ならない');
    rows.forEach(r => [...r._html.matchAll(/<(?:input(?! type="hidden")|select)[^>]*>/g)].forEach(m => assert.ok(/ name="/.test(m[0]), 'name が無い: ' + m[0])));
    const diff = page.el('#enDiffWrap');
    assert.ok(!diff.classes.has('text-danger') && !diff.classes.has('text-success'), '未入力は色を付けない');
    assert.ok(page.el('#enPostHint')._text, '確定できない理由を出す');
    rows[0].find('.ln-side').val('DEBIT'); rows[0].find('.ln-amount').val('100');
    rows[1].find('.ln-side').val('CREDIT'); rows[1].find('.ln-amount').val('90');
    page.delegated['input change .ln-side, .ln-amount']();
    assert.ok(diff.classes.has('text-danger') && page.el('#btnPostEntry').props.disabled);
    rows[1].find('.ln-amount').val('100');
    page.delegated['input change .ln-side, .ln-amount']();
    assert.ok(diff.classes.has('text-success') && !page.el('#btnPostEntry').props.disabled && page.el('#enPostHint')._text === '');
});
(function badges() {
    const GL = load([], 'ja', () => [], ALL).sandbox.GL;
    assert.strictEqual(GL.entryBadges({ entryType: 'OPENING' }, true), '', '種別を出した横に同じ印を重ねない');
    assert.ok(GL.entryBadges({ entryType: 'OPENING' }).includes('badge'));
    assert.strictEqual(GL.periodLabel(PERIOD), 'P1 [未確定] (2026-04-01〜2027-03-31)');
    assert.ok(!load([], 'ja', () => [], []).sandbox.GL.noticeHtml('x', 'system-config', '/a', 'gl.link.settings', 'y').includes('<a'), '開けない利用者にはリンクを出さない');
})();

// #1727 口座が無いとき: null の依頼を送らず、操作を押せず、登録先を案内する
(function bank() {
    const page = load(['gl-bank-statements.js'], 'ja', () => [], ALL);
    assert.ok(!page.calls.some(u => /bankAccountId=(null|undefined|NaN|&|$)/.test(u)), page.calls.join('\n'));
    ['#btnSaveBankSetting', '#btnBankPreview', '#btnBankReconcile', '#btnAddBankRule'].forEach(b => assert.strictEqual(page.el(b).props.disabled, true, b));
    assert.ok(page.el('#glBankAccountSummary')._html.includes('/system-config/issuer-profile'));
    ['#glBankPreviewBody', '#glBankLinesBody', '#glBankImportsBody'].forEach(b => assert.ok(page.el(b)._html.includes('colspan'), b + ' の空表示'));
})();

// #1856 / #1858 入金の対応づけ: 上限を超える差は手数料の初期値にせず、候補が 2 つ以上なら分ける操作を出す
(function deposit() {
    const invoice = (id, amount) => ({ type: 'INVOICE', targetId: id, label: 'INV-' + id, amount, amountMatch: false });
    const line = (lineId, candidates) => ({ lineId, txDate: '2026-09-10', direction: 'DEPOSIT', amount: 2255000, status: 'UNPROCESSED', candidates });
    const page = load(['gl-bank-statements.js'], 'ja', url => url.includes('/accounts?legalEntityId=') && url.includes('bank-statements')
        ? [{ bankAccountId: 1, bankName: 'B', feeLimit: 1000 }]
        : url.includes('/lines?') ? [line(1, [invoice(10, 660000), invoice(11, 1595000)]), line(2, [invoice(12, 2255440)])] : [], ALL, { '#glBankAccountSelect': '1' });
    const html = page.el('#glBankLinesBody')._html;
    assert.strictEqual((html.match(/class="form-check-input me-1 bank-split-check"/g) || []).length, 2, html);
    assert.ok(/btn-match-split" data-line="1"/.test(html) && !/btn-match-split" data-line="2"/.test(html));
    const fees = [];
    page.sandbox.Swal = { fire: o => { fees.push(o.inputValue); return sync({ isConfirmed: false }); } };
    const press = (balance, paid) => page.delegated['click .btn-match-invoice'].call({ on: true, data: k => ({ line: 1, invoice: 9, balance, 'line-amount': paid })[k] });
    press(2255440, 2255000); press(500000, 200000); press(100, 200);
    assert.deepStrictEqual(fees, [440, 0, 0]);
})();

// #1727 月の締め: 止める理由がある月は押せない。業務売掛の差だけなら理由付きで締められる
(function closing() {
    const month = (workMonth, codes) => ({ workMonth, glStatus: 'OPEN', blockers: codes.map(code => ({ code, message: code })), warnings: [] });
    const page = load(['gl-closing.js'], 'ja', url => url.includes('/periods?') ? [PERIOD]
        : url.includes('/period-months') ? [month('2026-04', ['BUSINESS_NOT_CLOSED']), month('2026-05', ['BUSINESS_AR_MISMATCH']), month('2026-06', []),
            month('2026-07', ['BANK_BALANCE_MISMATCH']), month('2026-08', ['BUSINESS_AR_MISMATCH', 'BANK_BALANCE_MISMATCH']), month('2026-09', ['BANK_BALANCE_MISMATCH', 'DRAFTS_REMAIN'])] : [], ALL);
    const buttons = [...page.el('#glClosingMonthsBody')._html.matchAll(/<button[^>]*data-month="([^"]+)"[^>]*>/g)];
    assert.deepStrictEqual(buttons.map(b => / disabled/.test(b[0])), [true, false, false, false, false, true]);
    // #1859: 差が 2 種類ある時は理由の欄を 2 つ出し、両方を送る
    let dialog = null;
    page.sandbox.Swal = { fire: o => { dialog = o; return sync({ isConfirmed: false }); }, showValidationMessage() {} };
    page.delegated['click .btn-close-month'].call({ on: true, data: () => '2026-08' });
    assert.ok(dialog.html.includes('glCloseArReason') && dialog.html.includes('glCloseBankReason'), dialog.html);
    assert.strictEqual(dialog.preConfirm(), false, '理由が空なら進めない');
    page.el('#glCloseArReason').val('a');
    page.el('#glCloseBankReason').val('b');
    assert.deepStrictEqual({ ...dialog.preConfirm() }, { ar: 'a', bank: 'b' });
    assert.ok(page.el('#glClosingMonthsBody')._html.includes('href="/monthly-closing"'));
    const none = load(['gl-closing.js'], 'ja', () => [], ALL);
    assert.ok(none.el('#btnReopenPeriod').props.disabled && none.el('#glPeriodSummary')._html.includes('/general-ledger/settings'));
})();

// #1728 マスタ履歴・自動仕訳規則: 内部の項目名・値を出さず、科目は名前で選べる
['ja', 'en', 'ko', 'zh'].forEach(lang => {
    const after = { tenantId: 'default', code: '1120', name: 'x', category: 'ASSET', displaySection: 'CURRENT_ASSET', normalBalance: 'DEBIT', subledgerType: 'NONE',
        etaxAccountCode: 'A', eltReportFlag: 1, depreciationTreatment: 'NORMAL', depreciationMethod: 'DECLINING_BALANCE_200', acquisitionCost: 250000, status: 'ACTIVE' };
    const page = load(['gl-settings.js'], lang, url => {
        if (url.includes('/master-history')) return [{ operation: 'INIT', masterType: 'FIXED_ASSET', afterJson: JSON.stringify(after) }];
        if (url.includes('/posting-rules')) return [{ ruleCode: 'R1', name: 'rule', debitAccountCode: '1130', creditAccountCode: '9999', taxCode: 'SALE_10', eventType: 'INVOICE_SENT' }];
        if (url.includes('/accounts?')) return [{ id: 1, code: '1130', name: 'Receivable', enabled: 1 }, { id: 2, code: '1140', name: 'Old', enabled: 0 }];
        if (url.includes('/tax-codes')) return [{ code: 'SALE_10', name: 'Tax name' }];
        if (url.includes('/settings/current')) return null;
        if (url.includes('/meta')) return {};
        return [];
    }, ALL);
    const history = page.el('#glHistoryBody')._html;
    assert.ok(history.includes('<details>') && history.includes('250,000'), history);
    ['INIT', 'tenantId', 'displaySection', 'CURRENT_ASSET', 'eltReportFlag', 'DECLINING_BALANCE_200', 'ACTIVE', 'etaxAccountCode'].forEach(w => assert.ok(!history.includes(w), `${lang}: ${w} が残る: ${history}`));
    const rules = page.el('#glPostingRuleBody')._html;
    assert.ok(rules.includes('<option value="1130" selected>1130 Receivable') && rules.includes('<option value="9999" selected>9999'), '使用中の科目を残す: ' + rules);
    assert.ok(!rules.includes('value="1140"') && rules.includes('Tax name (SALE_10)'));
});

// #1728 切り替え: 経費の連携先の内部値を出さない
(function provider() {
    const page = load(['gl-switch.js'], 'ja', () => [], ALL);
    const text = page.sandbox.GLSwitch.detailText({ detailParts: [{ key: 'gl.switch.detail.expenseProvider', params: ['mock'] }] });
    assert.ok(text.includes('送信しない') && !/mock|ledger/.test(text), text);
    assert.ok(page.el('#switchStatusBanner')._html.includes('/general-ledger/settings'));
})();

// #1728 freee比較: 未取込の区分には差額も赤字も出さない
(function comparison() {
    const amounts = v => ({ opening: v, debit: v, credit: v, closing: v });
    const row = (category, id) => ({ glAccountId: id, glAccountCode: String(id), glAccountName: 'a', category, hasDiff: true, local: amounts(5), freee: amounts(0), diff: amounts(5) });
    const html = (imported, types) => load(['gl-comparison.js'], 'ja', url => url.includes('/comparison?')
        ? { status: 'INCOMPLETE', snapshotImported: imported, snapshotTypes: types, rows: [row('ASSET', 1), row('REVENUE', 2)] } : [], ALL).el('#cmpBody')._html;
    assert.ok(!/text-danger|table-warning/.test(html(false, [])), '未取込は差額を出さない');
    const half = html(true, [{ reportType: 'BS', rowCount: 1, fetchedAt: '2027-01-01T00:00:00', upToDate: true }]);
    assert.strictEqual((half.match(/table-warning/g) || []).length, 1, '取り込んだ区分だけ差を出す');
})();
console.log('issue1720-1728 OK');
