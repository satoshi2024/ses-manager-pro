/*
 * #1721 職務経歴の変更申請で送る項目を、端末の下書き検査が全部許可していること。
 * #1722 客先工数差異の確認が、対象月の欄ではなく表に出ている月で保存されること。
 * #1723 業務の分類のコード（01〜09）が、数値にならず文字列のまま送られること。
 * #1730 派遣でない契約の詳細で、派遣の記録のAPIを呼ばないこと。
 * 実行: node src/test/resources/js/issue1721-1730-screen-test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = rel => fs.readFileSync(path.join(ROOT, 'src/main/resources', rel), 'utf8');
const tick = () => new Promise(resolve => setImmediate(resolve));

function functionSource(source, name) {
    const start = source.indexOf('function ' + name + '(');
    assert.ok(start >= 0, name + ' が存在する');
    let depth = 0;
    for (let i = source.indexOf('{', start); i < source.length; i++) {
        if (source[i] === '{') depth++;
        else if (source[i] === '}' && --depth === 0) return source.slice(start, i + 1);
    }
    return assert.fail(name + ' の終端が見つからない');
}

// ---- #1721: 画面が実際に作る行を、実物の検査へ通す ----
function careerPayloadIsAccepted() {
    const profile = read('static/js/modules/my-profile.js');
    const from = profile.indexOf('careers.push({');
    const literal = profile.slice(from + 'careers.push('.length, profile.indexOf('});', from) + 1);
    const row = { querySelector: () => ({ value: '' }) };
    const career = vm.runInNewContext('(' + literal + ')', { row, projectName: '架空案件' });
    assert.ok('phases' in career && 'framework' in career, '#1692 の4項目を送っている');

    const queue = read('static/js/pwa-queue.js');
    const validate = functionSource(queue, 'validatePayload');
    const block = validate.slice(validate.indexOf("requestType === 'career.change'"));
    const allowed = vm.runInNewContext(block.match(/assertExactKeys\(item, (\[[\s\S]*?\]), 'change-request\.careers'\)/)[1]);
    Object.keys(career).forEach(key => assert.ok(allowed.includes(key), key + ' が下書き検査で許可されている'));
}

// ---- #1722 ----
async function discrepancyConfirmUsesTableMonth() {
    const elements = new Map();
    const element = id => {
        if (!elements.has(id)) {
            elements.set(id, {
                id, value: '', innerHTML: '', textContent: '', dataset: {}, disabled: false, listeners: {},
                classList: { add() {}, remove() {}, toggle() {}, contains() { return false; } },
                addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
            });
        }
        return elements.get(id);
    };
    const present = ['managementMonth', 'managementReload', 'attendanceManagementBody', 'attendanceDiscrepancyBody',
        'attendanceDiscrepancyError', 'attendanceManagementError', 'attendanceManagementFlags'];
    let confirmButtons = [];
    const document = {
        getElementById: id => present.includes(id) ? element(id) : null,
        querySelector: () => null,
        querySelectorAll(selector) {
            if (selector !== '[data-discrepancy-confirm]') return [];
            confirmButtons = [...element('attendanceDiscrepancyBody').innerHTML
                .matchAll(/data-discrepancy-confirm="([^"]+)"/g)].map(m => ({
                dataset: { discrepancyConfirm: m[1] },
                addEventListener(type, fn) { this.click = fn; }
            }));
            return confirmButtons;
        },
        addEventListener() {}
    };
    const posts = [];
    const pending = [];
    const fetchStub = (url, options) => {
        if (options && options.method === 'POST') {
            posts.push(JSON.parse(options.body));
            return Promise.resolve({ json: () => Promise.resolve({ code: 200 }) });
        }
        if (url.includes('/discrepancy?')) {
            const month = new URL(url, 'http://localhost').searchParams.get('month');
            return new Promise(resolve => pending.push({
                month,
                answer: id => resolve({ json: () => Promise.resolve({ code: 200, data: { items: [
                    { engineerId: id, engineerName: month, overThreshold: true, confirmed: false }] } }) })
            }));
        }
        return new Promise(() => {});
    };
    const SES = {
        escapeHtml: v => String(v),
        i18n: { t: (k, f) => f },
        csrf: { header: () => ({}) },
        toast: { success() {}, error(m) { throw new Error(m); } },
        pagination: { render() {} }
    };
    const window = {
        SES, location: { search: '', origin: 'http://localhost', href: '' },
        Swal: { fire: () => Promise.resolve({ isConfirmed: true, value: '架空の理由' }) }
    };
    element('managementMonth').value = '2027-01';
    const context = vm.createContext({
        window, document, SES, Swal: window.Swal, fetch: fetchStub, URL, URLSearchParams, console, setTimeout,
        encodeURIComponent, location: window.location, bootstrap: undefined
    });
    vm.runInContext(read('static/js/modules/attendance-management.js'), context);

    pending.shift().answer(7);
    await tick(); await tick();
    assert.strictEqual(confirmButtons.length, 1, '要確認の行に確認ボタンが出る');

    element('managementMonth').value = '2026-12'; // 再読込は押さない
    await confirmButtons[0].click();
    await tick(); await tick();
    assert.strictEqual(posts.length, 1);
    assert.strictEqual(posts[0].month, '2027-01', '表に出ている月で保存する');
    assert.strictEqual(posts[0].engineerId, '7');

    // 応答が前後しても、後から頼んだ月の表が残る
    element('managementMonth').value = '2026-11';
    element('managementReload').listeners.click.forEach(fn => fn());
    const [older, newer] = pending.splice(-2);
    newer.answer(9);
    await tick(); await tick();
    older.answer(8);
    await tick(); await tick();
    assert.ok(element('attendanceDiscrepancyBody').innerHTML.includes('2026-11'), '後の応答で古い月へ戻らない');
}

// ---- #1723 ----
function classificationCodeStaysString() {
    const html = read('templates/contract/detail.html');
    const tag = html.match(/<select id="cpp-businessClassificationCode"[^>]*>/)[0];
    const attribute = (tag.match(/data-value-type="([^"]+)"/) || [])[1];
    const source = functionSource(read('static/js/modules/contract-compliance.js'), 'buildPayload');
    const select = {
        data: () => 'businessClassificationCode', closest: () => ({ length: 0 }), is: q => q === 'select',
        val: () => '01', attr: name => name === 'data-value-type' ? attribute : undefined
    };
    const $ = arg => arg === '[data-key]' ? { each: fn => fn.call('element') } : select;
    const payload = vm.runInNewContext('(' + source.replace('function buildPayload', 'function') + ')()',
        { $, detail: { maskLevel: 'FULL', profile: null }, collectBreaks: () => [], parseInt, parseFloat });
    assert.strictEqual(payload.businessClassificationCode, '01', '先頭の0が残る');
}

// ---- #1730 ----
function dispatchRecordsOnlyForDispatchContract() {
    const run = contractType => {
        const urls = [];
        const hidden = { value: true };
        const jq = selector => {
            const chain = {
                on: () => chain, html: () => chain, empty: () => chain, append: () => chain, ready: fn => { fn(); return chain; },
                removeClass: () => { if (selector === '#dispatch-records-card') hidden.value = false; return chain; },
                addClass: () => { if (selector === '#dispatch-records-card') hidden.value = true; return chain; }
            };
            return chain;
        };
        jq.ajax = options => { urls.push(options.url); options.success({ code: 200, data: [] }); };
        const context = vm.createContext({
            $: jq, window: {}, location: { pathname: '/contract/detail/3' }, console,
            SES: { i18n: { t: (k, f) => f }, escapeHtml: v => v },
            document: { getElementById: id => id === 'dispatch-records-card' ? {} : null }
        });
        vm.runInContext(read('static/js/modules/dispatch-records.js') + ';this.api = DispatchRecords;', context);
        assert.deepStrictEqual(urls, [], '契約形態が分かるまで読まない');
        context.api.showForContract(contractType);
        return { urls, hidden: hidden.value };
    };
    assert.deepStrictEqual(run('準委任'), { urls: [], hidden: true });
    assert.deepStrictEqual(run('請負'), { urls: [], hidden: true });
    const dispatch = run('派遣');
    assert.deepStrictEqual(dispatch.urls, ['/api/contracts/3/dispatch-records/complaints']);
    assert.strictEqual(dispatch.hidden, false);
    assert.ok(/DispatchRecords\.showForContract\(detail\.contractType\)/
        .test(read('static/js/modules/contract-compliance.js')), '契約詳細の読込から呼ばれる');
}

(async () => {
    careerPayloadIsAccepted();
    classificationCodeStaysString();
    dispatchRecordsOnlyForDispatchContract();
    await discrepancyConfirmUsesTableMonth();
    console.log('OK');
})().catch(error => { console.error(error); process.exit(1); });
