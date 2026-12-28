/*
 * #301: 提案カンバンの「さらに表示」が表示済み枚数（累計）を出すことを
 * 実物の proposal-kanban.js で確かめる。あわせて連打防止と、
 * ドラッグ移動後の追加取得で重複/欠落しないこと（#249 と同型）、
 * 取得失敗後に再試行できることを確かめる。
 * 実行: node src/test/resources/js/issue301-proposal-kanban-load-more-test.js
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

let nextId = 1;
let datasets = {};
function resetDatasets(totals) {
    datasets = {};
    STATUSES.forEach(status => {
        datasets[status] = Array.from({ length: totals[status] || 0 }, () => nextId++);
    });
}
resetDatasets({ '書類選考中': 61, '成約': 100 });
const columns = {};
STATUSES.forEach(status => { columns[status] = { cards: [], badge: '0', more: null, spinner: false }; });

function bodyWrapper(status) {
    const col = columns[status];
    return {
        html(v) {
            if (v === undefined) return '';
            col.cards = []; col.more = null;
            col.spinner = String(v).includes('spinner');
            return this;
        },
        empty() { col.cards = []; col.more = null; col.spinner = false; return this; },
        append(html) {
            const text = String(html);
            if (text.includes('kanban-load-more-btn')) {
                const m = /\((\d+)\/(\d+)\)/.exec(text);
                col.more = { shown: Number(m[1]), total: Number(m[2]), disabled: text.includes(' disabled') };
            } else {
                const m = /data-id="([^"]+)"/.exec(text);
                assert.ok(m, 'カードHTMLにdata-idがある: ' + text);
                col.cards.push(m[1]);
            }
            return this;
        },
        find(selector) {
            if (selector === '.kanban-card') {
                return {
                    length: col.cards.length,
                    each(cb) { col.cards.forEach(id => cb.call({ dataset: { id } })); }
                };
            }
            if (selector === '.kanban-load-more-btn') return { remove() { col.more = null; } };
            return { length: 0, remove() {} };
        },
        closest() {
            return { find: () => ({ text(v) { col.badge = String(v); } }) };
        }
    };
}
function jquery(arg) {
    if (typeof arg === 'function') return { ready() {}, on() {} };
    if (arg && arg.__document) return { ready() {}, on() {} };
    if (arg === '.kanban-column-body') return { html(v) {
        STATUSES.forEach(status => {
            columns[status].cards = []; columns[status].more = null;
            columns[status].spinner = String(v).includes('spinner');
        });
        return this;
    } };
    if (arg === '.kanban-column .badge') return { text(v) {
        STATUSES.forEach(status => { columns[status].badge = String(v); });
        return this;
    } };
    const status = STATUSES.find(s => SELECTORS[s] === arg);
    if (status) return bodyWrapper(status);
    return { length: 0, html() { return this; }, text() { return this; }, val: () => '', find: () => ({ length: 0 }) };
}

let deferNext = false;
let failNext = false;
const deferred = [];
const pageRequests = [];
// jqXHR の替身。後処理は complete: ではなく .always で登録されるため（#1559レビュー中1）、
// always を持ち、解決済みなら登録時に即実行する。
function xhrStub() {
    const callbacks = [];
    let resolved = false;
    return {
        always(cb) { if (resolved) cb(); else callbacks.push(cb); return this; },
        resolve() { resolved = true; callbacks.forEach(cb => cb()); }
    };
}
jquery.ajax = options => {
    const xhr = xhrStub();
    if (String(options.url).includes('/status')) {
        options.success({ code: 200 });
        if (options.complete) options.complete();
        xhr.resolve();
        return xhr;
    }
    pageRequests.push(Object.assign({}, options.data));
    const respond = () => {
        const ids = datasets[options.data.status];
        const start = (options.data.current - 1) * options.data.size;
        const records = ids.slice(start, start + options.data.size)
            .map(id => ({ id, projectName: '案件', engineerName: '要員' }));
        options.success({ code: 200, data: {
            records, total: ids.length, current: options.data.current,
            pages: Math.ceil(ids.length / options.data.size) } });
        if (options.complete) options.complete();
        xhr.resolve();
    };
    if (deferNext) {
        deferNext = false;
        deferred.push({
            resolve: respond,
            reject: () => { options.error(new Error('network')); if (options.complete) options.complete(); xhr.resolve(); }
        });
        return xhr;
    }
    if (failNext) {
        failNext = false;
        options.error(new Error('network'));
        if (options.complete) options.complete();
        xhr.resolve();
        return xhr;
    }
    respond();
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
        + '\n;globalThis.__load = loadKanbanData; globalThis.__more = loadMoreKanbanColumn;'
        + ' globalThis.__updateStatus = updateProposalStatus;',
    sandbox, { filename: 'proposal-kanban.js' });

function assertUnique(status) {
    assert.strictEqual(new Set(columns[status].cards).size, columns[status].cards.length,
        status + '列に重複カードがない');
}

sandbox.__load();
assert.strictEqual(columns['成約'].cards.length, 20);
assert.deepStrictEqual(columns['成約'].more, { shown: 20, total: 100, disabled: false },
    '初期表示は (20/100)');

sandbox.__more('成約');
assert.strictEqual(columns['成約'].cards.length, 40, '次の20件が追加される');
assert.deepStrictEqual(columns['成約'].more, { shown: 40, total: 100, disabled: false },
    '累計 (40/100) になる（#301）');
assertUnique('成約');

// 連打: 取得中はボタン無効化＋再呼び出しでも二重取得しない。
const requestsBefore = pageRequests.length;
deferNext = true;
sandbox.__more('成約');
assert.strictEqual(pageRequests.length, requestsBefore + 1, '1回だけ取得する');
assert.strictEqual(columns['成約'].more.disabled, true, '取得中はボタンが無効化される');
assert.strictEqual(columns['成約'].more.shown, 40, '取得中も累計は変わらない');
sandbox.__more('成約');
sandbox.__more('成約');
assert.strictEqual(pageRequests.length, requestsBefore + 1, '連打で二重取得しない');
deferred.shift().resolve();
assert.strictEqual(columns['成約'].cards.length, 60);
assert.deepStrictEqual(columns['成約'].more, { shown: 60, total: 100, disabled: false });
assertUnique('成約');

// 取得失敗: カードは増えず、ボタンが有効に戻って再試行できる。
failNext = true;
sandbox.__more('成約');
assert.strictEqual(columns['成約'].cards.length, 60, '失敗時はカードが増えない');
assert.deepStrictEqual(columns['成約'].more, { shown: 60, total: 100, disabled: false },
    '失敗後はボタンが有効に戻る');
sandbox.__more('成約');
assert.strictEqual(columns['成約'].cards.length, 80, '再試行で追加される');
assertUnique('成約');

// ドラッグ移動後の追加取得: 移動元で繰り上がった1件を飛ばさず、
// 移動先で末尾を重複させない。
resetDatasets({ '書類選考中': 45, '一次面接': 45 });
sandbox.__load();
assert.strictEqual(columns['書類選考中'].cards.length, 20);
assert.strictEqual(columns['一次面接'].cards.length, 20);
const movedId = columns['書類選考中'].cards[0];
const promotedId = String(datasets['書類選考中'][20]); // 移動で表示範囲へ繰り上がる21件目
columns['書類選考中'].cards = columns['書類選考中'].cards.filter(id => id !== movedId);
columns['一次面接'].cards.push(movedId);
datasets['書類選考中'] = datasets['書類選考中'].filter(id => String(id) !== movedId);
datasets['一次面接'].push(Number(movedId));

sandbox.__more('書類選考中');
assert.strictEqual(columns['書類選考中'].cards.length, 39, '移動元は表示済み19件+20件になる');
assert.ok(columns['書類選考中'].cards.includes(promotedId), '繰り上がった1件を飛ばさない');
assert.deepStrictEqual(columns['書類選考中'].more, { shown: 39, total: 44, disabled: false });
assertUnique('書類選考中');

sandbox.__more('一次面接');
assert.strictEqual(columns['一次面接'].cards.length, 42, '移動先は先頭41件の未表示21件が追加される');
assert.deepStrictEqual(columns['一次面接'].more, { shown: 42, total: 46, disabled: false });
assertUnique('一次面接');

// 全件表示後はボタンが消える。
sandbox.__more('書類選考中');
assert.strictEqual(columns['書類選考中'].cards.length, 44);
assert.strictEqual(columns['書類選考中'].more, null, '全件表示後はボタンが消える');
assertUnique('書類選考中');

// ドラッグ成功後は両列の「さらに表示 (shown/total)」が新しい件数になる。
resetDatasets({ '書類選考中': 45, '一次面接': 45 });
sandbox.__load();
assert.deepStrictEqual(columns['書類選考中'].more, { shown: 20, total: 45, disabled: false });
assert.deepStrictEqual(columns['一次面接'].more, { shown: 20, total: 45, disabled: false });
const dragId = columns['書類選考中'].cards[0];
columns['書類選考中'].cards = columns['書類選考中'].cards.filter(id => id !== dragId);
columns['一次面接'].cards.push(dragId);
datasets['書類選考中'] = datasets['書類選考中'].filter(id => String(id) !== dragId);
datasets['一次面接'].push(Number(dragId));
sandbox.__updateStatus(dragId, '書類選考中', '一次面接', {}, null, 0);
assert.deepStrictEqual(columns['書類選考中'].more, { shown: 19, total: 44, disabled: false },
    '移動元のさらに表示が (19/44) に更新される');
assert.deepStrictEqual(columns['一次面接'].more, { shown: 21, total: 46, disabled: false },
    '移動先のさらに表示が (21/46) に更新される');

// 追加取得の進行中に全件再取得したら、遅れた旧応答で上書きされず spinner も残らない。
resetDatasets({ '成約': 61 });
sandbox.__load();
assert.strictEqual(columns['成約'].cards.length, 20);
deferNext = true;
sandbox.__more('成約'); // 旧世代の追加取得（未応答）
resetDatasets({ '成約': 25 }); // サーバー側の件数が変わった状態で再取得する
const freshIds = datasets['成約'].slice(0, 20).map(String);
sandbox.__load();
assert.deepStrictEqual(columns['成約'].cards, freshIds, '再取得の結果が表示される');
assert.deepStrictEqual(columns['成約'].more, { shown: 20, total: 25, disabled: false });
assert.strictEqual(columns['成約'].spinner, false, 'spinner が残らない');
deferred.shift().resolve(); // 旧世代の応答が遅れて返る
assert.deepStrictEqual(columns['成約'].cards, freshIds, '旧応答がカードを上書きしない');
assert.deepStrictEqual(columns['成約'].more, { shown: 20, total: 25, disabled: false },
    '旧応答が件数を上書きしない');
assert.strictEqual(columns['成約'].badge, '25', '旧応答がバッジを上書きしない');
assert.strictEqual(columns['成約'].spinner, false);

console.log('ok - さらに表示は累計（表示済み/実件数）を出し、連打・移動後追加で重複/欠落しない');
