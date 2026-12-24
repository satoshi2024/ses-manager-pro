/*
 * BP要員空き編集で旧データ（bpCompany 自由テキストのみ・bpCompanyId null）の
 * 所属BP名称が黙って消えないことの実行級回帰テスト（Node）。
 * 実 bp-availability.js を vm で読み込み、編集表示→保存送信内容を確認する。
 * 未変更では bpCompany/bpCompanyId を送らず（サーバー保持）、
 * （未設定）への変更だけが明示クリアとして両方 null を送る。
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const code = fs.readFileSync(
    path.join(ROOT, 'src/main/resources/static/js/modules/bp-availability.js'), 'utf8');

function parseOptions(html) {
    const options = [];
    const re = /<option value="([^"]*)"[^>]*>([^<]*)<\/option>/g;
    let m;
    while ((m = re.exec(html)) !== null) {
        options.push({ value: m[1], textContent: m[2] });
    }
    return options;
}

function createPage(bpa, companyOptions, extraRecords) {
    const state = {}; // selector -> { value, options, selected }
    const handlers = {};
    const putPayloads = [];
    const pendingOptionsSuccesses = [];

    function el(sel) {
        if (!state[sel]) {
            state[sel] = { value: '', options: [], selected: '' };
        }
        return state[sel];
    }
    // テンプレート初期状態: 所属BPは（未設定）のみ、ステータスは候補あり
    el('#frm-bpCompanyId').options = [{ value: '', textContent: '（未設定）' }];
    el('#frm-status').options = [{ value: '提案可能', textContent: '提案可能' }];
    el('#frm-status').selected = '提案可能';

    function chain(sel) {
        const s = el(sel);
        return {
            on(event, fn) { handlers[sel + '|' + event] = fn; return this; },
            val(v) {
                if (v === undefined) {
                    return sel.startsWith('#frm-bpCompanyId') || sel === '#frm-status'
                        ? s.selected : s.value;
                }
                if (sel === '#frm-bpCompanyId' || sel === '#frm-status') {
                    // ブラウザ/jQuery: 対応する option が無ければ未選択（null）になる
                    s.selected = s.options.some(o => String(o.value) === String(v))
                        ? String(v) : null;
                } else {
                    s.value = v;
                }
                return this;
            },
            text() { return this; },
            html() { return this; },
            addClass() { return this; },
            removeClass() { return this; },
            trigger() { return this; },
            prop() { return this; },
            empty() { s.options = []; s.selected = null; return this; },
            append(x) {
                if (typeof x === 'string') {
                    parseOptions(x).forEach(o => s.options.push(o));
                    if (s.selected == null && s.options.length) s.selected = s.options[0].value;
                } else if (x && typeof x === 'object') {
                    s.options.push({ value: String(x.value), textContent: x.textContent });
                }
                return this;
            },
            get length() {
                const m = sel.match(/^#frm-status option\[value="([^"]*)"\]$/);
                if (m) return el('#frm-status').options.some(o => o.value === m[1]) ? 1 : 0;
                return 1;
            }
        };
    }

    const $ = function (arg) {
        if (typeof arg === 'function') { arg(); return undefined; }
        if (arg === '#frm-bpCompanyId option:selected') {
            const s = el('#frm-bpCompanyId');
            const opt = s.options.find(o => String(o.value) === String(s.selected));
            return { text: () => (opt ? opt.textContent : '') };
        }
        return chain(arg);
    };
    $.ajax = function (opts) {
        if (opts.url === '/api/bp-availabilities/pending-count') {
            // #1205: 初期表示で確認待ち件数を取りに行く。0件なら帯は隠れたまま。
            opts.success({ code: 200, data: 0 });
            return;
        }
        if (opts.url === '/api/bp-availabilities/bp-company-options') {
            pendingOptionsSuccesses.push(() => opts.success({ code: 200, data: companyOptions }));
            return;
        }
        if (opts.method === 'PUT') {
            putPayloads.push(JSON.parse(opts.data));
            opts.success({ code: 200 });
            return;
        }
        const detailMatch = opts.url.match(/^\/api\/bp-availabilities\/(\d+)$/);
        if (detailMatch && !opts.method) {
            const record = (extraRecords || {})[detailMatch[1]] || bpa;
            opts.success({ code: 200, data: record });
            return;
        }
        if (opts.url === '/api/bp-availabilities') {
            opts.success({ code: 200, data: { records: [], total: 0, size: 10, current: 1 } });
            return;
        }
        if (opts.url === '/api/skill-tags') {
            opts.success({ code: 200, data: [{ id: 1, skillName: 'Java' }] });
            return;
        }
        throw new Error('未対応の ajax: ' + opts.url);
    };

    const sandbox = {
        console,
        URLSearchParams,
        document: {
            createElement: () => ({ value: '', textContent: '' }),
            getElementById: () => ({})
        },
        bootstrap: {
            Modal: class {
                show() {}
                static getInstance() { return { hide() {} }; }
            }
        },
        SES: {
            escapeHtml: (s) => String(s),
            autocomplete: { attach() {} },
            csrf: { header: () => ({}) },
            // 実装の i18n は既定文言（末尾の文字列）へ戻すため、ここでも同じ扱いにする
            i18n: {
                t: (key, ...args) => {
                    let msg = args.length && typeof args[args.length - 1] === 'string' ? args.pop() : key;
                    const params = Array.isArray(args[0]) ? args[0] : args;
                    params.forEach((v, i) => { msg = msg.split('{' + i + '}').join(String(v)); });
                    return msg;
                }
            }
        },
        Toast: { success() {}, error() {} },
        Swal: { fire: () => Promise.resolve({ isConfirmed: false }) },
        window: { location: { search: '' } },
        $,
        jQuery: $
    };
    sandbox.window.window = sandbox.window;
    vm.createContext(sandbox);
    vm.runInContext(code, sandbox);

    return {
        edit(id) { sandbox.window.editBpa(id == null ? bpa.id : id); },
        deliverOptions() {
            assert.ok(pendingOptionsSuccesses.length, '候補取得リクエストが発行されていること');
            pendingOptionsSuccesses.shift()();
        },
        deliverOptionsAt(index) {
            assert.ok(pendingOptionsSuccesses[index], '候補取得リクエストが発行されていること');
            pendingOptionsSuccesses.splice(index, 1)[0]();
        },
        formId() { return el('#frm-id').value; },
        selectValue() { return el('#frm-bpCompanyId').selected; },
        selectOptions() { return el('#frm-bpCompanyId').options; },
        setSelect(v) { chain('#frm-bpCompanyId').val(v); },
        statusOptions() { return el('#frm-status').options.map(o => o.value); },
        typeSkill(v) { chain('#frm-skillInput').val(v); },
        addSkill() { handlers['#btn-skill-add|click'](); },
        save() {
            handlers['#btn-save|click']();
            assert.strictEqual(putPayloads.length, 1, 'PUT が1回送信されること');
            return putPayloads[0];
        }
    };
}

const OPTIONS = [{ id: 9, name: '新BP株式会社' }];

// 1. 旧データ未変更: 旧名称が選択肢に残り、保存では所属BP項目を送らない
{
    const page = createPage(
        { id: 1, initialName: 'AB', bpCompany: '旧BP株式会社', bpCompanyId: null, status: '提案可能' },
        OPTIONS);
    page.edit();
    page.deliverOptions();
    assert.ok(page.selectOptions().some(o => o.textContent.includes('旧BP株式会社')),
        '旧名称の選択肢が表示されること');
    assert.notStrictEqual(page.selectValue(), '', '（未設定）表示にならないこと');
    const payload = page.save();
    assert.ok(!('bpCompany' in payload), '未変更では bpCompany を送らないこと');
    assert.ok(!('bpCompanyId' in payload), '未変更では bpCompanyId を送らないこと');
}

// 2. 旧データを明示的に（未設定）へ変更: クリアとして両方 null を送る
{
    const page = createPage(
        { id: 1, initialName: 'AB', bpCompany: '旧BP株式会社', bpCompanyId: null, status: '提案可能' },
        OPTIONS);
    page.edit();
    page.deliverOptions();
    page.setSelect('');
    const payload = page.save();
    assert.strictEqual(payload.bpCompanyId, null);
    assert.strictEqual(payload.bpCompany, null);
}

// 3. 旧データから候補の会社へ変更: IDと会社名を送る
{
    const page = createPage(
        { id: 1, initialName: 'AB', bpCompany: '旧BP株式会社', bpCompanyId: null, status: '提案可能' },
        OPTIONS);
    page.edit();
    page.deliverOptions();
    page.setSelect('9');
    const payload = page.save();
    assert.strictEqual(payload.bpCompanyId, 9);
    assert.strictEqual(payload.bpCompany, '新BP株式会社');
}

// 4. 候補に無い現在値（取引停止等）未変更: 選択肢に残り、保存では送らない
{
    const page = createPage(
        { id: 2, initialName: 'CD', bpCompany: '停止中BP株式会社', bpCompanyId: 5, status: '提案可能' },
        OPTIONS);
    page.edit();
    page.deliverOptions();
    assert.strictEqual(page.selectValue(), '5');
    const payload = page.save();
    assert.ok(!('bpCompany' in payload) && !('bpCompanyId' in payload),
        '未変更では所属BP項目を送らないこと');
}

// 5. 候補読込前に保存: （未設定）表示でも黙って消さない（項目を送らない）
{
    const page = createPage(
        { id: 1, initialName: 'AB', bpCompany: '旧BP株式会社', bpCompanyId: null, status: '提案可能' },
        OPTIONS);
    page.edit();
    const payload = page.save();
    assert.ok(!('bpCompany' in payload) && !('bpCompanyId' in payload),
        '候補読込前の保存では所属BP項目を送らないこと');
}

// 6. 所属未設定から会社を選択: IDと会社名を送る
{
    const page = createPage(
        { id: 3, initialName: 'EF', bpCompany: null, bpCompanyId: null, status: '提案可能' },
        OPTIONS);
    page.edit();
    page.deliverOptions();
    assert.strictEqual(page.selectValue(), '');
    page.setSelect('9');
    const payload = page.save();
    assert.strictEqual(payload.bpCompanyId, 9);
    assert.strictEqual(payload.bpCompany, '新BP株式会社');
}

// 7. 候補読込競合: 別レコードを開いた後に旧レコード向け候補応答が来ても上書きしない
{
    const page = createPage(
        { id: 1, initialName: 'AB', bpCompany: '旧BP株式会社', bpCompanyId: 5, status: '提案可能' },
        [{ id: 5, name: '旧BP株式会社' }, { id: 9, name: '新BP株式会社' }],
        { 2: { id: 2, initialName: 'CD', bpCompany: '新BP株式会社', bpCompanyId: 9, status: '提案可能' } });
    page.edit(1);
    page.edit(2);
    // 新レコード向け候補（2件目）を先に、旧レコード向け候補（1件目）を後に届ける
    page.deliverOptionsAt(1);
    assert.strictEqual(page.selectValue(), '9');
    page.deliverOptionsAt(0);
    assert.strictEqual(page.selectValue(), '9', '旧応答で選択が上書きされないこと');
    assert.strictEqual(String(page.formId()), '2');
    const payload = page.save();
    assert.ok(!('bpCompany' in payload) && !('bpCompanyId' in payload),
        '新レコードの未変更所属BPを送らないこと');
}

// 8. 編集で選べる状態は、今の状態とサーバーが許す遷移先だけ（#983）
{
    const expected = {
        '未確認': ['未確認'],
        '提案可能': ['提案可能', '失効'],
        '失効': ['失効', '提案可能'],
        '却下': ['却下', '未確認'],
        '要員化済': ['要員化済']
    };
    Object.keys(expected).forEach(status => {
        const page = createPage({ id: 1, initialName: 'AB', status: status }, OPTIONS);
        page.edit();
        assert.deepStrictEqual(page.statusOptions(), expected[status], status + ' の選択肢');
        assert.strictEqual(page.save().status, status);
    });
}

// 9. スキルは JSON を書かずに足せる。重複は足さず、触らなければ元の値のまま送る（#983）
{
    const page = createPage(
        { id: 1, initialName: 'AB', status: '提案可能', skillsJson: '["Java"]' }, OPTIONS);
    page.edit();
    page.typeSkill('AWS');
    page.addSkill();
    page.typeSkill('java');
    assert.strictEqual(page.save().skillsJson, '["Java","AWS"]');

    const legacy = createPage(
        { id: 1, initialName: 'AB', status: '提案可能', skillsJson: 'Java、AWS' }, OPTIONS);
    legacy.edit();
    assert.strictEqual(legacy.save().skillsJson, 'Java、AWS');

    const pending = createPage({ id: 1, initialName: 'AB', status: '提案可能' }, OPTIONS);
    pending.edit();
    pending.typeSkill('React');
    assert.strictEqual(pending.save().skillsJson, '["React"]', '追加を押し忘れても保存に含める');
}

console.log('bp-availability-legacy-company-test: OK');
