/*
 * #249: かんばんがステージごとに取得し、列の件数バッジが実数になることを
 * 実物の crm-opportunities.js で確かめる（見込101件など、全体301件の再現）。
 * 実行: node src/test/resources/js/issue249-opportunity-kanban-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const STAGES = ['見込', '要件確認', '提案準備', '見積提出', '交渉', '受注', '失注'];
const TOTALS = { '見込': 101, '要件確認': 50, '提案準備': 40, '見積提出': 40, '交渉': 30, '受注': 20, '失注': 20 };

const columns = {};
STAGES.forEach(stage => { columns[stage] = { stage, cards: 0, more: false, badge: '0' }; });
const requests = [];

function listWrapper(stage) {
    const col = columns[stage];
    return {
        length: 1,
        empty() { col.cards = 0; col.more = false; return this; },
        append(html) {
            if (html.includes('data-load-more')) col.more = true;
            else col.cards += 1;
            return this;
        },
        find(selector) {
            if (selector === '[data-load-more]') return { remove() { col.more = false; } };
            if (selector === '.crm-opportunity-card') return { length: col.cards };
            return { length: 0, remove() {}, text() {} };
        }
    };
}
function columnWrapper(stage) {
    const col = columns[stage];
    return {
        __wrapper: true,
        attr(name) { return name === 'data-stage' ? stage : undefined; },
        find(selector) {
            if (selector === '[data-count]') return { text(v) { col.badge = String(v); } };
            if (selector === '.crm-opportunity-card') return { length: col.cards };
            return { length: 0, text() {} };
        }
    };
}
function jquery(arg) {
    if (typeof arg === 'function') return { on: () => {} };
    if (arg && arg.__wrapper) return arg;
    if (arg === '#opportunity-board [data-stage] .crm-kanban-list') {
        return { empty() { STAGES.forEach(s => { columns[s].cards = 0; columns[s].more = false; }); } };
    }
    if (arg === '#opportunity-board .crm-kanban-column') {
        return { each(cb) { STAGES.forEach(s => cb.call(columnWrapper(s))); } };
    }
    const m = /^#opportunity-board \.crm-kanban-list\[data-stage="(.+)"\]$/.exec(arg || '');
    if (m) return listWrapper(m[1]);
    if (arg === '#opportunity-pagination') return { empty() {}, html() {} };
    return { length: 0, on: () => {}, empty: () => {}, append: () => {}, html: () => {}, val: () => '', find: () => ({ length: 0 }) };
}
jquery.get = (url, params) => {
    requests.push(Object.assign({}, params));
    const total = TOTALS[params.stage];
    const start = (params.current - 1) * params.size;
    const count = Math.max(0, Math.min(params.size, total - start));
    const records = Array.from({ length: count }, (_, i) => ({
        id: params.stage + '-' + (start + i), stage: params.stage, title: '商機', customerName: '顧客', version: 1
    }));
    return Promise.resolve({ code: 200, data: { records, total, current: params.current, pages: Math.ceil(total / params.size) } });
};
jquery.ajax = () => ({ done: () => ({ fail: () => {} }) });

const sandbox = {
    console,
    window: { location: { search: '' } },
    document: {},
    $: jquery,
    SES: { i18n: { t: (key) => key }, escapeHtml: (s) => String(s == null ? '' : s) },
    CSS: { escape: (s) => s },
    URLSearchParams,
    history: { replaceState: () => {} },
    location: { pathname: '/crm/opportunities', search: '' },
    Toast: { error: () => {} }
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(
    fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/crm-opportunities.js'), 'utf8')
        + '\n;globalThis.__load = loadOpportunities; globalThis.__more = loadMoreOpportunities;',
    sandbox, { filename: 'crm-opportunities.js' });

(async () => {
    sandbox.__load();
    await new Promise(r => setTimeout(r, 20));
    assert.strictEqual(requests.length, 7, 'ステージごとに取得する');
    assert.deepStrictEqual(requests.map(r => r.stage).sort(), STAGES.slice().sort());
    STAGES.forEach(stage => {
        assert.strictEqual(columns[stage].badge, String(TOTALS[stage]), stage + ' のバッジは実数');
    });
    assert.strictEqual(columns['見込'].cards, 50, '見込は1列分50件を表示');
    assert.strictEqual(columns['見込'].more, true, '未表示分がある列に「もっと見る」');
    assert.strictEqual(columns['受注'].cards, 20);
    assert.strictEqual(columns['受注'].more, false);

    sandbox.__more('見込');
    await new Promise(r => setTimeout(r, 20));
    assert.strictEqual(columns['見込'].cards, 100, 'もっと見るで次の50件が追加される');
    assert.strictEqual(columns['見込'].badge, '101', 'バッジは実数のまま');
    console.log('ok - かんばんの列件数が実数と一致する');
})().catch(e => { console.error('FAIL - ' + e.message); process.exit(1); });
