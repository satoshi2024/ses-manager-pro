/*
 * #300: 提案カンバンでカードをドラッグしても、全列の件数バッジが
 * 表示済み枚数（最大20）ではなく実件数のままであることを実物の
 * proposal-kanban.js で確かめる。動かした2列だけ ±1 し、失敗時と
 * 更新中の再ドラッグでは件数を動かさない。
 * 実行: node src/test/resources/js/issue300-proposal-kanban-badge-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const STATUSES = ['書類選考中', '一次面接', '二次面接', '結果待ち', '成約', '見送り'];
const SELECTORS = {
    '書類選考中': '#col-document', '一次面接': '#col-interview1', '二次面接': '#col-interview2',
    '結果待ち': '#col-waiting', '成約': '#col-won', '見送り': '#col-lost'
};
const TOTALS = { '書類選考中': 61, '一次面接': 40, '二次面接': 25, '結果待ち': 25, '成約': 100, '見送り': 50 };

let nextId = 1;
const datasets = {};
STATUSES.forEach(status => {
    datasets[status] = Array.from({ length: TOTALS[status] }, () => nextId++);
});
const columns = {};
STATUSES.forEach(status => { columns[status] = { cards: [], badge: '0' }; });

function bodyWrapper(status) {
    const col = columns[status];
    return {
        html(v) { if (v) { col.cards = []; col.failedHtml = v; } return this; },
        empty() { col.failedHtml = null; col.cards = []; return this; },
        append(html) {
            const m = /data-id="([^"]+)"/.exec(String(html));
            if (m) col.cards.push(m[1]);
            return this;
        },
        find(selector) {
            if (selector === '.kanban-card') return { length: col.cards.length, each(cb) { col.cards.forEach(id => cb.call({ dataset: { id } })); } };
            if (selector === '[data-kanban-load-failed]') return [{ status }];
            return { length: 0, remove() {} };
        },
        closest() {
            return {
                find(selector) {
                    if (selector === '.badge') return { text(v) { col.badge = String(v); } };
                    if (selector === '.kanban-card') return { length: col.cards.length };
                    return { length: 0 };
                }
            };
        }
    };
}
function jquery(arg) {
    if (typeof arg === 'function') return { ready() {}, on() {} };
    if (arg && arg.__document) return { ready() {}, on() {} };
    if (arg === '.kanban-column-body') return { html() { return this; } };
    if (arg === '.kanban-column .badge') return { text() { return this; } };
    const status = STATUSES.find(s => SELECTORS[s] === arg);
    if (status) return bodyWrapper(status);
    return { length: 0, html() { return this; }, text() { return this; }, val: () => '', find: () => ({ length: 0 }) };
}

let putMode = 'success'; // success | error | pending
let pendingPut = null;
let failingStatus = null;
const retries = [];
const putRequests = [];
// jqXHR の替身。後処理は complete: ではなく .always で登録されるため（#1559レビュー中1）、
// always を持ち、pending の間は完了まで発火しない。
function xhrStub() {
    const callbacks = [];
    let resolved = false;
    return {
        // jQuery の Deferred と同じく、解決済みなら登録時に即実行する。
        always(cb) { if (resolved) cb(); else callbacks.push(cb); return this; },
        resolve() { resolved = true; callbacks.forEach(cb => cb()); }
    };
}
jquery.ajax = options => {
    const xhr = xhrStub();
    if (options.url === '/api/proposals/kanban/page') {
        if (options.data.status === failingStatus) {
            options.error(new Error('network'));
            if (options.complete) options.complete();
            xhr.resolve();
            return xhr;
        }
        const ids = datasets[options.data.status];
        const start = (options.data.current - 1) * options.data.size;
        const records = ids.slice(start, start + options.data.size)
            .map(id => ({ id, projectName: '案件', engineerName: '要員' }));
        options.success({ code: 200, data: {
            records, total: ids.length, current: options.data.current,
            pages: Math.ceil(ids.length / options.data.size) } });
        if (options.complete) options.complete();
        xhr.resolve();
        return xhr;
    }
    putRequests.push(options.url);
    if (putMode === 'pending') {
        pendingPut = Object.assign({}, options, {
            complete() { if (options.complete) options.complete(); xhr.resolve(); }
        });
        return xhr;
    }
    if (putMode === 'error') options.error(new Error('network'));
    else options.success({ code: 200, data: true });
    if (options.complete) options.complete();
    xhr.resolve();
    return xhr;
};
jquery.get = () => {};

const sandbox = {
    console,
    window: { location: { search: '' } },
    document: { __document: true },
    $: jquery,
    SES: {
        menu: { can: () => true },
        i18n: { t: key => key, e: (group, value) => value },
        listLoadError: { show(el, span, retry) { retries.push([el.status, retry]); } },
        interview: { confirmCancelFuture: () => Promise.resolve() },
        escapeHtml: s => String(s == null ? '' : s)
    },
    Toast: { error() {}, success() {} },
    Swal: { fire: () => ({ then() {} }) },
    URLSearchParams
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(
    fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/proposal-kanban.js'), 'utf8')
        + '\n;globalThis.__load = loadKanbanData;'
        + ' globalThis.__move = updateProposalStatus;'
        + ' globalThis.__badges = updateBadgeCounts;',
    sandbox, { filename: 'proposal-kanban.js' });

function assertBadges(expected, label) {
    STATUSES.forEach(status => {
        assert.strictEqual(columns[status].badge, String(expected[status]),
            label + ': ' + status + ' のバッジ');
    });
}
// ドラッグでカード要素が列間を移った状態を盤面モデルへ反映する。
function dragCard(from, to, wanted) {
    const id = wanted || columns[from].cards[0];
    columns[from].cards = columns[from].cards.filter(card => card !== id);
    columns[to].cards.push(id);
    datasets[from] = datasets[from].filter(x => String(x) !== id);
    datasets[to].push(Number(id));
    return id;
}
function fromColumn(status) {
    // moveProposalCardBack が使う children / insertBefore の最小の替身。
    return {
        children: columns[status].cards.map(id => ({ dataset: { id } })),
        insertBefore(item) { columns[status].cards.unshift(item.dataset.id); },
        // refreshKanbanEmptyState（#1563）が空表示の有無を確かめる。
        querySelector(selector) {
            if (selector === '.kanban-card') return columns[status].cards.length ? {} : null;
            return null;
        },
        appendChild() {}
    };
}

sandbox.__load();
assertBadges(TOTALS, '初期表示は実件数');
assert.strictEqual(columns['成約'].cards.length, 20, '表示は20枚まで');

// 書類選考中 -> 一次面接: 動かした2列だけ ±1、他列は実件数のまま。
let movedId = dragCard('書類選考中', '一次面接');
sandbox.__move(movedId, '書類選考中', '一次面接', { dataset: { id: movedId } }, fromColumn('書類選考中'), 0);
assertBadges({ '書類選考中': 60, '一次面接': 41, '二次面接': 25, '結果待ち': 25, '成約': 100, '見送り': 50 },
    'ドラッグ成功後');
sandbox.__badges();
assert.strictEqual(columns['成約'].badge, '100', '再描画しても表示枚数20で上書きしない');

// 通信失敗: カードは戻り、件数は変わらない。
putMode = 'error';
movedId = dragCard('一次面接', '二次面接');
sandbox.__move(movedId, '一次面接', '二次面接', { dataset: { id: movedId } }, fromColumn('一次面接'), 0);
assertBadges({ '書類選考中': 60, '一次面接': 41, '二次面接': 25, '結果待ち': 25, '成約': 100, '見送り': 50 },
    'ドラッグ失敗後');
datasets['二次面接'] = datasets['二次面接'].filter(x => String(x) !== movedId);
datasets['一次面接'].push(Number(movedId));

// 更新中の再ドラッグ: 二重に送らず、件数も二重に動かさない。
putMode = 'pending';
movedId = dragCard('一次面接', '二次面接');
sandbox.__move(movedId, '一次面接', '二次面接', { dataset: { id: movedId } }, fromColumn('一次面接'), 0);
const putsBefore = putRequests.length;
const againId = dragCard('二次面接', '結果待ち', movedId);
assert.strictEqual(againId, movedId, '同じカードを再ドラッグ');
sandbox.__move(againId, '二次面接', '結果待ち', { dataset: { id: againId } }, fromColumn('二次面接'), 0);
assert.strictEqual(putRequests.length, putsBefore, '更新中は二重送信しない');
pendingPut.success({ code: 200, data: true });
pendingPut.complete();
assertBadges({ '書類選考中': 60, '一次面接': 40, '二次面接': 26, '結果待ち': 25, '成約': 100, '見送り': 50 },
    '更新完了後');

// #1454: 1列だけ読めない時は、0件ではなく「－」と失敗表示にし、再試行で直る。
putMode = 'success';
failingStatus = '二次面接';
sandbox.__load();
assert.strictEqual(columns['二次面接'].badge, '－', '失敗した列の件数');
assert.ok(columns['二次面接'].failedHtml, '失敗を列に残す');
assert.strictEqual(columns['成約'].badge, '100', '他の列は表示できる');
assert.deepStrictEqual(retries.map(r => r[0]), ['二次面接']);
failingStatus = null;
retries[0][1]();
assert.strictEqual(columns['二次面接'].badge, String(datasets['二次面接'].length), '再試行で件数が戻る');

console.log('ok - 提案カンバンの件数バッジは実件数のまま、動かした2列だけ増減する');
