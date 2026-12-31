/*
 * #1672: 切断中の下書きが復帰後の送信で断られ同期エラー（ERROR）になった後、
 * 画面を移っても（新しいdocumentでも）復元の入口が出て、再認証後に理由と内容を
 * 見て破棄できること。勤怠・経費の両種別で固定する。
 * 実物の pwa-queue.js を読み込み、IndexedDB・fetch・document 等を代用品に差し替える。
 * 実行: node src/test/resources/js/issue1672-pwa-error-restore-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

// ---- IndexedDB の代用品（issue1603 の検査と同じもの） ----
// 複製は読み込み先documentのrealmで行う（実ブラウザでは同一realmのため、
// isPlainObjectのprototype判定が代用品のrealm差で落ちないようにする）。
let realmClone = value => structuredClone(value);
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
                        value: keyOnly ? undefined : realmClone(record),
                        continue() { schedule(step); },
                        update(value) { storeDef.records.set(primaryKey, realmClone(value)); },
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
                return request(() => { storeDef.records.set(key, realmClone(value)); return key; });
            },
            get(key) {
                return request(() => {
                    const record = storeDef.records.get(key);
                    return record === undefined ? undefined : realmClone(record);
                });
            },
            getAll() {
                return request(() => sortedEntries().map(([, record]) => realmClone(record)));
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
                            .map(([, record]) => realmClone(record)));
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
        return storeDef ? [...storeDef.records.values()].map(record => realmClone(record)) : [];
    };
    return { indexedDB, IDBKeyRange, storedRecords };
}

// ---- 画面遷移をまたいで共有する端末状態（IndexedDB・localStorage・cookie） ----
function createDevice() {
    return {
        fakeDb: createFakeIndexedDb(),
        storage: new Map(),
        cookies: new Map([['XSRF-TOKEN', 'test-csrf-token']]),
        rejectDrafts: false
    };
}

function loadDocument(device) {
    const fetchCalls = [];
    const listeners = new Map();
    const jsonResponse = data => ({
        ok: true, status: 200, redirected: false, url: '',
        headers: { get: () => 'application/json' },
        json: async () => ({ code: 200, data })
    });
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
        if (url === '/api/my/pwa/restore/reauthenticate') {
            return jsonResponse({ proof: 'proof-test' });
        }
        if (url === '/api/my/pwa/restore/confirm') {
            const now = Date.now();
            return jsonResponse({
                documentNonce: call.body.documentNonce,
                userScope: call.body.userScope,
                serverTime: new Date(now).toISOString(),
                permitExpiresAt: new Date(now + 10 * 60 * 1000).toISOString()
            });
        }
        if (url.startsWith('/api/my/pwa/')) {
            if (device.rejectDrafts) {
                return {
                    ok: false, status: 400, redirected: false, url: '',
                    headers: { get: () => 'application/json' },
                    json: async () => ({ code: 400, message: '対象日時点の所属法人・組織が確認できません' })
                };
            }
            return jsonResponse({ version: 1 });
        }
        throw new Error('unexpected fetch: ' + call.method + ' ' + url);
    };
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
            return [...device.cookies.entries()].map(([k, v]) => k + '=' + v).join('; ');
        },
        set cookie(text) {
            const [pair] = String(text).split(';');
            const eq = pair.indexOf('=');
            if (eq > 0) device.cookies.set(pair.slice(0, eq).trim(), pair.slice(eq + 1).trim());
        }
    };
    const sandbox = {
        console,
        document: documentStub,
        navigator: { onLine: true },
        location: { protocol: 'http:', href: '' },
        localStorage: {
            getItem: key => (device.storage.has(key) ? device.storage.get(key) : null),
            setItem: (key, value) => device.storage.set(key, String(value)),
            removeItem: key => device.storage.delete(key)
        },
        indexedDB: device.fakeDb.indexedDB,
        IDBKeyRange: device.fakeDb.IDBKeyRange,
        fetch: fetchStub,
        crypto: globalThis.crypto,
        btoa: globalThis.btoa,
        TextEncoder,
        performance,
        setTimeout,
        clearTimeout,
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
    realmClone = vm.runInContext('value => JSON.parse(JSON.stringify(value))', sandbox);
    vm.runInContext(read('src/main/resources/static/js/pwa-queue.js'), sandbox,
        { filename: 'pwa-queue.js' });
    const realmParse = text => vm.runInContext('JSON.parse(' + JSON.stringify(text) + ')', sandbox);
    return { sandbox, fetchCalls, elements, realmParse, queue: sandbox.SES.pwaQueue };
}

async function waitFor(condition, label) {
    for (let i = 0; i < 200; i++) {
        if (condition()) return;
        await new Promise(resolve => setTimeout(resolve, 5));
    }
    assert.fail('待ち時間内に成立しなかった: ' + label);
}

async function main() {
    const device = createDevice();
    const stored = () => device.fakeDb.storedRecords('queue');

    // ---- 1つ目の画面: 切断中に勤怠・経費の下書きを保存し、復帰後に断られる ----
    const first = loadDocument(device);
    await first.queue.whenReady();
    const request = spec => first.queue.request(first.realmParse(JSON.stringify(spec)));
    first.sandbox.navigator.onLine = false;
    const attendance = await request({
        screen: 'attendance', method: 'POST', path: '/api/my/pwa/attendance/daily',
        month: '2026-12', baseVersion: 0, resourceKey: 'attendance:2026-12',
        payload: {
            workDate: '2026-12-20', clockIn: '09:00', clockOut: '18:00', breaks: null,
            breakMinutes: 60, workType: '出勤', workplaceType: '在宅', remarks: null
        }
    });
    assert.strictEqual(attendance.queued, true, '切断中の勤怠は端末に保存される');
    const expense = await request({
        screen: 'expense', method: 'POST', path: '/api/my/pwa/expenses/drafts',
        month: '2026-12', baseVersion: 0, resourceKey: 'expense:new:1672',
        payload: {
            expenseDate: '2026-12-20', category: '交通費', amount: '1200', description: null,
            counterpartyName: null, hasInvoiceReg: null, invoiceRegNo: null
        }
    });
    assert.strictEqual(expense.queued, true, '切断中の経費は端末に保存される');

    device.rejectDrafts = true;
    first.sandbox.navigator.onLine = true;
    first.sandbox.dispatchEvent({ type: 'online' });
    await waitFor(() => stored().length === 2
        && stored().every(record => record.status === 'ERROR'), '復帰後の送信が断られてERRORになる');
    await first.queue.render();
    assert.ok(first.elements.get('pwa-conflicts').innerHTML.includes('同期エラー'),
        '同じ画面では同期エラーが出る');

    // ---- 画面を移る（新しいdocument）: 復元の入口が出る ----
    const second = loadDocument(device);
    await second.queue.whenReady();
    await second.queue.render();
    assert.strictEqual(second.elements.get('pwa-queue-panel').hidden, false,
        '画面遷移後も同期キューの枠が出る');
    assert.strictEqual(second.elements.get('pwa-restore-link').hidden, false,
        '画面遷移後も復元の入口が出る');
    assert.ok(second.elements.get('pwa-queue-status').textContent.includes('2 件'),
        'ロック中の下書き2件と出る: ' + second.elements.get('pwa-queue-status').textContent);
    assert.strictEqual(second.queue.draftLossSummary().locked, 2,
        'logout確認でもERROR下書きを数える');

    // ---- 再認証して復元: 理由と内容が見え、破棄できる。自動再送はしない ----
    await second.queue.prepareRestore('password');
    const result = await second.queue.confirmRestore();
    assert.strictEqual(result.restored, 2, 'ERROR下書き2件が復元される');
    const draftSends = second.fetchCalls.filter(call =>
        call.url.startsWith('/api/my/pwa/attendance') || call.url.startsWith('/api/my/pwa/expenses'));
    assert.strictEqual(draftSends.length, 0, 'ERRORは復元時に自動再送されない');
    const drafts = await second.queue.getOfflineDrafts();
    assert.strictEqual(drafts.length, 2, '復元したERROR下書きが一覧に出る');
    assert.ok(drafts.every(draft => draft.status === 'ERROR'
        && draft.error && draft.error.includes('所属法人・組織が確認できません')),
        '同期エラーの理由が付く');
    assert.ok(drafts.some(draft => draft.screen === 'attendance'
        && draft.payload && draft.payload.workDate === '2026-12-20'), '勤怠の内容が見える');
    assert.ok(drafts.some(draft => draft.screen === 'expense'
        && draft.payload && draft.payload.amount === '1200'), '経費の内容が見える');
    await second.queue.render();
    assert.ok(second.elements.get('pwa-conflicts').innerHTML.includes('破棄して再入力'),
        '通常画面でも破棄の入口が出る');

    for (const draft of drafts) {
        assert.strictEqual(await second.queue.discardDraft(draft.clientRequestId), true,
            'ERROR下書きを破棄できる');
    }
    assert.strictEqual(stored().length, 0, '破棄後は端末に残らない');

    console.log('issue1672-pwa-error-restore-test: OK');
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
