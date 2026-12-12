/*
 * #250: 絞り込みで1ページに収まったとき、前のページ送り（2 / 7）が残らないことを
 * 実物の crm-opportunities.js で確かめる。
 * 実行: node src/test/resources/js/issue250-opportunity-pagination-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
let paginationHtml = '';
const paginationEl = {
    html(value) { if (value === undefined) return paginationHtml; paginationHtml = value; return this; },
    empty() { paginationHtml = ''; return this; }
};
function jquery(arg) {
    if (typeof arg === 'function') return { on: () => {} }; // 初期化コールバックは実行しない
    if (arg === '#opportunity-pagination') return paginationEl;
    return { length: 0, on: () => {}, empty: () => {}, append: () => {}, html: () => {}, val: () => '' };
}
jquery.get = () => ({ fail: () => {} });
jquery.ajax = () => ({ done: () => ({ fail: () => {} }) });

const sandbox = {
    console,
    window: { location: { search: '' } },
    document: {},
    $: jquery,
    SES: { i18n: { t: (key) => key }, escapeHtml: (s) => String(s) },
    CSS: { escape: (s) => s },
    URLSearchParams,
    history: { replaceState: () => {} },
    location: { pathname: '/crm/opportunities', search: '' }
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(
    fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/crm-opportunities.js'), 'utf8')
        + '\n;globalThis.__render = renderOpportunityPagination;',
    sandbox, { filename: 'crm-opportunities.js' });

sandbox.__render({ current: 2, pages: 7 });
assert.ok(paginationHtml.includes('2 / 7'), '複数ページではページ送りが出る: ' + paginationHtml);
sandbox.__render({ current: 1, pages: 1 });
assert.strictEqual(paginationHtml, '', '1ページに収まったら前の表示が消える');
sandbox.__render({ current: 3, pages: 5 });
assert.ok(paginationHtml.includes('3 / 5'));
sandbox.__render(null);
assert.strictEqual(paginationHtml, '', 'ページ情報が無い場合も前の表示が消える');
console.log('ok - ページ送りが絞り込み後に残らない');
