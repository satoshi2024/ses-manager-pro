// #1657 会計の設定・仕訳の種別・取込日時で内部の値がそのまま出ないことを、
// 実物の bundle（4言語）と gl-common.js で確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

function bundle(name) {
    const map = {};
    fs.readFileSync('src/main/resources/' + name, 'utf8').split('\n').forEach(function (l) {
        const i = l.indexOf('=');
        if (i > 0 && l[0] !== '#') map[l.slice(0, i).trim()] = l.slice(i + 1).trim();
    });
    return map;
}

const VALUES = {
    taxPayerType: ['TAXABLE', 'EXEMPT'],
    taxAccountingMethod: ['EXCLUSIVE', 'INCLUSIVE'],
    taxRoundingMode: ['DOWN', 'HALF_UP', 'UP'],
    periodStatus: ['OPEN', 'CLOSED', 'FINALIZED'],
    accountCategory: ['ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE'],
    displaySection: ['CURRENT_ASSET', 'FIXED_ASSET', 'DEFERRED_ASSET', 'CURRENT_LIABILITY',
        'FIXED_LIABILITY', 'EQUITY', 'REVENUE', 'COST_OF_SALES', 'SGA', 'NON_OPERATING_INCOME',
        'NON_OPERATING_EXPENSE', 'EXTRAORDINARY_INCOME', 'EXTRAORDINARY_EXPENSE', 'INCOME_TAX'],
    normalBalance: ['DEBIT', 'CREDIT'],
    subledgerType: ['NONE', 'PARTNER', 'BANK_ACCOUNT', 'EMPLOYEE', 'FIXED_ASSET'],
    entryType: ['NORMAL', 'OPENING', 'CLOSING_ADJ', 'CARRY_FORWARD', 'REVERSAL', 'CORRECTION'],
    bankDirection: ['DEPOSIT', 'WITHDRAWAL', 'BOTH'],
    sourceType: ['MANUAL', 'INVOICE', 'INVOICE_PAYMENT', 'INVOICE_RETURN', 'INVOICE_PAYMENT_TRANSFER',
        'BP_PAYMENT', 'EXPENSE_REQUEST', 'BANK_STATEMENT_LINE', 'YEAR_END_TAX_SETTLEMENT',
        'YEAR_END_INCOME_TAX', 'DIVIDEND', 'FIXED_ASSET_DEPRECIATION', 'FIXED_ASSET_DISPOSAL',
        'DEFERRAL_TRANSFER', 'ACCOUNT', 'RECURRING_TEMPLATE', 'TRANSFER', 'GL_ENTRY'],
    pendingStatus: ['PENDING', 'RESOLVED', 'IGNORED'],
    fixedAssetStatus: ['ACTIVE', 'FULLY_DEPRECIATED', 'SOLD', 'RETIRED'],
    deferralStatus: ['ACTIVE', 'COMPLETED', 'CANCELLED'],
    deferralLineStatus: ['PLANNED', 'DRAFT', 'POSTED', 'SKIPPED'],
    postingEventType: ['INVOICE_SENT', 'INVOICE_RETURN_SENT', 'INVOICE_PAYMENT_RECEIVED',
        'BP_PAYMENT_ACCRUED', 'BP_PAYMENT_PAID', 'EXPENSE_APPROVED', 'EXPENSE_PAID', 'BANK_STATEMENT_LINE'],
    closingEventType: ['MONTH_CLOSE', 'MONTH_REOPEN', 'PERIOD_FINALIZE', 'PERIOD_REOPEN', 'TAX_FILED_RECORD'],
    etaxRowKind: ['1', '2', 'T']
};

function loadGl(messages) {
    const sandbox = {
        console: console,
        alert: function () {},
        document: { addEventListener: function () {}, body: { dataset: {} } },
        $: function () { return { length: 0 }; },
        SES: { i18n: { t: function (key, fallback) {
            return Object.prototype.hasOwnProperty.call(messages, key) ? messages[key] : fallback;
        } } }
    };
    sandbox.window = sandbox;
    sandbox.window.sessionStorage = { getItem: function () { return null; }, setItem: function () {} };
    vm.createContext(sandbox);
    vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/gl-common.js', 'utf8'), sandbox);
    return sandbox.window.GL;
}

