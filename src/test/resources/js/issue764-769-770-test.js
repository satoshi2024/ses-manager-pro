/*
 * #733 保存成功後の操作列再描画でも紐付け有無を引き継ぎ、紐付けのある要員に
 * 代理提出ボタンを出さないこと、
 * #764 確定済・提出済の行や値を変えていない欄を離れても保存を送らないこと、
 * #769 承認の申請者・履歴の氏名はサーバーDTOの氏名を優先すること、
 * #770 未紐付けの /my/timesheet で説明だけが出て権限トーストと二重にならないこと
 * （本当の権限エラーは覆わない）を実物のJSで確かめる。
 * 実行: node src/test/resources/js/issue764-769-770-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const tick = () => new Promise(r => setTimeout(r, 20));
const escapeHtml = s => String(s == null ? '' : s)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;');

// ---------- #733/#764: work-record.js ----------
function loadWorkRecord(linked) {
    const ajaxCalls = [];
    const toasts = [];
    let tbodyHtml = [];
    // 行の入力欄スタブ。val/attr は現在の値と描画時の値を返す。
    const inputs = {
        hours: { value: '40', original: '40' },
        remarks: { value: '備考', original: '備考' }
    };
    const inputStub = (input) => ({
        val: () => input.value,
        attr: (name, value) => {
            if (value !== undefined) return undefined;
            return name === 'data-original-value' ? input.original : undefined;
        }
    });
    // 保存成功時に書き換わるセル（操作列など）の受け皿。
    const cells = {};
    const cellStub = (selector) => cells[selector] || (cells[selector] = {
        htmlValue: '',
        textValue: '',
        html(value) { this.htmlValue = value; },
        text(value) { this.textValue = value; }
    });
    const row = {
        attr: (name) => name === 'data-engineer-account-linked'
            ? (linked ? 'true' : 'false') : undefined,
        find: (selector) => {
            if (selector === '.actual-hours-input') return inputStub(inputs.hours);
            if (selector === '.remarks-input') return inputStub(inputs.remarks);
            if (selector.includes('input')) return inputStub(inputs.hours);
            return cellStub(selector);
        }
    };
    function jquery(arg) {
        if (arg === '#work-record-table-body') {
            return {
                empty() { tbodyHtml = []; },
                append(html) { tbodyHtml.push(html); }
            };
        }
        if (arg && typeof arg === 'object' && arg.__element) {
            return {
                closest: () => row,
                data: (name) => name === 'contract-id' ? 7 : undefined,
                attr: (name) => arg.attrs[name]
            };
        }
        // $(document).ready 等は実行しない
        return { ready() {}, length: 0, val: () => '', html() {}, text() {} };
    }
    jquery.ajax = (opts) => { ajaxCalls.push(opts); };
    const sandbox = {
        console,
        document: { getElementById: () => null },
        window: {},
        $: jquery,
        URLSearchParams,
        SES: {
            i18n: { t: (key) => key },
            escapeHtml,
            csrf: { header: () => ({}) }
        },
        Toast: {
            error: (m) => toasts.push(['error', m]),
            warning: (m) => toasts.push(['warning', m]),
            success: (m) => toasts.push(['success', m])
        },
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        fetch: () => Promise.reject(new Error('not used'))
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(
        fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/work-record.js'), 'utf8')
            + '\n;globalThis.__saveHours = saveHours; globalThis.__render = renderWorkRecords;',
        sandbox, { filename: 'work-record.js' });
    const element = (attrs, readOnly) => ({ __element: true, attrs, readOnly: !!readOnly });
    return { sandbox, ajaxCalls, toasts, inputs, element, cells, tbody: () => tbodyHtml.join('') };
}

function testWorkRecord() {
    const ctx = loadWorkRecord();
    const attrs = { 'data-work-month': '2026-11', 'data-version': '3' };

    // 確定済（読み取り専用）の欄を離れても保存を送らず、エラーも出さない
    ctx.sandbox.__saveHours(ctx.element(attrs, true));
    assert.strictEqual(ctx.ajaxCalls.length, 0, '#764: readonly欄でPUTを送らない');
    assert.strictEqual(ctx.toasts.length, 0, '#764: readonly欄でトーストを出さない');

    // 値を変えていない欄（40 と 40.00 の表記違い含む）を離れても保存しない
    ctx.inputs.hours.value = '40.00';
    ctx.sandbox.__saveHours(ctx.element(attrs, false));
    assert.strictEqual(ctx.ajaxCalls.length, 0, '#764: 未変更の欄でPUTを送らない');
    assert.strictEqual(ctx.toasts.length, 0, '#764: 未変更の欄でトーストを出さない');

    // 備考だけ変えたら保存する。保存先の月は行を描画した月（#619の回帰防止）
    ctx.inputs.hours.value = '40';
    ctx.inputs.remarks.value = '備考2';
    ctx.sandbox.__saveHours(ctx.element(attrs, false));
    assert.strictEqual(ctx.ajaxCalls.length, 1, '変更があればPUTを送る');
    assert.strictEqual(ctx.ajaxCalls[0].method, 'PUT');
    const payload = JSON.parse(ctx.ajaxCalls[0].data);
    assert.strictEqual(payload.workMonth, '2026-11', '#619: 描画した月へ保存する');
    assert.strictEqual(payload.actualHours, 40);
    assert.strictEqual(payload.remarks, '備考2');

    // 実績が空の未変更行を通過しても警告しない。備考だけ入れたら警告して送らない
    ctx.inputs.hours.value = '';
    ctx.inputs.hours.original = '';
    ctx.inputs.remarks.value = '';
    ctx.inputs.remarks.original = '';
    ctx.sandbox.__saveHours(ctx.element(attrs, false));
    assert.strictEqual(ctx.ajaxCalls.length, 1, '空の未変更行でPUTを送らない');
    assert.strictEqual(ctx.toasts.length, 0, '空の未変更行で警告しない');
    ctx.inputs.remarks.value = '備考だけ';
    ctx.sandbox.__saveHours(ctx.element(attrs, false));
    assert.strictEqual(ctx.ajaxCalls.length, 1, '実績が空では備考だけの保存も送らない');
    assert.deepStrictEqual(ctx.toasts, [['warning', 'workRecord.msg.actualHoursRequiredForSave']]);

    // 描画: 確定・提出済の行には保存handlerを付けず、入力中の行には付ける
    const base = {
        contractId: 7, engineerName: '要員', projectName: '案件', contractNo: 'C-1',
        settlementHoursMin: 140, settlementHoursMax: 180, actualHours: 40,
        billingAmount: 1000, paymentAmount: 800, remarks: '', version: 1,
        workRecordId: 9, engineerAccountLinked: true
    };
    ctx.sandbox.__render([{ ...base, status: '確定' }], '2026-12');
    assert.ok(ctx.tbody().includes('readonly'), '確定行はreadonly');
    assert.ok(!ctx.tbody().includes('onblur="saveHours(this)"'), '#764: 確定行に保存handlerを付けない');
    assert.ok(!ctx.tbody().includes('workRecord.btn.reopenOne'), '#1111: 権限の印が無ければ確定解除ボタンを出さない');
    ctx.sandbox.__render([{ ...base, status: '提出済' }], '2026-12');
    assert.ok(!ctx.tbody().includes('onblur="saveHours(this)"'), '#764: 提出済行に保存handlerを付けない');
    ctx.sandbox.__render([{ ...base, status: '入力中' }], '2026-12');
    assert.ok(ctx.tbody().includes('onblur="saveHours(this)"'), '入力中行には保存handlerを付ける');
    // #733: 紐付け有無を行に保持し、紐付けのある入力中行には代理提出を出さない
    assert.ok(ctx.tbody().includes('data-engineer-account-linked="true"'),
        '#733: 紐付け有無を行に保持する');
    assert.ok(!ctx.tbody().includes('workRecord.proxySubmit'),
        '#733: 紐付けのある要員に代理提出ボタンを出さない');
    ctx.sandbox.__render([{ ...base, status: '入力中', engineerAccountLinked: false }], '2026-12');
    assert.ok(ctx.tbody().includes('data-engineer-account-linked="false"'));
    assert.ok(ctx.tbody().includes('workRecord.proxySubmit'),
        '#733: 紐付けの無い要員には代理提出ボタンを出す');
}

function testWorkRecordSaveKeepsAccountLinked() {
    // #733: 保存成功後の操作列再描画で紐付け有無を落とさない
    for (const linked of [true, false]) {
        const ctx = loadWorkRecord(linked);
        ctx.inputs.hours.value = '41';
        ctx.sandbox.__saveHours(ctx.element(
            { 'data-work-month': '2026-11', 'data-version': '3' }, false));
        assert.strictEqual(ctx.ajaxCalls.length, 1, '変更があればPUTを送る');
        ctx.ajaxCalls[0].success({
            code: 200,
            data: { id: 9, status: '入力中', billingAmount: 1000, paymentAmount: 800, version: 4 }
        });
        const actions = ctx.cells['.actions-cell-7'].htmlValue;
        if (linked) {
            assert.ok(!actions.includes('workRecord.proxySubmit'),
                '#733: 保存後も紐付けのある要員に代理提出ボタンを出さない');
        } else {
            assert.ok(actions.includes('workRecord.proxySubmit'),
                '#733: 保存後も紐付けの無い要員には代理提出ボタンを出す');
        }
    }
}

// ---------- #769: approval.js ----------
function testApprovalDisplayName() {
    function jquery() { return { length: 0 }; }
    jquery.get = () => Promise.reject(new Error('not used'));
    const sandbox = {
        console,
        window: {},
        document: { getElementById: () => null },
        $: jquery,
        URLSearchParams,
        SES: { i18n: { t: (key, fallback) => fallback || key }, escapeHtml }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(
        fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/approval.js'), 'utf8')
            + '\n;globalThis.__display = approvalUserDisplay;'
            + ' globalThis.__setMap = (m) => { approvalUserNameMap = m; };',
        sandbox, { filename: 'approval.js' });

    // 割り当て可能一覧に無い他組織・無効・退社者でも、サーバー氏名があれば氏名を出す
    sandbox.__setMap({});
    assert.strictEqual(sandbox.__display(10, '田中 次郎'), '田中 次郎',
        '#769: サーバー氏名を優先して #ID にしない');
    // サーバー氏名が無い時は従来どおり一覧→IDの順でfallbackする
    sandbox.__setMap({ '11': '山本 三咲' });
    assert.strictEqual(sandbox.__display(11, null), '山本 三咲');
    assert.strictEqual(sandbox.__display(12, ''), '#12');
    assert.strictEqual(sandbox.__display(null, null), '-');
    // サーバー氏名が一覧より優先する（無効化後に一覧から消えても氏名が残る）
    assert.strictEqual(sandbox.__display(11, '山本 三咲（旧姓）'), '山本 三咲（旧姓）');
}

// ---------- #770: common.js + my-timesheet.js ----------
async function testCommonForbiddenHandling() {
    let fetchResponse = null;
    const sandbox = {
        console,
        URL,
        URLSearchParams,
        setTimeout,
        fetch: async () => fetchResponse,
        document: { addEventListener() {}, createElement: () => ({}), body: {}, getElementById: () => null, querySelector: () => null, querySelectorAll: () => [] },
        // 403トーストは SES.i18n.t('error.http.403') で引くため、ja bundle の値を渡す
        SES_MESSAGES: { 'error.http.403': 'アクセス権限がありません。',
            'error.my.notLinked': 'ログインアカウントに要員が紐付いていません',
            'my.notLinked.guide': '管理者へ紐付けを依頼してください' },
        $: () => ({})
    };
    sandbox.window = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(
        fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/common.js'), 'utf8'),
        sandbox, { filename: 'common.js' });
    const toasts = [];
    sandbox.SES.toast.error = (m) => toasts.push(m);

    const forbidden = (message) => ({
        status: 403, redirected: false, url: '/api/my/timesheet',
        headers: { get: () => 'application/json' },
        json: async () => ({ code: 403, message, data: null })
    });

    // 画面側で表示する呼出しでは共通トーストを出さず、文言を例外で渡す
    fetchResponse = forbidden('ログインアカウントに要員が紐付いていません');
    await assert.rejects(
        sandbox.SES.api.get('/api/my/timesheet', { month: '2026-12' }, { suppressForbiddenToast: true }),
        (err) => err.status === 403 && err.notLinked === true
            && err.message === 'ログインアカウントに要員が紐付いていません'
            && err.serverMessage === 'ログインアカウントに要員が紐付いていません');
    assert.strictEqual(toasts.length, 0, '#770: 抑止指定時は権限トーストを出さない');

    // 抑止しない呼出しは従来どおり共通トーストを出す（真の権限エラーを隠さない）
    fetchResponse = forbidden('このactionへのアクセス権限がありません');
    await assert.rejects(
        sandbox.SES.api.get('/api/my/timesheet', { month: '2026-12' }),
        (err) => err.status === 403 && err.message === 'アクセス権限がありません。');
    assert.deepStrictEqual(toasts, ['アクセス権限がありません。']);
}

async function testMyTimesheetErrorDisplay() {
    const messages = {
        'error.my.notLinked': 'ログインアカウントに要員が紐付いていません',
        'my.notLinked.guide': '管理者へ紐付けを依頼してください',
        'error.forbidden': 'この操作を行う権限がありません'
    };
    let apiError = null;
    const elements = {
        myMonth: { value: '2026-12' },
        myTimesheetSummary: { innerHTML: 'x' },
        myContracts: null
    };
    const makeBox = () => ({
        className: '', textContent: '', innerHTML: '', children: [],
        appendChild(child) { this.children.push(child); }
    });
    elements.myContracts = { innerHTML: '', children: [], appendChild(c) { this.children.push(c); } };
    const toasts = [];
    const sandbox = {
        console,
        URLSearchParams,
        document: {
            addEventListener() {},
            getElementById: (id) => elements[id],
            createElement: () => makeBox()
        },
        SES: {
            i18n: { t: (key, fallback) => messages[key] || fallback || key },
            escapeHtml,
            api: { get: () => Promise.reject(apiError) },
            myNotLinked: {
                shown: 0,
                isMessage: (m) => m === messages['error.my.notLinked'],
                show() { this.shown++; }
            },
            toast: { error: (m) => toasts.push(m), success() {}, info() {} }
        }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(
        fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/my-timesheet.js'), 'utf8')
            + '\n;globalThis.__load = loadMyTimesheet;',
        sandbox, { filename: 'my-timesheet.js' });

    // 未紐付け: 説明（見出し＋案内）だけを出し、トーストは出さない
    const notLinked = new Error('Forbidden');
    notLinked.status = 403;
    notLinked.serverMessage = messages['error.my.notLinked'];
    apiError = notLinked;
    sandbox.__load();
    await tick();
    assert.strictEqual(toasts.length, 0, '#770: 未紐付けでトーストを出さない');
    // #1192: 案内は共通表示（SES.myNotLinked）に一本化し、画面内に二重に出さない
    assert.strictEqual(sandbox.SES.myNotLinked.shown, 1, '#1192: 共通案内を出す');
    assert.strictEqual(elements.myContracts.children.length, 0, '#1192: 画面内の案内を重ねない');
    let box;

    // 本当の権限エラー: 未紐付けの説明で覆わず、サーバーの文言を出す
    const denied = new Error('Forbidden');
    denied.status = 403;
    denied.serverMessage = 'このactionへのアクセス権限がありません';
    apiError = denied;
    sandbox.__load();
    await tick();
    box = elements.myContracts.children[elements.myContracts.children.length - 1];
    assert.strictEqual(box.className, 'alert alert-danger', '#770: 真の権限エラーは説明表示にしない');
    assert.strictEqual(box.textContent, 'このactionへのアクセス権限がありません');
    assert.strictEqual(toasts.length, 0);
}

(async () => {
    testWorkRecord();
    testWorkRecordSaveKeepsAccountLinked();
    testApprovalDisplayName();
    await testCommonForbiddenHandling();
    await testMyTimesheetErrorDisplay();
    console.log('ok');
})().catch((e) => { console.error(e); process.exit(1); });
