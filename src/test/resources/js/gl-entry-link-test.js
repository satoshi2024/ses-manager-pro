// #1676 帳簿・一覧の行から確定仕訳の詳細へ移れること、元の業務データへの
// リンクは開けるメニューを持つ利用者にだけ出すことを確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const MODULES = 'src/main/resources/static/js/modules/';
// 縦積みの見出し（#1907）: 合計の行は先頭が4列にまたがるので、後ろの金額は借方・貸方・残高になる
function cell(span) {
    const attrs = span ? { colspan: String(span) } : {};
    return {
        attrs: attrs,
        hasAttribute: function (k) { return k in attrs; },
        getAttribute: function (k) { return k in attrs ? attrs[k] : null; },
        setAttribute: function (k, v) { attrs[k] = v; }
    };
}
const detailRow = { children: [1, 2, 3, 4, 5, 6, 7].map(function () { return cell(); }) };
const totalRow = { children: [cell(4), cell(), cell(), cell()] };
const HEADS = ['取引日', '番号', '相手科目', '摘要', '借方', '貸方', '残高'];
const stackTable = {
    tBodies: [{}],
    querySelectorAll: function (q) {
        return q === 'thead th' ? HEADS.map(function (h) { return { textContent: h }; }) : [detailRow, totalRow];
    }
};
const sandbox = {
    console: console,
    document: { addEventListener: function () {}, querySelectorAll: function () { return [stackTable]; } },
    MutationObserver: function () { this.observe = function () {}; },
    SES: {
        menu: { can: function (k) { return k === 'invoice' || k === 'general-ledger'; } },
        i18n: { t: function (key, fallback) { return fallback || key; } }
    }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync(MODULES + 'gl-common.js', 'utf8'), sandbox);
const GL = sandbox.GL;
assert.ok(GL, 'GL helper が読み込めること');
const labels = function (row) { return row.children.map(function (c) { return c.attrs['data-label']; }); };
assert.deepStrictEqual(labels(detailRow), HEADS);
assert.deepStrictEqual(labels(totalRow), [undefined, '借方', '貸方', '残高']);

// 仕訳番号リンクは法人つきで詳細を開く。IDが無い・不正ならリンクにしない
assert.strictEqual(GL.entryLink(42, 7, 3),
    '<a href="/general-ledger/entries?entryId=42&legalEntityId=3">7</a>');
assert.strictEqual(GL.entryLink(42, '#7', null),
    '<a href="/general-ledger/entries?entryId=42">#7</a>');
assert.strictEqual(GL.entryLink(null, 7, 3), '7');
assert.strictEqual(GL.entryLink('1;drop', 7, 3), '7');
assert.strictEqual(GL.entryLink(0, 7, 3), '7');
// ラベルはエスケープする
assert.strictEqual(GL.entryLink(1, '<b>7</b>', 3),
    '<a href="/general-ledger/entries?entryId=1&legalEntityId=3">&lt;b&gt;7&lt;/b&gt;</a>');

// 仕訳画面のメニューが無ければ番号の文字だけ（403になるリンクを出さない）
sandbox.SES.menu.can = function () { return false; };
assert.strictEqual(GL.entryLink(42, 7, 3), '7');
sandbox.SES.menu.can = function (k) { return k === 'invoice' || k === 'general-ledger'; };

// 元データリンク: 請求書はメニュー有りで出る。経費はメニュー無しでは出ない（範囲外へ誘導しない）
assert.ok(GL.sourceLink('INVOICE', 9).indexOf('/invoice?highlight=9') >= 0);
assert.ok(GL.sourceLink('INVOICE_PAYMENT', 9).indexOf('/invoice?highlight=9') >= 0);
assert.ok(GL.sourceLink('INVOICE_RETURN', 9).indexOf('/invoice?highlight=9') >= 0);
assert.strictEqual(GL.sourceLink('EXPENSE_REQUEST', 9), '');
assert.strictEqual(GL.sourceLink('MANUAL', 9), '');
assert.strictEqual(GL.sourceLink('INVOICE', null), '');

// 各帳簿・一覧の行が entryLink を使っていること（1つでも戻ると失敗する）
const books = fs.readFileSync(MODULES + 'gl-books.js', 'utf8');
assert.ok(books.indexOf('GL.entryLink(e.id, e.entryNumber') >= 0, '仕訳帳の行リンク');
assert.strictEqual((books.match(/GL\.entryLink\(r\.entryId, r\.entryNumber/g) || []).length, 2,
    '総勘定元帳と補助簿の行リンク');
assert.strictEqual((books.match(/GL\.sourceLink\(/g) || []).length, 3,
    '仕訳帳・総勘定元帳・補助簿の元データリンク');
const bank = fs.readFileSync(MODULES + 'gl-bank-statements.js', 'utf8');
assert.strictEqual((bank.match(/GL\.entryLink\(g\.entryId/g) || []).length, 2, '銀行照合の行リンク');
const fa = fs.readFileSync(MODULES + 'gl-fixed-assets.js', 'utf8');
assert.strictEqual((fa.match(/GL\.entryLink\(/g) || []).length, 2, '固定資産・前払費用の行リンク');
// 表示は内部IDでなく仕訳番号（entryNumber）、遷移だけ entryId を使う
assert.ok(fa.indexOf("t('gl.js.entryNo', [h.entryNumber") >= 0, '償却履歴は仕訳番号を表示');
assert.ok(fa.indexOf("t('gl.js.entryNo', [l.entryNumber") >= 0, '前払費用は仕訳番号を表示');
assert.ok(fa.indexOf("t('gl.js.entryNo', [h.entryId]") < 0
    && fa.indexOf("t('gl.js.entryNo', [l.entryId]") < 0, '内部IDを仕訳番号として表示しない');

// 遷移先は entryId で詳細を開き、法人を初期選択に引き継ぐ
const entries = fs.readFileSync(MODULES + 'gl-entries.js', 'utf8');
assert.ok(entries.indexOf("queryParams.get('entryId')") >= 0, 'entryId を読む');
assert.ok(entries.indexOf('openEntryDetail(Number(openEntryId))') >= 0, '詳細を開く');
// 関連リンクの文言は日本語固定でなく i18n key（fallback は日本語）
for (const key of ['gl.entry.link.original', 'gl.entry.link.reversal',
        'gl.entry.link.reversalOfThis', 'gl.entry.link.correction',
        'gl.entry.link.period', 'gl.entry.link.related']) {
    assert.ok(entries.indexOf(key) >= 0, '関連リンクkey: ' + key);
}
assert.ok(entries.indexOf("setItem('gl_legal_entity_id', queryParams.get('legalEntityId'))") >= 0,
    '法人を引き継ぐ');

console.log('gl-entry-link-test OK');