['messages.properties', 'messages_en.properties', 'messages_zh_CN.properties', 'messages_ko.properties']
    .forEach(function (name) {
        const GL = loadGl(bundle(name));
        Object.keys(VALUES).forEach(function (group) {
            VALUES[group].forEach(function (value) {
                const shown = GL.label(group, value);
                assert.ok(shown && shown !== value,
                    name + ' ' + group + '.' + value + ' が内部の値のまま出ないこと: ' + shown);
                assert.ok(shown.indexOf('gl.label.') !== 0 && shown.indexOf('gl.setting.') !== 0,
                    name + ' ' + group + '.' + value + ' で key がそのまま出ないこと: ' + shown);
            });
        });
    });

const GL = loadGl(bundle('messages.properties'));
assert.strictEqual(GL.label('entryType', 'NORMAL'), '通常');
assert.strictEqual(GL.label('periodStatus', 'OPEN'), '未確定');
assert.strictEqual(GL.label('accountCategory', 'ASSET'), '資産');
assert.strictEqual(GL.label('displaySection', 'CURRENT_ASSET'), '流動資産');
assert.strictEqual(GL.label('entryType', 'UNKNOWN_VALUE'), 'UNKNOWN_VALUE');
assert.strictEqual(GL.label('entryType', ''), '');
assert.strictEqual(GL.dateTime('2027-01-05T10:22:19.916'), '2027-01-05 10:22:19');
assert.strictEqual(GL.dateTime(''), '');
assert.strictEqual(GL.dateTime(null), '');

// 選択肢（テンプレート）も内部の値をそのまま出さない
['settings.html', 'entries.html'].forEach(function (name) {
    const html = fs.readFileSync('src/main/resources/templates/general-ledger/' + name, 'utf8');
    assert.ok(!/<option value="[A-Z_]+">[A-Z_]+<\/option>/.test(html),
        name + ' の選択肢に内部の値がそのまま残っていないこと');
});

// 画面JSに内部の値をそのまま出す箇所が残っていないこと（PR #1680 review 低3の横掃）
const rawPatterns = [
    ['gl-bank-statements.js', /GL\.esc\(r\.direction\)|GL\.esc\(g\.side\)|c\.label \|\| c\.type/],
    ['gl-entries.js', /GL\.esc\(p\.sourceType\)|GL\.esc\(p\.status\)/],
    ['gl-fixed-assets.js', /GL\.esc\(s\.status\)|GL\.esc\(l\.status\)/],
    ['gl-settings.js', /GL\.esc\(r\.eventType\)/],
    ['gl-closing.js', /GL\.esc\(ev\.eventType\)|GL\.esc\(ev\.fromStatus|GL\.esc\(ev\.toStatus\)/],
    // #1698 横掃: 期の選択肢の状態・freee比較の区分バッジ・e-Tax行区分
    ['gl-switch.js', /\[' \+ p\.status \+ '\]/],
    ['gl-year-end.js', /\[' \+ p\.status \+ '\]/],
    ['gl-comparison.js', /GL\.esc\(u\.reportType\)/],
    ['gl-etax.js', /GL\.esc\(r\.kind\)/]
];
rawPatterns.forEach(function (pair) {
    const src = fs.readFileSync('src/main/resources/static/js/modules/' + pair[0], 'utf8');
    assert.ok(!pair[1].test(src), pair[0] + ' に内部の値の生表示が残っていないこと');
});

// #1698: 仕訳帳PDF・CSVの種別／補助区分も内部の値のまま出さない
const bookService = fs.readFileSync(
    'src/main/java/com/ses/service/gl/impl/GlBookServiceImpl.java', 'utf8');
assert.ok(bookService.indexOf('entryTypeLabel(e.getEntryType())') >= 0,
    '仕訳帳PDF・CSVで種別を表示名にすること');
assert.ok(bookService.indexOf('subledgerTypeLabel(l.getSubledgerType())') >= 0,
    '仕訳帳CSVで補助区分を表示名にすること');
assert.ok(bookService.indexOf('i == 0 ? e.getEntryType()') < 0,
    '仕訳帳PDFに種別の生表示が残っていないこと');
['通常', '開始残高', '決算整理', '損益振替', '取消', '訂正'].forEach(function (label) {
    assert.ok(bookService.indexOf('-> \'' + label + '\'') >= 0 || bookService.indexOf('-> "' + label + '"') >= 0,
        '種別の表示名 ' + label + ' があること');
});

console.log('gl-internal-value-labels-test OK');
