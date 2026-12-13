// #358: 要因内訳に変数名（openP0Deduction 等）、欠損データに英語コード
// （SLA, CSAT, INVOICE, QBR）をそのまま出さず表示名で出すことを実物のJSで確かめる。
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
const appended = [];
let ajaxOptions = null;
let swalOptions = null;
function element(selector) {
  const el = {
    on: (event, fn) => { handlers[selector + ':' + event] = fn; return el; },
    val: () => '',
    html: () => el,
    empty: () => el,
    append: (html) => { appended.push(html); return el; },
    text: () => el,
    prop: () => el,
    addClass: () => el,
    removeClass: () => el,
    modal: () => el,
    find: () => ({ text: () => '', length: 0 }),
  };
  return el;
}
const documentStub = {};
function $(arg) {
  if (arg === documentStub) return { ready: (fn) => fn() };
  if (arg && arg.__data) return { data: (name) => arg.__data[name] };
  return element(arg);
}
$.ajax = (opts) => {
  if (opts.url === '/api/customer-success/health') ajaxOptions = opts;
  else if (opts.success) opts.success({ code: 200, data: [] });
};
const sandbox = {
  console,
  document: documentStub,
  jQuery: $,
  $,
  Swal: { fire: (opts) => { swalOptions = opts; } },
  SES: { i18n: { t } },
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/customer-health.js', 'utf8'), sandbox);

const breakdown = {
  openP0Deduction: 30, openP1Deduction: 0, slaBreachDeduction: 10,
  slaBreachHistoricalUnknownCount: 2, csatDeduction: 5, arDeduction: 25, qbrDeduction: 10,
};
ajaxOptions.success({
  code: 200,
  data: [{
    customerId: 1, customerName: 'テスト顧客', healthScore: 20, healthStatus: 'CRITICAL',
    openCriticalIssuesCount: 1, slaBreachCount30d: 1, avgCsatScore: null, arOverdueFlag: true,
    missingInputs: ['SLA', 'SLA_BREACH_TIMESTAMP_HISTORICAL_UNKNOWN', 'CSAT', 'INVOICE', 'QBR'],
    factorsExplanation: '減点あり', factorBreakdown: breakdown,
  }],
});
const rowHtml = appended.join('');
for (const label of ['問い合わせ実績なし', '過去のSLA違反時刻不明', 'CSAT回答なし', '請求なし', '定例会記録なし']) {
  assert(rowHtml.includes(label), label + ' が欠損データに出ていない: ' + rowHtml);
}
assert(!rowHtml.includes('SLA_BREACH_TIMESTAMP_HISTORICAL_UNKNOWN'), rowHtml);
assert(!/SLA,|CSAT,|INVOICE/.test(rowHtml), rowHtml);

// 要因内訳ダイアログ: 変数名ではなく表示名と単位付きの値で出す。
const click = handlers['.btn-show-factors:click'];
assert(click, '要因内訳ボタンのハンドラが登録されていない');
click.call({ __data: {
  'customer-name': 'テスト顧客', score: 20, explanation: '減点あり', breakdown,
} });
assert(swalOptions, 'Swal.fire が呼ばれていない');
for (const text of ['未解決のP0障害による減点: 30点', 'SLA違反による減点: 10点',
  '過去のSLA違反（検知時刻不明）件数: 2件', 'CSAT評価による減点: 5点',
  '売掛金延滞による減点: 25点', '定例会未開催による減点: 10点']) {
  assert(swalOptions.html.includes(text), text + ' が内訳に出ていない: ' + swalOptions.html);
}
for (const name of Object.keys(breakdown)) {
  assert(!swalOptions.html.includes(name), name + ' がそのまま出ている: ' + swalOptions.html);
}
console.log('ok');
