/*
 * #1603（PR #1606 review 低1）: マイ経費の保存が SES.pwaQueue.request を実際に通る回帰検査。
 * Issue1603MyExpensePwaQueueKeysTest は項目集合の文字列照合だけだったため、ここでは
 * 実物の pwa-queue.js を読み込み、IndexedDB・fetch・document 等を代用品に差し替えて
 * 保存動作そのものを実行する。counterpartyName・hasInvoiceReg・invoiceRegNo が
 * オンライン即時送信（POST/PUT）でも、オフライン保存→復帰後の同期でも落ちないことを固定する。
 * あわせて 409 競合時の画面（renderConflict）が新しい値比較と項目名の受け渡しを
 * 実際に使っていることを、競合画面の HTML で固定する（PR #1606 第2回 review 低1。
 * 比較を JSON.stringify に戻したり項目名を渡さなくなると、この検査が落ちる）。
 * 実行: node src/test/resources/js/issue1603-expense-pwa-queue-request-test.js
 * （Maven/CI では Issue1603ExpensePwaQueueRequestJsTest が node で実行する）
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

// ---- IndexedDB の代用品（pwa-queue.js が使う範囲だけ） ----
// 実物と同じく put/get で複製し、request・cursor・transaction 完了は非同期に通知する。
function createFakeIndexedDb() {
    const databases = new Map(); // dbName -> Map(storeName -> {keyPath, records: Map})

    function keyRangeTest(range, value) {
        if (!range) return true;
        if (range.only !== undefined) return value === range.only;
        if (range.upper !== undefined) return range.upperOpen ? value < range.upper : value <= range.upper;
        return true;
    }

    function makeStore(tx, storeDef) {
        const schedule = job => tx._schedule(job);
        const request = produce => {
            const req = { result: undefined, error: null, onsuccess: null, onerror: null };
            schedule(() => {
                req.result = produce();
                if (req.onsuccess) req.onsuccess();
            });
            return req;
        };
        const cursorRequest = (entries, keyOnly) => {
            const req = { result: null, error: null, onsuccess: null, onerror: null };
            let index = 0;
            const step = () => {
                if (index >= entries.length) {
                    req.result = null;
                } else {
                    const [primaryKey, record] = entries[index++];
                    req.result = {
                        primaryKey,
                        value: keyOnly ? undefined : structuredClone(record),
                        continue() { schedule(step); },
                        update(value) { storeDef.records.set(primaryKey, structuredClone(value)); },
                        delete() { storeDef.records.delete(primaryKey); }
                    };
                }
                if (req.onsuccess) req.onsuccess();
            };
            schedule(step);
            return req;
        };
        const sortedEntries = () => [...storeDef.records.entries()]
            .sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
        return {
            transaction: tx,
            createIndex() {},
            put(value) {
                const key = value[storeDef.keyPath];
                return request(() => { storeDef.records.set(key, structuredClone(value)); return key; });
            },
            get(key) {
                return request(() => {
                    const record = storeDef.records.get(key);
                    return record === undefined ? undefined : structuredClone(record);
                });
            },
            getAll() {
                return request(() => sortedEntries().map(([, record]) => structuredClone(record)));
            },
            openCursor() { return cursorRequest(sortedEntries(), false); },
            delete(key) { return request(() => { storeDef.records.delete(key); }); },
            clear() { return request(() => { storeDef.records.clear(); }); },
            index(indexName) {
                const matching = range => sortedEntries()
                    .filter(([, record]) => keyRangeTest(range, record[indexName]));
                return {
                    getAll(value) {
                        return request(() => matching({ only: value })
                            .map(([, record]) => structuredClone(record)));
                    },
                    count(range) { return request(() => matching(range).length); },
                    openCursor(range) { return cursorRequest(matching(range), false); },
                    openKeyCursor(range) { return cursorRequest(matching(range), true); }
                };
            }
        };
    }

    function makeTransaction(dbDef, storeNames) {
        const tx = {
            error: null, oncomplete: null, onerror: null, onabort: null,
            _pending: 0, _aborted: false, _finished: false,
            _schedule(job) {
                tx._pending++;
                queueMicrotask(() => {
                    if (!tx._aborted) job();
                    tx._pending--;
                    tx._maybeComplete();
                });
            },
            _maybeComplete() {
                if (tx._finished || tx._pending > 0) return;
                tx._finished = true;
                queueMicrotask(() => {
                    if (tx._aborted) { if (tx.onabort) tx.onabort(); }
                    else if (tx.oncomplete) tx.oncomplete();
                });
            },
            abort() { tx._aborted = true; tx._maybeComplete(); },
            objectStore(name) {
                // storeNames=null は upgrade transaction（作成途中の store も引ける）。
                assert.ok(storeNames === null || storeNames.includes(name),
                    'transaction 対象外の store: ' + name);
                return makeStore(tx, dbDef.get(name));
            }
        };
        // request を1件も出さない transaction でも完了を通知する。
        queueMicrotask(() => tx._maybeComplete());
        return tx;
    }

    const indexedDB = {
        open(name, version) {
            const req = { result: null, error: null, transaction: null,
                onupgradeneeded: null, onsuccess: null, onerror: null };
            queueMicrotask(() => {
                const isNew = !databases.has(name);
                if (isNew) databases.set(name, new Map());
                const dbDef = databases.get(name);
                const db = {
                    objectStoreNames: { contains: storeName => dbDef.has(storeName) },
                    createObjectStore(storeName, options) {
                        dbDef.set(storeName, { keyPath: options.keyPath, records: new Map() });
                        return makeStore(makeTransaction(dbDef, [storeName]), dbDef.get(storeName));
                    },
                    transaction(storeNames) {
                        return makeTransaction(dbDef,
                            Array.isArray(storeNames) ? storeNames : [storeNames]);
                    },
                    close() {}
                };
                req.result = db;
                if (isNew && req.onupgradeneeded) {
                    req.transaction = makeTransaction(dbDef, null);
                    req.onupgradeneeded({ oldVersion: 0, newVersion: version });
                }
                if (req.onsuccess) req.onsuccess();
            });
            return req;
        }
    };
    const IDBKeyRange = {
        only: value => ({ only: value }),
        upperBound: (value, open) => ({ upper: value, upperOpen: Boolean(open) })
    };
    // 検査用に保存済み record を直接読む（queue store の中身）。
    const storedRecords = storeName => {
        const dbDef = databases.get('ses-pwa-self-service');
        const storeDef = dbDef && dbDef.get(storeName);
        return storeDef ? [...storeDef.records.values()].map(record => structuredClone(record)) : [];
    };
    return { indexedDB, IDBKeyRange, storedRecords };
}

// ---- ブラウザ環境の代用品を組み立てて実物の pwa-queue.js を読み込む ----
function loadPwaQueue() {
    const fakeDb = createFakeIndexedDb();
    const fetchCalls = [];
    const listeners = new Map();
    const storage = new Map();
    const cookies = new Map([['XSRF-TOKEN', 'test-csrf-token']]);

    const jsonResponse = data => ({
        ok: true, status: 200, redirected: false, url: '',
        headers: { get: () => 'application/json' },
        json: async () => ({ code: 200, data })
    });
    // 競合検査用: 設定すると drafts への送信が 409（競合 data 付き）を返す。
    let conflictData = null;
    const fetchStub = async (url, options = {}) => {
        const call = {
            url, method: options.method || 'GET',
            headers: options.headers || {},
            body: options.body ? JSON.parse(options.body) : null
        };
        fetchCalls.push(call);
        if (url === '/api/my/session-context') {
            return jsonResponse({ userScope: 'scope-test', restoreAvailable: true, preserveQueue: true });
        }
        if (/^\/api\/my\/pwa\/expenses\/drafts(?:\/\d+)?$/.test(url)) {
            if (conflictData) {
                return {
                    ok: false, status: 409, redirected: false, url: '',
                    headers: { get: () => 'application/json' },
                    json: async () => ({ code: 409, data: conflictData })
                };
            }
            return jsonResponse({ version: 1 });
        }
        throw new Error('unexpected fetch: ' + call.method + ' ' + url);
    };

    // 競合画面の描画先（render が使う要素だけ）。innerHTML を検査対象にする。
    const elements = new Map(['pwa-queue-panel', 'pwa-queue-status', 'pwa-conflicts', 'pwa-restore-link']
        .map(id => [id, {
            hidden: true, textContent: '', innerHTML: '',
            replaceChildren() { this.innerHTML = ''; }
        }]));
    const documentStub = {
        readyState: 'complete',
        visibilityState: 'visible',
        addEventListener() {},
        getElementById: id => elements.get(id) || null,
        get cookie() {
            return [...cookies.entries()].map(([k, v]) => k + '=' + v).join('; ');
        },
        set cookie(text) {
            const [pair] = String(text).split(';');
            const eq = pair.indexOf('=');
            if (eq > 0) cookies.set(pair.slice(0, eq).trim(), pair.slice(eq + 1).trim());
        }
    };

    // window はブラウザと同じく global そのものにする（window.SES が裸の SES になる）。
    const sandbox = {
        console,
        document: documentStub,
        navigator: { onLine: true },
        location: { protocol: 'http:', href: '' },
        localStorage: {
            getItem: key => (storage.has(key) ? storage.get(key) : null),
            setItem: (key, value) => storage.set(key, String(value)),
            removeItem: key => storage.delete(key)
        },
        indexedDB: fakeDb.indexedDB,
        IDBKeyRange: fakeDb.IDBKeyRange,
        fetch: fetchStub,
        crypto: globalThis.crypto,
        btoa: globalThis.btoa,
        TextEncoder,
        performance,
        setTimeout,
        clearTimeout,
        // 定期確認用 timer で node プロセスを終わらせなくしない。
        setInterval: () => 0,
        clearInterval: () => {},
        CustomEvent: class {
            constructor(type, init) { this.type = type; this.detail = init && init.detail; }
        },
        addEventListener(type, handler) {
            if (!listeners.has(type)) listeners.set(type, []);
            listeners.get(type).push(handler);
        },
        removeEventListener() {},
        dispatchEvent(event) {
            (listeners.get(event.type) || []).slice().forEach(handler => handler(event));
            return true;
        }
    };
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(read('src/main/resources/static/js/pwa-queue.js'), sandbox,
        { filename: 'pwa-queue.js' });
    const realmParse = text => vm.runInContext('JSON.parse(' + JSON.stringify(text) + ')', sandbox);
    return {
        sandbox, fetchCalls, storedRecords: fakeDb.storedRecords, realmParse, elements,
        setConflictData: data => { conflictData = data; }
    };
}

async function waitFor(condition, label) {
    for (let i = 0; i < 200; i++) {
        if (condition()) return;
        await new Promise(resolve => setTimeout(resolve, 5));
    }
    assert.fail('待ち時間内に成立しなかった: ' + label);
}

// my-expenses.js（saveExpense）と同じ形の spec。
function expenseSpec(method, id, payload) {
    return {
        screen: 'expense',
        method,
        path: id ? '/api/my/pwa/expenses/drafts/' + id : '/api/my/pwa/expenses/drafts',
        month: payload.expenseDate.slice(0, 7),
        baseVersion: 0,
        resourceKey: id ? 'expense:' + id : 'expense:new:' + Date.now() + ':' + Math.random(),
        payload
    };
}

async function main() {
    const { sandbox, fetchCalls, storedRecords, realmParse, elements, setConflictData } = loadPwaQueue();
    const pwaQueue = sandbox.SES.pwaQueue;
    assert.ok(pwaQueue && typeof pwaQueue.request === 'function', 'SES.pwaQueue.request が公開される');
    await pwaQueue.whenReady();
    assert.strictEqual(pwaQueue.getScope(), 'scope-test', 'bootstrap で scope が確定する');

    const draftCalls = () => fetchCalls.filter(call => call.url.startsWith('/api/my/pwa/expenses/drafts'));
    // payload の plain object 判定は vm 側 realm の Object.prototype で行われるため、
    // ブラウザで画面が組み立てるのと同じく vm 側 realm の object として渡す。
    const request = spec => pwaQueue.request(realmParse(JSON.stringify(spec)));

    // ---- オンライン新規（POST）: 支払先・インボイス3項目に値がある場合 ----
    const created = await request(expenseSpec('POST', null, {
        expenseDate: '2026-12-20', category: '交通費', amount: '1200', description: '客先訪問',
        counterpartyName: 'テスト商事', hasInvoiceReg: 1, invoiceRegNo: 'T1234567890123'
    }));
    assert.strictEqual(created.queued, false, 'オンライン新規は即時送信される');
    assert.strictEqual(draftCalls().length, 1, 'drafts へ1回だけ送る');
    assert.strictEqual(draftCalls()[0].method, 'POST');
    assert.strictEqual(draftCalls()[0].url, '/api/my/pwa/expenses/drafts');
    assert.deepStrictEqual(
        (({ counterpartyName, hasInvoiceReg, invoiceRegNo }) =>
            ({ counterpartyName, hasInvoiceReg, invoiceRegNo }))(draftCalls()[0].body.payload),
        { counterpartyName: 'テスト商事', hasInvoiceReg: 1, invoiceRegNo: 'T1234567890123' },
        'POST の送信 payload に3項目が残る');
    assert.strictEqual(storedRecords('queue').length, 0, '送信完了後は端末に残らない');

    // ---- オンライン編集（PUT）: id 付き・インボイス登録なし（0）・支払先と登録番号は null ----
    const updated = await request(expenseSpec('PUT', 42, {
        id: 42, expenseDate: '2026-12-21', category: '会議費', amount: '3000', description: null,
        counterpartyName: null, hasInvoiceReg: 0, invoiceRegNo: null
    }));
    assert.strictEqual(updated.queued, false, 'オンライン編集は即時送信される');
    assert.strictEqual(draftCalls().length, 2, 'drafts へもう1回送る');
    assert.strictEqual(draftCalls()[1].method, 'PUT');
    assert.strictEqual(draftCalls()[1].url, '/api/my/pwa/expenses/drafts/42');
    assert.strictEqual(draftCalls()[1].body.payload.id, 42, 'PUT の payload に id が残る');
    assert.deepStrictEqual(
        (({ counterpartyName, hasInvoiceReg, invoiceRegNo }) =>
            ({ counterpartyName, hasInvoiceReg, invoiceRegNo }))(draftCalls()[1].body.payload),
        { counterpartyName: null, hasInvoiceReg: 0, invoiceRegNo: null },
        'PUT の送信 payload に3項目（null・0）が残る');
    assert.strictEqual(storedRecords('queue').length, 0, '編集の送信完了後も端末に残らない');

    // ---- オフライン保存 → 復帰後の同期: 3項目（空文字・未選択 null 含む）が残る ----
    sandbox.navigator.onLine = false;
    const queued = await request(expenseSpec('POST', null, {
        expenseDate: '2026-12-22', category: '消耗品費', amount: '800', description: null,
        counterpartyName: '', hasInvoiceReg: null, invoiceRegNo: null
    }));
    assert.strictEqual(queued.queued, true, 'オフラインでは端末に保存される');
    assert.strictEqual(draftCalls().length, 2, 'オフライン中は送信しない');
    const stored = storedRecords('queue');
    assert.strictEqual(stored.length, 1, 'オフライン下書きが1件保存される');
    assert.deepStrictEqual(
        (({ counterpartyName, hasInvoiceReg, invoiceRegNo }) =>
            ({ counterpartyName, hasInvoiceReg, invoiceRegNo }))(stored[0].payload),
        { counterpartyName: '', hasInvoiceReg: null, invoiceRegNo: null },
        '保存された下書きに3項目が残る');

    sandbox.navigator.onLine = true;
    sandbox.dispatchEvent({ type: 'online' });
    await waitFor(() => draftCalls().length === 3, '復帰後に同期送信される');
    await pwaQueue.flush();
    assert.strictEqual(draftCalls()[2].method, 'POST');
    assert.deepStrictEqual(
        (({ counterpartyName, hasInvoiceReg, invoiceRegNo }) =>
            ({ counterpartyName, hasInvoiceReg, invoiceRegNo }))(draftCalls()[2].body.payload),
        { counterpartyName: '', hasInvoiceReg: null, invoiceRegNo: null },
        '同期送信の payload に3項目が残る');
    assert.strictEqual(storedRecords('queue').length, 0, '同期完了後は端末に残らない');

    // ---- 409 競合: 競合画面の HTML が新しい比較と項目名の受け渡しを使う ----
    // サーバーの conflictFields と同じ形（全項目の serverValue/clientValue）で返す。
    // 金額はサーバーが数値・端末がカンマ付き文字列で、同じ金額として扱われるはず。
    // 比較を JSON.stringify に戻す、または項目名を渡さなくなると金額の行が
    // 誤って出るため、この検査が落ちる（PR #1606 第2回 review 低1）。
    setConflictData({
        type: 'CONFLICT', resourceId: 43, serverVersion: 2,
        fields: [
            { name: 'expenseDate', serverValue: '2026-12-23', clientValue: '2026-12-23' },
            { name: 'category', serverValue: '交通費', clientValue: '交通費' },
            { name: 'amount', serverValue: 1200, clientValue: '1,200' },
            { name: 'description', serverValue: '客先訪問', clientValue: '客先訪問' },
            { name: 'counterpartyName', serverValue: 'サーバー商事', clientValue: 'テスト商事' },
            { name: 'hasInvoiceReg', serverValue: 0, clientValue: 1 },
            { name: 'invoiceRegNo', serverValue: 'T1111111111111', clientValue: 'T2222222222222' }
        ]
    });
    const conflicted = await request(expenseSpec('PUT', 43, {
        id: 43, expenseDate: '2026-12-23', category: '交通費', amount: '1,200', description: '客先訪問',
        counterpartyName: 'テスト商事', hasInvoiceReg: 1, invoiceRegNo: 'T2222222222222'
    }));
    assert.strictEqual(conflicted.conflict, true, '409 で競合として返る');
    const conflictHtml = elements.get('pwa-conflicts').innerHTML;
    assert.ok(conflictHtml.includes('競合: 経費（2026-12-23）'),
        '競合の見出しが出る: ' + conflictHtml);
    assert.ok(conflictHtml.includes(
        '<li>支払先: サーバー（現在）「サーバー商事」 / 端末（あなたの入力）「テスト商事」</li>'),
        '支払先の違いが項目名付きで出る: ' + conflictHtml);
    assert.ok(conflictHtml.includes(
        '<li>登録番号: サーバー（現在）「T1111111111111」 / 端末（あなたの入力）「T2222222222222」</li>'),
        '登録番号の違いが項目名付きで出る: ' + conflictHtml);
    // hasInvoiceReg は 0/1 のままではなく、項目名を受けた文言（ない／ある）で出る。
    assert.ok(conflictHtml.includes(
        '<li>インボイス登録有無: サーバー（現在）「ない」 / 端末（あなたの入力）「ある」</li>'),
        'インボイス登録有無が文言で出る: ' + conflictHtml);
    // 同じ内容の項目は違いとして出ない（金額は数値とカンマ付き文字列の表記差だけ）。
    for (const label of ['日付', '費目', '金額', '内容']) {
        assert.ok(!conflictHtml.includes('<li>' + label + ':'),
            label + ' は同じ内容なので違いとして出ない: ' + conflictHtml);
    }
    assert.strictEqual((conflictHtml.match(/<li>/g) || []).length, 3,
        '違う項目は支払先・インボイス登録有無・登録番号の3件だけ: ' + conflictHtml);
    assert.strictEqual(elements.get('pwa-queue-panel').hidden, false, '競合パネルが表示される');
    assert.ok(elements.get('pwa-queue-status').textContent.includes('競合 1 件'),
        '状態表示が競合件数を出す: ' + elements.get('pwa-queue-status').textContent);
    const conflictRecords = storedRecords('queue');
    assert.strictEqual(conflictRecords.length, 1, '競合した下書きが端末に残る');
    assert.strictEqual(conflictRecords[0].status, 'CONFLICT', '保存状態が CONFLICT になる');

    console.log('issue1603-expense-pwa-queue-request-test: OK');
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
