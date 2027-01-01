// #1612 決算と固定資産の画面を、実物の JS・common.js の SES.i18n・各言語の bundle で動かし、
// 画面へ出す文言に日本語（かな）が残らないことと、key がそのまま出ないことを確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const MODULES = 'src/main/resources/static/js/modules/';
const RES = 'src/main/resources/';
const common = fs.readFileSync(RES + 'static/js/common.js', 'utf8');
const tSource = common.slice(common.indexOf('t: function(key, ...args)') + 3, common.indexOf('        e: function(group, dbValue)')).trim().replace(/,$/, '');

function bundle(name) {
    const map = {};
    fs.readFileSync(RES + name, 'utf8').split('\n').forEach(function (l) {
        const i = l.indexOf('=');
        if (i > 0 && l[0] !== '#') map[l.slice(0, i).trim()] = l.slice(i + 1).trim();
    });
    return map;
}

const line = { accountCode: '1110', accountName: 'Cash', amount: 100 };
const eqs = ['EQ_BS_BALANCE', 'EQ_PL_SCE_NET_INCOME', 'EQ_SCE_BS_EQUITY', 'EQ_PRIOR_CLOSING_EQUALS_OPENING'].map(function (code, i) {
    return { code: code, label: '日本語の式', valid: i % 2 === 0, difference: 5, detail: '日本語の詳細',
        detailCode: i === 3 ? 'PREV_PROVISIONAL' : null, detailAccounts: i === 3 ? ['3130'] : [] };
});
const est = { periodMonths: 12, netTaxableSales: 1, annualizedTaxableSales: 1, taxableSalesRatioPercent: 90, nonTaxableSales: 1,
    estimatedNationalTax: 1, estimatedLocalTax: 1, estimatedTotalTax: 2, fullDeductionEligible: false,
    within500Million: false, atLeast95Percent: false, ineligibleReason: '日本語の理由です。' };
const asset = { id: 1, assetCode: 'FA-1', name: 'PC', assetKind: 'TANGIBLE', status: 'ACTIVE', usefulLifeYears: 4,
    depreciationTreatment: 'NORMAL', depreciationMethod: 'STRAIGHT_LINE', inServiceDate: '2026-04-01', acquisitionCost: 1, currentBookValue: 1 };

