// PR #1424 第3回レビュー中1: 候補者を見られないマネージャーが面談の予定を開いても
// 権限エラーのトーストが出ず、新しい参加者行に「候補者」が出ないこと。
// 既に候補者が入っている面談の編集行では候補者を残す。実物の common.js / interview.js を動かす。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

// --- 最小のDOM（interview.js が触る範囲だけ） ---
class El {
  constructor(tag) {
    this.tagName = String(tag).toUpperCase();
    this.children = [];
    this.options = [];
    this.dataset = {};
    this.style = {};
    this.listeners = {};
    this.checked = false;
    this.disabled = false;
    this.textContent = '';
    this.className = '';
    this._value = '';
    this._innerHTML = '';
    this.parentNode = null;
    const classes = new Set();
    this.classList = {
      add: (...names) => names.forEach(n => classes.add(n)),
      remove: (...names) => names.forEach(n => classes.delete(n)),
      toggle: (name, force) => {
        if (force === undefined) { classes.has(name) ? classes.delete(name) : classes.add(name); }
        else if (force) { classes.add(name); } else { classes.delete(name); }
      },
      contains: name => classes.has(name)
    };
    this._classes = classes;
  }
  get value() { return this._value; }
  set value(v) { this._value = v == null ? '' : String(v); }
  setAttribute(name, value) { this[name] = value; }
  addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
  click() {
    (this.listeners.click || []).forEach(fn =>
      fn({ currentTarget: this, preventDefault() {} }));
  }
  appendChild(child) {
    child.parentNode = this;
    this.children.push(child);
    if (this.tagName === 'SELECT' && child.tagName === 'OPTION') this.options.push(child);
    return child;
  }
  remove() {
    if (!this.parentNode) return;
    const parent = this.parentNode;
    parent.children = parent.children.filter(c => c !== this);
    parent.options = parent.options.filter(c => c !== this);
    this.parentNode = null;
  }
  descendants() {
    const out = [];
    this.children.forEach(c => { out.push(c); out.push(...c.descendants()); });
    return out;
  }
  matchesClass(cls) {
    return this.className.split(/\s+/).includes(cls) || this._classes.has(cls);
  }
  querySelectorAll(selector) {
    const all = this.descendants();
    if (selector.startsWith('.')) {
      const cls = selector.slice(1);
      return all.filter(el => el.matchesClass(cls));
    }
    if (selector === '[data-open]') return all.filter(el => el.dataset.open !== undefined);
    return [];
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
  parseOptions(html) {
    const options = [];
    const re = /<option value="([^"]*)"( selected)?>([^<]*)<\/option>/g;
    let m;
    while ((m = re.exec(html)) !== null) {
      const option = new El('option');
      option.value = m[1];
      option.textContent = m[3];
      option.parentNode = this;
      options.push(option);
      if (m[2]) this._value = m[1];
    }
    if (!this._value && options.length) this._value = options[0].value;
    return options;
  }
  set innerHTML(html) {
    this._innerHTML = html;
    this.children = [];
    this.options = [];
    if (this.tagName === 'SELECT') {
      this._value = '';
      this.options = this.parseOptions(html);
      return;
    }
    // 参加者行: 種別select・人select・氏名/メールinput・削除buttonを作る。
    if (html.includes('iv-participant-type')) {
      const typeSelect = new El('select');
      typeSelect.className = 'iv-participant-type';
      const typeHtml = html.match(/<select[^>]*iv-participant-type[^>]*>([\s\S]*?)<\/select>/)[1];
      typeSelect.options = typeSelect.parseOptions(typeHtml);
      const person = new El('select');
      person.className = 'iv-participant-person';
      const name = new El('input');
      name.className = 'iv-participant-name';
      const email = new El('input');
      email.className = 'iv-participant-email';
      const remove = new El('button');
      remove.className = 'iv-participant-remove';
      [typeSelect, person, name, email, remove].forEach(el => this.appendChild(el));
      return;
    }
    // 一覧の詳細ボタン。
    const open = html.match(/data-open="(\d+)"/);
    if (open) {
      const button = new El('button');
      button.dataset.open = open[1];
      this.appendChild(button);
    }
  }
  get innerHTML() { return this._innerHTML; }
}

const registry = new Map();
const SELECT_IDS = new Set(['iv-organizer', 'iv-filter-organizer', 'iv-subject-id',
  'iv-subject-type', 'iv-kind', 'iv-contract-form', 'iv-location-type', 'iv-mail-kind']);
function byId(id) {
  if (!registry.has(id)) {
    registry.set(id, new El(SELECT_IDS.has(id) ? 'select' : 'div'));
  }
  return registry.get(id);
}
let domReady = null;
const documentStub = {
  addEventListener(type, fn) { if (type === 'DOMContentLoaded') domReady = fn; },
  getElementById: byId,
  createElement: tag => new El(tag),
  querySelector: () => null,
  querySelectorAll(selector) {
    if (selector === '.iv-participant-row') return byId('iv-participants').children.slice();
    return [];
  },
  body: new El('body')
};

