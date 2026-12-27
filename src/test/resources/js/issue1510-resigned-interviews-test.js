// #1510: 退社の完了の前に残っている面談を知らせ、面談の一覧と詳細に退社済みの印を出す。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const elements = {};
const el = id => elements[id] || (elements[id] = {
  innerHTML: '', textContent: '', style: {}, dataset: {}, hidden: undefined,
  classList: { toggle(name, force) { if (name === 'd-none') elements[id].hidden = force; }, add() {}, remove() {} },
  querySelectorAll: () => [], addEventListener() {}
});
const i18n = { t: (key, args) => key + (Array.isArray(args) ? JSON.stringify(args) : '') };
const escapeHtml = s => String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;');
const source = name => fs.readFileSync('src/main/resources/static/js/modules/' + name, 'utf8');

async function lifecycle() {
  let canOpenInterviews = true;
  let gate = { passed: true, items: [], remainingInterviewCount: 2, resignationDate: '2026-10-31' };
  const posted = [];
  let dialog = null;
  const box = {
    console, setTimeout, bootstrap: {}, $: () => ({ ready() {} }),
    document: { getElementById: el, addEventListener() {}, querySelectorAll: () => [] },
    SES: { i18n, escapeHtml, menu: { can: key => key === 'interview' && canOpenInterviews },
      toast: { success() {} },
      api: { get: async () => gate, post: async url => { posted.push(url); } } },
    Swal: { fire: options => { dialog = options; return Promise.resolve({ isConfirmed: true }); } }
  };
  box.window = box;
  vm.createContext(box);
  vm.runInContext(source('lifecycle.js'), box);
  const page = box.SES.lifecycle;
  page.currentCaseId = 7;
  page.loadDetail = async () => {};
  el('resignationGateCard').style.display = 'block';
  const settle = () => new Promise(resolve => setTimeout(resolve, 0));

  await page.checkGate();
  const notice = elements.gateRemainingInterviews;
  assert(notice.innerHTML.includes('lifecycle.gate.remainingInterviews["2026-10-31",2]'), notice.innerHTML);
  assert(notice.innerHTML.includes('href="/interview"'));
  assert.strictEqual(notice.hidden, false);

  // 面談の画面を開けない人には件数だけを出す
  canOpenInterviews = false;
  await page.checkGate();
  assert(notice.innerHTML.includes(',2]') && !notice.innerHTML.includes('href'), notice.innerHTML);

  // 確認には直前に数え直した件数を出し、残っていても完了できる
  gate = { ...gate, remainingInterviewCount: 3 };
  await page.completeCase();
  assert(dialog.text.includes('["2026-10-31",3]') && dialog.text.includes('lifecycle.completeCase.text'), dialog.text);
  await settle();
  assert.deepStrictEqual(posted, ['/api/lifecycle/cases/7/complete']);

  // 残っていなければ何も出さない
  gate = { ...gate, remainingInterviewCount: 0 };
  await page.completeCase();
  assert.strictEqual(notice.hidden, true);
  assert.strictEqual(dialog.text, 'lifecycle.completeCase.text');

  // 退社以外の案件では数えない
  el('resignationGateCard').style.display = 'none';
  gate = { ...gate, remainingInterviewCount: 9 };
  await page.completeCase();
  assert.strictEqual(dialog.text, 'lifecycle.completeCase.text');
}

function interview() {
  const box = { console, window: {}, document: { getElementById: el, addEventListener() {}, querySelectorAll: () => [] },
    SES: { i18n, escapeHtml, util: {} } };
  vm.createContext(box);
  const code = source('interview.js');
  const end = code.lastIndexOf('})();');
  vm.runInContext(code.slice(0, end) + 'window.page = { render, showResigned };' + code.slice(end), box);
  const { render, showResigned } = box.window.page;
  const base = { id: 1, startAt: '2026-11-02T10:00:00', kind: 'ONE_ON_ONE', subjectType: 'ONE_ON_ONE', status: 'CONFIRMED' };

  const resigned = { ...base, subjectName: '架空<一郎', subjectResignedAt: '2026-10-31',
    participants: [{ displayName: '架空一郎', resignedAt: '2026-10-31' }, { displayName: '主催者', resignedAt: null }] };
  render([resigned]);
  let html = elements['interview-body'].innerHTML;
  assert.strictEqual(html.split('engineer.resigned.badge["2026-10-31"]').length - 1, 2, html);
  assert(html.includes('架空&lt;一郎'));
  showResigned(resigned);
  assert.strictEqual(elements['iv-resigned'].textContent, 'interview.resigned.notice["架空一郎（2026-10-31）"]');
  assert.strictEqual(elements['iv-resigned'].hidden, false);
  // 対象の要員が参加者に入っていない面談でも出す
  showResigned({ ...resigned, participants: [] });
  assert(elements['iv-resigned'].textContent.includes('架空<一郎（2026-10-31）'));

  // 復職の後・退社していない人には出ない
  const active = { ...base, subjectName: '架空二郎', subjectResignedAt: null, participants: [{ displayName: '架空二郎' }] };
  render([active]);
  html = elements['interview-body'].innerHTML;
  assert(!html.includes('engineer.resigned.badge'), html);
  for (const value of [active, null]) {
    showResigned(value);
    assert.strictEqual(elements['iv-resigned'].hidden, true);
  }
}

lifecycle().then(interview).then(() => console.log('issue1510 ok'))
  .catch(e => { console.error(e); process.exit(1); });
