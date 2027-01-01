'use strict';
// #1732/#1733/#1734/#1735: 実ファイルを読み込み、小さな jQuery の代わりで動きを確かめる。
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const root = path.resolve(__dirname, '../../../main/resources/static/js/modules');

function fakePage() {
    const nodes = {};
    const ready = [];
    function node(key) {
        if (nodes[key]) return nodes[key];
        const n = { key, value: '', props: {}, attrs: {}, classes: new Set(), handlers: {}, content: '', length: 1 };
        Object.assign(n, {
            val(v) { if (v === undefined) return n.value; n.value = v; return n; },
            prop(k, v) { if (v === undefined) return n.props[k]; n.props[k] = v; return n; },
            attr(k, v) { if (v === undefined) return n.attrs[k]; n.attrs[k] = v; return n; },
            html(v) { if (v === undefined) return n.content; n.content = v; return n; },
            text(v) { if (v === undefined) return n.content; n.content = v; return n; },
            toggleClass(c, on) { if (on) n.classes.add(c); else n.classes.delete(c); return n; },
            on(type, a, b) { const fn = b || a; (n.handlers[type] = n.handlers[type] || []).push(fn); return n; },
            trigger(type) { (n.handlers[type] || []).forEach(fn => fn.call({ value: n.value }, { preventDefault() {} })); return n; },
            click(fn) { return fn ? n.on('click', fn) : n.trigger('click'); },
            ready(fn) { ready.push(fn); return n; }
        });
        ['append', 'empty', 'find', 'each', 'closest', 'addClass', 'removeClass', 'remove', 'children', 'data', 'submit', 'show', 'hide']
            .forEach(name => { n[name] = n[name] || (() => n); });
        nodes[key] = n;
        return n;
    }
    const $ = key => { if (typeof key === 'function') { ready.push(key); return node('fn'); } return node(typeof key === 'string' ? key : 'document'); };
    return { $, node, ready, nodes };
}

function context(page, extra) {
    const errors = [];
    const ses = {
        escapeHtml: v => String(v == null ? '' : v),
        i18n: { t: key => key, e: (a, b) => b },
        toast: { error: m => errors.push(m), success() {}, warning: m => errors.push(m) }
    };
    return Object.assign(vm.createContext({
        console, $: page.$, jQuery: page.$, SES: ses, Toast: ses.toast, URLSearchParams,
        document: { getElementById: () => null, querySelectorAll: () => [], addEventListener() {} },
        window: {}, location: { search: '' }, navigator: {}, setTimeout, clearTimeout, errors
    }), extra || {});
}
const load = (ctx, file) => vm.runInContext(fs.readFileSync(path.join(root, file), 'utf8'), ctx, { filename: file });

// #1732 片方を選ぶともう片方が外れ、選ぶまで・実行中は押せない
(function matching() {
    const page = fakePage();
    const sent = [];
    page.$.get = () => ({ fail() { return this; } });
    page.$.ajax = o => { sent.push(o); return { done() { return this; }, fail() { return this; }, always() { return this; } }; };
    const ctx = context(page);
    ctx.SES.api = { get: () => new Promise(() => {}), post: () => new Promise(() => {}) };
    page.$.post = page.$.ajax;
    load(ctx, 'ai.js');
    page.ready.forEach(fn => fn());
    const button = page.node('#runMatchingBtn'), eng = page.node('#matchEngineer'), proj = page.node('#matchProject');
    assert.strictEqual(button.props.disabled, true, '対象を選ぶまで押せない');
    eng.val('1').trigger('change');
    assert.strictEqual(button.props.disabled, false);
    proj.val('7').trigger('change');
    assert.strictEqual(eng.val(), '', '案件を選んだら要員は外れる');
    page.node('#matchingResults').html('前の結果');
    button.click();
    assert.ok(page.node('#matchingResults').html().includes('ai.matching.running'), '前の結果を消して実行中を出す');
    assert.strictEqual(button.props.disabled, true, '実行中は押せない');
})();

