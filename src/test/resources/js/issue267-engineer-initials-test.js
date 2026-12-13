/*
 * #267 フリガナが6語以上だと自動生成イニシャルが10文字を超え登録が500になる
 * 不具合の実行級回帰テスト（Node）。実 engineer.js を vm で読み込む。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer.js'), 'utf8');

const chain = () => ({
    ready() { return this; }, on() { return this; }, val() { return ''; }
});
const $ = () => chain();
$.ajax = () => {};
$.get = () => ({ done() { return this; } });

const sandbox = {
    console, setTimeout, URLSearchParams,
    window: { location: { search: '' } },
    document: {},
    $,
    SES: { i18n: { t: (key) => key, e: (g, v) => v }, escapeHtml: (s) => String(s), util: { consumeNewActionParam: () => false } },
    Toast: { success() {}, error() {} },
    Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
    bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(code + '\n;globalThis.__api = { extractInitials };',
    sandbox, { filename: 'engineer.js' });
const extractInitials = sandbox.__api.extractInitials;

// issue の再現ケース: 6語で K.T.T.R.U.I（11文字）になっていた
const six = extractInitials('QA1-テスト 太郎', 'キューエー テスト タ ロ ウ イ');
assert.ok(six.length <= 10, 'イニシャルが10文字を超えている: ' + six);
assert.strictEqual(six, 'K.T.T.R.U');

// 通常ケースは従来どおり
assert.strictEqual(extractInitials('テスト 太郎', 'キューエー テスト'), 'K.T');
assert.strictEqual(extractInitials('山田 太郎', 'ヤマダ タロウ'), 'Y.T');

// 語数が多くても常に上限内（DB initial_name VARCHAR(10)）
for (let words = 1; words <= 12; words++) {
    const kana = Array.from({ length: words }, () => 'タ').join(' ');
    const result = extractInitials('テスト', kana);
    assert.ok(result.length <= 10, words + '語で上限超過: ' + result);
    assert.ok(!result.endsWith('.'), '末尾がドット: ' + result);
}

console.log('issue267 engineer initials: ok');
