/* #1826〜#1852: 勤怠・経費・設定・仕訳・文字数の画面部品。実行: node <this> */
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const root = path.resolve(__dirname, '../../../..', 'src/main/resources/static/js');
const read = name => fs.readFileSync(path.join(root, name), 'utf8').replace(/\r\n/g, '\n');
const t = (key, args) => key + (Array.isArray(args) ? ':' + args.join(',') : '');
const tick = () => new Promise(resolve => setTimeout(resolve, 0));

/** モジュールから名前の付いた関数1つを、行頭の「}」までで取り出す。 */
function fn(file, name) {
    const source = read('modules/' + file);
    const start = source.indexOf('function ' + name + '(');
    assert(start >= 0, file + ' の ' + name);
    return source.slice(start, source.indexOf('\n}\n', start) + 2);
}

function element(extra) {
    const classes = new Set(['d-none']);
    const handlers = {};
    return Object.assign({
        value: '', disabled: false, textContent: '', innerHTML: '', handlers,
        classList: {
            add: c => classes.add(c), remove: c => classes.delete(c), contains: c => classes.has(c),
            toggle: (c, on) => (on ? classes.add(c) : classes.delete(c))
        },
        addEventListener: (type, f) => { handlers[type] = f; },
        appendChild() {}, querySelector: () => element(), querySelectorAll: () => []
    }, extra);
}

async function attendance() {
    const els = {};
    const byId = id => els[id] || (els[id] = element());
    const inputs = [element(), element()];
    byId('attendanceDayForm').querySelectorAll = () => inputs;
    const toasts = [];
    const sent = [];
    const loads = [];
    let urlNow = 'https://x/my/attendance?month=2026-05';
    let result = { queued: false };
    const SES = {
        i18n: { t }, csrf: { header: () => ({}) }, escapeHtml: s => s, errorText: e => (e && e.message) || e,
        util: { isNextDayClockOut: () => false, clockOutLabel: (a, b) => b },
        myNotLinked: { isMessage: () => false },
        toast: { success: m => toasts.push('ok ' + m), error: m => toasts.push('ng ' + m), info: m => toasts.push('info ' + m) },
        pwaQueue: { request: r => { sent.push(r); return Promise.resolve(result); } }
    };
    const win = {
        location: { search: '?month=2026-05', get href() { return urlNow; } },
        history: { state: null, replaceState: (s, _, u) => { urlNow = String(u); } },
        addEventListener() {}
    };
    const document = { getElementById: byId, createElement: () => element(), querySelectorAll: () => [] };
    const fetch = url => new Promise(resolve => loads.push({ url, done: row => resolve({ json: () => ({ code: 200, data: { months: row ? [row] : [] } }) }) }));
    new Function('document', 'window', 'SES', 'fetch', 'Swal', read('modules/attendance-my.js'))(
        document, win, SES, fetch, { fire: () => Promise.resolve({ isConfirmed: true }) });

    assert.strictEqual(byId('attendanceMonth').value, '2026-05', '再読み込みしても見ていた月');
    assert.strictEqual(byId('attendanceDate').min, '2026-05-01');
    assert.strictEqual(byId('attendanceDate').max, '2026-05-31');
    assert(inputs.every(i => i.disabled), '読み込みが終わるまで入力できない');
    assert.strictEqual(byId('attendanceSubmit').disabled, true);

    // 月を切り替えた後に、前の月の応答が遅れて届く（#1843）
    byId('attendanceMonth').value = '2026-04';
    byId('attendanceMonth').handlers.change();
    assert(urlNow.endsWith('month=2026-04'), urlNow);
    loads[1].done({ status: '入力中', version: 7, days: [] });
    await tick();
    loads[0].done({ status: '提出済', version: 3, days: [] });
    await tick();
    assert(byId('attendanceState').textContent.includes('attendance.status.input'), byId('attendanceState').textContent);
    assert(inputs.every(i => !i.disabled), '入力中の月は入力できる');

    const save = async (date, clockIn, clockOut) => {
        byId('attendanceDate').value = date;
        byId('attendanceClockIn').value = clockIn;
        byId('attendanceClockOut').value = clockOut;
        byId('attendanceDayForm').handlers.submit({ preventDefault() {} });
        await tick();
    };
    await save('2026-04-02', '', '');
    await save('2026-04-02', '09:00', '');
    await save('2026-05-02', '09:00', '18:00');
    assert.strictEqual(sent.length, 0, '誤った入力は送らない');
    assert.deepStrictEqual(toasts, ['ng error.attendance.timeRequired', 'ng error.attendance.timeRequired',
        'ng error.attendance.dateOutsideMonth']);

    toasts.length = 0;
    result = { skipped: true };
    await save('2026-04-02', '09:00', '18:00');
    assert.strictEqual(sent[0].baseVersion, 7);
    assert.deepStrictEqual(toasts, ['ng pwa.notConfirmed'], '送れなかった時は保存と言わない');
    result = { queued: false };
    await save('2026-04-02', '09:00', '18:00');
    assert.strictEqual(toasts[1], 'ok common.saved');
    byId('attendanceDayBody').handlers.click({ target: { closest: () => ({ dataset: { date: '2026-04-02' } }) } });
    await tick(); await tick();
    assert.strictEqual(toasts[2], 'ok common.deleted');
}

