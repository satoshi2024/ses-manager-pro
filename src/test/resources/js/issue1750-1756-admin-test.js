/*
 * #1752〜#1756: 管理者テストで見つかった画面の不具合を、実物のモジュールで確かめる。
 * 実行: node src/test/resources/js/issue1750-1756-admin-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const read = file => fs.readFileSync(path.join(ROOT, file), 'utf8');
const tick = () => new Promise(resolve => setImmediate(resolve));

/** セレクタごとに値を持つ最小の jQuery。使っていない操作は自分を返すだけにする。 */
function page(name, overrides) {
    const state = {};
    const ready = [];
    const handlers = {};
    const requests = [];
    const el = selector => state[selector] || (state[selector] = { value: '', text: '', html: '', props: {}, children: [] });
    const wrap = (selector, s) => new Proxy({}, {
        get(_, key) {
            const self = wrap(selector, s);
            switch (key) {
            case '__state': return s;
            case 'length': return 1;
            case 'then': return undefined;
            case 'val': return v => { if (v === undefined) return s.value; selector.split(', ').forEach(one => { (one === selector ? s : el(one)).value = v == null ? '' : v; }); return self; };
            case 'text': return v => { if (v === undefined) return s.text; s.text = String(v); return self; };
            case 'html': return v => { if (v === undefined) return selector === '<div>' ? s.text.replace(/</g, '&lt;') : s.html; s.html = String(v); return self; };
            case 'prop': return (k, v) => { if (v === undefined) return s.props[k]; s.props[k] = v; return self; };
            case 'attr': return (k, v) => (v === undefined ? undefined : self);
            case 'is': case 'hasClass': return () => false;
            case 'empty': return () => { s.children = []; s.html = ''; return self; };
            case 'append': return x => { s.children.push(x && x.__state ? x.__state : x); return self; };
            case 'on': return (event, a, b) => { handlers[selector + '|' + event] = b || a; return self; };
            case 'ready': return fn => { ready.push(fn); return self; };
            case 'data': return () => undefined;
            case 'each': return cb => { ((overrides.lists || {})[selector] || []).forEach(x => cb.call(x)); return self; };
            case Symbol.toPrimitive: return () => selector;
            default: return () => self;
            }
        }
    });
    const $ = arg => {
        if (typeof arg === 'function') { ready.push(arg); return undefined; }
        if (arg && arg.cell) return arg;
        if (arg === '<option>') return wrap(arg, { value: '', text: '', html: '', props: {}, children: [] });
        return wrap(String(arg), el(String(arg)));
    };
    const answer = options => {
        requests.push(options);
        const key = (options.method || options.type || 'GET') + ' ' + options.url;
        const found = (overrides.responses || {})[key];
        const ok = !found || found.code === 200;
        const body = found || { code: 200, data: [] };
        if (ok && options.success) options.success(body);
        if (!ok && options.error) options.error({ status: body.code, responseJSON: body });
        const promise = {
            done(cb) { if (ok) cb(body); return promise; },
            fail(cb) { if (!ok) cb({ status: body.code, responseJSON: body }); return promise; },
            always(cb) { cb(); return promise; },
            then(a, b) { const r = ok ? a && a(body) : b && b({ responseJSON: body }); return r && r.then ? r : promise; }
        };
        return promise;
    };
    $.ajax = answer;
    $.get = (url, data) => answer({ url, data });
    $.Deferred = () => ({ resolve: () => ({ then: cb => cb && cb() }) });
    const dialogs = [];
    const toasts = [];
    const sandbox = {
        console, URLSearchParams, $, jQuery: $, setTimeout, CSS: { escape: v => v },
        document: {
            getElementById: id => overrides.elements && overrides.elements[id] || null,
            cookie: '', createElement: () => ({}), querySelector: () => null, querySelectorAll: () => [], addEventListener() {}
        },
        location: { search: '', href: '' },
        bootstrap: { Modal: Object.assign(function () { return { show() {}, hide() {} }; },
            { getOrCreateInstance: () => ({ show() {}, hide() {} }), getInstance: () => ({ hide() {} }) }) },
        Swal: { fire: options => { dialogs.push(options); return Promise.resolve({ isConfirmed: true }); } },
        Toast: { success: m => toasts.push(['success', m]), error: m => toasts.push(['error', m]), warning() {} },
        escapeHtml: v => String(v == null ? '' : v), getCsrfToken: () => 'token',
        SES: {
            escapeHtml: v => String(v == null ? '' : v).replace(/</g, '&lt;'),
            i18n: { t: (key, fallback) => (typeof fallback === 'string' ? fallback : key), e: (_, v) => v },
            util: { consumeNewActionParam: () => false, getLocalDateString: () => '2027-01-01' },
            csrf: { header: () => ({}) }, menu: { can: () => false }, autocomplete: { attach() {} }
        }
    };
    sandbox.window = sandbox;
    vm.createContext(sandbox);
    vm.runInContext(read('src/main/resources/static/js/modules/' + name), sandbox);
    return { el, ready, handlers, requests, dialogs, toasts, sandbox, run: code => vm.runInContext(code, sandbox) };
}