function api(eligible, empty) {
    return function (url) {
        const has = function (s) { return url.indexOf(s) >= 0; };
        if (has('/periods?')) return empty === 'periods' ? [] : [{ id: 1, name: 'FY1', status: 'OPEN', startDate: '2026-04-01', endDate: '2027-03-31' }];
        if (has('/accounts?')) return [{ id: 1, code: '2120', name: 'AP', category: 'LIABILITY' }];
        if (has('/checklist')) return { periodStatus: 'OPEN', periodName: 'FY1', startDate: '', endDate: '', taxFilingDeadline: '2027-05-31',
            items: [{ code: 'A', label: 'x', ok: false, level: 'BLOCKER', detail: 'x', linkUrl: '/a' }, { code: 'B', label: 'x', ok: false, level: 'WARN', detail: 'x' }] };
        if (has('/unbilled')) return empty ? [] : [{ invoiceNo: 'I-1', revenueDate: '2027-03-31', total: 1 }];
        if (has('/trial-balance')) return empty ? { rows: [] } : { provisionalOpening: true, rows: [line] };
        if (has('/statements/versions')) return [{ id: 1, versionNo: 1, statementStatus: 'SNAPSHOT' }];
        if (has('/statements/preview')) return { validation: { allValid: eligible, equations: eqs },
            balanceSheet: { currentAssets: [line] }, incomeStatement: { outsourcingDisplaySection: eligible ? 'SGA' : 'COST_OF_SALES', revenueRows: [line] },
            equityChanges: { columns: [{ accountCode: '3130', accountName: 'RE' }],
                rows: ['OPENING', 'ISSUED', 'DIVIDEND', 'NET_INCOME', 'OTHER', 'TOTAL_CHANGE', 'ENDING'].map(function (c) { return { code: c, label: 'その行', values: {}, total: 0 }; }) } };
        if (has('/consumption-tax-summary')) return { estimate: Object.assign({}, est, { fullDeductionEligible: eligible }),
            rows: empty ? [] : ['TAXABLE_SALES', 'SALES_REFUND', 'EXEMPT_EXPORT', 'NON_TAXABLE', 'TAXABLE_PURCHASE', 'PURCHASE_REFUND', 'OUT_OF_SCOPE'].map(function (c) {
                return { taxCategory: c, taxCode: 'T', taxCodeName: 'T', taxRate: 0.1, deductibleRatio: 1, bookOnlyException: true }; }) };
        if (has('/carry-forward')) return empty ? null : { provisional: eligible, executedAt: '2027-04-01T00:00:00', closingEntryId: 1, statementId: 1 };
        if (has('/m-assets')) return [];
        if (has('/depreciation/history')) return empty ? [] : [{ runScope: 'YEAR_END', status: 'DRAFT', draftId: 1 }, { runScope: 'MONTHLY', status: 'POSTED', entryId: 1 }, { runScope: 'DISPOSAL', status: 'REVERSED' }];
        if (has('/reconcile')) return { allMatched: eligible, rows: empty ? [] : [{ matched: true }, { matched: false }] };
        if (has('/beppyo16')) return { periodName: 'FY1', groups: ['16_1_SL', '16_2_DB', '16_6_DEF', '16_7_SME', '16_8_LUMP'].map(function (k) { return { groupKey: k, groupLabel: '別表の名前' }; }) };
        if (has('/deferrals')) return empty ? [] : [0, 1].map(function (f) {
            return { id: 1, name: 'D', shortTermExpenseFlag: f, status: 'ACTIVE', consistencyWarningNote: '前回と異なります', lines: [{ status: 'DRAFT', draftId: 1 }, { status: 'POSTED', entryId: 1 }] }; });
        if (has('/evaluate-treatments')) return { smeWithinTerm: true, options: [
            { treatmentCode: 'EXPENSE', eligible: true }, { treatmentCode: 'LUMP_SUM_3Y', eligible: true }, { treatmentCode: 'SME_IMMEDIATE', eligible: eligible },
            { treatmentCode: 'NORMAL', eligible: true, recommendedMethod: eligible ? 'STRAIGHT_LINE' : 'DECLINING_BALANCE_200' }].map(function (o) { return Object.assign({ label: 'ラベル', note: 'メモ' }, o); }) };
        if (has('/depreciation/preview')) return empty ? [] : [Object.assign({ fixedAssetId: 1, treatment: 'NORMAL', method: 'ARBITRARY', revisedRateApplied: true }, asset), { treatment: 'EXPENSE', method: 'IMMEDIATE' }];
        if (has('/fixed-assets?')) return empty ? [] : ['ACTIVE', 'FULLY_DEPRECIATED', 'SOLD', 'RETIRED'].map(function (s) { return Object.assign({}, asset, { status: s }); });
        return { id: 7, versionNo: 2, createdCount: 1, skippedCount: 2, disposalDraftId: 3 };
    };
}

