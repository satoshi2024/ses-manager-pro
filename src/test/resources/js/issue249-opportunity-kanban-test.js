/*
 * #249: かんばんがステージごとに取得し、列の件数バッジが実数になることを
 * 実物の crm-opportunities.js で確かめる（見込101件など、全体301件の再現）。
 * あわせて「もっと見る」の連打防止・重複除外と、ドラッグ移動後の
 * 追加取得で重複/欠落しないことを確かめる。
 * 実行: node src/test/resources/js/issue249-opportunity-kanban-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const STAGES = ['見込', '要件確認', '提案準備', '見積提出', '交渉', '受注', '失注'];
const TOTALS = { '見込': 101, '要件確認': 50, '提案準備': 40, '見積提出': 40, '交渉': 30, '受注': 20, '失注': 20 };

// サーバ側データ（ステージ -> 表示順のID配列）。ドラッグ移動はここも動かして再現する。
let datasets = {};
let nextId = 1;
function resetDatasets(totals) {
    datasets = {};
    STAGES.forEach(stage => {
        datasets[stage] = Array.from({ length: totals[stage] || 0 }, () => nextId++);
    });
}
resetDatasets(TOTALS);

// 盤面モデル（ステージ -> 表示中カードID・「もっと見る」ボタン・バッジ）。
const columns = {};
STAGES.forEach(stage => { columns[stage] = { stage, cards: [], more: null, badge: '0' }; });
const requests = [];

function cardFinder(cards) {
    return {
        length: cards.length,
        each(cb) { cards.forEach(id => cb.call({ dataset: { id: String(id) } })); }
    };
}
function listWrapper(stage) {
    const col = columns[stage];
    return {
        length: 1,
        empty() { col.cards = []; col.more = null; return this; },
        append(html) {
            if (typeof html !== 'string') {
                // rollback等でカード要素そのものが戻される場合
                col.cards.push(String(html.dataset.id));
            } else if (html.includes('data-load-more')) {
                col.more = { disabled: html.includes(' disabled') };
            } else {
                const m = /data-id="([^"]+)"/.exec(html);
                assert.ok(m, 'カードHTMLにdata-idがある: ' + html);
                col.cards.push(m[1]);
            }
            return this;
        },
        find(selector) {
            if (selector === '[data-load-more]') return { remove() { col.more = null; } };
            if (selector === '.crm-opportunity-card') return cardFinder(col.cards);
            return { length: 0, remove() {}, text() {}, each() {} };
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
            if (selector === '.crm-opportunity-card') return cardFinder(col.cards);
            if (selector === '.crm-kanban-list') return { find: () => ({ length: col.cards.length, remove() {} }), append() {} };
            return { length: 0, text() {}, each() {} };
        }
    };
}
function jquery(arg) {
    if (typeof arg === 'function') return { on: () => {} };
    if (arg && arg.__wrapper) return arg;
    if (arg === '#opportunity-board [data-stage] .crm-kanban-list') {
        return { empty() { STAGES.forEach(s => { columns[s].cards = []; columns[s].more = null; }); } };
    }
    if (arg === '#opportunity-board .crm-kanban-column') {
        return { each(cb) { STAGES.forEach(s => cb.call(columnWrapper(s))); } };
    }
    if (arg === '#opportunity-board .crm-opportunity-card') {
        return cardFinder(STAGES.flatMap(s => columns[s].cards));
    }
    const m = /^#opportunity-board \.crm-kanban-list\[data-stage="(.+)"\]$/.exec(arg || '');
    if (m) return listWrapper(m[1]);
    if (arg === '#opportunity-pagination') return { empty() {}, html() {} };
    return { length: 0, on: () => {}, empty: () => {}, append: () => {}, html: () => {}, val: () => '', find: () => ({ length: 0, each() {} }) };
}
function payloadFor(params) {
    const ids = datasets[params.stage];
    const start = (params.current - 1) * params.size;
    const records = ids.slice(start, start + params.size).map(id => ({
        id, stage: params.stage, title: '商機', customerName: '顧客', version: 1
    }));
    return { code: 200, data: { records, total: ids.length, current: params.current, pages: Math.ceil(ids.length / params.size) } };
}
let deferNextGet = false;
const deferredGets = [];
jquery.get = (url, params) => {
    requests.push(Object.assign({}, params));
    if (deferNextGet) {
        deferNextGet = false;
        return new Promise((resolve, reject) => {
            deferredGets.push({ resolve: () => resolve(payloadFor(params)), reject });
        });
    }
    return Promise.resolve(payloadFor(params));
};
jquery.ajax = () => {
    const chain = {
        done(cb) { cb({ code: 200, data: { version: 2 } }); return chain; },
        fail() { return chain; }
    };
    return chain;
};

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
    Toast: { error: () => {}, success: () => {} }
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(
    fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/crm-opportunities.js'), 'utf8')
        + '\n;globalThis.__load = loadOpportunities; globalThis.__more = loadMoreOpportunities;'
        + ' globalThis.__change = changeOpportunityStage;',
    sandbox, { filename: 'crm-opportunities.js' });

const tick = () => new Promise(r => setTimeout(r, 20));
function assertUniqueCards(stage) {
    assert.strictEqual(new Set(columns[stage].cards).size, columns[stage].cards.length,
        stage + '列に重複カードがない');
}
function assertUniqueKnown() {
    const ids = sandbox.window.crmOpportunities.map(item => String(item.id));
    assert.strictEqual(new Set(ids).size, ids.length, 'window.crmOpportunitiesに重複追加がない');
}

(async () => {
    sandbox.__load();
    await tick();
    assert.strictEqual(requests.length, 7, 'ステージごとに取得する');
    assert.deepStrictEqual(requests.map(r => r.stage).sort(), STAGES.slice().sort());
    STAGES.forEach(stage => {
        assert.strictEqual(columns[stage].badge, String(TOTALS[stage]), stage + ' のバッジは実数');
        assertUniqueCards(stage);
    });
    assert.strictEqual(columns['見込'].cards.length, 50, '見込は1列分50件を表示');
    assert.ok(columns['見込'].more, '未表示分がある列に「もっと見る」');
    assert.strictEqual(columns['見込'].more.disabled, false, '取得完了後はボタンが有効');
    assert.strictEqual(columns['受注'].cards.length, 20);
    assert.strictEqual(columns['受注'].more, null);

    sandbox.__more('見込');
    await tick();
    assert.strictEqual(columns['見込'].cards.length, 100, 'もっと見るで次の50件が追加される');
    assertUniqueCards('見込');
    assertUniqueKnown();
    assert.strictEqual(columns['見込'].badge, '101', 'バッジは実数のまま');

    // 連打: 取得中はボタン無効化＋再呼び出しでも二重取得しない。
    // 応答は表示済み100件を含む先頭再取得なので、重複除外で101件ちょうどになる。
    const requestsBefore = requests.length;
    deferNextGet = true;
    sandbox.__more('見込');
    assert.strictEqual(requests.length, requestsBefore + 1, 'もっと見るで1回だけ取得する');
    assert.ok(columns['見込'].more, '取得中もボタンは残る');
    assert.strictEqual(columns['見込'].more.disabled, true, '取得中はボタンが無効化される');
    sandbox.__more('見込');
    sandbox.__more('見込');
    assert.strictEqual(requests.length, requestsBefore + 1, '連打で二重取得しない');
    deferredGets.shift().resolve();
    await tick();
    assert.strictEqual(columns['見込'].cards.length, 101, '残り1件だけが追加される');
    assertUniqueCards('見込');
    assertUniqueKnown();
    assert.strictEqual(columns['見込'].more, null, '全件表示後はボタンが消える');

    // ドラッグ移動後の追加取得: 移動元で繰り上がった1件を飛ばさず、
    // 移動先で末尾を重複させない。
    resetDatasets({ '見込': 120, '要件確認': 80 });
    sandbox.__load();
    await tick();
    assert.strictEqual(columns['見込'].cards.length, 50);
    assert.strictEqual(columns['要件確認'].cards.length, 50);
    assert.strictEqual(columns['見込'].badge, '120');
    assert.strictEqual(columns['要件確認'].badge, '80');

    const movedId = columns['見込'].cards[0];
    const promotedId = String(datasets['見込'][50]); // 移動で表示範囲へ繰り上がる51件目
    columns['見込'].cards = columns['見込'].cards.filter(id => id !== movedId);
    columns['要件確認'].cards.push(movedId);
    datasets['見込'] = datasets['見込'].filter(id => String(id) !== movedId);
    datasets['要件確認'].push(Number(movedId));
    sandbox.__change({ dataset: { id: movedId, stage: '見込', version: '1' } }, '見込', '要件確認');
    assert.strictEqual(columns['見込'].cards.length, 49);
    assert.strictEqual(columns['要件確認'].cards.length, 51);
    assert.strictEqual(columns['見込'].badge, '119', '移動元のバッジが減る');
    assert.strictEqual(columns['要件確認'].badge, '81', '移動先のバッジが増える');

    sandbox.__more('見込');
    await tick();
    assert.strictEqual(columns['見込'].cards.length, 99, '移動元は表示済み49件+50件になる');
    assert.ok(columns['見込'].cards.includes(promotedId), '繰り上がった1件を飛ばさない');
    assertUniqueCards('見込');

    sandbox.__more('要件確認');
    await tick();
    assert.strictEqual(columns['要件確認'].cards.length, 81, '移動先は全件表示になる');
    assertUniqueCards('要件確認');
    assertUniqueKnown();
    assert.strictEqual(columns['要件確認'].more, null);

    // 取得失敗時は無効化が解け、再試行できる。
    deferNextGet = true;
    sandbox.__more('見込');
    assert.strictEqual(columns['見込'].more.disabled, true, '取得中はボタンが無効化される');
    deferredGets.shift().reject(new Error('network'));
    await tick();
    assert.strictEqual(columns['見込'].cards.length, 99, '失敗時はカードが増えない');
    assert.ok(columns['見込'].more, '失敗後もボタンは残る');
    assert.strictEqual(columns['見込'].more.disabled, false, '失敗後はボタンが有効に戻る');
    sandbox.__more('見込');
    await tick();
    assert.strictEqual(columns['見込'].cards.length, 119, '再試行で全件表示になる');
    assertUniqueCards('見込');
    assertUniqueKnown();

    console.log('ok - かんばんの列件数が実数と一致し、もっと見るの連打・移動後追加で重複/欠落しない');
})().catch(e => { console.error('FAIL - ' + e.message); process.exit(1); });