// --- fetch: 候補者の選択肢だけ403（マネージャー）、他は正常 ---
const fetched = [];
function response(status, body) {
  return {
    status, redirected: false, url: 'http://localhost/',
    headers: { get: name => (name === 'content-type' ? 'application/json' : null) },
    json: async () => body
  };
}
const ok = data => response(200, { code: 200, data });
async function fetchStub(url) {
  fetched.push(url);
  if (url.includes('/api/autocomplete/candidate-options')) {
    return response(403, { code: 403, message: 'アクセス権限がありません' });
  }
  if (url.includes('/api/autocomplete/assignable-users')) return ok([{ id: 11, realName: '担当者' }]);
  if (url.includes('/api/autocomplete/engineer-options')) return ok([{ id: 21, name: '要員A' }]);
  if (url.includes('/api/autocomplete/customer-contact-options')) return ok([{ id: 31, name: '顧客／担当' }]);
  if (url.includes('/api/interviews/subjects')) return ok([{ id: 5, name: '案件' }]);
  if (url.includes('/api/interviews/9/slots')) return ok([]);
  if (url.includes('/api/interviews/9/mail')) return ok([]);
  if (url.includes('/api/interviews/9')) {
    return ok({
      id: 9, subjectType: 'PROPOSAL', subjectId: 5, subjectName: '案件', roundNo: 1,
      organizerUserId: 11, kind: 'CLIENT_MEETING', expectedContractForm: 'UNDECIDED',
      workerRequested: false, startAt: '2026-12-27T10:00:00', endAt: '2026-12-27T11:00:00',
      locationType: 'ONSITE', locationText: '', meetingUrl: '', internalMemo: '',
      resultMemo: '', status: 'ADJUSTING', version: 1, warnings: [],
      participants: [{ participantType: 'CANDIDATE', participantId: 41, displayName: '候補者A', email: null }]
    });
  }
  if (url.includes('/api/interviews')) {
    return ok({
      total: 1,
      records: [{
        id: 9, startAt: '2026-12-27T10:00:00', kind: 'CLIENT_MEETING', subjectName: '案件',
        subjectType: 'PROPOSAL', participants: [{ displayName: '候補者A' }],
        organizerName: '', locationText: '', status: 'ADJUSTING'
      }]
    });
  }
  return ok([]);
}

const sandbox = {
  console, URL, URLSearchParams, setTimeout, clearTimeout, setImmediate,
  fetch: fetchStub,
  document: documentStub,
  $: () => {},
  location: { search: '', pathname: '/interview/list', hash: '' },
  history: { replaceState() {} },
  navigator: { clipboard: { writeText: async () => {} } },
  bootstrap: { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } },
  Swal: { fire: async () => ({ isConfirmed: true }) },
  SES_MESSAGES: { 'error.http.403': 'アクセス権限がありません' }
};
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/common.js', 'utf8'), sandbox);
const SES = sandbox.SES;
assert(SES && SES.api, 'SES.api missing');
let toastErrors = 0;
SES.toast.error = () => { toastErrors++; };
if (sandbox.Toast) sandbox.Toast.error = SES.toast.error;

vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/interview.js', 'utf8'), sandbox);
assert(domReady, 'DOMContentLoaded handler missing');

const flush = async () => {
  for (let i = 0; i < 5; i++) await new Promise(resolve => setImmediate(resolve));
};
const typeValues = row =>
  row.querySelector('.iv-participant-type').options.map(o => o.value);

(async () => {
  domReady();
  await flush();
  // #1467: 候補者メニューを持たない人では読みに行かない（403を出さない）。
  assert(!fetched.some(u => u.includes('/api/autocomplete/candidate-options')),
    'candidate-options must not be fetched without the candidate menu');
  assert.strictEqual(toastErrors, 0,
    'manager opening the interview screen must not see a forbidden toast');

  // 新しい参加者行には候補者が出ない。
  byId('btn-add-participant').click();
  const newRow = byId('iv-participants').children.at(-1);
  assert.deepStrictEqual(typeValues(newRow),
    ['USER', 'ENGINEER', 'CUSTOMER_CONTACT', 'OTHER']);

  // 既に候補者が入っている面談を開くと、その行では候補者が残る。
  const openButton = byId('interview-body').querySelector('[data-open]');
  assert(openButton, 'detail button missing');
  openButton.click();
  await flush();
  assert.strictEqual(toastErrors, 0, 'opening the detail must not toast either');
  const existingRow = byId('iv-participants').children[0];
  assert(typeValues(existingRow).includes('CANDIDATE'),
    'existing candidate participant must keep the CANDIDATE type');
  assert.strictEqual(existingRow.querySelector('.iv-participant-type').value, 'CANDIDATE');
  assert.strictEqual(existingRow.querySelector('.iv-participant-person').value, '41');

  // 編集画面で足した新しい行には候補者が出ない（既存行はそのまま）。
  byId('btn-add-participant').click();
  const addedRow = byId('iv-participants').children.at(-1);
  assert(!typeValues(addedRow).includes('CANDIDATE'),
    'new row in the edit form must not offer CANDIDATE');
  assert(typeValues(existingRow).includes('CANDIDATE'),
    'existing row must still keep CANDIDATE after adding a row');

  console.log('interview-manager-participant-options-test ok');
})().catch(e => { console.error(e); process.exit(1); });