function run(file, messages, eligible, empty) {
    const out = [];
    const clicks = [];
    const add = function (v) { if (typeof v === 'string') out.push(v); };
    const sync = function (v) {
        return { then: function (f) { f(v); return sync(v); }, done: function (f) { f(v); return this; }, fail: function () { return this; } };
    };
    const $ = function (arg) {
        if (typeof arg === 'function') { arg(); return null; }
        const el = {};
        ['empty', 'addClass', 'removeClass', 'toggleClass', 'prop', 'attr', 'trigger', 'each', 'find', 'closest', 'data', 'toggle'].forEach(function (n) { el[n] = function () { return el; }; });
        el.data = function () { return 1; };
        el.is = function () { return true; };
        el.val = function (v) { return arguments.length ? el : arg === '#yeVersionSelect' ? '' : '1'; };
        ['html', 'text', 'append'].forEach(function (n) { el[n] = function (v) { add(v); return el; }; });
        el.on = function (ev, sel, fn) { const f = typeof sel === 'function' ? sel : fn; if (ev === 'click') clicks.push(f); return el; };
        return el;
    };
    $.when = function () { const a = [].slice.call(arguments).map(function (p) { let r; p.then(function (v) { r = v; }); return r; });
        return { done: function (f) { f.apply(null, a); return { fail: function () {} }; } }; };
    const get = api(eligible, empty);
    const sandbox = { console: console, $: $, encodeURIComponent: encodeURIComponent,
        document: { getElementById: function () { return {}; }, addEventListener: function () {}, body: { dataset: {} } } };
    sandbox.window = sandbox;
    sandbox.location = {};
    sandbox.SES_MESSAGES = messages;
    sandbox.bootstrap = { Modal: function () { this.show = function () {}; } };
    sandbox.bootstrap.Modal.getInstance = function () { return { hide: function () {} }; };
    sandbox.Swal = { fire: function (o) { Object.keys(o).forEach(function (k) { if (k !== 'icon') add(o[k]); }); return sync({ isConfirmed: true }); } };
    vm.createContext(sandbox);
    vm.runInContext('var SES = { i18n: { t: ' + tSource + ' } };', sandbox);
    // label は手写しせず実物の gl-common.js から取る（表示名の key・初期値が画面とずれないように）
    vm.runInContext(fs.readFileSync(MODULES + 'gl-common.js', 'utf8'), sandbox);
    const real = sandbox.GL;
    const realLabel = real.label;
    sandbox.GL = { api: function (u) { return sync(get(u)); }, esc: function (v) { return v === null || v === undefined ? '' : String(v); }, yen: function (v) { return String(v || 0); },
        notifyError: function () {}, notifyOk: add, notifyWarn: add, today: function () { return '2026-04-01'; }, currentMonth: function () { return '2026-04'; },
        loadLegalEntities: function (s, f) { return sync(1); },
        requireEntityId: function (entityId) { return !!entityId; }, label: realLabel,
        periodLabel: real.periodLabel, noPeriodOption: real.noPeriodOption, noticeHtml: real.noticeHtml, taxCodeLabel: real.taxCodeLabel,
        // #1676: gl-common.js の GL.entryLink と同じ作法（仕訳詳細へのリンク、表示文言は呼出側の言語）。
        entryLink: function (id, label, entityId) { return '<a href="/general-ledger/entries?entryId=' + id + (entityId ? '&legalEntityId=' + entityId : '') + '">' + this.esc(label) + '</a>'; } };
    vm.runInContext(fs.readFileSync(MODULES + file, 'utf8'), sandbox);
    clicks.forEach(function (f) { f.call({}); });
    return out;
}

const KANA = /[ぁ-んァ-ヶ]/;
const KANJI = /[一-龠]/;
['messages_en.properties', 'messages_zh_CN.properties', 'messages_ko.properties', 'messages.properties'].forEach(function (name) {
    const messages = bundle(name);
    ['gl-year-end.js', 'gl-fixed-assets.js'].forEach(function (file) {
        [[true, false], [false, false], [true, true], [false, 'periods']].forEach(function (c) {
            const out = run(file, messages, c[0], c[1]);
            assert.ok(out.length >= 1, file + ': 何も描かれていない');
            out.forEach(function (text) {
                assert.ok(!/gl\.(ye|fa|js)\.[A-Za-z]/.test(text), name + ' ' + file + ': key がそのまま出ている: ' + text);
                assert.ok(!/\{\d\}/.test(text), name + ' ' + file + ': 値が入っていない: ' + text);
                assert.ok(!/\b(OPEN|SNAPSHOT)\b/.test(text), name + ' ' + file + ': 内部の記号が出ている: ' + text);
                if (name !== 'messages.properties') assert.ok(!KANA.test(text), name + ' ' + file + ': 日本語が残っている: ' + text);
                if (/_(en|ko)\./.test(name)) assert.ok(!KANJI.test(text), name + ' ' + file + ': 漢字が残っている: ' + text);
            });
        });
    });
});
console.log('OK');
