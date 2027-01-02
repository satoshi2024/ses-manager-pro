/* #1814〜#1821: 窓を閉じる・過去の日付の確認・入力の検査。実行: node <this> */
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const root = path.resolve(__dirname, '../../../..', 'src/main/resources/static/js');
const read = name => fs.readFileSync(path.join(root, name), 'utf8');
const common = read('common.js');
const t = (key, args) => key + ':' + (Array.isArray(args) ? args.join(',') : '');

function load(name, globals) {
    const start = common.indexOf('SES.' + name + ' = {');
    const end = common.indexOf('SES.' + name + '.init();', start);
    assert(start > 0 && end > start, name + ' を取り出せること');
    const SES = { i18n: { t } };
    new Function('SES', 'window', 'Swal', common.slice(start, end))(SES, {}, globals.Swal);
    return SES[name];
}

/** モジュールから名前の付いた関数1つを、行頭の「}」までで取り出す。 */
function fn(file, name) {
    const source = read('modules/' + file).replace(/\r\n/g, '\n');
    const start = source.indexOf('function ' + name + '(');
    assert(start >= 0, file + ' の ' + name);
    return source.slice(start, source.indexOf('\n}\n', start) + 2);
}

const tick = () => new Promise(resolve => setImmediate(resolve));

(async () => {
    // --- 開く途中の hide()（#1816） ---
    const shown = [];
    let hidden = 0;
    function Modal() { this._element = { addEventListener: (type, f) => { assert.strictEqual(type, 'shown.bs.modal'); shown.push(f); } }; }
    // Bootstrap と同じく、動いている途中の hide は捨てる
    Modal.prototype.hide = function () { if (this._isShown && !this._isTransitioning) { this._isShown = false; hidden++; } };
    const modalHide = load('modalHide', {});
    modalHide.install(Modal);
    modalHide.install(Modal);
    const modal = new Modal();
    modal._isShown = true; modal._isTransitioning = true;
    modal.hide(); modal.hide();
    assert.strictEqual(hidden, 0);
    assert.strictEqual(shown.length, 1, '2回呼んでも待つのは1つ');
    modal._isTransitioning = false; shown[0]();
    assert.strictEqual(hidden, 1, '開き終わったら閉じる');
    modal._isShown = true; modal.hide();
    assert.strictEqual(hidden, 2, '開いた後はすぐ閉じる');
    modal._isTransitioning = true; modal.hide();
    assert.strictEqual(shown.length, 1, '閉じている途中は待たない');

    // --- 過去の日付の確認（#1820） ---
    const asked = [];
    let answer = true;
    const pastDate = load('pastDate', { Swal: { fire: o => { asked.push(o.text); return Promise.resolve({ isConfirmed: answer }); } } });
    pastDate.today = () => '2027-01-02';
    let saved = 0;
    let cancelled = 0;
    const ask = (value, before) => pastDate.confirm([{ label: '期限', value, before }], () => saved++, () => cancelled++);
    ask('2027-01-02'); ask(null); ask('2026-12-01', '2026-12-01');
    assert.deepStrictEqual([saved, asked.length], [3, 0], '今日・空欄・前からの値は聞かずにすぐ保存する');
    ask('2026-12-31', '2026-12-01'); await tick();
    assert.deepStrictEqual([saved, asked], [4, ['common.pastDate.text:期限,2026-12-31']]);
    answer = false; ask('2026-12-31'); await tick();
    assert.deepStrictEqual([saved, cancelled], [4, 1], 'やめたら保存せず、押し直せるように知らせる');

    // --- 文書の検索の前後（#1820） ---
    const rangeError = new Function(fn('document.js', 'documentRangeError') + 'return documentRangeError;')();
    assert.strictEqual(rangeError({ startDate: '2027-02-01', endDate: '2027-01-01' }), 'validation.dateRange');
    assert.strictEqual(rangeError({ minAmount: '1000', maxAmount: '200' }), 'error.document.amountRange');
    assert.strictEqual(rangeError({ minAmount: '200', maxAmount: '1000', startDate: '2027-01-01', endDate: '2027-01-01' }), null);

    // --- 提案の単価は、重複の確認へ進む前に止める（#1814） ---
    for (const price of ['-100', '0.5', '12345678901']) {
        const errors = [];
        let requests = 0;
        const values = { '#prop-engineerId': '1', '#prop-projectId': '2', '#prop-proposedUnitPrice': price };
        const $ = selector => ({ prop: () => false, val: () => values[selector] || '' });
        $.ajax = () => { requests++; };
        new Function('$', 'SES', 'Toast', 'proposalModalVersion', fn('proposal-kanban.js', 'saveProposal') + 'saveProposal();')(
            $, { i18n: { t } }, { error: m => errors.push(m) }, null);
        assert.deepStrictEqual([errors.length, requests], [1, 0], price + ' は通信の前に止める');
    }

    // --- ログインIDの重複は、確認コードより先に調べる（#1820） ---
    const rows = [{ id: 7, username: 'Tanaka' }, { id: 8, username: 'tanaka2' }];
    const duplicate = new Function('$', fn('user.js', 'findDuplicateUsername') + 'return findDuplicateUsername;');
    const found = duplicate({ ajax: o => o.success({ code: 200, data: { records: rows } }) });
    assert.strictEqual(await found('tanaka', ''), true);
    assert.strictEqual(await found('tanaka', '7'), false, '自分自身は重複にしない');
    assert.strictEqual(await found('tana', ''), false, '一部が同じだけでは重複にしない');
    assert.strictEqual(await duplicate({ ajax: o => o.error() })('tanaka', ''), false, '調べられない時は止めない');

    // --- 取込の経験年数0（#1819） ---
    const resume = read('modules/resume-ingestion.js').replace(/\r\n/g, '\n');
    const yearsAt = resume.indexOf('    function yearsValue(');
    const years = new Function(resume.slice(yearsAt, resume.indexOf('\n    }\n', yearsAt) + 6) + 'return yearsValue;')();
    assert.deepStrictEqual(['0', '5', '', undefined].map(years), [0, 5, null, null]);
    assert.ok(!/experienceYears \|\| ''/.test(resume) && !/xperienceYears[^\n]*\|\| null/.test(resume));

    // --- 文書の期間が逆の時、前の結果を表に残さない（#1820） ---
    {
        const shown = {};
        let requests = 0;
        const $ = selector => ({ serializeArray: () => [{ name: 'startDate', value: '2027-02-01' }, { name: 'endDate', value: '2027-01-01' }],
            html: v => { shown[selector] = v; }, text: v => { shown[selector] = v; }, empty: () => { shown[selector] = ''; } });
        $.each = (list, f) => list.forEach((v, i) => f(i, v));
        $.ajax = () => { requests++; };
        new Function('$', 'SES', 'escapeHtml', 'documentRangeError', fn('document.js', 'loadDocuments') + 'loadDocuments(1);')(
            $, { i18n: { t }, toast: { error: () => {} } }, v => v, rangeError);
        assert.strictEqual(requests, 0);
        assert.ok(shown['#documentTableBody'].includes('validation.dateRange'));
        assert.strictEqual(shown['#paginationNav'], '');
    }

    // --- 帳簿の範囲の前後（#1820） ---
    const books = read('modules/gl-books.js').replace(/\r\n/g, '\n');
    const from = books.indexOf('    function rangeErrorKey(');
    const key = new Function(books.slice(from, books.indexOf('\n    }\n', from) + 6) + 'return rangeErrorKey;')();
    assert.strictEqual(key({ from: '2027-02-01', to: '2027-01-01' }), 'error.gl.validation.dateOrder');
    assert.strictEqual(key({ enteredFrom: '2027-02-01', enteredTo: '2027-01-01' }), 'error.gl.validation.dateOrder');
    assert.strictEqual(key({ min: '1000', max: '200' }), 'error.document.amountRange');
    assert.strictEqual(key({ from: '2027-01-01', to: '2027-01-01', min: '200', max: '1000', enteredFrom: false }), null);

    // --- 送付済の請求書を未送付へ戻す申請（#1825） ---
    for (const confirmed of [true, false]) {
        const sent = [];
        const SES = { i18n: { t }, once: (k, run) => run(), toast: { success: () => sent.push('done') },
            api: { put: (url, body) => { sent.push(url + ' ' + body.status); return Promise.resolve(); } } };
        new Function('SES', 'Swal', 'loadInvoices', fn('invoice.js', 'unsendInvoice') + "unsendInvoice(5, 'INV-5');")(
            SES, { fire: () => Promise.resolve({ isConfirmed: confirmed }) }, () => sent.push('reload'));
        await tick();
        assert.deepStrictEqual(sent, confirmed ? ['/api/invoices/5/status 未送付', 'done', 'reload'] : []);
    }
    assert.ok(read('modules/invoice.js').includes("inv.status === '送付済' ? `<button type=\"button\" class=\"btn btn-sm btn-outline-secondary text-nowrap\" onclick=\"unsendInvoice("));

    // --- 確定する実績が無い月（#1821） ---
    for (const empty of [true, false]) {
        const calls = [];
        new Function('workRecordDisplayedMonth', 'workRecordMonthEmpty', 'SES', 'Toast', 'Swal',
            fn('work-record.js', 'confirmMonth') + 'confirmMonth();')('2027-01', empty, { i18n: { t } },
            { info: () => calls.push('info') }, { fire: () => { calls.push('ask'); return Promise.resolve({}); } });
        assert.deepStrictEqual(calls, [empty ? 'info' : 'ask']);
    }

    // --- 503 の理由を出す。それ以外の5xxとJSONでない503は共通の文言（#1824） ---
    const at = common.replace(/\r\n/g, '\n');
    const head = at.indexOf('                if (response.status >= 500) {\n                    // 設定漏れ');
    const block = at.slice(head, at.indexOf('\n                }\n', head) + 18);
    const handle = new Function('response', 'SES', 'return (async () => {' + block + '})();');
    const failure = async (status, json) => {
        const toasts = [];
        const error = await handle({ status, json }, { i18n: { t: k => k }, toast: { error: m => toasts.push(m) } }).catch(e => e);
        assert.deepStrictEqual(toasts, [error.message]);
        assert.strictEqual(error.status, status);
        return error.message;
    };
    assert.strictEqual(await failure(503, async () => ({ code: 503, message: '公開ドメインが初期値' })), '公開ドメインが初期値');
    assert.strictEqual(await failure(503, async () => { throw new SyntaxError('html'); }), 'error.server');
    assert.strictEqual(await failure(500, async () => ({ code: 500, message: '内部' })), 'error.server');

    console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
