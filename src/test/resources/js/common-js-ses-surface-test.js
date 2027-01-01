// PR #1424 第4回レビュー高1の回帰テスト。
// common.js の古い版への上書きで SES.once / SES.confirmAnonymizedFreeText /
// SES.util.isNextDayClockOut / SES.util.clockOutLabel が消え、呼び出し側の画面が
// TypeError で止まった。既存テストは SES を差し替えていたため気付けなかったので、
// ここでは実際の common.js を読み込み、画面JS・テンプレートが呼ぶ SES.* が
// すべて存在することを確認する。
// 実行: node src/test/resources/js/common-js-ses-surface-test.js
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const STATIC_JS = path.join(ROOT, 'src/main/resources/static/js');
const TEMPLATES = path.join(ROOT, 'src/main/resources/templates');

// --- 実際の common.js を読み込む（SES の差し替えはしない） ---
function loadSes() {
    const noop = function () {};
    const jquery = function () {
        return { length: 0, on: noop, ajaxSend: noop, ajaxError: noop };
    };
    jquery.ajax = noop;
    jquery.ajaxSetup = noop;
    const sandbox = {
        console: console,
        setTimeout: setTimeout,
        setInterval: noop,
        clearTimeout: clearTimeout,
        window: { SES_MESSAGES: {}, addEventListener: noop },
        document: {
            addEventListener: noop,
            querySelector: () => null,
            querySelectorAll: () => [],
            getElementById: () => null
        },
        navigator: {},
        localStorage: { getItem: () => null, setItem: noop, removeItem: noop },
        $: jquery,
        jQuery: jquery
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(
        fs.readFileSync(path.join(STATIC_JS, 'common.js'), 'utf8') + '\n;globalThis.__SES = SES;',
        sandbox, { filename: 'common.js' });
    return sandbox.__SES;
}

const SES = loadSes();
assert(SES && typeof SES === 'object', 'common.js defines SES');

// --- 高1で消えた4関数が実在し、最低限の動作もすること ---
assert.strictEqual(typeof SES.once, 'function', 'SES.once exists (#1121)');
assert.strictEqual(typeof SES.confirmAnonymizedFreeText, 'function',
    'SES.confirmAnonymizedFreeText exists (#1273)');
assert.strictEqual(typeof SES.util.isNextDayClockOut, 'function',
    'SES.util.isNextDayClockOut exists (#1275)');
assert.strictEqual(typeof SES.util.clockOutLabel, 'function',
    'SES.util.clockOutLabel exists (#1275)');

assert.strictEqual(SES.util.isNextDayClockOut('22:00', '05:00'), true);
assert.strictEqual(SES.util.isNextDayClockOut('09:00', '18:00'), false);
assert(SES.util.clockOutLabel('22:00', '05:00').includes('05:00'),
    'clockOutLabel shows the clock-out time');
assert.strictEqual(SES.util.clockOutLabel('09:00', ''), '');

let proceeded = 0;
SES.confirmAnonymizedFreeText(false, () => { proceeded++; });
assert.strictEqual(proceeded, 1, 'non-anonymized export proceeds without confirmation');

let sends = 0;
const pending = SES.once('surface-test', () => { sends++; return new Promise(() => {}); });
assert(pending && typeof pending.then === 'function', 'SES.once returns the request');
assert.strictEqual(SES.once('surface-test', () => { sends++; return Promise.resolve(); }), null,
    'SES.once blocks a second send with the same key while the first is running');
assert.strictEqual(sends, 1, 'SES.once sends only once');

// --- common.js 以外で定義される SES.* のルート（画面モジュール側の定義） ---
// ここに載せる場合は定義ファイルと定義箇所の文字列を書き、下で実在を確認する。
// 載っていないルートは common.js に無ければ失敗する。
const EXTERNAL_ROOTS = {
    lifecycle: ['src/main/resources/static/js/modules/lifecycle.js', 'SES.lifecycle = {'],
    lifecycleDual: ['src/main/resources/static/js/modules/lifecycle-dual.js', 'SES.lifecycleDual = {'],
    myLifecycle: ['src/main/resources/static/js/modules/my-lifecycle.js', 'SES.myLifecycle = {'],
    action: ['src/main/resources/static/js/action-permission.js', 'SES.action = {'],
    savedView: ['src/main/resources/static/js/modules/saved-view.js', 'SES.savedView = {'],
    privacyHoldRelease: ['src/main/resources/static/js/modules/privacy-holds.js',
        'window.SES.privacyHoldRelease ='],
    pwaQueue: ['src/main/resources/static/js/pwa-queue.js', 'targetSes.pwaQueue = {']
};
for (const [root, [file, needle]] of Object.entries(EXTERNAL_ROOTS)) {
    assert(fs.readFileSync(path.join(ROOT, file), 'utf8').includes(needle),
        'external SES.' + root + ' is still defined in ' + file);
}

// --- 画面JS（common.js 以外の static/js 配下）とテンプレートの SES.* 参照を走査 ---
// SES['x'] のような動的参照と分割代入は対象外（静的な SES.xxx 参照のみ）。
function walk(dir, ext) {
    const out = [];
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
        const p = path.join(dir, entry.name);
        if (entry.isDirectory()) out.push(...walk(p, ext));
        else if (entry.name.endsWith(ext)) out.push(p);
    }
    return out;
}

const jsFiles = walk(STATIC_JS, '.js')
    .filter(f => path.basename(f) !== 'common.js');
const templateFiles = walk(TEMPLATES, '.html');
assert(jsFiles.length >= 50, 'scans the screen JS files, got ' + jsFiles.length);
assert(templateFiles.length >= 50, 'scans the templates, got ' + templateFiles.length);

const references = new Map(); // 'util.clockOutLabel' -> 最初に見つけたファイル
const SES_REF = /(?<![\w$])(?:window\.)?SES\.([A-Za-z_$][\w$]*)((?:\.[A-Za-z_$][\w$]*)*)/g;
for (const file of [...jsFiles, ...templateFiles]) {
    const src = fs.readFileSync(file, 'utf8');
    for (const m of src.matchAll(SES_REF)) {
        const ref = m[1] + m[2];
        if (!references.has(ref)) references.set(ref, path.relative(ROOT, file));
    }
}
assert(references.size >= 50, 'finds SES.* references, got ' + references.size);

function existsInSes(ref) {
    let obj = SES;
    for (const key of ref.split('.')) {
        if (obj == null || !(key in Object(obj))) return false;
        obj = obj[key];
    }
    return true;
}

const missing = [];
for (const [ref, file] of references) {
    if (Object.prototype.hasOwnProperty.call(EXTERNAL_ROOTS, ref.split('.')[0])) continue;
    if (!existsInSes(ref)) missing.push('SES.' + ref + ' (used in ' + file + ')');
}
assert.deepStrictEqual(missing, [],
    'every SES.* used by screen JS/templates must exist in common.js '
    + '(or be added to EXTERNAL_ROOTS with its defining file):\n' + missing.join('\n'));

console.log('common.js SES surface ok (' + references.size + ' references, '
    + jsFiles.length + ' JS files, ' + templateFiles.length + ' templates)');
