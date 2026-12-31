/*
 * #1239/#1240/#1241: スマートフォン/PWA系の回帰検査。
 * 実行: node src/test/resources/js/issue1239-1241-mobile-pwa-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = rel => fs.readFileSync(path.join(ROOT, rel), 'utf8');

async function main() {
    // ---- #1239: カンバンの吸着・文字選択と、編集モーダルのステータス選択 ----
    const css = read('src/main/resources/static/css/kanban.css');
    assert.ok(!css.includes('scroll-snap-type'), '自動横スクロールを打ち消す scroll-snap が無い');
    assert.ok(css.includes('user-select: none'), '長押しで文字選択が始まらない');
    const kanbanTemplate = read('src/main/resources/templates/proposal/kanban.html');
    assert.ok(kanbanTemplate.includes('<select id="prop-status"'), 'ステータスは選択欄');

    const elements = {};
    const element = selector => (elements[selector] ||= { value: '', text: '', disabled: false });
    const wrapper = selector => {
        const el = element(selector);
        return {
            0: { reset() {} },
            length: 1,
            val(v) { if (v === undefined) return el.value; el.value = String(v); return this; },
            text(v) { if (v === undefined) return el.text; el.text = String(v); return this; },
            prop(name, v) { if (v === undefined) return el[name]; el[name] = v; return this; },
            html() { return this; },
            empty() { return this; },
            append() { return this; },
            find() { return { length: 0, remove() {}, text() {}, each() {}, filter: () => ({ length: 0 }) }; },
            closest() { return { find: () => ({ text() {} }) }; }
        };
    };
    const jquery = arg => (typeof arg === 'function' || (arg && arg.__document))
        ? { ready() {}, on() {} } : wrapper(String(arg));
    const requests = [];
    jquery.ajax = options => {
        requests.push(options.method + ' ' + options.url + ' ' + (options.data || ''));
        if (options.url === '/api/proposals/303/detail') {
            options.success({ code: 200, data: { id: 303, engineerId: 1, projectId: 2, status: '一次面接' } });
        } else if (options.url.startsWith('/api/proposals/duplicate-check')) {
            options.success({ code: 200, data: [] });
        } else if (options.url === '/api/proposals/303' && options.method === 'PUT') {
            options.success({ code: 200, data: true });
        } else if (options.url === '/api/proposals/303/status' && options.method === 'PUT') {
            options.success({ code: 200, data: true });
        } else if (options.url === '/api/proposals/kanban/page') {
            options.success({ code: 200, data: { records: [], total: 0 } });
        } else {
            throw new Error('unexpected request: ' + options.method + ' ' + options.url);
        }
        if (options.complete) options.complete();
        return {};
    };
    jquery.get = () => {};
    const toasts = [];
    const sandbox = {
        console,
        window: { location: { search: '' } },
        document: { __document: true, getElementById: id => ({ id }) },
        $: jquery,
        SES: { i18n: { t: key => key, e: (group, value) => value }, escapeHtml: s => String(s ?? '') },
        Toast: { error: t => toasts.push('error:' + t), success: t => toasts.push('success:' + t) },
        Swal: { fire: () => ({ then() {} }) },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } },
        URLSearchParams
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(read('src/main/resources/static/js/modules/proposal-kanban.js')
        + '\n;globalThis.__view = viewProposalDetail; globalThis.__save = saveProposal;',
        sandbox, { filename: 'proposal-kanban.js' });
    sandbox.__view(303);
    assert.strictEqual(element('#prop-status').value, '一次面接');
    assert.strictEqual(element('#prop-status').disabled, false, '遷移先がある間は選べる');
    element('#prop-status').value = '二次面接';
    sandbox.__save();
    assert.ok(requests.some(r => r.startsWith('PUT /api/proposals/303/status')
        && r.includes('"status":"二次面接"')), 'ドラッグと同じステータスAPIで遷移する: ' + requests.join(' / '));
    assert.deepStrictEqual(toasts, ['success:js.kanban.success.update']);

    // ---- #1240: 「申請する」で申請まで進む・文書ID欄なし・電話は tel ----
    const profileJs = read('src/main/resources/static/js/modules/my-profile.js');
    assert.ok(!profileJs.includes('change-attachment-doc-id'), '文書IDの手入力欄が無い');
    assert.ok(profileJs.includes("'tel'") && profileJs.includes('inputmode="tel"'), '電話番号は数字キーボード');

    const apiPosts = [];
    const profileToasts = [];
    const profileSandbox = {
        console,
        window: { myProfileData: { version: 3 } },
        navigator: { onLine: true },
        document: {
            addEventListener() {},
            getElementById: () => ({})
        },
        SES: {
            i18n: { t: (key, fallback) => fallback || key },
            escapeHtml: s => String(s ?? ''),
            api: {
                post: async url => { apiPosts.push(url); return { id: 42, status: '申請中' }; },
                get: async () => ({ records: [] })
            },
            pwaQueue: {
                request: async () => ({ queued: false, data: { result: { id: 42, status: '下書き' }, version: 4 } })
            },
            // #1673: common.js の SES.errorText と同じ作法。
            errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed')),
            toast: {
                error: t => profileToasts.push('error:' + t),
                info: t => profileToasts.push('info:' + t),
                warning: t => profileToasts.push('warning:' + t)
            }
        },
        Toast: { success: t => profileToasts.push('success:' + t) },
        bootstrap: { Modal: { getInstance: () => ({ hide() {} }) } },
        FormData: class { append() {} },
        fetch: async () => ({ json: async () => ({ code: 200, data: {} }) })
    };
    profileSandbox.globalThis = profileSandbox;
    vm.createContext(profileSandbox);
    vm.runInContext(profileJs + '\n;globalThis.__doCreate = doCreate;',
        profileSandbox, { filename: 'my-profile.js' });
    await profileSandbox.__doCreate('profile.change', { phone: '09000000000' }, '理由', null);
    assert.deepStrictEqual(apiPosts, ['/api/my/change-requests/42/submit'],
        '下書き作成の後に申請APIを呼ぶ');
    assert.ok(profileToasts.some(t => t.startsWith('success:')), '申請完了を出す');

    // オフライン保存時は「まだ申請されていない」と明示する。
    profileSandbox.SES.pwaQueue.request = async () => ({ queued: true });
    profileToasts.length = 0;
    await profileSandbox.__doCreate('profile.change', { phone: '09000000000' }, null, null);
    assert.ok(profileToasts.some(t => t.includes('まだ申請されていません')),
        'オフライン時は未申請と明示する: ' + profileToasts.join(' / '));

    // ---- #1241: 競合表示・復元後の解決・別日の付け替え ----
    const queueJs = read('src/main/resources/static/js/pwa-queue.js');
    assert.ok(!queueJs.includes('clientRequestId: ${'), '競合表示に clientRequestId を出さない');
    assert.ok(!queueJs.includes('resource: ${'), '競合表示に resource を出さない');
    assert.ok(!queueJs.includes('safeJson(server)'), '競合表示にJSON全体を出さない');
    assert.ok(queueJs.includes('サーバー（現在）') && queueJs.includes('端末（あなたの入力）'),
        'サーバー/端末を日本語で比べる');
    assert.ok(queueJs.includes('discardDraft') && queueJs.includes('reapplyDraft')
        && queueJs.includes('refreshDraft'), 'offline.htmlから競合を解決できる');
    assert.ok(queueJs.includes("record.status === 'CONFLICT')\n                    .map(record => record.resourceKey)"),
        '既存競合の集約は後続を送らず別日まで競合化しない');
    assert.ok(queueJs.includes('dailyWorkDate(candidate) !== dailyWorkDate(record)'),
        '付け替えはぶつかっていない別日だけ（同日は黙って上書きしない）');

    // PR #1606中1: 経費の支払先・インボイス項目が競合画面に出ることと、
    // 同じ金額（サーバー数値／端末文字列）を違いとして出さないこと。
    // 純粋な判定だけを取り出し、文言は日本語の既定文言で実行する。
    const conflictStart = queueJs.indexOf('// __PWA_CONFLICT_PURE_START__');
    const conflictEnd = queueJs.indexOf('// __PWA_CONFLICT_PURE_END__');
    assert.ok(conflictStart >= 0 && conflictEnd > conflictStart, '競合判定の純粋関数範囲がある');
    const conflictSandbox = { console, uiText: (key, fallback) => fallback };
    conflictSandbox.globalThis = conflictSandbox;
    vm.createContext(conflictSandbox);
    vm.runInContext(queueJs.slice(conflictStart, conflictEnd)
        + '\n;globalThis.__label = conflictFieldLabel;'
        + 'globalThis.__valueText = conflictValueText;'
        + 'globalThis.__equal = conflictValuesEqual;',
        conflictSandbox, { filename: 'pwa-queue-conflict-pure.js' });
    const conflictLabel = conflictSandbox.__label;
    const conflictText = conflictSandbox.__valueText;
    const conflictEqual = conflictSandbox.__equal;
    assert.strictEqual(conflictLabel('counterpartyName'), '支払先', '支払先の項目名がある');
    assert.strictEqual(conflictLabel('hasInvoiceReg'), 'インボイス登録有無', '登録有無の項目名がある');
    assert.strictEqual(conflictLabel('invoiceRegNo'), '登録番号', '登録番号の項目名がある');
    assert.strictEqual(conflictLabel('customerId'), '顧客', '顧客の項目名がある');
    assert.strictEqual(conflictLabel('projectId'), '案件', '案件の項目名がある');
    assert.strictEqual(conflictText(1, 'hasInvoiceReg'), 'ある', '登録有無1は「ある」');
    assert.strictEqual(conflictText(0, 'hasInvoiceReg'), 'ない', '登録有無0は「ない」');
    assert.strictEqual(conflictText(null, 'hasInvoiceReg'), 'わからない', '登録有無nullは「わからない」');
    assert.strictEqual(conflictText('', 'hasInvoiceReg'), 'わからない', '登録有無空は「わからない」');
    // 金額・数値・真偽値の表記差は違いにしない。
    assert.strictEqual(conflictEqual(1000, '1000', 'amount'), true, '同じ金額（数値/文字列）は同じ');
    assert.strictEqual(conflictEqual(1000, '1000.00', 'amount'), true, '同じ金額（小数表記）は同じ');
    assert.strictEqual(conflictEqual(1000, '1,000', 'amount'), true, '同じ金額（桁区切り）は同じ');
    assert.strictEqual(conflictEqual(1000, '1001', 'amount'), false, '違う金額は違う');
    assert.strictEqual(conflictEqual(60, '60', 'breakMinutes'), true, '休憩分（数値/文字列）は同じ');
    assert.strictEqual(conflictEqual('500000', '500000.00', 'expectedUnitPrice'), true,
        '希望単価（文字列同士の数値表記差）は同じ');
    assert.strictEqual(conflictEqual(1, true, 'hasInvoiceReg'), true, '登録有無1とtrueは同じ');
    assert.strictEqual(conflictEqual(0, false, 'hasInvoiceReg'), true, '登録有無0とfalseは同じ');
    assert.strictEqual(conflictEqual(1, '1', 'hasInvoiceReg'), true, '登録有無1と"1"は同じ');
    assert.strictEqual(conflictEqual(1, 0, 'hasInvoiceReg'), false, '登録有無1と0は違う');
    assert.strictEqual(conflictEqual(12, '12', 'customerId'), true, '顧客ID（数値/文字列）は同じ');
    // 未入力と0・falseは混同しない。未入力同士（null/空文字）は同じ。
    assert.strictEqual(conflictEqual(null, 0, 'amount'), false, '未入力と0は違う');
    assert.strictEqual(conflictEqual('', 0, 'amount'), false, '空文字と0は違う');
    assert.strictEqual(conflictEqual(null, false, 'hasInvoiceReg'), false, '未回答と「ない」は違う');
    assert.strictEqual(conflictEqual(null, '', 'description'), true, '未入力同士は同じ');
    assert.strictEqual(conflictEqual(null, [], 'breaks'), true, '休憩なし（null/空配列）は同じ');
    assert.strictEqual(conflictEqual(null, [{ startTime: '12:00', endTime: '13:00' }], 'breaks'),
        false, '休憩なしと休憩ありは違う');
    assert.strictEqual(conflictEqual(null, '店', 'counterpartyName'), false, '未入力と支払先は違う');
    // 文字列項目は数値化しない（電話番号の先頭0を落とさない）。
    assert.strictEqual(conflictEqual('09000000000', '9000000000', 'phone'), false,
        '電話番号は文字列として比べる');
    // 登録番号・時刻の表記差は違いにしない。
    assert.strictEqual(conflictEqual('T1234567890123', 't1234567890123', 'invoiceRegNo'), true,
        '登録番号の大文字小文字差は同じ');
    assert.strictEqual(conflictEqual('T1234567890123', 'T1234567890124', 'invoiceRegNo'), false,
        '違う登録番号は違う');
    assert.strictEqual(conflictEqual('09:00', '9:00:00', 'clockIn'), true, '時刻の表記差は同じ');
    assert.strictEqual(conflictEqual(
        [{ startTime: '12:00', endTime: '13:00' }, { startTime: '15:00', endTime: '15:15' }],
        [{ startTime: '15:00:00', endTime: '15:15' }, { startTime: '12:00', endTime: '13:00' }],
        'breaks'), true, '休憩区間は並び順の違いだけでは競合にしない');

    // #1241自review P1: 別日の付け替えはサーバーの現在値を確認できた場合だけ。
    // PC側で別日も直されていたら付け替えず、旧い版のまま送って競合にする（黙って上書きしない）。
    // pwa-queue.js全体はIndexedDB等のブラウザ前提で読み込めないため、純粋な判定だけを取り出して実行する。
    const pureStart = queueJs.indexOf('// __PWA_REBASE_PURE_START__');
    const pureEnd = queueJs.indexOf('// __PWA_REBASE_PURE_END__');
    assert.ok(pureStart >= 0 && pureEnd > pureStart, '付け替え判定の純粋関数範囲がある');
    const rebaseSandbox = { console };
    rebaseSandbox.globalThis = rebaseSandbox;
    vm.createContext(rebaseSandbox);
    vm.runInContext(queueJs.slice(pureStart, pureEnd)
        + '\n;globalThis.__canRebase = canRebaseDifferentDay;'
        + 'globalThis.__serverDailyState = serverDailyState;',
        rebaseSandbox, { filename: 'pwa-queue-rebase-pure.js' });
    const canRebase = rebaseSandbox.__canRebase;
    const serverDailyState = rebaseSandbox.__serverDailyState;
    // 競合した日=2026-12-10、別日の下書き=2026-12-11（9:00-18:00、休憩60分）。
    const otherDayDraft = {
        screen: 'timesheet', method: 'POST', month: '2026-12', baseVersion: 3,
        payload: { contractId: 7, workMonth: '2026-12', workDate: '2026-12-11',
            startTime: '09:00', endTime: '18:00', breakMinutes: 60, remarks: '' }
    };
    const timesheetState = dailies => serverDailyState(
        { code: 200, data: { month: '2026-12', rows: [{ contractId: 7, version: 5, dailies }] } },
        otherDayDraft);
    // PCが別日（12/11）も直していた（17:00退勤）→ 付け替えない。
    assert.strictEqual(canRebase(otherDayDraft, timesheetState([
        { workDate: '2026-12-10', startTime: '09:00:00', endTime: '17:00:00', breakMinutes: 60 },
        { workDate: '2026-12-11', startTime: '09:00:00', endTime: '17:00:00', breakMinutes: 60 }
    ]), 5), false, 'PCが別日も直していたら付け替えない');
    // サーバーに別日の記録が無い → 付け替えてよい。
    assert.strictEqual(canRebase(otherDayDraft, timesheetState([
        { workDate: '2026-12-10', startTime: '09:00:00', endTime: '17:00:00', breakMinutes: 60 }
    ]), 5), true, 'サーバーに別日の記録が無ければ付け替える');
    // サーバーの別日が下書きと一致（秒付き時刻・空備考の表記差だけ）→ 付け替えてよい。
    assert.strictEqual(canRebase(otherDayDraft, timesheetState([
        { workDate: '2026-12-11', startTime: '09:00:00', endTime: '18:00:00', breakMinutes: 60, remarks: null }
    ]), 5), true, 'サーバーの別日が下書きと一致すれば付け替える');
    // 最新確認が取れない／版が付け替え先より古い → 付け替えない。
    assert.strictEqual(canRebase(otherDayDraft, null, 5), false, '確認できなければ付け替えない');
    assert.strictEqual(canRebase(otherDayDraft, timesheetState([]), 6), false,
        '確認した版が古ければ付け替えない');
    assert.strictEqual(serverDailyState({ code: 200, data: {} }, otherDayDraft), null,
        '想定と違う応答は確認できない扱い');
    // 削除の下書きは、サーバーにその日の記録が残っていれば付け替えない（他人の入力を消さない）。
    const deleteDraft = { screen: 'timesheet', method: 'DELETE', month: '2026-12', baseVersion: 3,
        payload: { contractId: 7, workMonth: '2026-12', workDate: '2026-12-11' } };
    assert.strictEqual(canRebase(deleteDraft, serverDailyState(
        { code: 200, data: { rows: [{ contractId: 7, version: 5, dailies: [
            { workDate: '2026-12-11', startTime: '09:00:00', endTime: '18:00:00', breakMinutes: 60 }] }] } },
        deleteDraft), 5), false, '削除の下書きはサーバーに記録があれば付け替えない');
    assert.strictEqual(canRebase(deleteDraft, serverDailyState(
        { code: 200, data: { rows: [{ contractId: 7, version: 5, dailies: [] }] } },
        deleteDraft), 5), true, '削除の下書きはサーバーに記録が無ければ付け替える');
    // 勤怠: 休憩区間を持つサーバー値へ、区間を持たない下書きは付け替えない（区間が消えるため）。
    const attendanceDraft = { screen: 'attendance', method: 'POST', month: '2026-12', baseVersion: 3,
        payload: { workDate: '2026-12-11', clockIn: '09:00', clockOut: '18:00', breakMinutes: 60,
            workType: '通常', workplaceType: '自社', remarks: '' } };
    const attendanceState = days => serverDailyState(
        { code: 200, data: { months: [{ workMonth: '2026-12', version: 5, days }] } },
        attendanceDraft);
    assert.strictEqual(canRebase(attendanceDraft, attendanceState([
        { workDate: '2026-12-11', clockIn: '09:00', clockOut: '18:00', breakMinutes: 60,
            breaks: [{ startTime: '12:00', endTime: '13:00' }],
            workType: '通常', workplaceType: '自社', remarks: null }
    ]), 5), false, '休憩区間が消える付け替えはしない');
    assert.strictEqual(canRebase(attendanceDraft, attendanceState([]), 5), true,
        '勤怠でもサーバーに別日の記録が無ければ付け替える');
    // 付け替え経路が最新確認を通ること（無条件付け替えに戻っていないこと）。
    assert.ok(queueJs.includes('fetchLatestDailyState(record, ticket)')
        && queueJs.includes('canRebaseDifferentDay(candidate, serverState, version)')
        && queueJs.includes('canRebaseDifferentDay(candidate, serverState, serverVersion)'),
        '付け替えはサーバー現在値の確認を通る');

    const offline = read('src/main/resources/static/offline.html');
    assert.ok(offline.includes('pwa.offline.headingOnline'), 'オンライン時は見出しを切り替える');
    assert.ok(offline.includes('href="/my/timesheet"'), '作業報告へ戻るリンクがある');
    assert.ok(offline.includes('reapplyDraft') && offline.includes('discardDraft'),
        '復元画面で送り直し・破棄ができる');

    // ---- #1234自review P2: unsavedGuard の合成確定と表示直後の入力 ----
    const commonJs = read('src/main/resources/static/js/common.js');
    const guardStart = commonJs.indexOf('SES.unsavedGuard = {');
    const guardEnd = commonJs.indexOf('\nwindow.SES = SES;');
    assert.ok(guardStart >= 0 && guardEnd > guardStart, 'unsavedGuard定義を取り出せる');
    const guardListeners = {};
    const guardSandbox = {
        console, setTimeout,
        SES: { i18n: { t: (key, fallback) => fallback || key } },
        document: {
            addEventListener: (name, handler) => { (guardListeners[name] ||= []).push(handler); },
            querySelector: () => null,
            querySelectorAll: () => []
        },
        window: { addEventListener() {}, confirm: () => false }
    };
    guardSandbox.globalThis = guardSandbox;
    vm.createContext(guardSandbox);
    vm.runInContext(commonJs.slice(guardStart, guardEnd), guardSandbox, { filename: 'common-unsaved-guard.js' });
    const guard = guardSandbox.SES.unsavedGuard;
    guard.init();
    const fireGuard = (name, event) => (guardListeners[name] || []).forEach(handler => handler(event));
    const makeModal = initial => {
        const input = { type: 'text', disabled: false, readOnly: false, value: initial,
            closest: selector => (selector === '.modal.show' ? modal : null) };
        const modal = { id: 'editModal', hasAttribute: () => false,
            classList: { contains: name => name === 'modal' || name === 'show' },
            querySelectorAll: () => [input] };
        return { modal, input };
    };
    const tick = () => new Promise(resolve => setTimeout(resolve, 5));
    // P2-3: show直後（shownの取り直し前）に触っても、値を戻せばdirtyでなくなる。
    {
        const { modal, input } = makeModal('a');
        fireGuard('show.bs.modal', { target: modal });
        input.value = 'b';
        fireGuard('input', { isTrusted: true, target: input });
        fireGuard('shown.bs.modal', { target: modal });
        await tick();
        assert.strictEqual(guard.isDirty(modal), true, '表示直後の入力はdirty');
        input.value = 'a';
        assert.strictEqual(guard.isDirty(modal), false, '値を戻せば常時dirtyにならない');
    }
    // P2-2: 合成確定（markTouched）でもdirtyになり、モーダル外では無害。
    {
        const { modal, input } = makeModal('2026-12-01');
        fireGuard('show.bs.modal', { target: modal });
        fireGuard('shown.bs.modal', { target: modal });
        await tick();
        assert.strictEqual(guard.isDirty(modal), false, '開いただけではdirtyでない');
        input.value = '2026-12-11';
        guard.markTouched(input);
        assert.strictEqual(guard.isDirty(modal), true, 'ピッカー確定はdirty');
        input.value = '2026-12-01';
        assert.strictEqual(guard.isDirty(modal), false, '元の値へ戻せばdirtyでない');
        guard.markTouched({ closest: () => null });
        guard.markTouched(null);
    }
    // #1561: 保存して窓を開いたままなら、控えを取り直して未保存の確認を出さない。
    {
        const { modal, input } = makeModal('a');
        fireGuard('show.bs.modal', { target: modal });
        fireGuard('shown.bs.modal', { target: modal });
        await tick();
        input.value = 'b';
        fireGuard('input', { isTrusted: true, target: input });
        assert.strictEqual(guard.isDirty(modal), true, '保存前はdirty');
        guard.markSaved(modal);
        assert.strictEqual(guard.isDirty(modal), false, '保存後はdirtyでない');
        input.value = 'c';
        fireGuard('input', { isTrusted: true, target: input });
        assert.strictEqual(guard.isDirty(modal), true, '保存後の変更はdirty');
        input.value = 'b';
        assert.strictEqual(guard.isDirty(modal), false, '保存した値へ戻せばdirtyでない');
        guard.markSaved(null);
    }
    assert.ok(read('src/main/resources/static/js/modules/interview.js')
        .includes('SES.unsavedGuard.markSaved(modal)'), '面談の保存後は控えを取り直す');
    assert.ok(read('src/main/resources/static/js/modules/contract.js')
        .includes("SES.unsavedGuard.markSaved(document.getElementById('contractModal'))"),
        '契約の警告時（保存済み・開いたまま）も控えを取り直す');
    assert.ok(read('src/main/resources/static/js/modules/proposal-kanban.js')
        .includes("SES.unsavedGuard.markSaved(document.getElementById('proposalModal'))"),
        '提案の遷移失敗時（項目保存済み）も控えを取り直す');
    assert.ok(read('src/main/resources/static/js/date-picker.js')
        .includes('SES.unsavedGuard.markTouched(input)'), '日付ピッカー確定がmarkTouchedを呼ぶ');
    assert.ok(commonJs.includes('SES.unsavedGuard.markTouched(input)'),
        '候補選択がmarkTouchedを呼ぶ');

    // ---- #1241追加指摘: 同期送信後に表・合計を読み直す ----
    assert.ok(queueJs.includes("new CustomEvent('ses:pwa-synced'"), '同期完了イベントを出す');
    assert.ok(queueJs.includes('notifySynced(sentScreens, sentTotal)'),
        'flush完了後に送信できた画面を知らせる');
    assert.ok(queueJs.includes('sentScreens.push(record.screen)'),
        'countedIdsの絞り込みとは別に送信画面を記録する');
    // 競合の破棄（サーバー版を残す）・最新確認でも画面を合わせる。
    assert.ok((queueJs.match(/notifySynced\(\[record\.screen\], 0\)/g) || []).length >= 2,
        '破棄・競合再取得でも通知する');
    const timesheetJs = read('src/main/resources/static/js/modules/my-timesheet.js');
    assert.ok(timesheetJs.includes("addEventListener('ses:pwa-synced'"), '作業報告が同期完了を受ける');
    assert.ok(timesheetJs.includes("screens.includes('timesheet')"), '自画面のときだけ読み直す');
    assert.ok(timesheetJs.includes('saved[input.id] = input.value'),
        '読み直しで入力中の日次フォームを消さない');
    assert.ok(read('src/main/resources/static/js/modules/attendance-my.js')
        .includes("screens.includes('attendance')"), '勤怠も同型で読み直す');
    assert.ok(read('src/main/resources/static/js/modules/my-expenses.js')
        .includes("screens.includes('expense')"), '経費も同型で読み直す');
    assert.ok(profileJs.includes("screens.includes('change-request')"), '変更申請も同型で読み直す');
    assert.ok(profileJs.includes('if (screens.includes(\'change-request\')) loadRequests();'),
        '変更申請は一覧だけ読み直し入力中フォームを消さない');

    // ---- #1242: 有効時間切れは認証失敗と区別する ----
    const loginHtml = read('src/main/resources/templates/login.html');
    assert.ok(loginHtml.includes("param.error[0] != 'timeout'"), '認証失敗文はtimeout以外');
    assert.ok(loginHtml.includes("param.error[0] == 'timeout'"), 'timeoutで有効時間切れ文');
    assert.ok(loginHtml.includes('param.sessionExpired != null'), 'sessionExpiredでも有効時間切れ文');
    assert.ok(loginHtml.includes('#{login.expired}'), '有効時間切れは画面言語の文');
    assert.ok(loginHtml.includes('#{login.timeoutDrafts}'), '未送信下書きの案内文');
    assert.ok(loginHtml.includes("objectStore('queue').count()"), '下書きは件数だけ数える');
    assert.ok(!loginHtml.includes('getAll'), '下書きの内容は読まない');

    // ---- MB-26: cache名ハッシュがshell資産の内容と一致する ----
    const crypto = require('crypto');
    const workerJs = read('src/main/resources/static/service-worker.js');
    const declared = workerJs.match(/const CACHE_NAME = CACHE_PREFIX \+ 'v\d+-([0-9a-f]{12})'/);
    assert.ok(declared, 'cache名に版+ハッシュがある');
    const assetsBlock = workerJs.split('const SHELL_ASSETS = [')[1].split('];')[0];
    const assets = [...assetsBlock.matchAll(/'(\/[^']+)'/g)].map(m => m[1]);
    assert.ok(assets.length > 0, 'shell資産が列挙されている');
    const digest = crypto.createHash('sha256');
    assets.forEach(asset => {
        digest.update(asset + '\n');
        digest.update(fs.readFileSync(path.join(ROOT, 'src/main/resources/static' + asset)));
        digest.update('\n');
    });
    assert.strictEqual(declared[1], digest.digest('hex').slice(0, 12),
        'shell資産を変えたらcache名ハッシュも更新する');

    // ---- i18n: 4言語のキー parity と重複なし ----
    const bundles = ['messages.properties', 'messages_en.properties',
        'messages_zh_CN.properties', 'messages_ko.properties'].map(name => {
        const keys = read('src/main/resources/' + name).split('\n')
            .filter(line => line.includes('=') && !line.trimStart().startsWith('#'))
            .map(line => line.split('=')[0].trim());
        assert.strictEqual(new Set(keys).size, keys.length, name + ' に重複キーが無い');
        return new Set(keys);
    });
    bundles.forEach((keys, i) => assert.deepStrictEqual([...keys].sort(), [...bundles[0]].sort(),
        'bundle ' + i + ' のキーが一致する'));
    ['my.changeRequest.submitted', 'my.changeRequest.queuedNotSubmitted',
        'pwa.queue.emptyValue', 'pwa.offline.headingOnline', 'pwa.offline.leaveWarning',
        'pwa.queue.field.counterpartyName', 'pwa.queue.field.hasInvoiceReg',
        'pwa.queue.field.invoiceRegNo', 'pwa.queue.field.customerId',
        'pwa.queue.field.projectId', 'pwa.queue.value.hasInvoiceRegYes',
        'pwa.queue.value.hasInvoiceRegNo', 'pwa.queue.value.hasInvoiceRegUnknown']
        .forEach(key => assert.ok(bundles[0].has(key), key + ' がある'));

    console.log('ok - #1239/#1240/#1241 スマートフォン/PWA回帰');
}

main().catch(error => { console.error(error); process.exit(1); });
