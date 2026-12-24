/*
 * #1000: 返還請求書の発行画面で、同じ品目の明細が要員名・案件名・期間で
 * 見分けられることを、実物の invoice.js（createReturnInvoice）で確かめる。
 * 実行: node src/test/resources/js/issue1000-return-invoice-item-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = (p) => fs.readFileSync(path.join(ROOT, p), 'utf8');

const elements = {};
function el(id) {
    if (!elements[id]) {
        elements[id] = { id, value: '', textContent: '', innerHTML: '', disabled: false,
            checked: false, style: {}, rows: [],
            classList: { add: () => {}, remove: () => {} },
            addEventListener: () => {},
            appendChild: function (child) { this.rows.push(child); } };
    }
    return elements[id];
}
const noop = function () {};
const jquery = function () { return { length: 0, on: noop, val: noop, find: noop }; };
jquery.ajaxSetup = noop;

// 要員2人・同額の基本行と、案件名が description 側にしか無い控除行。
const items = [
    { id: 1, itemName: 'SES業務委託料（基本）', engineerDisplayName: 'カ.',
        description: 'SES業務委託料（基本） カ. 様 / IT26 物流WMS開発',
        detailText: '案件: IT26 物流WMS開発',
        workPeriodFrom: '2026-11-01', workPeriodTo: '2026-11-30',
        amount: 600000, returnedAmount: 0, returnableAmount: 600000 },
    { id: 2, itemName: '控除精算', engineerDisplayName: 'カ.',
        description: '控除精算 カ. 様 / IT26 物流WMS開発',
        detailText: '下限 140.00h − 実績 130.00h',
        workPeriodFrom: '2026-11-01', workPeriodTo: '2026-11-30',
        amount: -37500, returnedAmount: 0, returnableAmount: -37500 },
    { id: 3, itemName: 'SES業務委託料（基本）', engineerDisplayName: 'サ.',
        description: 'SES業務委託料（基本） サ. 様 / IT26 基幹刷新',
        detailText: '案件: IT26 基幹刷新',
        workPeriodFrom: '2026-11-01', workPeriodTo: '2026-11-30',
        amount: 600000, returnedAmount: 0, returnableAmount: 600000 },
    // 手入力行（要員なし）は品目だけ、旧形行は description のまま出る。
    { id: 4, itemName: '立替交通費', description: '立替交通費', detailText: '',
        amount: 12000, returnedAmount: 0, returnableAmount: 12000 },
    { id: 5, itemName: null, description: 'SES業務委託料（基本） タ. 様 / 旧案件',
        amount: 500000, returnedAmount: 0, returnableAmount: 500000 }
];

const sandbox = {
    console,
    setTimeout,
    setInterval: noop,
    clearTimeout,
    window: { SES_MESSAGES: {}, addEventListener: noop, location: { search: '' } },
    document: {
        addEventListener: noop,
        getElementById: el,
        querySelector: (selector) => {
            if (selector === '#invoiceReturnItemsTable tbody') return el('returnItemsBody');
            return el(selector);
        },
        querySelectorAll: () => [],
        createElement: () => ({ innerHTML: '', querySelector: () => null })
    },
    $: jquery,
    jQuery: jquery,
    bootstrap: { Modal: class { show() {} static getOrCreateInstance() { return { show() {}, hide() {} }; } } },
    fetch: () => Promise.resolve({
        json: () => Promise.resolve({ code: 200, data: { items } })
    })
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(read('src/main/resources/static/js/common.js') + '\n;globalThis.SES = SES;', sandbox, { filename: 'common.js' });
vm.runInContext(read('src/main/resources/static/js/modules/invoice.js')
    + '\n;globalThis.__createReturnInvoice = createReturnInvoice;',
    sandbox, { filename: 'invoice.js' });

sandbox.__createReturnInvoice(10, 'INV-202611-0002');
setTimeout(() => {
    try {
        const rows = el('returnItemsBody').rows.map((tr) => tr.innerHTML);
        assert.strictEqual(rows.length, 5);
        // 同額・同品目の2行が要員名と案件名で見分けられる。
        assert.ok(rows[0].includes('SES業務委託料（基本） カ. 様'), rows[0]);
        assert.ok(rows[0].includes('IT26 物流WMS開発'), rows[0]);
        assert.ok(rows[0].includes('2026-11-01〜2026-11-30'), rows[0]);
        assert.ok(rows[2].includes('SES業務委託料（基本） サ. 様'), rows[2]);
        assert.ok(rows[2].includes('IT26 基幹刷新'), rows[2]);
        // 控除行も要員名と案件名（description 側）が出る。
        assert.ok(rows[1].includes('控除精算 カ. 様'), rows[1]);
        assert.ok(rows[1].includes('IT26 物流WMS開発'), rows[1]);
        // 要員名が二重に付かない。
        assert.ok(!rows[0].includes('カ. 様 カ.'), rows[0]);
        // 手入力行・旧形行は従来どおり。
        assert.ok(rows[3].includes('立替交通費'), rows[3]);
        assert.ok(rows[4].includes('SES業務委託料（基本） タ. 様 / 旧案件'), rows[4]);
        console.log('ok - 返還画面の明細が要員名・案件名・期間で見分けられる');
    } catch (e) {
        console.error('FAIL - ' + e.message);
        process.exit(1);
    }
}, 50);
