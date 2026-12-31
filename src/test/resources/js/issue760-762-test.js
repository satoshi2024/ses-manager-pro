/*
 * #760 商機かんばんのドラッグ後に item.version/probability とカード表示が最新になること、
 * #761 見積受注ダイアログで契約ドラフトのチェックを外しても確定でき createDraft=false が
 * 送られること、#762 契約が既にある見積行に「契約ドラフト生成を申請」が出ないことを
 * 実物の JS で確かめる。
 * 実行: node src/test/resources/js/issue760-762-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const tick = () => new Promise(r => setTimeout(r, 20));

// ---------- #760: crm-opportunities.js ----------
function testOpportunityStageSync() {
    const item = { id: 1, stage: '見込', version: 3, probability: 20, probabilityOverrideReason: null };
    let ajaxDone = null;
    function jquery() {
        return {
            length: 0,
            each() {},
            find() { return { length: 0, remove() {}, text() {}, each() {} }; },
            empty() {},
            append() {},
            html() {},
            on() {}
        };
    }
    jquery.ajax = () => {
        const chain = {
            done(cb) { ajaxDone = cb; return chain; },
            fail() { return chain; }
        };
        return chain;
    };
    const sandbox = {
        console,
        window: { location: { search: '' }, crmOpportunities: [item] },
        document: {},
        $: jquery,
        SES: { menu: { can: () => true }, i18n: { t: (key) => key }, escapeHtml: (s) => String(s == null ? '' : s) },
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
            + '\n;globalThis.__submit = submitOpportunityStageChange;',
        sandbox, { filename: 'crm-opportunities.js' });

    const probabilityLabel = { textContent: '20%' };
    const card = {
        dataset: { id: '1', stage: '見込', version: '3' },
        querySelector: (selector) => selector === '[data-opportunity-probability]' ? probabilityLabel : null
    };
    sandbox.__submit(card, '見込', '交渉', null);
    assert.ok(ajaxDone, 'stage変更のajaxが送られる');
    // サーバ応答は最新version・確度（交渉=80%）を持つ商機そのもの。
    ajaxDone({ code: 200, data: { id: 1, stage: '交渉', version: 4, probability: 80, probabilityOverrideReason: null } });

    assert.strictEqual(card.dataset.version, 4, 'cardのversionが最新になる');
    assert.strictEqual(item.stage, '交渉');
    assert.strictEqual(item.version, 4, '#760: item.versionが古いままだと直後の編集保存が競合する');
    assert.strictEqual(item.probability, 80, '#760: item.probabilityが最新になる（編集モーダルの確度）');
    assert.strictEqual(probabilityLabel.textContent, '80%', '#760: カード表示の確度も最新になる');
}

// ---------- #761 / #762: quotation.js ----------
async function testQuotationWinDialogAndDraftButton() {
    let swalConfig = null;
    let checkbox = { checked: false };
    const fetchCalls = [];
    let listRecords = [];
    const tbody = {
        innerHTML: '',
        children: [],
        appendChild(tr) { this.children.push(tr); }
    };
    const sandbox = {
        console,
        document: {
            addEventListener: () => {},
            getElementById: (id) => {
                if (id === 'createDraftChecked') return checkbox;
                if (id === 'quotationKeyword') return { value: '' };
                if (id === 'quotationStatusFilter') return { value: '' };
                return null;
            },
            querySelector: (selector) => selector === '#quotationTable tbody' ? tbody : null,
            createElement: () => ({ innerHTML: '' })
        },
        location: { search: '' },
        URLSearchParams,
        SES: {
            menu: { can: () => true },
            i18n: { t: (key, a, b) => (typeof a === 'string' ? a : (b || key)) },
            escapeHtml: (s) => String(s == null ? '' : s),
            csrf: { header: () => ({}) },
            toast: { success: () => {}, error: () => {} },
            // #1673: common.js の SES.errorText と同じ作法。
            errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
        },
        Swal: {
            fire: (config) => {
                swalConfig = config;
                // SweetAlert2はpreConfirmがfalseを返すと確定を止める。ここでは実物の
                // preConfirmの戻り値をそのままvalueとして確定したことにする。
                return Promise.resolve({ isConfirmed: true, value: config.preConfirm() });
            }
        },
        fetch: (url, options) => {
            fetchCalls.push({ url, options });
            if (url.startsWith('/api/quotations?')) {
                return Promise.resolve({
                    json: () => Promise.resolve({
                        code: 200,
                        data: { records: listRecords, total: listRecords.length, current: 1, pages: 1 }
                    })
                });
            }
            return Promise.resolve({ json: () => Promise.resolve({ code: 200, data: {} }) });
        },
        $: () => {
            const chain = { empty: () => chain, html: () => chain, addClass: () => chain, removeClass: () => chain };
            return chain;
        }
    };
    sandbox.globalThis = sandbox;
    sandbox.window = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(
        fs.readFileSync(path.join(ROOT, 'src/main/resources/static/js/modules/quotation.js'), 'utf8')
            + '\n;globalThis.__changeStatus = changeQuotationStatus; globalThis.__load = loadQuotations;',
        sandbox, { filename: 'quotation.js' });

    // #761: チェックを外して確定すると createDraft=false が送られる。
    checkbox = { checked: false };
    sandbox.__changeStatus(1, '受注');
    await tick();
    assert.ok(swalConfig, '受注ダイアログが開く');
    const preConfirmResult = swalConfig.preConfirm();
    assert.notStrictEqual(preConfirmResult, false,
        '#761: preConfirmがfalseを返すとSweetAlert2が確定を止める');
    assert.strictEqual(preConfirmResult.createDraft, false);
    const statusCall = fetchCalls.find(c => c.url === '/api/quotations/1/status');
    assert.ok(statusCall, 'チェックを外しても受注申請が送られる');
    assert.deepStrictEqual(JSON.parse(statusCall.options.body), { status: '受注', createDraft: false });

    // チェックありでは createDraft=true。
    fetchCalls.length = 0;
    checkbox = { checked: true };
    sandbox.__changeStatus(2, '受注');
    await tick();
    const checkedCall = fetchCalls.find(c => c.url === '/api/quotations/2/status');
    assert.ok(checkedCall);
    assert.deepStrictEqual(JSON.parse(checkedCall.options.body), { status: '受注', createDraft: true });

    // #762: 契約が既にある受注見積には「契約ドラフト生成を申請」ボタンを出さない。
    listRecords = [
        { id: 11, quotationNo: 'Q-1', customerName: '顧客', title: '契約あり', unitPrice: 700000, status: '受注', validUntil: null, contractExists: true },
        { id: 12, quotationNo: 'Q-2', customerName: '顧客', title: '契約なし', unitPrice: 700000, status: '受注', validUntil: null, contractExists: false }
    ];
    tbody.children = [];
    sandbox.__load(1);
    await tick();
    assert.strictEqual(tbody.children.length, 2);
    assert.ok(!tbody.children[0].innerHTML.includes('createQuotationDraft(11)'),
        '#762: 契約が既にある見積にドラフト生成ボタンが出ない');
    assert.ok(tbody.children[1].innerHTML.includes('createQuotationDraft(12)'),
        '契約が無い受注見積にはドラフト生成ボタンが出る');
}

(async () => {
    testOpportunityStageSync();
    await testQuotationWinDialogAndDraftButton();
    console.log('ok - #760 かんばん移動後に版・確度が同期し、#761 チェックを外しても受注申請でき、#762 契約あり見積にドラフト生成ボタンが出ない');
})().catch(e => { console.error('FAIL - ' + e.message); process.exit(1); });