/** サーバーの遷移表（Map.of("A", Set.of("B", …))）を読む。 */
function serverTable(file, constant) {
    const java = read(file);
    const block = java.slice(java.indexOf(' ' + constant + ' = Map.of('));
    const table = {};
    block.slice(0, block.indexOf(');')).replace(/"([^"]+)",\s*Set\.of\(([^)]*)\)/g, (_, from, to) => {
        table[from] = (to.match(/"([^"]+)"/g) || []).map(v => v.slice(1, -1));
    });
    return table;
}
const sorted = list => Array.from(list).sort();

(async () => {
    // ---- #1752 商機: 見込からも失注を選べ、画面の外の列へ横送りできる
    const crm = page('crm-opportunities.js', {});
    const stages = crm.run('OPPORTUNITY_NEXT_STAGES');
    const server = serverTable('src/main/java/com/ses/service/impl/OpportunityServiceImpl.java', 'ALLOWED_TRANSITIONS');
    assert.strictEqual(Object.keys(server).length, 7);
    Object.keys(server).forEach(from => server[from].forEach(to =>
        assert.ok(stages[from].includes(to), `${from}→${to} を画面でも選べる`)));
    assert.ok(stages['見込'].includes('失注'));
    crm.sandbox.innerWidth = 1000;
    const step = crm.run('opportunityAutoScrollStep');
    assert.ok(step({ left: 200, right: 1900 }, 980) > 0, '画面の右端へ近づけると右へ送る');
    assert.ok(step({ left: 200, right: 1900 }, 210) < 0, '左端へ近づけると左へ送る');
    assert.strictEqual(step({ left: 200, right: 1900 }, 600), 0, '真ん中では動かさない');
    assert.strictEqual(step({ left: 0, right: 100 }, 90), 0, '狭すぎる盤面では動かさない');

    // ---- #1754 提案: 全部の状態を出し、選べないものは押せない
    const kanban = page('proposal-kanban.js', { elements: { proposalModal: {} },
        responses: { 'DELETE /api/proposals/7': { code: 400, message: '契約が 1 件あります' } } });
    const proposalServer = serverTable('src/main/java/com/ses/service/impl/ProposalServiceImpl.java', 'ALLOWED');
    const proposalScreen = kanban.run('PROPOSAL_STATUS_TRANSITIONS');
    assert.deepStrictEqual(sorted(Object.keys(proposalScreen)), sorted(Object.keys(proposalServer)));
    Object.keys(proposalServer).forEach(from =>
        assert.deepStrictEqual(sorted(proposalScreen[from]), sorted(proposalServer[from]), from));
    const choices = status => {
        kanban.run(`renderProposalStatusOptions('${status}', true)`);
        return kanban.el('#prop-status').children;
    };
    const first = choices('一次面接');
    assert.strictEqual(first.length, 6, '全部の状態が見える');
    assert.deepStrictEqual(first.filter(o => o.props.disabled).map(o => o.value), ['成約']);
    assert.ok(!first.find(o => o.value === '書類選考中').props.disabled, '前の段階へ戻せる');
    assert.strictEqual(kanban.el('#prop-status-help').text, 'proposal.status.help.edit');
    assert.strictEqual(kanban.el('#btn-delete-proposal').props.hidden, true);
    choices('見送り');
    assert.strictEqual(kanban.el('#prop-status').props.disabled, true);
    assert.strictEqual(kanban.el('#prop-status-help').text, 'proposal.status.help.closed');

    // ---- #1753 提案の削除: 見送りだけに出し、断られた時は成功と言わない
    assert.strictEqual(kanban.el('#btn-delete-proposal').props.hidden, false);
    kanban.el('#prop-id').value = '7';
    kanban.run('deleteProposal()');
    await tick();
    assert.strictEqual(kanban.requests.filter(r => r.method === 'DELETE').length, 1);
    assert.deepStrictEqual(kanban.toasts, [['error', '契約が 1 件あります']]);

    // ---- #1753 BP会社の削除: 断られた理由を窓に出し、消せた時だけ一覧へ戻る
    const reason = { code: 400, message: '注文書 2 件' };
    const company = page('bp-company.js', { responses: { 'DELETE /api/bp-companies/9': reason } });
    company.el('#bpCompanyId').value = '9';
    company.run('deleteBpCompany()');
    await tick();
    assert.strictEqual(company.dialogs.length, 2);
    assert.strictEqual(company.dialogs[1].text, '注文書 2 件');
    assert.strictEqual(company.sandbox.location.href, '');
    reason.code = 200;
    company.run('deleteBpCompany()');
    await tick();
    assert.strictEqual(company.sandbox.location.href, '/bp-company');

    // ---- #1755 外部要員: 手で入力して新規登録する
    const bpa = page('bp-availability.js', { elements: { bpaModal: {} }, responses: {
        'GET /api/bp-availabilities/3': { code: 200, data: { id: 3, initialName: 'A.B', status: '提案可能', version: 4 } },
        'GET /api/bp-availabilities': { code: 200, data: { records: [], total: 0 } } } });
    bpa.ready.forEach(fn => fn());
    bpa.sandbox.editBpa(3);
    assert.strictEqual(bpa.el('#btn-delete').props.hidden, false);
    bpa.handlers['#btn-new|click']();
    assert.strictEqual(bpa.el('#frm-initialName').value, '', '前に開いた人の値を残さない');
    assert.strictEqual(bpa.el('#btn-delete').props.hidden, true);
    bpa.el('#frm-initialName').value = 'T.K';
    bpa.el('#frm-unitPrice').value = '600000';
    bpa.handlers['#btn-save|click']();
    const post = bpa.requests.find(r => r.method === 'POST');
    assert.strictEqual(post.url, '/api/bp-availabilities');
    const sent = JSON.parse(post.data);
    assert.strictEqual(sent.initialName, 'T.K');
    assert.strictEqual(sent.unitPrice, 600000);
    assert.strictEqual(sent.version, null, '前に開いた人の版を送らない');

    // ---- #1756 組織一覧: 法人の欄に名前を出す
    const units = [{ id: 1, code: 'HQ', name: '本社', type: '法人', legalEntityId: 1, status: '有効' },
        { id: 2, code: 'X', name: '別会社の部', type: '部', parentId: 1, legalEntityId: 2, status: '有効' }];
    const cell = { cell: true, shown: '本社', attr: () => '1', text(v) { this.shown = v; } };
    const org = page('organization.js', { lists: { '[data-legal-entity-name]': [cell] }, responses: {
        'GET /api/organizations': { code: 200, data: units },
        'GET /api/autocomplete/legal-entities': { code: 200, data: [{ id: 1, name: '株式会社試験' }] } } });
    org.ready.forEach(fn => fn());
    const html = org.el('#organizationTableBody').html;
    assert.ok(/data-legal-entity-name="1">本社<\/span> <span[^>]*>\(1\)/.test(html), html);
    assert.ok(/data-legal-entity-name="2">organization.legalEntity.unnamed<\/span> <span[^>]*>\(2\)/.test(html), html);
    assert.strictEqual(cell.shown, '株式会社試験', '正式名称が取れたら正式名称を出す');

    console.log('issue1750-1756-admin-test: OK');
})().catch(error => { console.error(error); process.exit(1); });