(async () => {
    await attendance();

    // 最初の読み込みは宣言より前に走るため、順番の変数は関数の先頭で宣言する
    for (const [file, name] of [['leave-my.js', 'loadSeq'], ['attendance-my.js', 'loadSeq'],
        ['asset.js', 'assetLoadSeq'], ['asset-accounts.js', 'accountLoadSeq']]) {
        const source = read('modules/' + file);
        const call = source.search(/^ {4}load(Accounts|Assets)?\(/m);
        assert(source.indexOf('let ' + name) < (call < 0 ? 1500 : call), file);
    }

    // --- 経費の金額（#1841・#1842） ---
    const expense = read('modules/my-expenses.js');
    const amountError = new Function('SES', expense.match(/const EXPENSE_MAX_AMOUNT = \d+;/)[0]
        + fn('my-expenses.js', 'expenseAmountError') + '; return expenseAmountError;')({ i18n: { t } });
    assert.strictEqual(amountError('10000000'), null);
    assert.strictEqual(amountError('10000001'), 'error.expense.amountTooLarge');
    assert.strictEqual(amountError('1000.5'), 'error.expense.amountInteger');
    assert.strictEqual(amountError('0'), 'error.expense.invalidAmount');

    // --- 設定の形式（#1844） ---
    const configError = new Function('SES', 'configInputRules', fn('system-config.js', 'configFormatError')
        + '; return configFormatError;')({ i18n: { t } }, {
        n: { type: 'INT', min: '1', max: '10' }, d: { type: 'DECIMAL', min: '0' }, c: { type: 'STRING', allowed: ['a', 'b'] }
    });
    assert.strictEqual(configError('n', '5'), null);
    assert.strictEqual(configError('n', 'abc'), 'error.config.invalidValue.integer:n');
    assert.strictEqual(configError('n', '1.5'), 'error.config.invalidValue.integer:n');
    assert.strictEqual(configError('n', '11'), 'error.config.invalidValue.range:n,1,10');
    assert.strictEqual(configError('d', '-1'), 'error.config.invalidValue.min:d,0');
    assert.strictEqual(configError('c', 'x'), 'error.config.invalidValue.choice:c,a / b');
    assert.strictEqual(configError('unknown', 'x'), null, '規則の無いキーはサーバーに任せる');

    // --- 会計のCSRFヘッダー（#1850）: header() は名前と値の組をそのまま返す ---
    for (const file of ['gl-eltax.js', 'gl-common.js']) {
        const source = read('modules/' + file);
        assert(!source.includes('csrf.headerName'), file);
        assert(/Object\.assign\(h, SES\.csrf\.header\(\)\)/.test(source), file);
    }

    // --- 文字数の途中表示（#1832） ---
    const common = read('common.js');
    const start = common.indexOf('SES.maxLengthNote = {');
    const SES = { i18n: { t } };
    new Function('SES', common.slice(start, common.indexOf('SES.maxLengthNote.init();', start)))(SES);
    const input = { tagName: 'TEXTAREA', maxLength: 100, value: 'x'.repeat(79), closest: () => null,
        insertAdjacentElement: (_, note) => { note.isConnected = true; } };
    global.document = { createElement: () => ({ setAttribute() {}, remove() {} }) };
    const type = length => { input.value = 'x'.repeat(length); SES.maxLengthNote.input({ target: input }); return input._sesMaxNote && input._sesMaxNote.textContent; };
    assert(!type(79));
    assert.strictEqual(type(80), 'common.maxLength.count:80,100');
    assert.strictEqual(type(100), 'common.maxLength.reached:100');
    assert.strictEqual(type(99), 'common.maxLength.count:99,100');
    assert(!type(10));

    // --- 駅名を選び直した時（#1826） ---
    const state = { value: '', options: [] };
    const station = {};
    const select = {
        val: v => (v === undefined ? state.value : (state.value = state.options.includes(v) ? v : '')),
        empty: () => { state.options = []; state.value = ''; },
        append: html => { state.options.push(/value="([^"]*)"/.exec(html)[1]); }, prop() {}
    };
    const populate = new Function('$', 'window', 'document', 'SES', 'splitPref', 'applyRailwaySelection',
        fn('engineer.js', 'populateRailwayLines') + '; return populateRailwayLines;')(
        () => select, { stationIndex: { 新宿: ['東京都 JR', '東京都 京王'], 渋谷: ['東京都 JR', '東京都 東急'] } },
        { getElementById: () => station }, { i18n: { t }, escapeHtml: s => s }, p => ({ line: p }), () => {});
    populate('新宿', null);
    assert.strictEqual(state.value, '');
    select.val('東京都 JR');
    populate('渋谷', null);
    assert.strictEqual(state.value, '東京都 JR', '同じ路線があれば残す');
    select.val('東京都 東急');
    populate('新宿', null);
    assert.strictEqual(state.value, '', '無い路線は残さない');
    select.val('東京都 京王');
    populate('新宿', '');
    assert.strictEqual(state.value, '', '別の要員を開いた時は前の人の路線を引き継がない');
})().catch(error => { console.error(error); process.exit(1); });
