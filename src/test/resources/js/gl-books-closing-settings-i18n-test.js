// #1678 帳簿・月の締め・設定の画面（JSと締める前の確認API）が使う文言keyが
// 4言語すべてにあり、英語・中国語・韓国語に日本語（かな）が残らないことを確認する。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const RES = 'src/main/resources/';
function bundle(name) {
    const map = {};
    fs.readFileSync(RES + name, 'utf8').split('\n').forEach(function (l) {
        const i = l.indexOf('=');
        if (i > 0 && l[0] !== '#') map[l.slice(0, i).trim()] = l.slice(i + 1).trim();
    });
    return map;
}
const bundles = {
    ja: bundle('messages.properties'),
    en: bundle('messages_en.properties'),
    zh: bundle('messages_zh_CN.properties'),
    ko: bundle('messages_ko.properties')
};

const sources = [
    'static/js/modules/gl-books.js',
    'static/js/modules/gl-closing.js',
    'static/js/modules/gl-settings.js',
    'static/js/modules/gl-common.js'
].map(function (f) { return fs.readFileSync(RES + f, 'utf8'); }).join('\n');
const javaSource = fs.readFileSync(
    'src/main/java/com/ses/service/gl/impl/GlPeriodClosingServiceImpl.java', 'utf8');

const keys = new Set();
let m;
const jsKey = /(?:SES\.i18n\.t|(?<![\w.])tt?)\('((?:gl|common)\.[\w.]+)'/g;
while ((m = jsKey.exec(sources)) !== null) keys.add(m[1]);
const javaKey = /msg\("((?:gl|error\.gl)\.[\w.]+)"/g;
while ((m = javaKey.exec(javaSource)) !== null) keys.add(m[1]);
assert.ok(keys.size > 80, '対象keyが十分に拾えていること: ' + keys.size);

const kana = /[\u3040-\u30ff]/;
keys.forEach(function (key) {
    Object.keys(bundles).forEach(function (lang) {
        assert.ok(bundles[lang][key], lang + ' に ' + key + ' があること');
    });
    ['en', 'zh', 'ko'].forEach(function (lang) {
        assert.ok(!kana.test(bundles[lang][key]),
            lang + ' の ' + key + ' に日本語が残らないこと: ' + bundles[lang][key]);
    });
    const jaPh = (bundles.ja[key].match(/\{\d+\}/g) || []).sort().join(',');
    ['en', 'zh', 'ko'].forEach(function (lang) {
        assert.strictEqual((bundles[lang][key].match(/\{\d+\}/g) || []).sort().join(','), jaPh,
            lang + ' の ' + key + ' のプレースホルダーが一致すること');
    });
});

// issueで挙がった文言が各言語で解決できること
['gl.books.js.diagTitle', 'gl.js.prev', 'gl.js.next', 'gl.closing.js.closeMonth',
 'error.gl.closing.notReady.draftsRemain', 'error.gl.closing.notReady.businessNotClosed',
 'gl.settings.js.fiscalHint', 'gl.settings.js.cycleMonths'].forEach(function (key) {
    assert.ok(keys.has(key), key + ' が画面・APIから使われていること');
});

// 実物の SES.i18n.t と gl-common のバッジで、英語表示に日本語が残らないこと
const common = fs.readFileSync(RES + 'static/js/common.js', 'utf8');
const tSource = common.slice(common.indexOf('t: function(key, ...args)') + 3,
    common.indexOf('        e: function(group, dbValue)')).trim().replace(/,$/, '');
['en', 'zh', 'ko'].forEach(function (lang) {
    const sandbox = { console: console, document: { addEventListener: function () {} } };
    sandbox.window = sandbox;
    sandbox.SES_MESSAGES = bundles[lang];
    vm.createContext(sandbox);
    vm.runInContext('var SES = { i18n: { t: ' + tSource + ' }, menu: { can: function () { return true; } } };', sandbox);
    vm.runInContext(fs.readFileSync(RES + 'static/js/modules/gl-common.js', 'utf8'), sandbox);
    const badges = sandbox.GL.entryBadges(
        { lateEntryFlag: 1, priorMonthFlag: 1, reversed: true, entryType: 'CLOSING_ADJ', originalEntryId: 1 });
    assert.ok(!kana.test(badges), lang + ' のバッジに日本語が残らないこと: ' + badges);
    assert.ok(badges.indexOf('gl.js.badge') < 0, lang + ' でkeyがそのまま出ないこと');
});

console.log('gl-books-closing-settings-i18n-test OK (' + keys.size + ' keys)');
