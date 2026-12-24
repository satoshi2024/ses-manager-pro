/*
 * #268 所属組織・原価部門の現在値が選択肢（有効なマスタのみ）に無い要員を編集保存すると、
 * ALWAYS更新で organization_id / cost_center_id が NULL に消える不具合の実行級回帰テスト（Node）。
 * 実 engineer.js を vm で読み込み、ブラウザの select 挙動（対応する option が無い .val() は
 * 未選択になる）を再現したスタブ上で、編集表示→保存送信内容までを確認する。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/engineer.js'), 'utf8');

const ORG = '#eng-organizationId';
const COST = '#eng-costCenterId';
const SELECTS = [ORG, COST, '#eng-railwayLine', '#eng-status', '#eng-employmentType'];

function parseOptions(html) {
    const options = [];
    const re = /<option value="([^"]*)"([^>]*)>([^<]*)<\/option>/g;
    let m;
    while ((m = re.exec(html)) !== null) {
        options.push({ value: m[1], text: m[3], attrs: {}, selectedAttr: /\bselected\b/.test(m[2]) });
    }
    return options;
}

function createPage() {
    const state = {};   // selector -> { value, text, options, selected }
    const handlers = {};
    const getCallbacks = {}; // url -> [done callbacks]
    const ajaxCalls = [];
    let readyFn = null;
    let pendingEdit = null;

    function el(sel) {
        if (!state[sel]) {
            const isSelect = SELECTS.includes(sel);
            state[sel] = {
                value: '', text: '',
                options: isSelect ? [{ value: '', text: '—', attrs: {} }] : [],
                selected: isSelect ? '' : null
            };
        }
        return state[sel];
    }

    function chain(sel) {
        const s = el(sel);
        const isSelect = SELECTS.includes(sel);
        return {
            0: { reset() {} },
            ready(fn) { readyFn = fn; return this; },
            on(event, fn) { handlers[sel + '|' + event] = fn; return this; },
            val(v) {
                if (v === undefined) return isSelect ? s.selected : s.value;
                if (isSelect) {
                    // ブラウザ/jQuery: 対応する option が無ければ未選択（null）になる
                    s.selected = s.options.some(o => String(o.value) === String(v)) ? String(v) : null;
                } else {
                    s.value = v;
                }
                return this;
            },
            text(v) {
                if (v === undefined) return s.text;
                s.text = v; return this;
            },
            html(v) {
                if (v === undefined) return '';
                s.options = parseOptions(v);
                s.selected = s.options.length ? s.options[0].value : null;
                return this;
            },
            empty() { s.options = []; s.selected = null; return this; },
            append(x) {
                if (typeof x === 'string') {
                    parseOptions(x).forEach(o => {
                        s.options.push(o);
                        if (o.selectedAttr) s.selected = o.value;
                    });
                } else if (x && x._option) {
                    s.options.push(x._option);
                }
                return this;
            },
            prop() { return this; },
            addClass() { return this; },
            removeClass() { return this; },
            toggleClass() { return this; },
            find(query) {
                let matched = s.options.slice();
                if (query === 'option[data-current-value="true"]') {
                    matched = matched.filter(o => o.attrs['data-current-value'] === 'true');
                } else {
                    assert.strictEqual(query, 'option', '未対応の find: ' + query);
                }
                return {
                    length: matched.length,
                    filter(fn) {
                        return { length: matched.filter(o => fn.call(o)).length };
                    },
                    remove() {
                        s.options = s.options.filter(o => !matched.includes(o));
                        if (!s.options.some(o => String(o.value) === String(s.selected))) {
                            s.selected = s.options.length ? s.options[0].value : null;
                        }
                    }
                };
            }
        };
    }

    const documentStub = { getElementById: () => ({}) };
    const $ = (arg) => {
        if (arg === documentStub) return { ready(fn) { readyFn = fn; } };
        if (arg === '<option>') {
            const builder = {
                _option: { value: '', text: '', attrs: {} },
                attr(k, v) { this._option.attrs[k] = v; return this; },
                val(v) { this._option.value = String(v); return this; },
                text(v) { this._option.text = v; return this; }
            };
            return builder;
        }
        if (arg === '<div>') {
            return {
                _t: '',
                text(v) { this._t = v; return this; },
                html() { return this._t; }
            };
        }
        return chain(arg);
    };
    $.get = (url) => ({
        done(cb) { (getCallbacks[url] = getCallbacks[url] || []).push(cb); return this; }
    });
    $.ajax = (opts) => {
        ajaxCalls.push(opts);
        if (opts.method === 'GET' && /^\/api\/engineers\/\d+$/.test(opts.url)) {
            pendingEdit = opts;
        }
    };

    const sandbox = {
        console, setTimeout, URLSearchParams,
        window: { location: { search: '' } },
        document: documentStub,
        $,
        SES: {
            listState: { page: () => 1 },
            i18n: {
                t: (key, args) => (args ? key + ':' + args.join(',') : key),
                e: (g, v) => v
            },
            escapeHtml: (s) => String(s),
            // #320: engineer.js の ready が参照する。action=new でない通常表示として false。
            util: { consumeNewActionParam: () => false }
        },
        Toast: { success() {}, error() {} },
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } }
    };
    sandbox.globalThis = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(code, sandbox, { filename: 'engineer.js' });
    assert.ok(readyFn, 'ready ハンドラが登録されていない');
    readyFn();

    return {
        sandbox,
        val: (sel) => chain(sel).val(),
        setVal: (sel, v) => chain(sel).val(v),
        options: (sel) => el(sel).options,
        currentOptions: (sel) => el(sel).options.filter(o => o.attrs['data-current-value'] === 'true'),
        fire: (sel, event) => {
            assert.ok(handlers[sel + '|' + event], 'ハンドラが無い: ' + sel + '|' + event);
            handlers[sel + '|' + event]();
        },
        resolveGet(url, data) {
            (getCallbacks[url] || []).forEach(cb => cb({ code: 200, data }));
            getCallbacks[url] = [];
        },
        edit(eng) {
            sandbox.editEngineer(eng.id);
            assert.ok(pendingEdit, '編集取得のajaxが発行されていない');
            pendingEdit.success({ code: 200, data: eng });
            pendingEdit = null;
        },
        savePayload() {
            const before = ajaxCalls.length;
            sandbox.saveEngineer();
            const call = ajaxCalls.slice(before).find(c => c.method === 'PUT' || c.method === 'POST');
            assert.ok(call, '保存ajaxが発行されていない');
            return JSON.parse(call.data);
        }
    };
}

const ENGINEER = {
    id: 10, version: 1, fullName: '山田 太郎', fullNameKana: 'ヤマダ タロウ',
    employmentType: '正社員', status: 'Bench',
    experienceYears: 5, expectedUnitPrice: 700000,
    organizationId: 99, costCenterId: 88, // 選択肢（有効のみ）に無い現在値
    resumeSummary: '経歴要約', nearestStation: '新宿',
    prefecture: '東京都', railwayCompany: 'JR山手線'
};

function resolveOptions(page, orgs, costs) {
    page.resolveGet('/api/autocomplete/organizations', orgs);
    page.resolveGet('/api/autocomplete/cost-centers', costs);
}

// 1. 選択肢読込済み・現在値が選択肢に無い: 現在値optionが補われ、保存で原値が送られる
{
    const page = createPage();
    resolveOptions(page,
        [{ id: 1, code: 'A', name: '組織A' }, { id: 2, code: 'B', name: '組織B' }],
        [{ id: 5, code: 'C', name: '部門C' }]);
    page.edit(ENGINEER);

    assert.strictEqual(page.val(ORG), '99', '組織の現在値が選択されていない');
    assert.strictEqual(page.val(COST), '88', '原価部門の現在値が選択されていない');
    assert.strictEqual(page.currentOptions(ORG).length, 1);
    assert.strictEqual(page.currentOptions(ORG)[0].text, 'engineer.currentValueOption:99');
    assert.strictEqual(page.currentOptions(COST)[0].text, 'engineer.currentValueOption:88');

    const payload = page.savePayload();
    assert.strictEqual(payload.organizationId, 99, '保存で組織がNULLに消えている');
    assert.strictEqual(payload.costCenterId, 88, '保存で原価部門がNULLに消えている');
    // 横掃: 他のALWAYS任意項目も編集保存で原値が残る
    assert.strictEqual(payload.prefecture, '東京都');
    assert.strictEqual(payload.railwayCompany, 'JR山手線');
    assert.strictEqual(payload.expectedUnitPrice, 700000);
    assert.strictEqual(payload.experienceYears, 5);
    assert.strictEqual(payload.resumeSummary, '経歴要約');

    // 選択肢にある値の要員へ切り替えると現在値optionは残らない
    page.edit(Object.assign({}, ENGINEER, { id: 11, organizationId: 1, costCenterId: 5 }));
    assert.strictEqual(page.val(ORG), '1');
    assert.strictEqual(page.val(COST), '5');
    assert.strictEqual(page.currentOptions(ORG).length, 0);
    assert.strictEqual(page.currentOptions(COST).length, 0);

    // 明示的に空へ戻せばNULL保存できる（意図したクリアは妨げない）
    page.edit(ENGINEER);
    page.setVal(ORG, '');
    page.fire(ORG, 'change');
    assert.strictEqual(page.savePayload().organizationId, null);
}

// 2. 選択肢の非同期読込が編集表示より後に完了しても現在値が消えない
{
    const page = createPage();
    page.edit(ENGINEER); // 読込未完了のまま編集を開く
    assert.strictEqual(page.val(ORG), '99');
    assert.strictEqual(page.val(COST), '88');

    // 組織99は読込結果にも無い（現在値optionで保持）、原価部門88は実在する
    resolveOptions(page,
        [{ id: 1, code: 'A', name: '組織A' }, { id: 2, code: 'B', name: '組織B' }],
        [{ id: 88, code: 'D', name: '部門D' }, { id: 5, code: 'C', name: '部門C' }]);
    assert.strictEqual(page.val(ORG), '99', '読込完了で組織の現在値が消えた');
    assert.strictEqual(page.currentOptions(ORG).length, 1);
    assert.strictEqual(page.val(COST), '88', '読込完了で原価部門の現在値が消えた');
    assert.strictEqual(page.currentOptions(COST).length, 0, '実在する値に現在値optionが残っている');

    const payload = page.savePayload();
    assert.strictEqual(payload.organizationId, 99);
    assert.strictEqual(payload.costCenterId, 88);
}

// 3. 読込完了前に手で空へ戻したら、読込完了で現在値が復活しない
{
    const page = createPage();
    page.edit(ENGINEER);
    page.setVal(ORG, '');
    page.fire(ORG, 'change');
    resolveOptions(page, [{ id: 1, code: 'A', name: '組織A' }], [{ id: 5, code: 'C', name: '部門C' }]);
    assert.strictEqual(page.val(ORG), '', '手動クリア後に現在値が復活した');
    assert.strictEqual(page.savePayload().organizationId, null);
}

// 4. 新規登録では前回編集の現在値option・保持値が残らず、遅れて届いた選択肢でも復活しない
{
    const page = createPage();
    page.edit(ENGINEER);
    assert.strictEqual(page.currentOptions(ORG).length, 1);

    page.setVal('#eng-id', '');
    page.fire('#engineerModal', 'show.bs.modal');
    assert.strictEqual(page.val(ORG), '');
    assert.strictEqual(page.val(COST), '');
    assert.strictEqual(page.currentOptions(ORG).length, 0, '新規に現在値optionが残っている');
    assert.strictEqual(page.currentOptions(COST).length, 0);

    resolveOptions(page, [{ id: 1, code: 'A', name: '組織A' }], [{ id: 5, code: 'C', name: '部門C' }]);
    assert.strictEqual(page.val(ORG), '', '新規表示後に現在値が復活した');
    assert.strictEqual(page.val(COST), '');

    page.setVal('#eng-fullName', '新規 要員');
    const payload = page.savePayload();
    assert.strictEqual(payload.organizationId, null);
    assert.strictEqual(payload.costCenterId, null);
}

console.log('issue268 engineer current value option: ok');
