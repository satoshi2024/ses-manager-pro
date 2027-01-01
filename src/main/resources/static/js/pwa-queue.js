/* 要員PWAの最小draft/queue。API/portal/document/給与等のレスポンスは保存しない。 */
'use strict';

(() => {
    const DB_NAME = 'ses-pwa-self-service';
    const DB_VERSION = 2;
    const STORE = 'queue';
    const META_STORE = 'meta';
    const MAX_AGE_MS = 30 * 24 * 60 * 60 * 1000;
    const MAX_PAYLOAD_BYTES = 32 * 1024;
    const MAX_PAYLOAD_DEPTH = 8;
    const CLAIM_LEASE_MS = 30000;
    const FORBIDDEN_KEY = /(password|token|secret|payroll|salary|bank|mynumber|receipt|attachment|binary|blob|file|document)/i;
    const ALLOWED_PATHS = [
        /^\/api\/my\/pwa\/attendance\/daily$/,
        /^\/api\/my\/pwa\/timesheet\/daily$/,
        /^\/api\/my\/pwa\/expenses\/drafts(?:\/\d+)?$/,
        /^\/api\/my\/pwa\/change-requests\/drafts$/
    ];
    const state = {
        scope: null,
        paused: false,
        flushing: false,
        flushPromise: null,
        initialized: false,
        ready: null,
        inFlight: new Map(),
        resourceLocks: new Map(),
        revocationEpoch: null,
        quarantined: false,
        documentNonce: newDocumentNonce(),
        documentGeneration: 0,
        candidateRestoreScope: null,
        lockedDraftCount: 0,
        newRequestIds: new Set(),
        restoredRequestIds: new Set(),
        restoreProof: null,
        restoreScope: null,
        permitDeadline: null,
        permitServerTime: null,
        permitWallTime: null,
        permitMonotonicTime: null,
        // server（session-context）が返す「このsessionでロック中の下書きを復元できるか」。null=未確認。
        // 表示（復元入口・離脱確認）にだけ使い、認可はserverの復元APIが同じ判定をやり直す。
        restoreAvailable: null,
        // 現在documentで扱う未送信の下書き（render時点のIndexedDB）と、送信中（fetch未完了）の新規record。
        // 離脱確認・logout確認だけに使う。送信中は応答まで render されないため別に数える（W3-09 P2-W309-1）。
        unsentRequestIds: new Set(),
        sendingRequestIds: new Set(),
        // request()が直接送信中のaggregate（resourceKey→件数）。flushはこのaggregateを待たずに飛ばす（W3-09 R2-P3-5）。
        sendingResourceKeys: new Map()
    };
    // 保存の送信が止まったときだけ同期パネルへ「送信中」を出すまでの待ち時間（通常の保存で警告を点滅させない）。
    const SENDING_NOTICE_DELAY_MS = 1000;

    const REVOCATION_KEY = 'ses_pwa_revocation_epoch';
    const SCOPE_EPOCH_KEY = 'ses_pwa_scope_epoch';
    const TAB_ID = newRequestId();
    let unloadGuardBound = false;

    // 画面文言の端末内コピー（pwa.* のkeyだけ）。offline.htmlは静的ページで /js/i18n.js（no-store、SWもcacheしない）を
    // 読めないため、オンラインの画面で使っていた言語の文言をここから引く（RB-I18N P3-N4-6）。利用者データではない。
    const UI_MESSAGES_KEY = 'ses_pwa_ui_messages';
    const UI_MESSAGE_PREFIX = 'pwa.';
    let storedUiMessages;

    /** 端末に保存した画面文言（{lang, messages}）。無い・壊れている場合はnull。 */
    function readStoredUiMessages() {
        if (storedUiMessages !== undefined) return storedUiMessages;
        storedUiMessages = null;
        try {
            const parsed = JSON.parse(localStorage.getItem(UI_MESSAGES_KEY) || 'null');
            if (parsed && typeof parsed === 'object' && typeof parsed.lang === 'string'
                && parsed.messages && typeof parsed.messages === 'object') {
                storedUiMessages = parsed;
            }
        } catch (_) { /* 既定文言を使う */ }
        return storedUiMessages;
    }

    /** オンラインの画面（window.SES_MESSAGESあり）で、pwa.* の文言と言語を端末へ写す。内容が同じなら書かない。 */
    function persistUiMessages() {
        try {
            const messages = window.SES_MESSAGES;
            if (!messages || typeof messages !== 'object') return;
            const subset = {};
            Object.keys(messages).sort().forEach(key => {
                if (key.startsWith(UI_MESSAGE_PREFIX) && typeof messages[key] === 'string') subset[key] = messages[key];
            });
            const serialized = JSON.stringify({ lang: String(window.SES_LANG || 'ja'), messages: subset });
            if (localStorage.getItem(UI_MESSAGES_KEY) !== serialized) localStorage.setItem(UI_MESSAGES_KEY, serialized);
            storedUiMessages = undefined;
        } catch (_) { /* 保存できなくても画面の表示は続ける */ }
    }

    /**
     * 画面文言。共通のi18n（window.SES_MESSAGES）→ 端末に保存した文言 → 日本語の既定文言の順に使う。
     * 既定文言はjaのbundleと同じ文字列にしておく（offline.htmlで端末の文言が無い場合も日本語で表示される）。
     */
    function uiText(key, fallback, ...args) {
        let template = fallback;
        try {
            const messages = window.SES_MESSAGES;
            if (messages && typeof messages[key] === 'string' && messages[key]) {
                template = messages[key];
            } else {
                const stored = readStoredUiMessages();
                const value = stored && stored.messages[key];
                if (typeof value === 'string' && value) template = value;
            }
        } catch (_) { /* 既定文言を使う */ }
        return String(template).replace(/\{(\d+)\}/g,
            (match, index) => (args[index] === undefined ? match : String(args[index])));
    }

    /** 画面の言語（BCP 47）。オンラインの画面ではSES_LANG、offline.htmlでは端末に保存した文言の言語。 */
    function uiLanguage() {
        if (typeof window.SES_LANG === 'string' && window.SES_LANG) return window.SES_LANG;
        const stored = readStoredUiMessages();
        return stored && stored.lang ? stored.lang : 'ja';
    }

    function uiError(key, fallback, ...args) {
        return new Error(uiText(key, fallback, ...args));
    }

    function restoreUnavailableError() {
        return Object.assign(new Error(uiText('pwa.restore.unavailable',
            '現在のログイン方式（シングルサインオン）では、この下書きは復元できません。')), { restoreUnavailable: true });
    }

    /** 現在documentの未送信の下書き件数（送信中を含む。同じrecordは1件と数える）。 */
    function currentUnsentCount() {
        return new Set([...state.unsentRequestIds, ...state.sendingRequestIds]).size;
    }

    /**
     * 復元できないsession（OIDC等。未確認も含む）で、現在documentに未送信（送信中を含む）の下書きがあるか。
     * この状態で画面を離れると下書きはロックされ、復元できないまま30日後またはlogout時に削除される。
     */
    function draftLossWarningRequired() {
        return state.restoreAvailable !== true && currentUnsentCount() > 0
            && !state.quarantined && Boolean(state.scope);
    }

    function onBeforeUnload(event) {
        if (!draftLossWarningRequired()) return undefined;
        event.preventDefault();
        event.returnValue = '';
        return '';
    }

    /** beforeunloadは必要な間だけ登録する（常時登録するとbfcacheの対象外になるブラウザがある）。 */
    function updateUnloadGuard() {
        const required = draftLossWarningRequired();
        if (required && !unloadGuardBound) {
            window.addEventListener('beforeunload', onBeforeUnload);
            unloadGuardBound = true;
        } else if (!required && unloadGuardBound) {
            window.removeEventListener('beforeunload', onBeforeUnload);
            unloadGuardBound = false;
        }
    }

    function resetUnsentDrafts() {
        state.unsentRequestIds = new Set();
        state.sendingRequestIds = new Set();
        state.sendingResourceKeys = new Map();
        updateUnloadGuard();
    }

    function markSending(record) {
        state.sendingRequestIds.add(record.clientRequestId);
        state.sendingResourceKeys.set(record.resourceKey, (state.sendingResourceKeys.get(record.resourceKey) || 0) + 1);
        updateUnloadGuard();
    }

    function unmarkSending(record) {
        state.sendingRequestIds.delete(record.clientRequestId);
        const remaining = (state.sendingResourceKeys.get(record.resourceKey) || 0) - 1;
        if (remaining > 0) state.sendingResourceKeys.set(record.resourceKey, remaining);
        else state.sendingResourceKeys.delete(record.resourceKey);
        updateUnloadGuard();
    }

    function newDocumentNonce() {
        const bytes = new Uint8Array(16);
        crypto.getRandomValues(bytes);
        return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    }

    function clearRestorePermit() {
        state.restoreProof = null;
        state.restoreScope = null;
        state.restoredRequestIds.clear();
        state.permitDeadline = null;
        state.permitServerTime = null;
        state.permitWallTime = null;
        state.permitMonotonicTime = null;
    }

    function clearDraftDom() {
        const conflictBox = document.getElementById('pwa-conflicts');
        if (conflictBox) conflictBox.replaceChildren();
        const panel = document.getElementById('pwa-queue-panel');
        if (panel) panel.hidden = true;
    }

    function restorePermitIsCurrent() {
        if (!state.permitDeadline || !state.restoreScope) return false;
        const elapsed = performance.now() - state.permitMonotonicTime;
        const wallElapsed = Date.now() - state.permitWallTime;
        if (elapsed < 0 || wallElapsed < 0 || Math.abs(elapsed - wallElapsed) > 5000) {
            state.quarantined = true;
            state.paused = true;
            clearRestorePermit();
            clearDraftDom();
            window.dispatchEvent(new CustomEvent('ses:pwa-revoked'));
            return false;
        }
        if (performance.now() >= state.permitDeadline) {
            const scope = state.scope;
            clearRestorePermit();
            state.candidateRestoreScope = scope;
            countLockedScope(scope).then(count => {
                if (scope === state.scope) {
                    state.lockedDraftCount = count;
                    render();
                }
            }).catch(() => undefined);
            clearDraftDom();
            window.dispatchEvent(new CustomEvent('ses:pwa-revoked'));
            return false;
        }
        return true;
    }

    function csrfHeader() {
        const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
        let token = '';
        try { token = match ? decodeURIComponent(match[1]) : ''; }
        catch (_) { /* 不正なcookieはCSRF tokenとして使わない */ }
        if (!token) throw uiError('pwa.error.csrfUnavailable', 'CSRFトークンを確認できません。オンラインで再読み込みしてください');
        return { 'X-XSRF-TOKEN': token };
    }

    function hasCurrentSendAuthorization(record, ticket) {
        if (!record || !ticketIsCurrent(ticket) || record.userScope !== ticket.scope
                || record.revocationEpoch !== ticket.epoch) return false;
        if (state.newRequestIds.has(record.clientRequestId)) return true;
        return state.restoredRequestIds.has(record.clientRequestId) && restorePermitIsCurrent();
    }

    function restoreOperationIsCurrent(generation, epoch) {
        return generation === state.documentGeneration && !state.quarantined
            && restorePermitIsCurrent() && state.revocationEpoch === epoch
            && readRevocationEpoch() === epoch;
    }

    function readRevocationEpoch() {
        let localEpoch = null;
        try {
            localEpoch = localStorage.getItem(REVOCATION_KEY);
        } catch (_) { /* cookieの撤回記録も照合する */ }
        try {
            const match = document.cookie.match(/(?:^|;\s*)ses_pwa_revocation_epoch=([^;]+)/);
            const cookieEpoch = match ? decodeURIComponent(match[1]) : null;
            if (!localEpoch && !cookieEpoch) return 'uninitialized';
            if (!localEpoch || !cookieEpoch || localEpoch !== cookieEpoch) return 'unverified';
            return localEpoch;
        } catch (_) { /* 保存状態を検証できない場合はfail closedにする */ }
        return 'unverified';
    }

    function newRevocationEpoch() {
        try { return crypto.randomUUID(); }
        catch (_) { return `${newRequestId()}-${Math.random().toString(36).slice(2)}`; }
    }

    function writeRevocationCookie(epoch) {
        // 本番はHTTPSなのでSecureを付ける（http://localhost等の開発・試験ではSecure cookieを書けないため付けない）。
        const secure = location.protocol === 'https:' ? '; Secure' : '';
        try { document.cookie = `ses_pwa_revocation_epoch=${encodeURIComponent(epoch)}; Max-Age=31536000; Path=/; SameSite=Strict${secure}`; }
        catch (_) { /* localStorage側の記録を照合する */ }
    }

    function persistRevocationEpoch(epoch) {
        try { localStorage.setItem(REVOCATION_KEY, epoch); } catch (_) { /* cookie側の記録を照合する */ }
        writeRevocationCookie(epoch);
        return readRevocationEpoch() === epoch;
    }

    /**
     * 照合済みの撤回epoch cookieを同じ値で書き直し、期限を延ばす（P2-N4-2）。
     * Safari（ITP）はscriptで書いたcookieの期限を最終書込みから7日に制限するため、online bootstrap
     * （画面表示・同期のたび）に書き直して「最後の利用から7日」まで延ばす。
     * localStorageは書き直さない。他tabの撤回と交差しても、cookieだけが旧値になり不一致（unverified）として
     * 隔離側に倒れる（旧epochを復活させない）。
     */
    function refreshRevocationEpochCookie(epoch) {
        if (!epoch || epoch === 'uninitialized' || epoch === 'unverified'
                || readRevocationEpoch() !== epoch) return false;
        writeRevocationCookie(epoch);
        return readRevocationEpoch() === epoch;
    }

    function scopeTicket() {
        return { scope: state.scope, epoch: readRevocationEpoch() };
    }

    function ticketIsCurrent(ticket) {
        return Boolean(ticket && !state.quarantined && !state.paused
            && ticket.scope && ticket.scope === state.scope
            && ticket.epoch === readRevocationEpoch());
    }

    function acceptRevocation(epoch) {
        state.documentGeneration++;
        state.newRequestIds.clear();
        state.candidateRestoreScope = null;
        state.lockedDraftCount = 0;
        resetUnsentDrafts();
        clearRestorePermit();
        clearDraftDom();
        window.dispatchEvent(new CustomEvent('ses:pwa-revoked'));
        state.revocationEpoch = epoch || newRevocationEpoch();
        state.scope = null;
        state.paused = true;
        state.quarantined = true;
        deleteAll().catch(() => undefined);
        render();
    }

    function quarantineDocument() {
        state.documentGeneration++;
        state.newRequestIds.clear();
        state.candidateRestoreScope = null;
        state.lockedDraftCount = 0;
        resetUnsentDrafts();
        clearRestorePermit();
        state.scope = null;
        state.paused = true;
        state.quarantined = true;
        clearDraftDom();
        window.dispatchEvent(new CustomEvent('ses:pwa-revoked'));
        render();
    }

    function broadcastRevocation(epoch) {
        try {
            if ('BroadcastChannel' in window) {
                const channel = new BroadcastChannel('ses-pwa-revocation');
                channel.postMessage({ type: 'REVOKE', epoch });
                channel.close();
            }
        } catch (_) { /* storage eventを他tabへの通知手段として維持する */ }
    }

    async function revokeScope() {
        state.documentGeneration++;
        state.newRequestIds.clear();
        state.candidateRestoreScope = null;
        state.lockedDraftCount = 0;
        resetUnsentDrafts();
        clearRestorePermit();
        clearDraftDom();
        window.dispatchEvent(new CustomEvent('ses:pwa-revoked'));
        const epoch = newRevocationEpoch();
        state.revocationEpoch = epoch;
        state.scope = null;
        state.paused = true;
        state.quarantined = true;
        const durableEpoch = persistRevocationEpoch(epoch);
        try { localStorage.removeItem('ses_pwa_user_scope'); } catch (_) { /* 現在tabは引き続き隔離する */ }
        try { localStorage.removeItem(SCOPE_EPOCH_KEY); } catch (_) { /* epoch不一致で隔離する */ }
        broadcastRevocation(epoch);
        try {
            await withStore('readwrite', store => store.clear());
            await withStore('readwrite', store => store.put({ key: 'revocationEpoch', value: epoch }), META_STORE);
            return { cleared: durableEpoch, epoch };
        } catch (_) {
            // queue DBのclearに失敗しても、DB外の撤回記録で旧scopeを隔離する。
            return { cleared: false, epoch };
        }
    }

    function openDb() {
        return new Promise((resolve, reject) => {
            if (!window.indexedDB) return reject(uiError('pwa.error.storageUnsupported', 'このブラウザではoffline保存を利用できません'));
            const request = indexedDB.open(DB_NAME, DB_VERSION);
            request.onupgradeneeded = event => {
                const db = request.result;
                const tx = request.transaction;
                if (!db.objectStoreNames.contains(STORE)) {
                    const store = db.createObjectStore(STORE, { keyPath: 'clientRequestId' });
                    store.createIndex('userScope', 'userScope', { unique: false });
                    store.createIndex('status', 'status', { unique: false });
                    store.createIndex('createdAt', 'createdAt', { unique: false });
                }
                if (!db.objectStoreNames.contains(META_STORE)) db.createObjectStore(META_STORE, { keyPath: 'key' });
                if (event.oldVersion < 2 && db.objectStoreNames.contains(STORE)) {
                    const cursorRequest = tx.objectStore(STORE).openCursor();
                    cursorRequest.onsuccess = () => {
                        const cursor = cursorRequest.result;
                        if (!cursor) return;
                        const record = cursor.value;
                        let changed = false;
                        if (!record.revocationEpoch) {
                            const migrationEpoch = readRevocationEpoch();
                            // epoch契約導入前のrecordは未撤回初期値(0)のときだけ引き継ぐ。
                            // 付与したepochは保存する（従来はconflict・過大recordの場合しか書き戻していなかった）。
                            record.revocationEpoch = migrationEpoch === '0' ? '0' : 'legacy-revoked';
                            changed = true;
                        }
                        if (record.conflict || JSON.stringify(record).length > MAX_PAYLOAD_BYTES) {
                            record.status = 'ERROR';
                            record.error = uiText('pwa.error.conflictUnsafe', '安全な競合情報へ更新できないため、この下書きは破棄して再入力してください。');
                            record.payload = null;
                            record.payloadHash = null;
                            delete record.conflict;
                            changed = true;
                        }
                        if (changed) cursor.update(record);
                        cursor.continue();
                    };
                }
            };
            request.onsuccess = () => resolve(request.result);
            request.onerror = () => reject(request.error || uiError('pwa.error.storageInitFailed', 'offline保存を初期化できません'));
        });
    }

    function withStore(mode, operation, storeName = STORE) {
        return openDb().then(db => new Promise((resolve, reject) => {
            let result;
            let failed = false;
            let tx;
            try {
                tx = db.transaction(storeName, mode);
                result = operation(tx.objectStore(storeName));
            } catch (error) {
                failed = true;
                db.close();
                reject(error);
                return;
            }
            tx.oncomplete = () => { db.close(); if (!failed) resolve(result); };
            tx.onerror = () => { failed = true; db.close(); reject(tx.error || uiError('pwa.error.storageSaveFailed', 'offline保存に失敗しました')); };
            tx.onabort = () => { failed = true; db.close(); reject(tx.error || uiError('pwa.error.storageAborted', 'offline保存を中断しました')); };
        }));
    }

    function put(record, ticket) {
        if (ticket && (!ticketIsCurrent(ticket) || record.userScope !== ticket.scope
                || record.revocationEpoch !== ticket.epoch)) {
            return Promise.resolve(false);
        }
        return withStore('readwrite', store => {
            if (ticket && (!ticketIsCurrent(ticket) || record.userScope !== ticket.scope
                    || record.revocationEpoch !== ticket.epoch)) return false;
            store.put(record);
            return record;
        });
    }

    function remove(clientRequestId) {
        return withStore('readwrite', store => { store.delete(clientRequestId); });
    }

    async function putClaimed(record, ticket, claim) {
        if (!ticketIsCurrent(ticket) || record.userScope !== ticket.scope
                || record.revocationEpoch !== ticket.epoch) return false;
        const db = await openDb();
        try {
            return await new Promise((resolve, reject) => {
                const tx = db.transaction([STORE, META_STORE], 'readwrite');
                const leaseRequest = tx.objectStore(META_STORE).get(claim.key);
                let wrote = false;
                leaseRequest.onsuccess = () => {
                    const lease = leaseRequest.result;
                    if (ticketIsCurrent(ticket) && lease && lease.ownerToken === claim.token
                            && lease.epoch === ticket.epoch && lease.expiresAt >= now()) {
                        tx.objectStore(STORE).put(record);
                        wrote = true;
                    }
                };
                tx.oncomplete = () => resolve(wrote);
                tx.onerror = tx.onabort = () => reject(tx.error || uiError('pwa.error.storageSaveFailed', 'offline保存に失敗しました'));
            });
        } finally { db.close(); }
    }

    async function removeClaimed(clientRequestId, ticket, claim) {
        if (!ticketIsCurrent(ticket)) return false;
        const db = await openDb();
        try {
            return await new Promise((resolve, reject) => {
                const tx = db.transaction([STORE, META_STORE], 'readwrite');
                const leaseRequest = tx.objectStore(META_STORE).get(claim.key);
                let removed = false;
                leaseRequest.onsuccess = () => {
                    const lease = leaseRequest.result;
                    if (ticketIsCurrent(ticket) && lease && lease.ownerToken === claim.token
                            && lease.epoch === ticket.epoch && lease.expiresAt >= now()) {
                        tx.objectStore(STORE).delete(clientRequestId);
                        removed = true;
                    }
                };
                tx.oncomplete = () => resolve(removed);
                tx.onerror = tx.onabort = () => reject(tx.error || uiError('pwa.error.storageDeleteFailed', 'offline削除に失敗しました'));
            });
        } finally { db.close(); }
    }

    function readRestoreScope(scope) {
        return withStore('readonly', store => {
            const request = store.index('userScope').getAll(scope);
            request.onsuccess = () => { request._pwaResult = request.result || []; };
            return request;
        }).then(request => request._pwaResult || []);
    }

    function readById(clientRequestId) {
        return withStore('readonly', store => {
            const request = store.get(clientRequestId);
            request.onsuccess = () => { request._pwaResult = request.result || null; };
            return request;
        }).then(request => request._pwaResult || null);
    }

    async function readAllowedRecords() {
        const allowedIds = new Set([...state.newRequestIds, ...state.restoredRequestIds]);
        const records = await Promise.all([...allowedIds].map(readById));
        return scopeRecords(records.filter(Boolean));
    }

    function countScope(scope) {
        if (!scope) return Promise.resolve(0);
        return withStore('readonly', store => {
            const request = store.index('userScope').count(IDBKeyRange.only(scope));
            request.onsuccess = () => { request._pwaResult = request.result || 0; };
            return request;
        }).then(request => request._pwaResult || 0);
    }

    function countLockedScope(scope) {
        if (!scope) return Promise.resolve(0);
        const allowedIds = new Set([...state.newRequestIds, ...state.restoredRequestIds]);
        const epoch = readRevocationEpoch();
        return withStore('readonly', store => {
            const request = store.index('userScope').openCursor(IDBKeyRange.only(scope));
            let count = 0;
            request.onsuccess = () => {
                const cursor = request.result;
                if (!cursor) { request._pwaResult = count; return; }
                const record = cursor.value;
                // confirmRestoreが復元候補にする条件（現在epoch・PENDING/CONFLICT/ERROR）だけを数える。
                // 同期エラー（ERROR）を数えないと、画面を移った後に復元の入口が出ず、
                // 下書きを見ることも破棄することもできなくなる（#1672）。
                // payloadが無いERROR（期限切れ・移行で内容を消したもの）も理由の表示と破棄のため数える。
                // 撤回済みepochのrecordを「復元できる」と数えない（P3-N4-4）。
                if (!allowedIds.has(cursor.primaryKey) && record && record.revocationEpoch === epoch
                        && (['PENDING', 'CONFLICT'].includes(record.status) && record.payload
                            || record.status === 'ERROR')) count++;
                cursor.continue();
            };
            return request;
        }).then(request => request._pwaResult || 0);
    }

    function deleteAll() {
        return withStore('readwrite', store => { store.clear(); });
    }

    async function deleteScope(scope) {
        if (!scope) return;
        return withStore('readwrite', store => {
            const request = store.index('userScope').openKeyCursor(IDBKeyRange.only(scope));
            request.onsuccess = () => {
                const cursor = request.result;
                if (!cursor) return;
                // key-only cursorにdelete()は使えないため、主キーをobjectStoreから削除する。
                store.delete(cursor.primaryKey);
                cursor.continue();
            };
            return request;
        });
    }

    function bootstrapOperationIsCurrent(generation, epoch) {
        return generation === state.documentGeneration && !state.quarantined
            && epoch === readRevocationEpoch();
    }

    async function rebindScope(oldScope, newScope, allowedRequestIds = null, guard = () => true) {
        return withStore('readwrite', store => {
            const ids = allowedRequestIds ? [...allowedRequestIds] : [];
            if (!guard()) { store.transaction.abort(); return null; }
            ids.forEach(id => {
                const request = store.get(id);
                request.onsuccess = () => {
                    if (!guard()) { store.transaction.abort(); return; }
                    const record = request.result;
                    if (record && record.userScope === oldScope) {
                        record.userScope = newScope;
                        store.put(record);
                    }
                };
            });
            return null;
        });
    }

    function canonical(value) {
        if (Array.isArray(value)) return value.map(canonical);
        if (value !== null && typeof value === 'object') {
            const result = {};
            Object.keys(value).sort().forEach(key => { result[key] = canonical(value[key]); });
            return result;
        }
        return value;
    }

    async function sha256(value) {
        const bytes = new TextEncoder().encode(value);
        const digest = await crypto.subtle.digest('SHA-256', bytes);
        return Array.from(new Uint8Array(digest)).map(byte => byte.toString(16).padStart(2, '0')).join('');
    }

    function commandFor(record) {
        return {
            baseVersion: Number(record.baseVersion),
            month: record.month || null,
            operation: operationFor(record),
            payload: record.payload,
            screen: record.screen
        };
    }

    async function commandHash(record) {
        return sha256(JSON.stringify(canonical(commandFor(record))));
    }

    function operationFor(record) {
        return `${record.screen}:${String(record.method).toUpperCase()}:${record.path}`;
    }

    function newRequestId() {
        if (crypto.randomUUID) return crypto.randomUUID();
        return 'pwa-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 12);
    }

    function validPath(path) {
        return typeof path === 'string' && ALLOWED_PATHS.some(pattern => pattern.test(path));
    }

    function validMethod(screen, path, method) {
        if (screen === 'attendance' && path === '/api/my/pwa/attendance/daily') {
            return method === 'POST' || method === 'DELETE';
        }
        if (screen === 'timesheet' && path === '/api/my/pwa/timesheet/daily') {
            return method === 'POST' || method === 'DELETE';
        }
        if (screen === 'expense' && path === '/api/my/pwa/expenses/drafts') return method === 'POST';
        if (screen === 'expense' && /^\/api\/my\/pwa\/expenses\/drafts\/\d+$/.test(path)) {
            return method === 'PUT';
        }
        return screen === 'change-request'
                && path === '/api/my/pwa/change-requests/drafts'
                && method === 'POST';
    }

    function isPlainObject(value) {
        if (value === null || typeof value !== 'object') return false;
        const prototype = Object.getPrototypeOf(value);
        return prototype === Object.prototype || prototype === null;
    }

    function rejectPayload(message) {
        throw uiError('pwa.error.payloadRejected', 'offline保存できないpayloadです: {0}', message);
    }

    function validateSafeValue(value, path, depth) {
        if (depth > MAX_PAYLOAD_DEPTH) rejectPayload(uiText('pwa.error.payload.tooDeep', '階層が深すぎます'));
        if (value === null || typeof value === 'string' || typeof value === 'boolean') {
            if (typeof value === 'string' && value.length > 8192) rejectPayload(uiText('pwa.error.payload.tooLong', '{0}が長すぎます', path));
            return;
        }
        if (typeof value === 'number') {
            if (!Number.isFinite(value)) rejectPayload(uiText('pwa.error.payload.invalidValue', '{0}が不正です', path));
            return;
        }
        if (typeof value !== 'object') rejectPayload(uiText('pwa.error.payload.typeNotAllowed', '{0}の型は保存できません', path));
        if ((typeof Blob !== 'undefined' && value instanceof Blob)
            || (typeof File !== 'undefined' && value instanceof File)
            || (typeof ArrayBuffer !== 'undefined' && value instanceof ArrayBuffer)
            || (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView(value))) {
            rejectPayload(uiText('pwa.error.payload.binary', '{0}にbinaryを含められません', path));
        }
        if (Array.isArray(value)) {
            value.forEach((item, index) => validateSafeValue(item, `${path}[${index}]`, depth + 1));
            return;
        }
        if (!isPlainObject(value)) rejectPayload(uiText('pwa.error.payload.typeNotAllowed', '{0}の型は保存できません', path));
        Object.keys(value).forEach(key => {
            if (FORBIDDEN_KEY.test(key)) rejectPayload(uiText('pwa.error.payload.forbiddenKey', '{0}は保存できません', `${path}.${key}`));
            validateSafeValue(value[key], `${path}.${key}`, depth + 1);
        });
    }

    function assertExactKeys(value, allowed, path) {
        if (!isPlainObject(value)) rejectPayload(uiText('pwa.error.payload.objectRequired', '{0}はobjectが必要です', path));
        const unknown = Object.keys(value).filter(key => !allowed.includes(key));
        if (unknown.length) rejectPayload(uiText('pwa.error.payload.notAllowedFields', '{0}の項目がoffline許可外です', path));
    }

    function validatePayload(spec, method, payload) {
        if (!validMethod(spec.screen, spec.path, method)) {
            rejectPayload(uiText('pwa.error.payload.invalidOperation', 'screen/method/pathの組み合わせが不正です'));
        }
        validateSafeValue(payload, 'payload', 0);
        const path = spec.path;
        if (spec.screen === 'attendance' && path === '/api/my/pwa/attendance/daily') {
            assertExactKeys(payload, method === 'DELETE'
                ? ['month', 'workDate']
                : ['workDate', 'clockIn', 'clockOut', 'breaks', 'breakMinutes', 'workType', 'workplaceType', 'remarks'], 'attendance');
            if (method === 'POST' && payload.breaks !== undefined && payload.breaks !== null) {
                if (!Array.isArray(payload.breaks)) rejectPayload(uiText('pwa.error.payload.invalidValue', '{0}が不正です', 'attendance.breaks'));
                payload.breaks.forEach(item => assertExactKeys(item, ['startTime', 'endTime'], 'attendance.breaks'));
            }
        } else if (spec.screen === 'timesheet' && path === '/api/my/pwa/timesheet/daily') {
            assertExactKeys(payload, method === 'DELETE'
                ? ['contractId', 'workMonth', 'workDate']
                : ['contractId', 'workMonth', 'workDate', 'startTime', 'endTime', 'breakMinutes', 'remarks'], 'timesheet');
        } else if (spec.screen === 'expense' && /^\/api\/my\/pwa\/expenses\/drafts(?:\/\d+)?$/.test(path)) {
            // my-expenses.jsが送る項目（支払先・インボイス登録有無・登録番号を含む）と
            // サーバー（PwaMutationApiController.expenseCommand）が受ける任意項目
            // （customerId・projectId）を許可する。片方だけ変えると
            // Issue1603MyExpensePwaQueueKeysTestが落ちる（#1603）。
            assertExactKeys(payload, method === 'POST'
                ? ['expenseDate', 'category', 'amount', 'customerId', 'projectId', 'description',
                    'counterpartyName', 'hasInvoiceReg', 'invoiceRegNo']
                : ['id', 'expenseDate', 'category', 'amount', 'customerId', 'projectId', 'description',
                    'counterpartyName', 'hasInvoiceReg', 'invoiceRegNo'], 'expense');
            if (method === 'PUT') {
                const pathId = path.match(/\/(\d+)$/)[1];
                if (payload.id === undefined || String(payload.id) !== pathId) {
                    rejectPayload(uiText('pwa.error.payload.idMismatch', 'expenseのURL IDとpayload.idが一致しません'));
                }
            }
        } else if (spec.screen === 'change-request' && path === '/api/my/pwa/change-requests/drafts') {
            assertExactKeys(payload, ['requestType', 'payload', 'reason'], 'change-request');
            const requestType = payload.requestType;
            const nested = payload.payload;
            if (requestType === 'profile.change') {
                assertExactKeys(nested, ['fullName', 'fullNameKana', 'initialName', 'gender', 'birthDate', 'nationality',
                    'nearestStation', 'prefecture', 'railwayCompany', 'expectedUnitPrice', 'availableDate',
                    'experienceYears', 'japaneseLevel', 'resumeSummary', 'email', 'phone'], 'change-request.payload');
            } else if (requestType === 'skill.change') {
                assertExactKeys(nested, ['skills'], 'change-request.payload');
                if (!Array.isArray(nested.skills)) rejectPayload(uiText('pwa.error.payload.invalidValue', '{0}が不正です', 'change-request.skills'));
                nested.skills.forEach(item => assertExactKeys(item, ['skillId', 'proficiency', 'experienceYears'], 'change-request.skills'));
            } else if (requestType === 'career.change') {
                assertExactKeys(nested, ['careers'], 'change-request.payload');
                if (!Array.isArray(nested.careers)) rejectPayload(uiText('pwa.error.payload.invalidValue', '{0}が不正です', 'change-request.careers'));
                nested.careers.forEach(item => assertExactKeys(item, ['periodFrom', 'periodTo', 'projectName', 'clientIndustry',
                    'role', 'description', 'techStack', 'teamSize',
                    // 担当工程・OS・DB・フレームワークは #1692 から毎回送る（無いと申請を全部断る。#1721）
                    'phases', 'os', 'db', 'framework'], 'change-request.careers'));
            } else {
                rejectPayload(uiText('pwa.error.payload.invalidValue', '{0}が不正です', 'change-request.requestType'));
            }
        } else {
            rejectPayload(uiText('pwa.error.payload.invalidOperation', 'screen/method/pathの組み合わせが不正です'));
        }
        const bytes = new TextEncoder().encode(JSON.stringify(canonical(payload)).replace(/\u2028|\u2029/g, '')).byteLength;
        if (bytes > MAX_PAYLOAD_BYTES) rejectPayload(uiText('pwa.error.payload.tooLarge', 'payloadが大きすぎます'));
    }

    function now() { return Date.now(); }

    function persistedScope() {
        try { return localStorage.getItem('ses_pwa_user_scope'); } catch (_) { return null; }
    }

    function persistScope(scope) {
        try {
            if (scope) localStorage.setItem('ses_pwa_user_scope', scope);
            else localStorage.removeItem('ses_pwa_user_scope');
        } catch (_) { /* private browsingではメモリ上だけで扱う */ }
    }

    function sanitizeConflict(record, data) {
        const source = data && typeof data === 'object' ? data : {};
        const changeRequest = record.screen === 'change-request';
        const allowed = changeRequest ? ((record.payload || {}).payload || {}) : (record.payload || {});
        const fieldNames = new Set(Object.keys(allowed));
        Object.values(allowed).forEach(value => {
            if (Array.isArray(value)) Object.keys(value[0] || {}).forEach(key => fieldNames.add(key));
            else if (value && typeof value === 'object') Object.keys(value).forEach(key => fieldNames.add(key));
        });
        const safeValue = (value, depth = 0) => {
            if (depth > MAX_PAYLOAD_DEPTH) return null;
            if (typeof value === 'string') return value.slice(0, 8192);
            if (value === null || typeof value === 'boolean' || typeof value === 'number') return value;
            if (Array.isArray(value)) return value.slice(0, 100).map(item => safeValue(item, depth + 1));
            if (!value || typeof value !== 'object') return null;
            const result = {};
            Object.keys(value).filter(key => fieldNames.has(key) && !FORBIDDEN_KEY.test(key))
                .forEach(key => { result[key] = safeValue(value[key], depth + 1); });
            return result;
        };
        const project = value => {
            if (!value || typeof value !== 'object' || Array.isArray(value)) return null;
            const result = {};
            Object.keys(allowed).forEach(key => {
                if (!Object.prototype.hasOwnProperty.call(value, key)) return;
                const allowedValue = allowed[key];
                if (Array.isArray(allowedValue)) {
                    const nestedKeys = Object.keys(allowedValue[0] || {});
                    result[key] = Array.isArray(value[key]) ? value[key].slice(0, 100).map(item => {
                        if (!item || typeof item !== 'object' || Array.isArray(item)) return null;
                        const projected = {};
                        nestedKeys.forEach(nestedKey => {
                            if (Object.prototype.hasOwnProperty.call(item, nestedKey)) projected[nestedKey] = safeValue(item[nestedKey]);
                        });
                        return projected;
                    }).filter(Boolean) : [];
                } else if (allowedValue && typeof allowedValue === 'object') {
                    const nested = {};
                    Object.keys(allowedValue).forEach(nestedKey => {
                        if (Object.prototype.hasOwnProperty.call(value[key] || {}, nestedKey)) nested[nestedKey] = safeValue(value[key][nestedKey]);
                    });
                    result[key] = nested;
                } else result[key] = safeValue(value[key]);
            });
            return result;
        };
        const fields = Array.isArray(source.fields) ? source.fields.filter(item => item && fieldNames.has(item.name))
            .map(item => ({ name: item.name, serverValue: safeValue(item.serverValue), clientValue: safeValue(item.clientValue) })) : [];
        const sanitized = {
            type: typeof source.type === 'string' ? source.type.slice(0, 40) : 'CONFLICT',
            resource: record.screen,
            resourceId: Number.isFinite(Number(source.resourceId)) ? Number(source.resourceId) : null,
            serverVersion: Number.isFinite(Number(source.serverVersion)) ? Number(source.serverVersion) : undefined,
            clientBaseVersion: record.baseVersion,
            serverRefreshAt: typeof source.serverRefreshAt === 'string' ? source.serverRefreshAt.slice(0, 40) : undefined,
            server: project(source.server),
            client: project(source.client) || project(allowed),
            fields
        };
        if (new TextEncoder().encode(JSON.stringify(sanitized)).byteLength > MAX_PAYLOAD_BYTES) {
            return { type: sanitized.type, resource: sanitized.resource, serverVersion: sanitized.serverVersion,
                clientBaseVersion: sanitized.clientBaseVersion };
        }
        return sanitized;
    }

    async function bootstrapScope() {
        const bootstrapGeneration = state.documentGeneration;
        let bootstrapEpoch = readRevocationEpoch();
        const oldScope = state.scope || persistedScope();
        if (!navigator.onLine) {
            if (!oldScope || bootstrapEpoch === 'uninitialized' || bootstrapEpoch === 'unverified'
                    || localStorage.getItem(SCOPE_EPOCH_KEY) !== bootstrapEpoch) {
                state.quarantined = true;
                throw uiError('pwa.error.restoreAfterLogout', 'logout後の下書きは復元できません');
            }
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)) {
                throw uiError('pwa.error.scopeRecheck', 'logout後のscope再確認が必要です');
            }
            state.candidateRestoreScope = oldScope;
            state.scope = oldScope;
            state.revocationEpoch = bootstrapEpoch;
            const lockedDraftCount = await countLockedScope(state.candidateRestoreScope);
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)) {
                throw uiError('pwa.error.scopeRecheck', 'logout後のscope再確認が必要です');
            }
            state.lockedDraftCount = lockedDraftCount;
            if (!state.scope) throw uiError('pwa.error.loginOnlineFirst', 'offlineで利用するには一度オンラインでログインしてください');
            return state.scope;
        }
        try {
            const contextHeaders = { 'Accept': 'application/json' };
            if (oldScope) contextHeaders['X-User-Scope'] = oldScope;
            const response = await fetch('/api/my/session-context', {
                method: 'GET', cache: 'no-store', credentials: 'same-origin',
                headers: contextHeaders
            });
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)) {
                throw uiError('pwa.error.scopeRecheck', 'logout後のscope再確認が必要です');
            }
            if (response.status === 401) throw Object.assign(new Error('Session timeout'), { sessionExpired: true });
            if (!response.ok) throw uiError('pwa.error.scopeUnavailable', 'ユーザーscopeを確認できません');
            const result = await response.json();
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)) {
                throw uiError('pwa.error.scopeRecheck', 'logout後のscope再確認が必要です');
            }
            const scope = result && result.data && result.data.userScope;
            if (!scope || typeof scope !== 'string') throw uiError('pwa.error.scopeInvalid', 'ユーザーscopeが不正です');
            // 復元可否はserverのsession認証主体で決まる（OIDC等はfalse）。欠落は復元できない側に倒す。
            state.restoreAvailable = result.data.restoreAvailable === true;
            if (bootstrapEpoch === 'uninitialized' || bootstrapEpoch === 'unverified') {
                bootstrapEpoch = newRevocationEpoch();
                if (!persistRevocationEpoch(bootstrapEpoch)) throw uiError('pwa.error.revocationPersistFailed', '撤回状態を永続化できません');
            } else {
                // Safari ITPの7日上限に対し、照合済みの同じepochでcookie期限だけを延ばす（失敗しても続行し、次回照合で隔離される）。
                refreshRevocationEpochCookie(bootstrapEpoch);
            }
            const preserveQueue = Boolean(result && result.data && result.data.preserveQueue);
            if (!preserveQueue) state.candidateRestoreScope = null;
            else if (oldScope !== scope || !state.candidateRestoreScope) state.candidateRestoreScope = oldScope;
            if (oldScope && oldScope !== scope) {
                // 通常のcontext GETでは旧draftを再束縛・読取対象へ移さない。
                state.scope = null;
                if (!preserveQueue) await deleteScope(oldScope);
            }
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)) {
                throw uiError('pwa.error.scopeRecheck', 'logout後のscope再確認が必要です');
            }
            state.scope = scope;
            state.revocationEpoch = bootstrapEpoch;
            persistScope(scope);
            try { localStorage.setItem(SCOPE_EPOCH_KEY, bootstrapEpoch); } catch (_) {}
            state.quarantined = false;
            state.paused = false;
            const lockedDraftCount = await countLockedScope(state.candidateRestoreScope);
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)
                    || state.scope !== scope || state.revocationEpoch !== bootstrapEpoch) {
                throw uiError('pwa.error.scopeRecheck', 'logout後のscope再確認が必要です');
            }
            state.lockedDraftCount = lockedDraftCount;
            return scope;
        } catch (error) {
            if (!bootstrapOperationIsCurrent(bootstrapGeneration, bootstrapEpoch)) throw error;
            if (error.sessionExpired) {
                state.paused = true;
                if (window.SES && SES.pwa) SES.pwa.sessionExpired();
                throw error;
            }
            // オンラインでcontextを再検証できない場合は、古いscopeで送信しない。
            state.paused = true;
            throw error;
        }
    }

    async function cleanupExpired() {
        const threshold = now() - MAX_AGE_MS;
        await withStore('readwrite', store => {
            const request = store.index('createdAt').openKeyCursor(IDBKeyRange.upperBound(threshold, true));
            request.onsuccess = () => {
                const cursor = request.result;
                if (!cursor) return;
                // key-only cursorにdelete()は使えないため、主キーをobjectStoreから削除する。
                store.delete(cursor.primaryKey);
                cursor.continue();
            };
            return request;
        });
    }

    function scopeRecords(records) {
        const epoch = readRevocationEpoch();
        const permit = restorePermitIsCurrent();
        return records.filter(record => record.userScope === state.scope && record.revocationEpoch === epoch
            && (state.newRequestIds.has(record.clientRequestId)
                || (permit && state.restoredRequestIds.has(record.clientRequestId))));
    }

    function safeJson(value) {
        try { return JSON.stringify(value, null, 2); } catch (_) { return String(value); }
    }

    function escapeHtml(value) {
        return String(value ?? '').replace(/[&<>'"]/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;' }[char]));
    }

    function lockedDraftText() {
        const count = state.lockedDraftCount;
        if (!count) return '';
        if (state.restoreAvailable === true) {
            return uiText('pwa.queue.lockedRestorable', 'ロック中の下書き {0} 件。再認証後に明示的に復元できます。', count);
        }
        if (state.restoreAvailable === false) {
            return uiText('pwa.queue.lockedUnavailable',
                'ロック中の下書き {0} 件は、現在のログイン方式（シングルサインオン）では復元できません。必要な内容は再入力してください。', count);
        }
        return uiText('pwa.queue.lockedUnknown', 'ロック中の下書き {0} 件。復元できるかはオンラインで確認できます。', count);
    }

    async function render() {
        const renderGeneration = state.documentGeneration;
        let records = [];
        try { records = await readAllowedRecords(); } catch (_) { return; }
        const pending = records.filter(record => record.status === 'PENDING');
        const conflicts = records.filter(record => record.status === 'CONFLICT');
        const errors = records.filter(record => record.status === 'ERROR');
        // request()が応答を待っている（保存が止まっている）record。応答が遅いときだけrenderされる（R2-P2-1）。
        const sending = pending.filter(record => state.sendingRequestIds.has(record.clientRequestId)).length;
        if (renderGeneration === state.documentGeneration) {
            // 撤回後に遅れて完了したrenderで件数を戻さない。
            state.unsentRequestIds = new Set(records
                .filter(record => ['PENDING', 'CONFLICT', 'ERROR'].includes(record.status))
                .map(record => record.clientRequestId));
        }
        updateUnloadGuard();
        const panel = document.getElementById('pwa-queue-panel');
        const status = document.getElementById('pwa-queue-status');
        const conflictBox = document.getElementById('pwa-conflicts');
        const restoreLink = document.getElementById('pwa-restore-link');
        if (panel && status && conflictBox) {
            const unavailable = state.restoreAvailable === false;
            // 復元できない（または未確認の）sessionでは、この画面を離れると未送信の下書きを失うことを先に示す。
            const unsentWarning = state.restoreAvailable !== true && pending.length > 0;
            const lockedText = lockedDraftText();
            panel.hidden = pending.length === 0 && conflicts.length === 0 && errors.length === 0
                && state.lockedDraftCount === 0;
            // 復元入口はserverが復元可能と返したsessionだけに出す（OIDC等・未確認では隠す）。
            if (restoreLink) restoreLink.hidden = state.lockedDraftCount === 0 || state.restoreAvailable !== true;
            if (state.quarantined) {
                status.textContent = unavailable
                    ? uiText('pwa.queue.quarantinedUnavailable', '下書きはロックされています。現在のログイン方式（シングルサインオン）では復元できません。')
                    : uiText('pwa.queue.quarantinedRestorable', '下書きはロックされています。オンラインで再認証し、明示的に復元してください。');
            }
            else if (state.paused) status.textContent = uiText('pwa.queue.sessionExpired', 'セッション期限切れ。再認証後に同じユーザーで同期を再開します。');
            else if (unsentWarning) {
                // 復元できない（未確認を含む）sessionでは、同期中でも警告を隠さない（iOSでは離脱確認が出ないため）。
                let warning;
                if (!navigator.onLine) {
                    warning = uiText('pwa.queue.offlineLeaveWarning', 'オフライン: 未送信 {0} 件。通信が戻ったら、すぐにこの画面で送信を終えてください。この画面を離れるか、オフラインなどでサーバーとの通信が無い状態がログインの有効時間（30分。端末のスリープ中を含む。画面での入力だけでは延長されません）を超えると、この下書きは復元できなくなります。', pending.length);
                } else if (sending > 0) {
                    warning = uiText('pwa.queue.sendingLeaveWarning', '送信中を含む未送信 {0} 件（サーバーの応答を待っています）。送信が終わる前にこの画面を離れるか、サーバーとの通信が無い状態がログインの有効時間（30分。端末のスリープ中を含む。画面での入力だけでは延長されません）を超えると、この下書きは復元できなくなります。', pending.length);
                } else {
                    warning = uiText('pwa.queue.unsentLeaveWarning', '未送信 {0} 件。送信が終わる前にこの画面を離れるか、サーバーとの通信が無い状態がログインの有効時間（30分。端末のスリープ中を含む。画面での入力だけでは延長されません）を超えると、この下書きは復元できなくなります。', pending.length);
                }
                status.textContent = lockedText ? `${warning} ${lockedText}` : warning;
            }
            else if (state.lockedDraftCount) status.textContent = lockedText;
            else if (!navigator.onLine && pending.length) status.textContent = uiText('pwa.queue.offlineUnsent', 'オフライン: 未送信 {0} 件', pending.length);
            else if (sending > 0) {
                status.textContent = uiText('pwa.queue.sending', '送信中を含む未送信 {0} 件（サーバーの応答を待っています）。', pending.length);
            }
            else if (state.flushing) status.textContent = uiText('pwa.queue.syncing', '同期中: {0} 件', pending.length);
            else if (pending.length) status.textContent = uiText('pwa.queue.unsent', '未送信 {0} 件', pending.length);
            else if (conflicts.length) status.textContent = uiText('pwa.queue.conflicts', '競合 {0} 件。サーバー版と端末版を確認してください。', conflicts.length);
            else if (errors.length) status.textContent = uiText('pwa.queue.errors', '同期停止 {0} 件。再認証または破棄を確認してください。', errors.length);
            else status.textContent = '';
            conflictBox.innerHTML = conflicts.concat(errors).map(renderConflict).join('');
        }
        if (window.SES && SES.pwa) {
            const nextState = state.paused || errors.length ? 'error'
                : conflicts.length ? 'conflict'
                    : state.flushing || sending > 0 ? 'syncing'
                        : pending.length ? 'pending' : (navigator.onLine ? 'online' : 'offline');
            SES.pwa.setStatus(nextState);
        }
    }

    /** 競合・同期エラーの画面名（内部のscreen名は出さない。#1241）。 */
    function screenLabel(screen) {
        const labels = {
            attendance: uiText('pwa.offline.screen.attendance', '勤怠'),
            timesheet: uiText('pwa.offline.screen.timesheet', '作業報告'),
            expense: uiText('pwa.offline.screen.expense', '経費'),
            'change-request': uiText('pwa.offline.screen.changeRequest', '変更申請')
        };
        return labels[screen] || uiText('pwa.offline.screen.draft', '下書き');
    }

    // __PWA_CONFLICT_PURE_START__
    // 競合の項目名・値表示・値比較の純粋な判定（node回帰テストがこの範囲を取り出して実行する）。
    // 文言はpwa.*のkeyだけを使う（端末へ写してoffline.htmlでも同じ言語で出すため）。

    /** 競合の項目名。内部の項目名（startTime等）は利用者向けの名前に置き換える（#1241）。 */
    function conflictFieldLabel(name) {
        const labels = {
            workDate: uiText('pwa.offline.field.date', '日付'),
            expenseDate: uiText('pwa.offline.field.date', '日付'),
            clockIn: uiText('pwa.offline.field.clockIn', '出勤'),
            clockOut: uiText('pwa.offline.field.clockOut', '退勤'),
            startTime: uiText('pwa.offline.field.startTime', '開始'),
            endTime: uiText('pwa.offline.field.endTime', '終了'),
            breakMinutes: uiText('pwa.offline.field.breakMinutes', '休憩（分）'),
            breaks: uiText('pwa.queue.field.breaks', '休憩'),
            workType: uiText('pwa.offline.field.workType', '勤務区分'),
            workplaceType: uiText('pwa.offline.field.workplaceType', '勤務場所'),
            remarks: uiText('pwa.queue.field.remarks', '備考'),
            category: uiText('pwa.offline.field.category', '費目'),
            amount: uiText('pwa.offline.field.amount', '金額'),
            description: uiText('pwa.queue.field.description', '内容'),
            // 経費の支払先・インボイス項目（#1603で許可項目に入った）。名前が無いと
            // 競合画面から隠れ、サーバー側の値を気付かず上書きできてしまう（PR #1606中1）。
            counterpartyName: uiText('pwa.queue.field.counterpartyName', '支払先'),
            hasInvoiceReg: uiText('pwa.queue.field.hasInvoiceReg', 'インボイス登録有無'),
            invoiceRegNo: uiText('pwa.queue.field.invoiceRegNo', '登録番号'),
            // 経費の任意項目。値はIDのまま出るが、違うこと自体は隠さない。
            customerId: uiText('pwa.queue.field.customerId', '顧客'),
            projectId: uiText('pwa.queue.field.projectId', '案件'),
            fullName: uiText('pwa.queue.field.fullName', '氏名'),
            phone: uiText('pwa.queue.field.phone', '電話番号'),
            email: uiText('pwa.queue.field.email', 'メールアドレス'),
            nearestStation: uiText('pwa.queue.field.nearestStation', '最寄駅'),
            prefecture: uiText('pwa.queue.field.prefecture', '都道府県'),
            availableDate: uiText('pwa.queue.field.availableDate', '稼働可能日'),
            experienceYears: uiText('pwa.queue.field.experienceYears', '経験年数'),
            japaneseLevel: uiText('pwa.queue.field.japaneseLevel', '日本語レベル'),
            expectedUnitPrice: uiText('pwa.queue.field.expectedUnitPrice', '希望単価'),
            reason: uiText('pwa.queue.field.reason', '申請理由')
        };
        return labels[name] || null;
    }

    /** 競合の値をそのまま読める形にする（JSONは出さない。#1241）。 */
    function conflictValueText(value, name) {
        // インボイス登録有無は1/0/nullのまま出さず、経費画面の選択肢
        // （ある／ない／わからない）と同じ言葉で出す。nullは未回答＝「わからない」。
        if (name === 'hasInvoiceReg') {
            if (value === 1 || value === '1' || value === true) {
                return uiText('pwa.queue.value.hasInvoiceRegYes', 'ある');
            }
            if (value === 0 || value === '0' || value === false) {
                return uiText('pwa.queue.value.hasInvoiceRegNo', 'ない');
            }
            if (value === null || value === undefined || value === '') {
                return uiText('pwa.queue.value.hasInvoiceRegUnknown', 'わからない');
            }
        }
        if (value === null || value === undefined || value === '') {
            return uiText('pwa.queue.emptyValue', '（未入力）');
        }
        if (Array.isArray(value)) {
            if (!value.length) return uiText('pwa.queue.emptyValue', '（未入力）');
            return value.map(item => {
                if (item && typeof item === 'object') {
                    const parts = Object.keys(item)
                        .map(key => conflictValueText(item[key], key))
                        .filter(text => text !== uiText('pwa.queue.emptyValue', '（未入力）'));
                    return parts.join('〜');
                }
                return conflictValueText(item);
            }).join('、');
        }
        if (typeof value === 'object') {
            const parts = Object.keys(value)
                .map(key => {
                    const label = conflictFieldLabel(key);
                    return label ? `${label}: ${conflictValueText(value[key], key)}` : null;
                })
                .filter(Boolean);
            return parts.length ? parts.join('、') : uiText('pwa.queue.emptyValue', '（未入力）');
        }
        return String(value);
    }

    /** 未入力（null・未設定・空文字・空白だけ・空の配列）か。0とfalseは未入力ではない。 */
    function isBlankConflictValue(value) {
        return value === null || value === undefined
            || (typeof value === 'string' && value.trim() === '')
            || (Array.isArray(value) && value.length === 0);
    }

    // 文字列同士でも数値として比べる項目。電話番号のような先頭0に意味がある
    // 文字列項目は入れない（"090…"と"90…"を同じにしない）。
    const CONFLICT_NUMERIC_FIELDS = new Set([
        'amount', 'breakMinutes', 'experienceYears', 'expectedUnitPrice',
        'hasInvoiceReg', 'customerId', 'projectId', 'id', 'version',
        'workedHours', 'actualHours', 'teamSize', 'skillId'
    ]);
    const CONFLICT_TIME_FIELDS = new Set(['clockIn', 'clockOut', 'startTime', 'endTime']);

    /**
     * 数値として読める値だけを数値にする（読めなければundefined）。
     * 空文字は0にしない（未入力と0を混同しない）。true/falseの文字列は
     * 相手が真偽値のとき（allowBooleanWord）だけ1/0として読む。
     */
    function conflictNumericValue(value, name, allowBooleanWord) {
        if (typeof value === 'boolean') return value ? 1 : 0;
        if (typeof value === 'number') return Number.isFinite(value) ? value : undefined;
        if (typeof value !== 'string') return undefined;
        const text = value.trim();
        if (allowBooleanWord && /^(?:true|false)$/i.test(text)) {
            return text.toLowerCase() === 'true' ? 1 : 0;
        }
        // 金額・単価は桁区切りのカンマ付きで来ても同じ金額として比べる。
        const plain = (name === 'amount' || name === 'expectedUnitPrice')
            ? text.replace(/,/g, '') : text;
        return /^-?\d+(?:\.\d+)?$/.test(plain) ? Number(plain) : undefined;
    }

    /** 時刻の表記差（9:00／09:00／09:00:00）をそろえる。時刻でなければnull。 */
    function conflictTimeText(value) {
        if (typeof value !== 'string') return null;
        const time = value.trim().match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/);
        if (!time) return null;
        const base = time[1].padStart(2, '0') + ':' + time[2];
        return time[3] && time[3] !== '00' ? base + ':' + time[3] : base;
    }

    /**
     * 競合のサーバー値と端末値が同じ内容か。
     * 金額はサーバーが数値・端末が文字列（入力欄の値）で来るため、そのまま比べると
     * 同じ金額が違いとして出る（PR #1606中1）。数値・真偽値・時刻・登録番号は
     * 表記差をそろえて比べ、未入力と0／falseの区別は残す。
     */
    function conflictValuesEqual(serverValue, clientValue, name) {
        const serverBlank = isBlankConflictValue(serverValue);
        const clientBlank = isBlankConflictValue(clientValue);
        if (serverBlank || clientBlank) return serverBlank && clientBlank;
        if (Array.isArray(serverValue) || Array.isArray(clientValue)) {
            if (!Array.isArray(serverValue) || !Array.isArray(clientValue)) return false;
            if (serverValue.length !== clientValue.length) return false;
            // 休憩区間は並び順の違いだけで競合にしない。
            const order = items => name === 'breaks'
                ? items.slice().sort((a, b) =>
                    String(a && a.startTime).localeCompare(String(b && b.startTime))
                    || String(a && a.endTime).localeCompare(String(b && b.endTime)))
                : items;
            const serverItems = order(serverValue);
            const clientItems = order(clientValue);
            return serverItems.every((item, index) =>
                conflictValuesEqual(item, clientItems[index], undefined));
        }
        const serverObject = typeof serverValue === 'object';
        const clientObject = typeof clientValue === 'object';
        if (serverObject || clientObject) {
            if (!serverObject || !clientObject) return false;
            const keys = new Set([...Object.keys(serverValue), ...Object.keys(clientValue)]);
            return [...keys].every(key =>
                conflictValuesEqual(serverValue[key], clientValue[key], key));
        }
        // 登録番号はサーバー保存時にNFKC・trim・大文字化される（ExpenseRequestServiceImpl）。
        if (name === 'invoiceRegNo'
            && typeof serverValue === 'string' && typeof clientValue === 'string') {
            const normalize = text => text.normalize('NFKC').trim().toUpperCase();
            return normalize(serverValue) === normalize(clientValue);
        }
        if (CONFLICT_TIME_FIELDS.has(name)) {
            const serverTime = conflictTimeText(serverValue);
            const clientTime = conflictTimeText(clientValue);
            if (serverTime !== null && clientTime !== null) return serverTime === clientTime;
        }
        // 片方が数値・真偽値、または数値項目なら、数値として読める範囲で比べる
        // （1000と"1000"、1とtrue、60と"60"を同じにする）。
        if (typeof serverValue === 'number' || typeof serverValue === 'boolean'
            || typeof clientValue === 'number' || typeof clientValue === 'boolean'
            || CONFLICT_NUMERIC_FIELDS.has(name)) {
            const allowBooleanWord = typeof serverValue === 'boolean'
                || typeof clientValue === 'boolean' || name === 'hasInvoiceReg';
            const serverNumber = conflictNumericValue(serverValue, name, allowBooleanWord);
            const clientNumber = conflictNumericValue(clientValue, name, allowBooleanWord);
            if (serverNumber !== undefined && clientNumber !== undefined) {
                return serverNumber === clientNumber;
            }
        }
        return serverValue === clientValue;
    }
    // __PWA_CONFLICT_PURE_END__

    function renderConflict(record) {
        const targetDate = record.payload && (record.payload.workDate || record.payload.expenseDate);
        const heading = targetDate ? uiText('pwa.queue.headingWithDate', '{0}（{1}）', screenLabel(record.screen), targetDate) : screenLabel(record.screen);
        if (record.status === 'ERROR') {
            return `<div class="pwa-queue-conflict" data-request-id="${escapeHtml(record.clientRequestId)}">` +
                `<div class="fw-bold">${escapeHtml(uiText('pwa.queue.syncErrorTitle', '同期エラー'))}: ${escapeHtml(heading)}</div>` +
                `<div class="small mt-1">${escapeHtml(record.error || uiText('pwa.queue.syncFailed', '同期できません'))}</div>` +
                `<button type="button" class="btn btn-sm btn-outline-danger" data-pwa-discard="${escapeHtml(record.clientRequestId)}">${escapeHtml(uiText('pwa.queue.discardAndReenter', '破棄して再入力'))}</button>` +
                `</div>`;
        }
        const conflict = record.conflict || {};
        // 違う項目だけを、項目名・サーバーの現在値・端末の入力値で並べる。
        // clientRequestId・resource・version・JSON全体は利用者に出さない（#1241）。
        const fields = (Array.isArray(conflict.fields) ? conflict.fields : [])
            .filter(field => conflictFieldLabel(field.name)
                && !conflictValuesEqual(field.serverValue, field.clientValue, field.name));
        const fieldMarkup = fields.length
            ? `<div class="small mt-1">${escapeHtml(uiText('pwa.queue.diffFields', 'サーバーと端末で違う項目'))}</div>` +
              `<ul class="small">${fields.map(field =>
                `<li>${escapeHtml(conflictFieldLabel(field.name))}: ` +
                `${escapeHtml(uiText('pwa.queue.serverVersion', 'サーバー（現在）'))}「${escapeHtml(conflictValueText(field.serverValue, field.name))}」 / ` +
                `${escapeHtml(uiText('pwa.queue.deviceVersion', '端末（あなたの入力）'))}「${escapeHtml(conflictValueText(field.clientValue, field.name))}」</li>`).join('')}</ul>`
            : `<div class="small mt-1">${escapeHtml(uiText('pwa.queue.conflictGuide', 'サーバーの内容が変わっています。どちらを残すか選んでください。'))}</div>`;
        const refreshed = conflict.serverRefreshAt
            ? `<div class="small text-muted">${escapeHtml(uiText('pwa.queue.serverRefreshed', 'サーバーの最新内容を確認済みです'))}</div>` : '';
        const reapply = conflict.serverVersion === undefined ? ''
            : `<button type="button" class="btn btn-sm btn-outline-primary me-1" data-pwa-reapply="${escapeHtml(record.clientRequestId)}">${escapeHtml(uiText('pwa.queue.reapply', '端末の内容で送り直す'))}</button>`;
        return `<div class="pwa-queue-conflict" data-request-id="${escapeHtml(record.clientRequestId)}">` +
            `<div class="fw-bold">${escapeHtml(uiText('pwa.queue.conflictTitle', '競合'))}: ${escapeHtml(heading)}</div>` +
            refreshed + fieldMarkup +
            `<button type="button" class="btn btn-sm btn-outline-secondary me-1" data-pwa-refresh="${escapeHtml(record.clientRequestId)}">${escapeHtml(uiText('pwa.queue.refreshServer', 'サーバーの最新内容を確認'))}</button>` +
            reapply +
            `<button type="button" class="btn btn-sm btn-outline-danger" data-pwa-discard="${escapeHtml(record.clientRequestId)}">${escapeHtml(uiText('pwa.queue.discardDevice', 'サーバーの内容を残す'))}</button>` +
            `</div>`;
    }

    function setPendingStatus() { render(); }

    /** 日次入力（勤怠・作業報告）の対象日。競合していない別日かどうかを分ける（#1241）。 */
    function dailyWorkDate(record) {
        if (!record || (record.screen !== 'attendance' && record.screen !== 'timesheet')) return null;
        return record.payload && typeof record.payload.workDate === 'string'
            ? record.payload.workDate : null;
    }

    // __PWA_REBASE_PURE_START__
    // 別日の下書きを新しい版へ付け替えてよいかの純粋な判定（node回帰テストがこの範囲を取り出して実行する）。
    // 競合の原因が「PC側で別日も直されていた」場合に、付け替えるとその別日の変更を
    // 黙って上書きしてしまうため、サーバーの現在値を確認できた場合だけ付け替える（#1241自review P1）。

    /** 比較用に値をそろえる（未入力・空文字はnull、時刻は秒00を落とし、休憩分は数値にする）。 */
    function normalizeDailyFieldValue(value, numeric) {
        if (value === null || value === undefined) return null;
        if (typeof value === 'number') return value;
        const text = String(value).trim();
        if (text === '') return null;
        const time = text.match(/^(\d{1,2}):(\d{2})(?::(\d{2}))?$/);
        if (time) {
            const base = time[1].padStart(2, '0') + ':' + time[2];
            return time[3] && time[3] !== '00' ? base + ':' + time[3] : base;
        }
        if (numeric && /^-?\d+(?:\.\d+)?$/.test(text)) return Number(text);
        return text;
    }

    function normalizeDailyBreaks(breaks) {
        if (!Array.isArray(breaks)) return null;
        return breaks
            .map(item => ({
                startTime: normalizeDailyFieldValue(item && item.startTime),
                endTime: normalizeDailyFieldValue(item && item.endTime)
            }))
            .sort((a, b) => String(a.startTime).localeCompare(String(b.startTime))
                || String(a.endTime).localeCompare(String(b.endTime)));
    }

    /**
     * 下書きの内容がサーバーのその日の現在値と一致するか。
     * サーバーにその日の記録が無い（serverDay=null）場合は付け替えてよい。
     * 削除の下書きは、サーバーに記録が残っている限り一致しない（他人の入力を黙って消さない）。
     */
    function dailyDraftMatchesServerDay(candidate, serverDay) {
        if (!serverDay) return true;
        if (!candidate || String(candidate.method).toUpperCase() === 'DELETE') return false;
        const payload = candidate.payload || {};
        const fields = candidate.screen === 'attendance'
            ? ['clockIn', 'clockOut', 'workType', 'workplaceType', 'remarks']
            : ['startTime', 'endTime', 'remarks'];
        for (const field of fields) {
            if (normalizeDailyFieldValue(payload[field]) !== normalizeDailyFieldValue(serverDay[field])) {
                return false;
            }
        }
        if (candidate.screen === 'attendance') {
            const draftBreaks = normalizeDailyBreaks(payload.breaks);
            if (draftBreaks !== null) {
                // 休憩区間を指定した下書きは区間そのもので比べる（breakMinutesは区間から導出される）。
                if (JSON.stringify(draftBreaks) !== JSON.stringify(normalizeDailyBreaks(serverDay.breaks) || [])) {
                    return false;
                }
                if (payload.breakMinutes === undefined || payload.breakMinutes === null) return true;
            } else if (Array.isArray(serverDay.breaks) && serverDay.breaks.length > 0) {
                // 区間を持たない下書きで送ると、サーバー側の休憩区間が消えてしまう。
                return false;
            }
        }
        return normalizeDailyFieldValue(payload.breakMinutes, true)
            === normalizeDailyFieldValue(serverDay.breakMinutes, true);
    }

    /**
     * 最新確認の応答から、候補の下書きの日のサーバー現在値と集約の版を取り出す。
     * 形が想定と違う・対象の集約が見つからない場合はnull（確認できない＝付け替えない）。
     * その日の記録が無い場合は day=null で返す（付け替えてよい）。
     */
    function serverDailyState(data, candidate) {
        const root = data && data.data !== undefined ? data.data : data;
        if (!root || !candidate || !candidate.payload) return null;
        const workDate = String(candidate.payload.workDate || '');
        if (!workDate) return null;
        if (candidate.screen === 'attendance') {
            if (!Array.isArray(root.months)) return null;
            const row = root.months.find(item => item
                && String(item.workMonth || '').startsWith(String(candidate.month || '')));
            if (!row) return { version: 0, day: null };
            if (!Array.isArray(row.days)) return null;
            const day = row.days.find(item => item && String(item.workDate) === workDate) || null;
            return { version: Number(row.version || 0), day };
        }
        if (candidate.screen === 'timesheet') {
            if (!Array.isArray(root.rows)) return null;
            const row = root.rows.find(item => item
                && String(item.contractId) === String(candidate.payload.contractId));
            if (!row) return { version: 0, day: null };
            if (!Array.isArray(row.dailies)) return null;
            const day = row.dailies.find(item => item && String(item.workDate) === workDate) || null;
            return { version: Number(row.version || 0), day };
        }
        return null;
    }

    /**
     * 別日の下書きを付け替えてよいか。最新確認が取れていて、その版が付け替え先以上で、
     * その日のサーバー現在値が無いか下書きと一致する場合だけtrue。
     * 確認できない・版が古い・その日に違う値がある場合はfalse（旧い版のまま送って競合にし、人が判断する）。
     */
    function canRebaseDifferentDay(candidate, serverState, targetVersion) {
        if (!serverState || !Number.isInteger(serverState.version)
                || serverState.version < targetVersion) return false;
        return dailyDraftMatchesServerDay(candidate, serverState.day);
    }
    // __PWA_REBASE_PURE_END__

    /**
     * サーバーの最新内容（その月の日次一覧）を取得する。取得できない場合はnull。
     * 取得した内容は付け替え判定にだけ使い、端末へ保存しない。
     */
    async function fetchLatestDailyState(record, ticket) {
        if (!navigator.onLine || !dailyWorkDate(record)) return null;
        const path = conflictRefreshPath(record);
        if (!path) return null;
        try {
            const response = await fetch(path, { method: 'GET', cache: 'no-store',
                credentials: 'same-origin', headers: { 'Accept': 'application/json' } });
            if (ticket && !ticketIsCurrent(ticket)) return null;
            if (!response.ok || response.status === 401
                    || (response.redirected && /\/login(?:[/?#]|$)/.test(response.url))) return null;
            const result = await response.json();
            if (ticket && !ticketIsCurrent(ticket)) return null;
            if (!result || result.code !== 200) return null;
            return result;
        } catch (_) {
            return null;
        }
    }

    async function updateFollowingVersions(record, responseData, ticket, claim) {
        if (ticket && !ticketIsCurrent(ticket)) return;
        const version = responseData && Number.isInteger(Number(responseData.version))
            ? Number(responseData.version) : null;
        if (version === null) return;
        const records = await readAllowedRecords();
        const following = records.filter(candidate => candidate.status === 'PENDING'
            && candidate.resourceKey === record.resourceKey
            && (!ticket || candidate.revocationEpoch === ticket.epoch)
            && candidate.createdAt >= record.createdAt);
        // 同じ版を土台にした後続は、先行の送信が通った時点で他人の変更が割り込んでいないことが
        // 確定しているため、そのまま新しい版へ付け替える。
        const sequential = following.filter(candidate => candidate.baseVersion === record.baseVersion);
        // 競合を解決して送り直した後は、ぶつかっていない別日の下書きだけ付け替えて続けて送る（#1241）。
        // 同じ日の下書きは付け替えない。別日でも、PC側でその日が直されていたら黙って上書きしないよう、
        // サーバーの最新内容でその日の現在値を確認できた場合だけ付け替える（確認できなければ
        // 旧い版のまま送って競合にし、人が判断する）。
        const differentDay = following.filter(candidate => candidate.baseVersion !== record.baseVersion
            && candidate.baseVersion < version
            && dailyWorkDate(record) && dailyWorkDate(candidate)
            && dailyWorkDate(candidate) !== dailyWorkDate(record));
        const rebase = sequential.map(candidate => ({ candidate, version }));
        if (differentDay.length > 0) {
            const latest = await fetchLatestDailyState(record, ticket);
            differentDay.forEach(candidate => {
                const serverState = latest ? serverDailyState(latest, candidate) : null;
                if (canRebaseDifferentDay(candidate, serverState, version)) {
                    rebase.push({ candidate, version: serverState.version });
                }
            });
        }
        await Promise.all(rebase.map(async ({ candidate, version: targetVersion }) => {
            candidate.baseVersion = targetVersion;
            candidate.payloadHash = await commandHash(candidate);
            if (ticket && !ticketIsCurrent(ticket)) return false;
            return claim ? putClaimed(candidate, ticket, claim) : put(candidate, ticket);
        }));
    }

    async function claimAggregate(resourceKey, ticket) {
        const key = `aggregate:${resourceKey}`;
        const expiresAt = now() + CLAIM_LEASE_MS;
        const token = newRequestId();
        const db = await openDb();
        try {
            return await new Promise((resolve, reject) => {
                const tx = db.transaction(META_STORE, 'readwrite');
                const store = tx.objectStore(META_STORE);
                let claimed = false;
                const request = store.get(key);
                request.onsuccess = () => {
                    if (!ticketIsCurrent(ticket)) return;
                    const current = request.result;
                    if (!current || current.epoch !== ticket.epoch || current.expiresAt < now()) {
                        store.put({ key, owner: TAB_ID, ownerToken: token, epoch: ticket.epoch, expiresAt });
                        claimed = { key, token, resourceKey };
                    }
                };
                tx.oncomplete = () => resolve(claimed);
                tx.onerror = tx.onabort = () => reject(tx.error || uiError('pwa.error.claimFailed', '同期claimを取得できません'));
            });
        } finally { db.close(); }
    }

    async function releaseAggregate(claim) {
        try {
            const db = await openDb();
            await new Promise((resolve, reject) => {
                const tx = db.transaction(META_STORE, 'readwrite');
                const store = tx.objectStore(META_STORE);
                const request = store.get(claim.key);
                request.onsuccess = () => {
                    if (request.result && request.result.ownerToken === claim.token) store.delete(claim.key);
                };
                tx.oncomplete = resolve;
                tx.onerror = tx.onabort = () => reject(tx.error);
            });
            db.close();
        } catch (_) { /* lease失効後はserverのidempotency/CASを最終境界とする */ }
    }

    async function markConflict(record, data, ticket, claim) {
        record.status = 'CONFLICT';
        record.conflict = sanitizeConflict(record, data);
        if (await putClaimed(record, ticket, claim) === false) return { skipped: true };
        await render();
        return { conflict: true, data: record.conflict, clientRequestId: record.clientRequestId };
    }

    function conflictRefreshPath(record) {
        const month = encodeURIComponent(record.month || '');
        if (record.screen === 'attendance') return `/api/my/attendance?month=${month}`;
        if (record.screen === 'timesheet') return `/api/my/timesheet?month=${month}`;
        if (record.screen === 'expense') return '/api/my/expenses?current=1&size=100';
        if (record.screen === 'change-request') return '/api/my/profile';
        return null;
    }

    function refreshedVersion(data, record) {
        const root = data && data.data !== undefined ? data.data : data;
        if (record.screen === 'attendance' && root && Array.isArray(root.months)) {
            const row = root.months.find(item => item && String(item.workMonth || '').startsWith(String(record.month || '')));
            return row && Number.isInteger(Number(row.version)) ? Number(row.version) : 0;
        }
        if (record.screen === 'timesheet' && root && Array.isArray(root.rows)) {
            const row = root.rows.find(item => item && String(item.contractId) === String(record.payload.contractId));
            return row && Number.isInteger(Number(row.version)) ? Number(row.version) : 0;
        }
        if (record.screen === 'expense' && root && root.records && Array.isArray(root.records)) {
            const row = root.records.find(item => item && String(item.id) === String(record.payload.id));
            return row && Number.isInteger(Number(row.version)) ? Number(row.version) : 0;
        }
        if (record.screen === 'change-request' && root && Number.isInteger(Number(root.version))) return Number(root.version);
        return null;
    }

    function refreshedSnapshot(data, record) {
        const root = data && data.data !== undefined ? data.data : data;
        if (!root) return null;
        if (record.screen === 'attendance' && Array.isArray(root.months)) {
            const row = root.months.find(item => item && String(item.workMonth || '').startsWith(String(record.month || '')));
            if (!row) return { exists: false, version: 0 };
            const daily = Array.isArray(row.days)
                ? row.days.find(item => item && String(item.workDate) === String(record.payload.workDate))
                : null;
            return daily ? Object.assign({}, daily, { exists: true, version: Number(row.version || 0) })
                : { exists: false, version: Number(row.version || 0) };
        }
        if (record.screen === 'timesheet' && Array.isArray(root.rows)) {
            const row = root.rows.find(item => item && String(item.contractId) === String(record.payload.contractId));
            if (!row) return { exists: false, version: 0 };
            const daily = Array.isArray(row.dailies)
                ? row.dailies.find(item => item && String(item.workDate) === String(record.payload.workDate))
                : null;
            return daily ? Object.assign({}, daily, { exists: true, version: Number(row.version || 0) })
                : { exists: false, version: Number(row.version || 0) };
        }
        if (record.screen === 'expense' && Array.isArray(root.records)) {
            const row = root.records.find(item => item && String(item.id) === String(record.payload.id));
            return row || { exists: false, version: 0 };
        }
        if (record.screen === 'change-request' && typeof root === 'object') return root;
        return null;
    }

    function refreshedFields(server, client, baseVersion) {
        const serverObject = server && typeof server === 'object' ? server : {};
        const clientObject = client && typeof client === 'object' ? client : {};
        const names = Array.from(new Set(['version', ...Object.keys(serverObject), ...Object.keys(clientObject)]));
        return names.map(name => ({
            name,
            serverValue: serverObject[name],
            clientValue: name === 'version' ? baseVersion : clientObject[name]
        }));
    }

    async function refreshConflict(clientRequestId) {
        const ticket = scopeTicket();
        const record = (await readAllowedRecords()).find(candidate => candidate.clientRequestId === clientRequestId);
        if (!ticketIsCurrent(ticket) || !record || record.userScope !== state.scope || record.status !== 'CONFLICT') return;
        if (!navigator.onLine) { await render(); return; }
        const path = conflictRefreshPath(record);
        if (!path) return;
        try {
            const response = await fetch(path, { method: 'GET', cache: 'no-store', credentials: 'same-origin',
                headers: { 'Accept': 'application/json' } });
            if (!ticketIsCurrent(ticket)) return;
            if (response.status === 401 || (response.redirected && /\/login(?:[/?#]|$)/.test(response.url))) {
                state.paused = true;
                if (window.SES && SES.pwa) SES.pwa.sessionExpired();
                await render();
                return;
            }
            const result = await response.json();
            if (!ticketIsCurrent(ticket)) return;
            if (!response.ok || !result || result.code !== 200) throw uiError('pwa.error.serverFetchFailed', 'server版を再取得できません');
            const server = refreshedSnapshot(result, record);
            const version = server && Number.isInteger(Number(server.version))
                ? Number(server.version) : refreshedVersion(result, record);
            if (version === null) throw uiError('pwa.error.serverVersionFetchFailed', 'server versionを再取得できません');
            // change-requestは外側の {requestType,payload,reason} ではなく申請内容（payload.payload）と比べる（P3-N4-5）。
            const clientPayload = record.screen === 'change-request'
                ? ((record.payload || {}).payload || {}) : record.payload;
            record.conflict = sanitizeConflict(record, Object.assign({}, record.conflict, {
                server: server || record.conflict.server,
                serverVersion: version,
                fields: refreshedFields(server || record.conflict.server, clientPayload,
                    record.baseVersion),
                serverRefreshAt: new Date().toISOString()
            }));
            await put(record, ticket);
            // 競合パネルだけでなく画面の表・合計もサーバー最新へ合わせる（#1241追加指摘と同型）。
            notifySynced([record.screen], 0);
        } catch (error) {
            if (!ticketIsCurrent(ticket)) return;
            record.error = error.message || uiText('pwa.error.serverFetchFailed', 'server版を再取得できません');
            await put(record, ticket);
        }
        await render();
    }

    /**
     * 競合データの上書き再送の確認（#1745）。通常画面では SweetAlert2 でテーマ・ボタン文言をそろえ、
     * SweetAlert2 の無い offline.html では window.confirm に落とす（確認自体は省略しない）。
     */
    async function confirmReapply() {
        const message = uiText('pwa.queue.reapplyConfirm', '端末の内容でサーバーの内容を上書きして送り直しますか？');
        if (!window.Swal || typeof window.Swal.fire !== 'function') {
            return window.confirm(message);
        }
        const ses = window.SES;
        const theme = ses && ses.swal && typeof ses.swal.themeConfig === 'function'
            ? ses.swal.themeConfig() : {};
        try {
            const result = await window.Swal.fire(Object.assign({}, theme, {
                text: message,
                icon: 'warning',
                showCancelButton: true,
                reverseButtons: true,
                confirmButtonText: ses && ses.i18n
                    ? ses.i18n.t('common.btn.confirm', '確定する') : '確定する',
                cancelButtonText: ses && ses.i18n
                    ? ses.i18n.t('common.cancel', 'キャンセル') : 'キャンセル'
            }));
            return !!(result && result.isConfirmed);
        } catch (_) {
            return window.confirm(message);
        }
    }

    async function reapplyConflict(clientRequestId) {
        const ticket = scopeTicket();
        const record = (await readAllowedRecords()).find(candidate => candidate.clientRequestId === clientRequestId);
        if (!ticketIsCurrent(ticket) || !record || record.userScope !== state.scope || record.status !== 'CONFLICT') return;
        const serverVersion = Number(record.conflict && record.conflict.serverVersion);
        if (!Number.isInteger(serverVersion) || serverVersion < 0) return;
        if (!await confirmReapply()) return;
        record.baseVersion = serverVersion;
        record.payloadHash = await commandHash(record);
        if (!ticketIsCurrent(ticket)) return;
        record.status = 'PENDING';
        delete record.conflict;
        delete record.error;
        if (await put(record, ticket) === false) return;
        await render();
        await flush();
    }

    /**
     * 下書きを破棄する（競合では「サーバーの内容を残す」）。
     * 競合を破棄したら、ぶつかっていない別日の未送信分をサーバーの版へ付け替えて
     * 続けて送る（同じ日の分は付け替えず、競合として人の判断を待つ。#1241）。
     * 別日でもPC側でその日が直されていたら黙って上書きしないよう、サーバーの最新内容で
     * その日の現在値を確認できた場合だけ付け替える（確認できなければ旧い版のまま送って
     * 競合にし、人が判断する）。
     * 現在documentで扱える下書き（新規・復元済み）以外は破棄しない。
     */
    async function discardRecord(clientRequestId) {
        const ticket = scopeTicket();
        const record = (await readAllowedRecords())
            .find(candidate => candidate.clientRequestId === clientRequestId);
        if (!record) return false;
        const serverVersion = record.status === 'CONFLICT' && record.conflict
            ? Number(record.conflict.serverVersion) : null;
        await remove(clientRequestId);
        state.newRequestIds.delete(clientRequestId);
        state.restoredRequestIds.delete(clientRequestId);
        if (Number.isInteger(serverVersion) && serverVersion >= 0 && dailyWorkDate(record)) {
            const following = (await readAllowedRecords()).filter(candidate =>
                candidate.status === 'PENDING'
                && candidate.resourceKey === record.resourceKey
                && candidate.createdAt >= record.createdAt
                && dailyWorkDate(candidate)
                && dailyWorkDate(candidate) !== dailyWorkDate(record)
                && candidate.baseVersion < serverVersion);
            if (following.length > 0) {
                const latest = await fetchLatestDailyState(record, ticket);
                for (const candidate of following) {
                    const serverState = latest ? serverDailyState(latest, candidate) : null;
                    if (!canRebaseDifferentDay(candidate, serverState, serverVersion)) continue;
                    candidate.baseVersion = serverState.version;
                    candidate.payloadHash = await commandHash(candidate);
                    await put(candidate, ticket);
                }
            }
        }
        await render();
        const summary = await flush();
        // 競合を破棄してサーバー版を残した場合、後続の送信が無くても表・合計をサーバー版へ合わせる。
        if (record.status === 'CONFLICT' && !(summary && (summary.screens || []).includes(record.screen))) {
            notifySynced([record.screen], 0);
        }
        return true;
    }

    async function markError(record, message, ticket, claim) {
        record.status = 'ERROR';
        record.error = message || uiText('pwa.queue.syncFailed', '同期できません');
        if (await putClaimed(record, ticket, claim) === false) return;
        await render();
    }

    async function markExpired(record, message, ticket, claim) {
        record.status = 'ERROR';
        record.error = message || uiText('error.pwa.queueExpired', '保持期間（30日）を過ぎたため送信できません。破棄して再入力してください。');
        record.payload = null;
        record.payloadHash = null;
        if (await putClaimed(record, ticket, claim) === false) return { skipped: true };
        await render();
        return { expired: true, clientRequestId: record.clientRequestId };
    }

    function sendRecord(record, options) {
        const key = record.resourceKey;
        const previous = state.resourceLocks.get(key) || Promise.resolve();
        const current = previous.catch(() => undefined).then(() => sendRecordAcrossTabs(record, options));
        state.resourceLocks.set(key, current);
        current.catch(() => undefined).finally(() => {
            if (state.resourceLocks.get(key) === current) state.resourceLocks.delete(key);
        });
        return current;
    }

    async function sendRecordAcrossTabs(record, options) {
        const ticket = scopeTicket();
        if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
        let claim = await claimAggregate(record.resourceKey, ticket);
        while (!claim && hasCurrentSendAuthorization(record, ticket) && navigator.onLine) {
            await new Promise(resolve => setTimeout(resolve, 40));
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            claim = await claimAggregate(record.resourceKey, ticket);
        }
        if (!claim) return { skipped: true };
        try {
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            const latest = await readById(record.clientRequestId);
            if (!hasCurrentSendAuthorization(latest, ticket) || !latest || latest.status !== 'PENDING'
                    || latest.revocationEpoch !== ticket.epoch
                    || latest.userScope !== ticket.scope) return { skipped: true };
            record = latest;
            return await sendClaimedRecord(record, ticket, claim, options);
        } finally { await releaseAggregate(claim); }
    }

    async function sendClaimedRecord(record, ticket, claim, options) {
        if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
        if (!record.createdAt || record.createdAt < now() - MAX_AGE_MS) {
            return markExpired(record, undefined, ticket, claim);
        }
        if (!navigator.onLine) return { queued: true, clientRequestId: record.clientRequestId };
        const headers = Object.assign({
            'Accept': 'application/json',
            'Content-Type': 'application/json',
            'X-Client-Request-Id': record.clientRequestId,
            'X-Client-Payload-Hash': record.payloadHash,
            'X-Client-Base-Version': String(record.baseVersion),
            'X-Client-Created-At': String(record.createdAt),
            'X-User-Scope': record.userScope
        }, csrfHeader());
        try {
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            const response = await fetch(record.path, {
                method: record.method, cache: 'no-store', credentials: 'same-origin',
                headers, body: JSON.stringify({ screen: record.screen, month: record.month, payload: record.payload })
            });
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            const contentType = response.headers.get('content-type') || '';
            const sessionRedirect = (response.redirected && /\/login(?:[/?#]|$)/.test(response.url))
                || contentType.toLowerCase().includes('text/html');
            if (response.status === 401 || sessionRedirect) {
                state.paused = true;
                if (window.SES && SES.pwa) SES.pwa.sessionExpired();
                await render();
                window.location.href = '/login?error=timeout';
                return { paused: true };
            }
            let result = null;
            try { result = await response.json(); } catch (_) { /* 非JSONは下記で処理 */ }
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            if (response.status === 409 || (result && result.code === 409)) {
                if (result && result.data && result.data.type === 'QUEUE_EXPIRED') {
                    const message = uiText('error.pwa.queueExpired', '保持期間（30日）を過ぎたため送信できません。破棄して再入力してください。');
                    return markExpired(record, message, ticket, claim);
                }
                return markConflict(record, result && result.data, ticket, claim);
            }
            if (!response.ok || !result || result.code !== 200) {
                const message = (result && result.message) || `HTTP ${response.status}`;
                if (response.status >= 500 || response.status === 0) {
                    await render();
                    return { queued: true, clientRequestId: record.clientRequestId };
                }
                if (options && options.immediate && (response.status === 400 || response.status === 422)) {
                    // オンラインで今入力した内容への入力エラーは、画面に入力が残っているため
                    // 同期キューへERRORとして残さず、呼び出し側へ例外で返してその場で修正させる（#466）。
                    // オフラインで溜めたcommandの再送時（immediateでない）は、入力が画面に無いため
                    // 黙って消さず従来どおりERRORとして残し、破棄・再入力を人に委ねる。
                    await removeClaimed(record.clientRequestId, ticket, claim);
                    await render();
                    const inputError = new Error(message);
                    inputError.status = response.status;
                    inputError.inputError = true;
                    throw inputError;
                }
                await markError(record, message, ticket, claim);
                const error = new Error(message);
                error.httpStatus = response.status;
                throw error;
            }
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            if (!await removeClaimed(record.clientRequestId, ticket, claim)) return { skipped: true };
            if (!hasCurrentSendAuthorization(record, ticket)) return { skipped: true };
            await updateFollowingVersions(record, result.data, ticket, claim);
            await render();
            return { queued: false, data: result.data, clientRequestId: record.clientRequestId };
        } catch (error) {
            if (error && (error.name === 'TypeError' || error.name === 'NetworkError')) {
                if (hasCurrentSendAuthorization(record, ticket)) await putClaimed(record, ticket, claim);
                await render();
                return { queued: true, clientRequestId: record.clientRequestId };
            }
            throw error;
        }
    }

    async function request(spec) {
        if (!spec || !validPath(spec.path) || !spec.screen || !spec.method) {
            throw uiError('pwa.error.notOfflineOperation', 'offline対象外の操作です');
        }
        const method = String(spec.method).toUpperCase();
        const payload = spec.payload || {};
        const baseVersion = Number(spec.baseVersion);
        if (!Number.isInteger(baseVersion) || baseVersion < 0) throw uiError('pwa.error.invalidBaseVersion', 'baseVersionが不正です');
        validatePayload(spec, method, payload);
        const dedupeKey = JSON.stringify(canonical({
            screen: spec.screen, month: spec.month || null, method, path: spec.path,
            baseVersion, payload
        }));
        if (state.inFlight.has(dedupeKey)) return state.inFlight.get(dedupeKey);
        const operation = (async () => {
            await state.ready;
            if (state.paused || state.quarantined || !state.scope) throw uiError('pwa.error.confirmUserOnline', 'オンラインでユーザーを確認してください');
            if (!state.scope) throw uiError('pwa.error.scopeUnavailable', 'ユーザーscopeを確認できません');
            const ticket = scopeTicket();
            const record = {
                clientRequestId: spec.clientRequestId || newRequestId(),
                payloadHash: '', baseVersion, userScope: state.scope, revocationEpoch: ticket.epoch,
                screen: spec.screen, month: spec.month || null, method,
                path: spec.path, payload, resourceKey: spec.resourceKey || `${spec.screen}:${spec.month || ''}`,
                createdAt: now(), expiresAt: now() + MAX_AGE_MS, status: 'PENDING'
            };
            record.payloadHash = await commandHash(record);
            if (!ticketIsCurrent(ticket) || await put(record, ticket) === false) return { skipped: true };
            state.newRequestIds.add(record.clientRequestId);
            if (!navigator.onLine) {
                await render();
                return { queued: true, clientRequestId: record.clientRequestId };
            }
            // 送信中（fetch未完了）も未送信として数え、保存が止まっている間の離脱・logoutを確認できるようにする（P2-W309-1）。
            markSending(record);
            // 応答が遅いときだけ同期パネルに「送信中」を出す（iOSでは離脱確認が出ず、パネルが唯一の目印になる。R2-P2-1）。
            const sendingNotice = setTimeout(() => {
                if (state.sendingRequestIds.has(record.clientRequestId)) render();
            }, SENDING_NOTICE_DELAY_MS);
            try {
                return await sendRecord(record, { immediate: true });
            } finally {
                clearTimeout(sendingNotice);
                unmarkSending(record);
                // 送信中の表示を外し、送信を飛ばした・端末に残った場合も表示を現在の状態へ戻す。
                render();
            }
        })();
        state.inFlight.set(dedupeKey, operation);
        // finallyだけだと派生Promiseが未処理拒否（pageerror）になるため、catchで受けてから掃除する（#475）。
        operation.catch(() => undefined).finally(() => setTimeout(() => state.inFlight.delete(dedupeKey), 250));
        return operation;
    }

    /**
     * 同期でサーバー側の表示内容が変わったことを画面へ知らせる（#1241追加指摘）。
     * 圏外下書きが後から送信されても、画面の表・合計は読み直すまで古いままだった。
     * detail.screens は影響を受けた画面（timesheet/attendance/expense/change-request）、
     * detail.sent は今回送信完了した件数（破棄・競合の再取得では0）。各画面は自画面が
     * 含まれるときだけ一覧を読み直す。入力中の欄を消さない配慮は画面側で行う。
     */
    function notifySynced(screens, sent) {
        const unique = [...new Set((screens || []).filter(Boolean))];
        if (!unique.length) return;
        window.dispatchEvent(new CustomEvent('ses:pwa-synced', {
            detail: { screens: unique, sent: sent || 0 }
        }));
    }

    /**
     * 未送信recordを送信し、送信完了（sent）と送信できずERRORとして残した（failed）件数を返す。
     * 競合（CONFLICT）・応答喪失等で端末に残る分はどちらにも数えない（#883: 復元後の成功表示に使う）。
     * countedIdsを指定した場合はそのIDの分だけを数える（復元対象でない新規下書きの送信を
     * 「復元N件」に混ぜないため。送信自体は従来どおり許可済み全件が対象）。
     * 先行flushが走っている場合はその完了を待ってから自分のpassを回す（0件を返して
     * 呼び出し側に「下書きがありません」と誤表示させないため）。
     */
    async function flush(countedIds = null) {
        while (state.flushing && state.flushPromise) {
            await state.flushPromise.catch(() => undefined);
        }
        const summary = { sent: 0, failed: 0 };
        if (state.paused || !navigator.onLine) return summary;
        const counted = record => !countedIds || countedIds.has(record.clientRequestId);
        // countedIdsの絞り込みとは別に、実際に送信できた画面を全件記録する（画面再描画用。#1241追加指摘）。
        const sentScreens = [];
        let sentTotal = 0;
        state.flushing = true;
        const operation = (async () => {
            try {
                await bootstrapScope();
                const allowed = await readAllowedRecords();
                let records = allowed
                    .filter(record => record.status === 'PENDING')
                    .sort((a, b) => a.createdAt - b.createdAt);
                await render();
                // 既に競合している集約の後続は送らない。旧い版のまま送ると
                // ぶつかっていない別日まで競合になり、解決の手間が増える（#1241）。
                // 競合を解決（送り直し／破棄）した時点で付け替えて送る。
                const blocked = new Set(allowed
                    .filter(record => record.status === 'CONFLICT')
                    .map(record => record.resourceKey));
                for (const record of records) {
                    if (state.paused || !navigator.onLine) break;
                    if (blocked.has(record.resourceKey)) continue;
                    // request()が送信中（応答待ち）のaggregateは、その送信の終了を待たずに飛ばす。
                    // 待つとflushが終わらず、flushingのまま後続のflushと表示が止まる（W3-09 R2-P3-5）。
                    if (state.sendingResourceKeys.has(record.resourceKey)) {
                        blocked.add(record.resourceKey);
                        continue;
                    }
                    let result;
                    try {
                        result = await sendRecord(record);
                    } catch (error) {
                        // 1件の入力エラー等で後続の別aggregateまで止めない（#466）。
                        // 失敗したrecord自体はERRORとして残っており、同aggregateの後続だけを止める。
                        if (counted(record)) summary.failed++;
                        blocked.add(record.resourceKey);
                        continue;
                    }
                    if (result && result.queued === false) {
                        sentScreens.push(record.screen);
                        sentTotal++;
                        if (counted(record)) summary.sent++;
                    }
                    if (result && result.expired && counted(record)) summary.failed++;
                    // 送信できなかった（応答喪失・5xx・offline）recordより後の同aggregateは送らない。
                    // serverが先行commandをcommit済みでも応答を失った場合、後続を旧baseVersionで送ると
                    // 自己生成の409になるため、次回flushで同じIDを再送しledger replayで版を進めてから送る（PRD-NF04-002）。
                    if (result && (result.conflict || result.queued)) blocked.add(record.resourceKey);
                    if (result && result.paused) break;
                }
            } catch (error) {
                console.warn('PWA queue sync paused', error);
            }
        })();
        state.flushPromise = operation;
        try {
            await operation;
        } finally {
            state.flushing = false;
            if (state.flushPromise === operation) state.flushPromise = null;
            await render();
        }
        // 送信が終わってから知らせる（画面が読み直した時点でサーバーへ反映済みにする。#1241追加指摘）。
        summary.screens = [...new Set(sentScreens)];
        notifySynced(sentScreens, sentTotal);
        return summary;
    }

    async function resume() {
        state.paused = false;
        try { await bootstrapScope(); } catch (_) { state.paused = true; }
        if (!state.paused) await flush();
    }

    /** 復元できないsessionで画面が隠れる・離れる直前に、未送信の下書きの送信を試みる（完了は保証しない）。 */
    function flushBeforeLeaving() {
        if (state.restoreAvailable === true || currentUnsentCount() === 0 || state.paused
                || state.quarantined || state.flushing || !navigator.onLine) return;
        flush().catch(() => undefined);
    }

    function bind() {
        window.addEventListener('offline', () => { render(); });
        window.addEventListener('online', () => { if (!state.paused) flush(); else render(); });
        window.addEventListener('ses:session-expired', quarantineDocument);
        window.addEventListener('pageshow', event => {
            if (event.persisted) quarantineDocument();
        });
        document.addEventListener('visibilitychange', () => {
            if (document.visibilityState === 'hidden') flushBeforeLeaving();
        });
        window.addEventListener('pagehide', flushBeforeLeaving);
        document.addEventListener('click', event => {
            const toggle = event.target.closest('#pwa-panel-toggle');
            if (toggle) {
                const body = document.getElementById('pwa-panel-body');
                const icon = document.getElementById('pwa-panel-toggle-icon');
                if (body) {
                    const isHidden = body.hidden;
                    body.hidden = !isHidden;
                    toggle.setAttribute('aria-expanded', String(isHidden));
                    if (icon) {
                        icon.className = isHidden ? 'bi bi-chevron-down' : 'bi bi-chevron-up';
                    }
                }
                return;
            }
            const discard = event.target.closest('[data-pwa-discard]');
            if (discard) discardRecord(discard.dataset.pwaDiscard);
            const refresh = event.target.closest('[data-pwa-refresh]');
            if (refresh) refreshConflict(refresh.dataset.pwaRefresh);
            const reapply = event.target.closest('[data-pwa-reapply]');
            if (reapply) reapplyConflict(reapply.dataset.pwaReapply);
            if (event.target.closest('#pwa-sync-now')) resume();
        });
    }

    function init() {
        if (state.initialized) return;
        state.initialized = true;
        persistUiMessages();
        bind();
        state.ready = cleanupExpired().catch(() => undefined)
            .then(() => bootstrapScope())
            .then(() => render())
            .catch(error => { if (!error.sessionExpired) render(); });
    }

    const targetSes = (typeof SES !== 'undefined' && SES) ? SES : (window.SES = window.SES || {});
    window.SES = targetSes;
    window.addEventListener('ses:pwa-revoked', () => render());
    window.addEventListener('storage', event => {
        if (event.key === REVOCATION_KEY && event.newValue && event.newValue !== state.revocationEpoch) {
            acceptRevocation(event.newValue);
        }
    });
    try {
        if ('BroadcastChannel' in window) {
            const channel = new BroadcastChannel('ses-pwa-revocation');
            channel.onmessage = event => {
                if (event.data && event.data.type === 'REVOKE' && event.data.epoch !== state.revocationEpoch) {
                    acceptRevocation(event.data.epoch);
                }
            };
        }
    } catch (_) { /* BroadcastChannelが使えない場合はstorage eventを使う */ }

    window.setInterval(() => {
        if (state.permitDeadline) restorePermitIsCurrent();
    }, 1000);

    /**
     * このsessionでロック中の下書きを復元できるかをserverへ確認する（true/false、確認できなければnull）。
     * offline起動後にonlineへ戻ったoffline.html等、bootstrapで確認できていない場合だけGETする。
     * 結果は表示にだけ使う（復元APIはserver側で同じ判定をやり直す）。
     */
    async function checkRestoreAvailability() {
        try { await state.ready; } catch (_) { /* 下で確認する */ }
        if (state.restoreAvailable !== null) return state.restoreAvailable;
        if (!navigator.onLine) return null;
        const generation = state.documentGeneration;
        try {
            const response = await fetch('/api/my/session-context', {
                method: 'GET', cache: 'no-store', credentials: 'same-origin',
                headers: { 'Accept': 'application/json' }
            });
            if (!response.ok) return null;
            const result = await response.json();
            if (generation !== state.documentGeneration || !result || result.code !== 200 || !result.data) return null;
            state.restoreAvailable = result.data.restoreAvailable === true;
            render();
            return state.restoreAvailable;
        } catch (_) {
            return null;
        }
    }

    /**
     * logoutで端末から削除される下書きの件数（logout確認用。W3-09 P3-4）。
     * logoutはIndexedDBのqueueを丸ごと削除するため、現在documentの未送信（送信中を含む）に加えて、
     * IndexedDB上の現在epochの下書き（他tabの入力、session期限切れ等で隔離されたdocumentのロック中を含む）を数える。
     * IndexedDBを読めないときは、このdocumentが把握している件数を返す。
     */
    async function draftLossCount() {
        const ids = new Set(state.quarantined ? [] : [...state.unsentRequestIds, ...state.sendingRequestIds]);
        try {
            const epoch = readRevocationEpoch();
            const records = await withStore('readonly', store => {
                const request = store.getAll();
                request.onsuccess = () => { request._pwaResult = request.result || []; };
                return request;
            }).then(request => request._pwaResult || []);
            records.forEach(record => {
                if (record && record.revocationEpoch === epoch && record.payload
                        && ['PENDING', 'CONFLICT', 'ERROR'].includes(record.status)) ids.add(record.clientRequestId);
            });
            return ids.size;
        } catch (_) {
            return ids.size + (state.quarantined ? 0 : state.lockedDraftCount);
        }
    }

    targetSes.pwaQueue = {
        init,
        /** 画面文言（offline.htmlも使う）。key・既定文言・{0}等の引数。 */
        text: uiText,
        /** 画面の言語（BCP 47）。 */
        language: uiLanguage,
        whenReady: () => state.ready,
        request,
        flush,
        resume,
        render,
        clear: deleteAll,
        reset: revokeScope,
        getScope: () => state.scope,
        /** serverが返した復元可否（true/false、未確認はnull）。 */
        restoreAvailability: () => state.restoreAvailable,
        checkRestoreAvailability,
        /** logout確認用の同期値。unsent=現在documentの未送信、locked=ロック中（logoutでどちらも削除される）。 */
        draftLossSummary: () => ({
            unsent: state.quarantined ? 0 : currentUnsentCount(),
            locked: state.quarantined ? 0 : state.lockedDraftCount,
            restoreAvailable: state.restoreAvailable
        }),
        draftLossCount,
        getOfflineDrafts: async () => {
            await state.ready;
            if (!restorePermitIsCurrent()) return [];
            const records = await readAllowedRecords();
            if (!restorePermitIsCurrent()) return [];
            return records.filter(record => ['PENDING', 'CONFLICT', 'ERROR'].includes(record.status))
                .map(record => ({ clientRequestId: record.clientRequestId,
                    screen: record.screen, month: record.month, status: record.status,
                    createdAt: record.createdAt, payload: record.payload,
                    // 同期エラーの理由（#1672）。復元後に内容と並べて出し、破棄できるようにする。
                    error: record.status === 'ERROR' ? (record.error || null) : null,
                    // 競合の比較表示用（sanitize済みの項目だけ。#1241）。
                    conflict: record.status === 'CONFLICT' && record.conflict ? {
                        serverVersion: record.conflict.serverVersion,
                        fields: Array.isArray(record.conflict.fields) ? record.conflict.fields : []
                    } : null }));
        },
        /** 復元した下書きの競合解決（offline.html用）。扱える下書き以外は各関数側で止める。 */
        discardDraft: clientRequestId => discardRecord(clientRequestId),
        reapplyDraft: clientRequestId => reapplyConflict(clientRequestId),
        refreshDraft: clientRequestId => refreshConflict(clientRequestId),
        prepareRestore: async password => {
            await state.ready;
            if (!navigator.onLine || !password || state.quarantined) throw uiError('pwa.error.loginAgainOnline', 'オンラインでログインし直してください');
            // パスワードを送る前に、このsessionがパスワード再認証に対応するかを確かめる（OIDC等では送らない）。
            const availability = await checkRestoreAvailability();
            if (availability === false) throw restoreUnavailableError();
            if (availability !== true) throw uiError('pwa.error.availabilityUnknown', '復元できるかを確認できません。オンラインで再読み込みしてください');
            const generation = state.documentGeneration;
            const oldScope = state.candidateRestoreScope;
            if (generation !== state.documentGeneration || !oldScope
                    || await countScope(oldScope) === 0) throw uiError('pwa.error.restoreTargetAmbiguous', '復元対象を一意に確認できません');
            if (generation !== state.documentGeneration || state.quarantined || oldScope !== state.candidateRestoreScope) {
                throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            }
            const response = await fetch('/api/my/pwa/restore/reauthenticate', {
                method: 'POST', cache: 'no-store', credentials: 'same-origin',
                headers: Object.assign({ 'Accept': 'application/json', 'Content-Type': 'application/json' }, csrfHeader()),
                body: JSON.stringify({ password, documentNonce: state.documentNonce, userScope: oldScope })
            });
            if (generation !== state.documentGeneration) throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            const result = await response.json().catch(() => null);
            if (result && result.data && result.data.type === 'PWA_RESTORE_REAUTH_UNSUPPORTED') {
                // serverが「このsessionはパスワード再認証に対応しない」と返した。以後は復元入口を出さない。
                state.restoreAvailable = false;
                render();
                throw restoreUnavailableError();
            }
            if (!response.ok || !result || result.code !== 200 || !result.data || !result.data.proof) {
                throw uiError('pwa.error.reauthFailed', '再認証できませんでした。入力を確認してください');
            }
            state.restoreProof = result.data.proof;
            state.restoreScope = oldScope;
            return true;
        },
        confirmRestore: async () => {
            await state.ready;
            if (state.restoreAvailable === false) {
                clearRestorePermit();
                throw restoreUnavailableError();
            }
            const generation = state.documentGeneration;
            const operationEpoch = state.revocationEpoch;
            if (!state.restoreProof || !state.restoreScope || !navigator.onLine) throw uiError('pwa.error.reauthRequired', '再認証からやり直してください');
            const response = await fetch('/api/my/pwa/restore/confirm', {
                method: 'POST', cache: 'no-store', credentials: 'same-origin',
                headers: Object.assign({ 'Accept': 'application/json', 'Content-Type': 'application/json' }, csrfHeader()),
                body: JSON.stringify({ proof: state.restoreProof, documentNonce: state.documentNonce, userScope: state.restoreScope })
            });
            const result = await response.json().catch(() => null);
            const oldScope = state.restoreScope;
            state.restoreProof = null;
            if (result && result.data && result.data.type === 'PWA_RESTORE_REAUTH_UNSUPPORTED') {
                clearRestorePermit();
                state.restoreAvailable = false;
                render();
                throw restoreUnavailableError();
            }
            if (generation !== state.documentGeneration || !response.ok || !result || result.code !== 200
                    || !result.data || result.data.documentNonce !== state.documentNonce
                    || result.data.userScope !== oldScope || !result.data.serverTime || !result.data.permitExpiresAt) {
                clearRestorePermit();
                throw uiError('pwa.error.restoreConfirmFailed', '復元を確認できませんでした。再認証からやり直してください');
            }
            const serverTime = Date.parse(result.data.serverTime);
            const expiresAt = Date.parse(result.data.permitExpiresAt);
            const wallTime = Date.now();
            const monotonicTime = performance.now();
            if (!Number.isFinite(serverTime) || !Number.isFinite(expiresAt) || expiresAt <= serverTime
                    || expiresAt - serverTime > 15 * 60 * 1000 || Math.abs(wallTime - serverTime) > 5000) {
                clearRestorePermit();
                throw uiError('pwa.error.clockUnsafe', '時刻を安全に確認できません。再認証からやり直してください');
            }
            state.restoreProof = null;
            state.restoreScope = oldScope;
            state.permitServerTime = serverTime;
            state.permitWallTime = wallTime;
            state.permitMonotonicTime = monotonicTime;
            state.permitDeadline = monotonicTime + Math.min(expiresAt - serverTime, 15 * 60 * 1000);
            const context = await fetch('/api/my/session-context', {
                method: 'GET', cache: 'no-store', credentials: 'same-origin',
                headers: { 'Accept': 'application/json', 'X-User-Scope': oldScope }
            });
            const contextResult = await context.json().catch(() => null);
            if (generation !== state.documentGeneration || !restorePermitIsCurrent() || !context.ok
                    || !contextResult || !contextResult.data || !contextResult.data.userScope
                    || !contextResult.data.preserveQueue) {
                clearRestorePermit();
                throw uiError('pwa.error.draftUserUnknown', '保存した下書きのユーザーを確認できませんでした');
            }
            const newScope = contextResult.data.userScope;
            const records = await readRestoreScope(oldScope);
            const restorable = [];
            for (const record of records) {
                // 同期エラー（ERROR）も復元し、理由と内容を見て破棄・再入力できるようにする（#1672）。
                // 送信はflushがPENDINGだけを送るため、ERRORが自動で再送されることはない。
                const isError = record.status === 'ERROR';
                if (record.userScope !== oldScope || record.revocationEpoch !== readRevocationEpoch()
                        || !['PENDING', 'CONFLICT', 'ERROR'].includes(record.status)
                        || (!isError && !record.payload)
                        || !record.createdAt || record.createdAt > Date.now() + 5 * 60 * 1000
                        || record.createdAt < Date.now() - MAX_AGE_MS) continue;
                try {
                    if (record.payload) {
                        validatePayload(record, String(record.method).toUpperCase(), record.payload);
                        if (await commandHash(record) !== record.payloadHash) continue;
                    }
                    restorable.push(record.clientRequestId);
                } catch (_) { /* 不正recordは復元候補に含めない */ }
            }
            if (!restoreOperationIsCurrent(generation, operationEpoch)) {
                clearRestorePermit();
                throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            }
            try {
                await rebindScope(oldScope, newScope, new Set(restorable),
                    () => restoreOperationIsCurrent(generation, operationEpoch));
            } catch (_) {
                clearRestorePermit();
                throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            }
            if (!restoreOperationIsCurrent(generation, operationEpoch)) {
                clearRestorePermit();
                throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            }
            if (oldScope !== newScope) await deleteScope(oldScope);
            if (!restoreOperationIsCurrent(generation, operationEpoch)) {
                clearRestorePermit();
                throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            }
            state.scope = newScope;
            state.candidateRestoreScope = newScope;
            state.lockedDraftCount = 0;
            state.restoredRequestIds = new Set(restorable);
            state.quarantined = false;
            state.paused = false;
            persistScope(newScope);
            await render();
            if (!restoreOperationIsCurrent(generation, operationEpoch)) {
                clearRestorePermit();
                clearDraftDom();
                throw uiError('pwa.error.restoreCancelled', '復元が取り消されました。最初からやり直してください');
            }
            // 自動同期で送信完了した分はIndexedDBから消えるため、件数を呼び出し側へ返して
            // 成功表示に使わせる（空読みで「復元できる下書きがありません。」と誤表示しない。#883）。
            // 集計は復元対象IDだけに絞り、競合flushが先に送信完了・失敗させた分は
            // 端末に残った復元対象との突合で数える（送信完了分は端末から消え、
            // ERRORで残った分が失敗。競合・応答喪失で残る分はどちらにも数えない）。
            const restorableIds = new Set(restorable);
            const summary = await flush(restorableIds);
            const remaining = (await Promise.all(restorable.map(readById))).filter(Boolean);
            const sent = Math.max(summary.sent, restorable.length - remaining.length);
            const failed = Math.max(summary.failed,
                    remaining.filter(record => record.status === 'ERROR').length);
            return { restored: restorable.length, sent, failed };
        },
        canonicalHash: record => commandHash(record)
    };

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