// #1734 要員の変数は差し込み、残った変数は知らせてコピーを出さない
(function draft() {
    const page = fakePage();
    page.$.get = () => ({ fail() { return this; } });
    const ctx = context(page);
    load(ctx, 'ai-matching.js');
    vm.runInContext(`var detailEngineer = { fullNameKana: 'テスト', experienceYears: 0, expectedUnitPrice: 650000, availableDate: '2027-02-01' };
        currentEngineerName = '架空 太郎'; currentEngineerSkills = [{ skillName: 'Java' }, { skillName: 'AWS' }];
        var shown = ''; appendUserMessage = () => {}; appendAiLoading = () => 'x';
        replaceAiLoadingWithMessage = (id, html) => { shown = html; };`, ctx);
    assert.strictEqual(vm.runInContext(
        "fillTemplate('{engineer_initial}/{{engineer_name}}/{engineerName}/{要員名}/{main_skill}/{main_skills}/{experience_years}/{expected_price}/{available_date}')", ctx),
        'テ./架空 太郎/架空 太郎/架空 太郎/Java/Java、AWS/0/65/2027年2月1日');
    page.node('#chat-template-select').val('1');
    vm.runInContext("loadedTemplates = [{ id: 1, bodyTemplate: '{engineer_name} {customer_name} {gender}' }]; generateEmailDraft();", ctx);
    let shown = vm.runInContext('shown', ctx);
    assert.ok(shown.includes('{customer_name}, {gender}'), '残った項目を知らせる');
    assert.ok(shown.includes('/proposal/kanban') && !shown.includes('copyDraftToClipboard'), '未完成ならコピーを出さない');
    vm.runInContext("loadedTemplates = [{ id: 1, bodyTemplate: '{engineer_name}' }]; generateEmailDraft();", ctx);
    shown = vm.runInContext('shown', ctx);
    assert.ok(shown.includes('copyDraftToClipboard') && !shown.includes('ai.msg.draftMissing'));
})();

// #1735 渡し方を選んで確認してから作る。取り消したら送らない
(async function hiring() {
    const page = fakePage();
    const sent = [];
    page.$.ajax = o => sent.push(o);
    const ctx = context(page);
    ctx.window.SES = ctx.SES;
    ctx.Swal = { fire: () => Promise.resolve(ctx.answer) };
    load(ctx, 'engineer-dispatch-employment.js');
    const generate = ctx.window.generateHiringTreatmentStatement;
    ctx.answer = { isConfirmed: false };
    generate(); await new Promise(r => setImmediate(r));
    assert.strictEqual(sent.filter(o => /generate/.test(o.url)).length, 0, '取り消したら送らない');
    ctx.answer = { isConfirmed: true, value: 'PAPER' };
    generate(); await new Promise(r => setImmediate(r));
    const request = sent.filter(o => /generate/.test(o.url));
    assert.strictEqual(request.length, 1);
    assert.strictEqual(JSON.parse(request[0].data).deliveryMethod, 'PAPER');
    console.log('issue1731-1735 OK');
})().catch(e => { console.error(e); process.exit(1); });

// #1733 JSON読込の誤りを黙って捨てない
(function approvalJson() {
    const src = fs.readFileSync(path.join(root, 'approval-routes.js'), 'utf8');
    assert.ok(/f\[0\]\.reset\(\); loadApprovalDelegations\(\);/.test(src), '代理の登録後に一覧を読み直す');
    const body = /#approvalStepLoadJson'\)\.on\('click', function \(\) \{([\s\S]*?)\n    \}\);/.exec(src);
    assert.ok(body, 'JSON読込の処理が見つからない');
    const run = raw => {
        const page = fakePage(); const ctx = context(page); let rows = null;
        page.node('#approvalRouteForm [name=steps]').val(raw);
        ctx.setApprovalStepBuilderRows = v => { rows = v; };
        ctx.routeJson = v => { try { return JSON.parse(v); } catch (e) { ctx.errors.push('json'); return null; } };
        vm.runInContext('(function () {' + body[1] + '})()', ctx);
        return { errors: ctx.errors, rows };
    };
    ['', '{', '{}', '[]', 'null', '5'].forEach(raw => {
        const r = run(raw);
        assert.strictEqual(r.errors.length, 1, JSON.stringify(raw) + ' は1回だけ知らせる');
        assert.strictEqual(r.rows, null);
    });
    assert.strictEqual(run('[{"a":1}]').rows.length, 1);
})();
