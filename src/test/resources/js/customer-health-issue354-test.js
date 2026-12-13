// #354: 登録した定例会(QBR)記録を一覧・詳細・編集・削除できることを実物のJSで確かめる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const messages = {};
for (const line of fs.readFileSync('src/main/resources/messages.properties', 'utf8').split(/\r?\n/)) {
  const i = line.indexOf('=');
  if (i > 0 && !line.startsWith('#')) messages[line.slice(0, i)] = line.slice(i + 1);
}
function t(key, ...args) {
  let value = messages[key] || key;
  args.forEach((arg, i) => { value = value.replace('{' + i + '}', String(arg)); });
  return value;
}

const handlers = {};
const ajaxCalls = [];
const shownModals = [];
const record = {
  id: 5, customerId: 353, customerName: '架空虹ヶ丘印刷株式会社',
  meetingDate: '2026-12-10', title: 'QA9-定例会テスト', attendees: 'QA9-参加者',
  agenda: '議題', minutes: '議事録の本文', actionItems: '次のアクション',
  createdByName: '管理者', createdAt: '2026-12-10T10:00:00',
};
const elements = {};
function element(selector) {
  if (!elements[selector]) {
    const el = {
      _val: '', _html: '', _text: '',
      0: { reset: () => {} },
      on: (event, fn) => { handlers[selector + ':' + event] = fn; return el; },
      val: function (v) {
        if (v === undefined) return el._val;
        el._val = v;
        return el;
      },
      html: function (v) {
        if (v === undefined) return el._html;
        el._html = v;
        return el;
      },
      text: function (v) {
        if (v === undefined) return el._text;
        el._text = v;
        return el;
      },
      empty: () => { el._html = ''; return el; },
      append: (html) => { el._html += html; return el; },
      prop: () => el,
      addClass: () => el,
      removeClass: () => el,
      modal: () => el,
      find: () => ({ text: () => '' }),
    };
    elements[selector] = el;
  }
  return elements[selector];
}
const documentStub = {
  getElementById: (id) => ({ id, scrollIntoView: () => {} }),
};
function $(arg) {
  if (arg === documentStub) return { ready: (fn) => fn() };
  if (arg && arg.__data) return { data: (name) => arg.__data[name] };
  return element(arg);
}
$.ajax = (opts) => {
  ajaxCalls.push(opts);
  if (opts.url === '/api/customer-success/health') {
    opts.success({ code: 200, data: [{
      customerId: 353, customerName: '架空虹ヶ丘印刷株式会社', healthScore: 90,
      healthStatus: 'HEALTHY', openCriticalIssuesCount: 0, slaBreachCount30d: 0,
      avgCsatScore: null, arOverdueFlag: false, missingInputs: [],
      factorsExplanation: '', factorBreakdown: {},
    }] });
  } else if (opts.url === '/api/customer-success/qbrs' && opts.type === 'GET') {
    opts.success({ code: 200, data: { records: [record], total: 1, current: 1, size: 10 } });
  } else if (opts.url === '/api/customer-success/qbrs/5' && opts.type === 'GET') {
    opts.success({ code: 200, data: record });
  } else {
    opts.success({ code: 200, data: null });
  }
};
const sandbox = {
  console,
  document: documentStub,
  jQuery: $,
  $,
  bootstrap: { Modal: { getOrCreateInstance: (el) => ({ show: () => shownModals.push(el.id) }) } },
  Swal: { fire: () => Promise.resolve({ isConfirmed: true }) },
  SES: { i18n: { t } },
};
sandbox.window = sandbox;
sandbox.window.Toast = { success: () => {} };
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/customer-health.js', 'utf8'), sandbox);

// 一覧: 開催日・顧客名・タイトル・参加者と詳細/編集/削除ボタンが出る。
const listHtml = elements['#qbrTableBody']._html;
for (const text of ['2026-12-10', '架空虹ヶ丘印刷株式会社', 'QA9-定例会テスト', 'QA9-参加者',
  'btn-qbr-detail', 'btn-qbr-edit', 'btn-qbr-delete']) {
  assert(listHtml.includes(text), text + ' が一覧に出ていない: ' + listHtml);
}

// 詳細: 議事録・ネクストアクションまで読める。
handlers['.btn-qbr-detail:click'].call({ __data: { 'qbr-id': 5 } });
assert(elements['#qbrDetailBody']._html.includes('議事録の本文'), elements['#qbrDetailBody']._html);
assert(elements['#qbrDetailBody']._html.includes('次のアクション'), elements['#qbrDetailBody']._html);
assert(shownModals.includes('qbrDetailModal'), shownModals.join(','));

// 編集: 現在値がフォームに入り、保存は PUT になる。
handlers['.btn-qbr-edit:click'].call({ __data: { 'qbr-id': 5 } });
assert.strictEqual(String(elements['#qbrId']._val), '5');
assert.strictEqual(elements['#qbrTitle']._val, 'QA9-定例会テスト');
assert.strictEqual(elements['#qbrMinutes']._val, '議事録の本文');
assert.strictEqual(elements['#qbrModalTitle']._text, '定例会(QBR)記録の編集');
elements['#qbrTitle']._val = '修正後のタイトル';
handlers['#qbrForm:submit']({ preventDefault: () => {} });
const put = ajaxCalls.find((c) => c.type === 'PUT');
assert(put && put.url === '/api/customer-success/qbrs/5', JSON.stringify(ajaxCalls.map((c) => c.type + ' ' + c.url)));
assert.strictEqual(JSON.parse(put.data).title, '修正後のタイトル');

// 削除: 確認後に DELETE する。
handlers['.btn-qbr-delete:click'].call({ __data: { 'qbr-id': 5, 'qbr-title': 'QA9-定例会テスト' } });
setImmediate(() => {
  const del = ajaxCalls.find((c) => c.type === 'DELETE');
  assert(del && del.url === '/api/customer-success/qbrs/5', 'DELETE が呼ばれていない');
  console.log('ok');
});
