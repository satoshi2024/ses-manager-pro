/*
 * 組織の基準日（asOf）一覧から編集を開いても、現在状態が過去の status / parentId へ
 * 巻き戻らないことの実行級回帰テスト（Node）。
 * 一覧は asOf 時点の status / parentId と現在版 version を持つため、そのまま
 * 編集モーダルへ入れて保存すると CAS を通って現在状態が巻き戻る。
 * 編集時は GET /api/organizations/{id} の現在値（親候補も現在の一覧）で開くこと、
 * 現在値を取得できない時はモーダルを開かないことを、実物の organization.js で確かめる。
 * 実行: node src/test/resources/js/organization-edit-current-value-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const source = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/organization.js'), 'utf8');

const state = {}; // selector -> { value, text, html, options, selected }
function el(sel) {
    if (!state[sel]) {
        state[sel] = {
            value: '', text: '', html: '', options: [], selected: null
        };
        if (sel === '#organizationType') {
            state[sel].options = [{ value: '部', text: '部' }, { value: '課', text: '課' }];
            state[sel].selected = '部';
        }
    }
    return state[sel];
}
function parseOptions(html) {
    const options = [];
    const re = /<option value="([^"]*)"([^>]*)>([^<]*)<\/option>/g;
    let m;
    while ((m = re.exec(html)) !== null) {
        options.push({ value: m[1], text: m[3], selectedAttr: /\bselected\b/.test(m[2]) });
    }
    return options;
}
function chain(sel) {
    const s = el(sel);
    const obj = {
        _sel: sel, _val: undefined, _text: undefined,
        val(v) {
            if (v === undefined) return s.options.length ? s.selected : s.value;
            this._val = v;
            if (s.options.length) {
                s.selected = s.options.some(o => String(o.value) === String(v)) ? String(v) : null;
            } else {
                s.value = v;
            }
            return this;
        },
        text(v) {
            if (v === undefined) return sel === '<div>' ? escapeText(s.text) : s.text;
            this._text = v; s.text = v; return this;
        },
        html(v) {
            if (v === undefined) return sel === '<div>' ? escapeText(s.text) : s.html;
            s.html = v;
            s.options = parseOptions(v);
            const selected = s.options.find(o => o.selectedAttr);
            s.selected = selected ? selected.value : (s.options.length ? s.options[0].value : null);
            return this;
        },
        append(x) {
            if (x && x._sel === '<option>') {
                s.options.push({ value: String(x._val), text: x._text });
            }
            return this;
        },
        find() {
            return {
                length: s.options.length,
                filter(cb) {
                    const matched = s.options.filter(o => cb.call(o));
                    return { length: matched.length };
                }
            };
        },
        prop() { return this; },
        attr(name) { return s.attrs ? s.attrs[name] : undefined; },
        toggleClass(name, on) { (s.classes = s.classes || {})[name] = !!on; return this; },
        addClass(name) { return this.toggleClass(name, true); },
        on() { return this; },
        is() { return false; }
    };
    return obj;
}
function escapeText(v) {
    return String(v == null ? '' : v)
        .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}
function jquery(arg) {
    if (typeof arg === 'function') return {}; // 初期化（loadOrganizations 等）は実行しない
    return chain(String(arg));
}

// 現在値: 子組織10は現在「無効」で親は2（基準日時点では「有効」・親1だった想定）。
const currentItem = {
    id: 10, code: 'CHILD', name: '子組織（現在名）', type: '課', parentId: 2,
    validFrom: '2026-01-01', validTo: null, legalEntityId: 1, status: '無効', version: 7
};
// 現在の一覧: 親2は現在「有効」、3は現在「無効」（新規候補に出ない）、4は現在「有効」。
const currentList = [
    { id: 2, code: 'P2', name: '現在の親', type: '部', parentId: null, status: '有効', legalEntityId: 1 },
    { id: 3, code: 'P3', name: '無効な組織', type: '部', parentId: null, status: '無効', legalEntityId: 1 },
    { id: 4, code: 'P4', name: '有効な組織', type: '部', parentId: 2, status: '有効', legalEntityId: 1 },
    Object.assign({}, currentItem)
];
let detailFails = false;
const getUrls = [];
jquery.get = function (url) {
    getUrls.push(url);
    let data = { code: 200, data: [] };
    let fail = false;
    if (url === '/api/organizations/10') {
        if (detailFails) { fail = true; } else { data = { code: 200, data: currentItem }; }
    } else if (url === '/api/organizations') {
        data = { code: 200, data: currentList };
    }
    const req = {
        done(cb) { if (!fail) cb(data); return req; },
        fail(cb) { if (fail) cb({ responseJSON: { message: 'not found' } }); return req; }
    };
    return req;
};
let savedPayload = null;
jquery.ajax = function (options) {
    savedPayload = JSON.parse(options.data);
    return { done() { return this; }, fail() { return this; } };
};
jquery.extend = Object.assign;

const shownModals = [];
const toastErrors = [];
const sandbox = {
    console,
    document: { getElementById: id => ({ id }) },
    jQuery: jquery,
    bootstrap: {
        Modal: {
            getOrCreateInstance: elm => ({ show() { shownModals.push(elm.id); } }),
            getInstance: () => ({ hide() {} })
        }
    }
};
sandbox.window = {
    SES: { i18n: { t: (key, fallback) => fallback || key } },
    Toast: { error: msg => toastErrors.push(msg), success() {} }
};
sandbox.SES = sandbox.window.SES;
sandbox.Toast = sandbox.window.Toast;
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(source, sandbox, { filename: 'organization.js' });

sandbox.window.editOrganization(10);
assert.ok(getUrls.includes('/api/organizations/10'), '現在値を取り直す: ' + getUrls.join(','));
assert.deepStrictEqual(shownModals, ['organizationModal']);
assert.strictEqual(el('#organizationName').value, '子組織（現在名）');
assert.strictEqual(String(el('#organizationVersion').value), '7');
const parentHtml = el('#organizationParent').html;
assert.ok(parentHtml.includes('value="2" selected'), '現在の親2が選択される: ' + parentHtml);
assert.ok(!parentHtml.includes('現在の親（無効）'), '現在の親に無効ラベルが付かない: ' + parentHtml);
assert.ok(parentHtml.includes('value="4"'), '現在有効な組織4が親候補に出る: ' + parentHtml);
assert.ok(!parentHtml.includes('value="3"'), '現在無効な組織3は親候補に出ない: ' + parentHtml);

// 保存 payload は現在値のまま（基準日時点の「有効」・親1へ巻き戻らない）。
sandbox.window.saveOrganization();
assert.strictEqual(savedPayload.status, '無効', 'status が現在値のまま送られる');
assert.strictEqual(String(savedPayload.parentId), '2', 'parentId が現在値のまま送られる');
assert.strictEqual(savedPayload.version, 7);

// 現在値を取得できない時はモーダルを開かない（基準日の値で保存させない）。
detailFails = true;
shownModals.length = 0;
sandbox.window.editOrganization(10);
assert.deepStrictEqual(shownModals, [], '取得失敗時はモーダルを開かない');
assert.ok(toastErrors.length > 0, '取得失敗がエラー表示される');

// #1777: 最上位の組織を作れない人には、登録フォームを開いた時に案内を出し、親の無い登録は送らない。
savedPayload = null;
el('#organizationPageConfig').attrs = { 'data-root-creatable': 'false' };
sandbox.window.openOrganizationModal();
assert.strictEqual(el('#organizationParentHelp').classes['d-none'], false, '登録フォームに案内が出る');
el('#organizationParent').html = '';
el('#organizationParent').options = [];
el('#organizationParent').value = '';
toastErrors.length = 0;
sandbox.window.saveOrganization();
assert.strictEqual(savedPayload, null, '必ず断られる登録は送らない');
assert.deepStrictEqual(toastErrors, ['organization.parent.rootNotCreatable']);
el('#organizationPageConfig').attrs = { 'data-root-creatable': 'true' };
sandbox.window.openOrganizationModal();
assert.strictEqual(el('#organizationParentHelp').classes['d-none'], true, '管理者には出さない');

console.log('ok - 組織編集は現在値で開き、基準日の status/parentId へ巻き戻らない');
