// PR #1680 review 中3: 請求書からの逆リンクは売上計上（INVOICE）の仕訳を開き、
// BP支払は計上と支払を種類で区別できることを、実物の gl-entries.js で確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const sandbox = { console: console };
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/gl-entries.js', 'utf8'), sandbox);
const GLEntries = sandbox.window.GLEntries;
assert.ok(GLEntries, 'GLEntries が公開されていること');

function entry(id, sourceType, extra) {
    return Object.assign({
        id: id, entryNumber: id, sourceType: sourceType,
        entryType: 'NORMAL', reversed: false, sourceEvent: null
    }, extra || {});
}

// 入金・返還・振替が計上より後にあっても計上を開く
const invoiceList = [
    entry(1, 'INVOICE'),
    entry(2, 'INVOICE_PAYMENT'),
    entry(3, 'INVOICE_RETURN'),
    entry(4, 'INVOICE_PAYMENT_TRANSFER')
];
assert.strictEqual(GLEntries.pickInvoiceEntry(invoiceList).id, 1);

// 計上が取消され訂正で作り直されたら、取消されていない最新の計上を開く
const corrected = [
    entry(1, 'INVOICE', { reversed: true }),
    entry(2, 'INVOICE', { entryType: 'REVERSAL' }),
    entry(3, 'INVOICE', { entryType: 'CORRECTION' }),
    entry(4, 'INVOICE_PAYMENT')
];
assert.strictEqual(GLEntries.pickInvoiceEntry(corrected).id, 3);

// 計上が無い（返還請求書だけ等）ときは取消されていない最新の仕訳に落とす
assert.strictEqual(GLEntries.pickInvoiceEntry([entry(5, 'INVOICE_RETURN')]).id, 5);
assert.strictEqual(GLEntries.pickInvoiceEntry([]), null);
assert.strictEqual(GLEntries.pickInvoiceEntry(null), null);

// BP支払は計上と支払を sourceEvent で区別する（選択一覧の表示名の元）
assert.strictEqual(
    GLEntries.sourceEntryKind(entry(6, 'BP_PAYMENT', { sourceEvent: 'BP_PAYMENT_ACCRUED' })), 'BP_ACCRUED');
assert.strictEqual(
    GLEntries.sourceEntryKind(entry(7, 'BP_PAYMENT', { sourceEvent: 'BP_PAYMENT_PAID' })), 'BP_PAID');
assert.strictEqual(
    GLEntries.sourceEntryKind(entry(8, 'BP_PAYMENT', { entryType: 'REVERSAL', sourceEvent: 'BP_PAYMENT_PAID' })),
    'REVERSAL');
assert.strictEqual(GLEntries.sourceEntryKind(entry(9, 'INVOICE_PAYMENT')), 'INVOICE_PAYMENT');

// 逆リンクの開き方: 請求書は計上を選び、BP支払・入金の複数件は選択一覧を出す
const src = fs.readFileSync('src/main/resources/static/js/modules/gl-entries.js', 'utf8');
assert.ok(src.indexOf('pickInvoiceEntry(list)') >= 0, '請求書は pickInvoiceEntry で開くこと');
assert.ok(src.indexOf('chooseSourceEntry(list)') >= 0, '複数件は選択一覧を出すこと');
assert.ok(src.indexOf('list[list.length - 1].id') < 0, '最新の1件を無条件に開かないこと');
assert.ok(src.indexOf('relatedSourceEntries') >= 0, '詳細から他の仕訳へ辿れること');

console.log('gl-source-entry-pick-test OK');
