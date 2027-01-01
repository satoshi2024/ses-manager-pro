// #1580 eLTAX画面: 直す所がある提出先はCSVを出せないこと、申告年の初期値、
// 償却資産申告項目の検証と資産（AssetView）からの初期値を、実物の gl-eltax.js で確認する。
// 項目名は GlEltaxAssetDtos（AssetView / AssetUpdateRequest / Group / Row）とそろえる。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const source = fs.readFileSync('src/main/resources/static/js/modules/gl-eltax.js', 'utf8');
const sandbox = { console };
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(source, sandbox);

const E = sandbox.GLEltax;
assert.ok(E, 'GLEltax が公開されていない');

// 申告年の初期値: 12月は翌年1月1日現在の準備として翌年、それ以外は当年。
assert.strictEqual(E.defaultYear(new Date(2026, 11, 30)), 2027);
assert.strictEqual(E.defaultYear(new Date(2027, 0, 15)), 2027);
assert.strictEqual(E.defaultYear(new Date(2027, 10, 30)), 2027);

// CSV可否: Group.exportable と提出先の直す所で決める。全体の直す所は止めない。
const clean = { groupCode: '13101', officeCode: '101', exportable: true, rows: [{ assetId: 1, changeType: 1 }], issues: [] };
assert.strictEqual(E.canExport(clean).ok, true);
assert.strictEqual(E.canExport(clean).reasonKey, null);
assert.strictEqual(E.canExport({ exportable: false, rows: [{ assetId: 1 }], issues: [] }).reasonKey,
  'gl.eltax.csvDisabledIssues');
assert.strictEqual(E.canExport({ exportable: true, rows: [{ assetId: 1 }], issues: [{ message: '種類がありません' }] }).ok, false);
assert.strictEqual(E.canExport({ exportable: true, rows: [], issues: [] }).ok, true); // 0件の年も記録のため出せる
assert.strictEqual(E.canExport(null).ok, false);

// 直す所の表示: Issue（code / message / assetCode）から読める形になる。
assert.strictEqual(E.issueText({ code: 'TYPE_MISSING', message: '種類がありません', assetCode: 'FA-001' }),
  'FA-001: 種類がありません');
assert.strictEqual(E.issueText({ code: 'SUBMISSION_MISSING', message: '提出先がありません' }), '提出先がありません');

// 償却資産申告項目の検証（AssetUpdateRequestの項目名）: 団体コード5桁・区事務所3桁は両方そろえるか両方空、
// 数量は必須で1〜999の整数。
assert.strictEqual(E.validateElt({ eltSubmissionGroupCode: '13101', eltSubmissionOfficeCode: '101', eltQuantity: 2 }), null);
assert.strictEqual(E.validateElt({ eltSubmissionGroupCode: null, eltSubmissionOfficeCode: null, eltQuantity: 1 }), null);
assert.strictEqual(E.validateElt({ eltSubmissionGroupCode: '1310', eltSubmissionOfficeCode: '101', eltQuantity: 1 }),
  'gl.eltax.validation.groupCode');
assert.strictEqual(E.validateElt({ eltSubmissionGroupCode: '13101', eltSubmissionOfficeCode: '10a', eltQuantity: 1 }),
  'gl.eltax.validation.officeCode');
assert.strictEqual(E.validateElt({ eltSubmissionGroupCode: '13101', eltSubmissionOfficeCode: null, eltQuantity: 1 }),
  'gl.eltax.validation.officeCode');
assert.strictEqual(E.validateElt({ eltQuantity: 0 }), 'gl.eltax.validation.quantity');
assert.strictEqual(E.validateElt({ eltQuantity: 1000 }), 'gl.eltax.validation.quantity');
assert.strictEqual(E.validateElt({ eltQuantity: 1.5 }), 'gl.eltax.validation.quantity');

// 上書き（eltReportFlag 1=出す / 0=出さない）には理由が必須。初期値判定（null）は理由なしでよい。
assert.strictEqual(E.validateElt({ eltReportFlag: 1, eltReportReason: null, eltQuantity: 1 }),
  'gl.eltax.validation.reportReason');
assert.strictEqual(E.validateElt({ eltReportFlag: 0, eltReportReason: '', eltQuantity: 1 }),
  'gl.eltax.validation.reportReason');
assert.strictEqual(E.validateElt({ eltReportFlag: 1, eltReportReason: '   ', eltQuantity: 1 }),
  'gl.eltax.validation.reportReason');
assert.strictEqual(E.validateElt({ eltReportFlag: 1, eltReportReason: '対象になる車のため', eltQuantity: 1 }), null);
assert.strictEqual(E.validateElt({ eltReportFlag: 0, eltReportReason: '自動車税の対象のため', eltQuantity: 1 }), null);
assert.strictEqual(E.validateElt({ eltReportFlag: null, eltReportReason: null, eltQuantity: 1 }), null);
assert.strictEqual(E.validateElt({ eltQuantity: 1 }), null);

// 資産（AssetView）＋提出先（Group）から編集初期値: 資産の値を優先し、無い項目は提出先で補う。
const fields = E.eltFieldsOf(
  {
    assetId: 7, assetCode: 'FA-7', name: '架空PC', report: false, reason: '対象外の理由',
    depreciableType: 6, submissionGroupCode: null, submissionOfficeCode: null, submissionName: null,
    eltReportFlag: 0, eltReportReason: '対象外', quantity: 3, ownerCode: null, version: 5
  },
  { groupCode: '13101', officeCode: '101', submissionName: '架空区', ownerCode: 'OWN1' });
assert.strictEqual(fields.eltDepreciableType, 6);
assert.strictEqual(fields.eltSubmissionGroupCode, '13101');
assert.strictEqual(fields.eltSubmissionOfficeCode, '101');
assert.strictEqual(fields.eltSubmissionName, '架空区');
assert.strictEqual(fields.eltDeclarationMode, 'EXCLUDE');
assert.strictEqual(fields.eltReportReason, '対象外');
assert.strictEqual(fields.eltQuantity, 3);
assert.strictEqual(fields.eltOwnerCode, 'OWN1');
// 一覧で持った version を編集初期値に残し、保存で送り返す（古い画面の上書きは409）
assert.strictEqual(fields.version, 5);
assert.strictEqual(E.eltFieldsOf({ assetId: 8 }, null).version, null);
assert.strictEqual(E.isOptimisticLockError({ status: 409 }), true);
assert.strictEqual(E.isOptimisticLockError({ res: { code: 409 } }), true);
assert.strictEqual(E.isOptimisticLockError({ status: 400 }), false);
assert.strictEqual(E.isOptimisticLockError(null), false);
// 数量が無ければ1（保存APIの eltQuantity は必須）
assert.strictEqual(E.eltFieldsOf({ assetId: 8 }, null).eltQuantity, 1);

// 申告可否の読み取り: eltReportFlag（1=出す、0=出さない、null=初期値判定）
assert.strictEqual(E.declarationModeOf({ eltReportFlag: 1 }), 'INCLUDE');
assert.strictEqual(E.declarationModeOf({ eltReportFlag: 0 }), 'EXCLUDE');
assert.strictEqual(E.declarationModeOf({ eltReportFlag: null }), 'DEFAULT');
assert.strictEqual(E.declarationModeOf({}), 'DEFAULT');

// 増減区分は数字（1=増加、2=減少）
assert.strictEqual(E.changeLabel(1), '増加');
assert.strictEqual(E.changeLabel(2), '減少');
assert.strictEqual(E.changeLabel(null), '');

// 会計期間の初期選択: periods は開始日の降順。確定済みが無ければ最新の期（先頭）、
// 選択中の期が一覧にあれば読み直しでも保つ。
const periodList = [
  { periodId: 3, finalizedStatementId: null },
  { periodId: 2, finalizedStatementId: 20 },
  { periodId: 1, finalizedStatementId: 10 }
];
assert.strictEqual(E.defaultPeriodId(periodList, null), 2);
assert.strictEqual(E.defaultPeriodId(periodList.map(p => ({ periodId: p.periodId })), null), 3);
assert.strictEqual(E.defaultPeriodId(periodList, '1'), '1');
assert.strictEqual(E.defaultPeriodId(periodList, '99'), 2);
assert.strictEqual(E.defaultPeriodId([], null), null);

// 世代管理とPDFボタン可否（切り替え後の古い応答・失敗、PDFの誤有効化を防ぐ部品）
const gate = E.createRequestGate();
const first = gate.next();
const second = gate.next();
assert.strictEqual(gate.isCurrent(first), false);
assert.strictEqual(gate.isCurrent(second), true);
gate.invalidate();
assert.strictEqual(gate.isCurrent(second), false);
assert.strictEqual(E.pdfButtonEnabled({ entityId: 1, periodId: 2 }, 1, 2), true);
assert.strictEqual(E.pdfButtonEnabled({ entityId: 1, periodId: 2 }, 1, 3), false);
assert.strictEqual(E.pdfButtonEnabled({ entityId: 1, periodId: 2 }, 9, 2), false);
assert.strictEqual(E.pdfButtonEnabled(null, 1, 2), false);

// 画面側: 年・期間の切り替えで旧データを消してボタンを無効化し、
// 古い応答・失敗を捨て、PDFの finally で誤って有効化しないことを実物で確認する。
async function screenTest() {
  class Deferred {
    then(cb) { this.thenCb = cb; return this; }
    fail(cb) { this.failCb = cb; return this; }
    always(cb) { this.alwaysCb = cb; return this; }
    resolve(v) { if (this.thenCb) this.thenCb(v); }
    reject(e) { if (this.failCb) this.failCb(e); }
  }
  class El {
    constructor() { this._val = ''; this._html = ''; this.disabled = false; this.handlers = {}; }
    val(v) { if (v === undefined) return this._val; this._val = v; return this; }
    html(v) { if (v === undefined) return this._html; this._html = v; return this; }
    empty() { this._html = ''; this._val = ''; return this; }
    text() { return this; }
    prop(name, v) { if (name === 'disabled') this.disabled = !!v; return this; }
    on(ev, fn) { this.handlers[ev] = fn; return this; }
    data() { return undefined; }
  }
  const els = {};
  const el = sel => els[sel] || (els[sel] = new El());
  let readyFn = null;
  const apiCalls = [];
  const errors = [];
  const legalEntities = new Deferred();
  let fetchResolve = null;
  const sandbox2 = { console };
  sandbox2.globalThis = sandbox2;
  sandbox2.window = sandbox2;
  sandbox2.$ = arg => {
    if (typeof arg === 'function') { readyFn = arg; return; }
    if (typeof arg === 'string') return el(arg);
    return arg; // $(this)
  };
  sandbox2.SES = { i18n: { t: key => key }, csrf: { header: () => null } };
  sandbox2.GL = {
    api: url => { const d = new Deferred(); apiCalls.push({ url, d }); return d; },
    notifyError: e => errors.push(e),
    notifyOk: () => {},
    notifyWarn: () => {},
    yen: v => String(v),
    periodLabel: p => p.name,
    noticeHtml: text => text,
    canOpenMenu: () => false,
    loadLegalEntities: () => legalEntities
  };
  sandbox2.bootstrap = { Modal: { getOrCreateInstance: () => ({ show() {}, hide() {} }) } };
  sandbox2.document = {
    createElement: () => ({ click() {}, remove() {} }),
    body: { appendChild() {} },
    getElementById: () => ({})
  };
  sandbox2.URL = { createObjectURL: () => 'blob:x', revokeObjectURL: () => {} };
  sandbox2.fetch = () => new Promise(resolve => { fetchResolve = resolve; });
  vm.createContext(sandbox2);
  vm.runInContext(source, sandbox2);
  el('#eltaxYear')._val = '2027';
  readyFn();
  legalEntities.resolve(1);
  const lastCall = part => [...apiCalls].reverse().find(c => c.url.includes(part));
  const group = { groupCode: '13101', officeCode: '101', exportable: true, assets: [], rows: [], issues: [] };

  // 初期読み込み: 一覧と期間
  lastCall('etax/assets').d.resolve({ groups: [group], excludedAssets: [], issues: [] });
  assert.ok(el('#eltaxGroups')._html.includes('btn-eltax-csv'), 'CSVボタンが出ていない');
  lastCall('/etax?').d.resolve({ periods: [
    { periodId: 2, name: '第2期', startDate: '2026-04-01', endDate: '2027-03-31' },
    { periodId: 1, name: '第1期', startDate: '2025-04-01', endDate: '2026-03-31' }] });
  lastCall('local-tax').d.resolve({ companyName: '架空', offices: [], notes: [] });
  assert.strictEqual(el('#btnEltaxLocalTaxPdf').disabled, false);

  // 申告年の切り替え: 旧一覧（CSVボタン）を消し、古い失敗は通知しない
  el('#eltaxYear')._val = '2028';
  el('#eltaxYear').handlers.change();
  assert.ok(!el('#eltaxGroups')._html.includes('btn-eltax-csv'), '年切り替えで旧一覧が残った');
  const staleAssets = lastCall('year=2028');
  el('#eltaxYear')._val = '2029';
  el('#eltaxYear').handlers.change();
  staleAssets.d.reject(new Error('stale'));
  assert.strictEqual(errors.length, 0, '古い失敗を通知した');
  lastCall('year=2029').d.resolve({ groups: [group], excludedAssets: [], issues: [] });
  assert.ok(el('#eltaxGroups')._html.includes('btn-eltax-csv'));

  // 期間の切り替え: 旧一覧を消してPDFを無効化し、古い失敗は通知しない
  el('#eltaxPeriod')._val = '1';
  el('#eltaxPeriod').handlers.change();
  assert.strictEqual(el('#eltaxLocalTax')._html, '', '期間切り替えで旧一覧が残った');
  assert.strictEqual(el('#btnEltaxLocalTaxPdf').disabled, true);
  const staleLocalTax = lastCall('periodId=1');
  el('#eltaxPeriod')._val = '2';
  el('#eltaxPeriod').handlers.change();
  staleLocalTax.d.reject(new Error('stale'));
  assert.strictEqual(errors.length, 0, '古い失敗を通知した');
  assert.strictEqual(el('#btnEltaxLocalTaxPdf').disabled, true);
  lastCall('periodId=2').d.resolve({ companyName: '架空', offices: [], notes: [] });
  assert.strictEqual(el('#btnEltaxLocalTaxPdf').disabled, false);

  // 期間一覧の読み直し: 古い応答で期間を上書きしない
  el('#btnEltaxReload').handlers.click();
  const stalePeriods = lastCall('/etax?');
  el('#btnEltaxReload').handlers.click();
  const before = apiCalls.filter(c => c.url.includes('local-tax')).length;
  stalePeriods.d.resolve({ periods: [{ periodId: 9, name: '古い期', startDate: '2020-04-01', endDate: '2021-03-31' }] });
  assert.strictEqual(apiCalls.filter(c => c.url.includes('local-tax')).length, before,
    '古い期間応答が一覧読み込みを起こした');
  assert.ok(!el('#eltaxPeriod')._html.includes('古い期'), '古い期間応答で上書きした');
  lastCall('/etax?').d.resolve({ periods: [
    { periodId: 2, name: '第2期', startDate: '2026-04-01', endDate: '2027-03-31' },
    { periodId: 1, name: '第1期', startDate: '2025-04-01', endDate: '2026-03-31' }] });
  lastCall('local-tax').d.resolve({ companyName: '架空', offices: [], notes: [] });
  lastCall('etax/assets').d.resolve({ groups: [group], excludedAssets: [], issues: [] });
  assert.strictEqual(el('#btnEltaxLocalTaxPdf').disabled, false);

  // PDFダウンロード中に期間を切り替えたら、finally で有効化しない
  const pdfButton = el('#btnEltaxLocalTaxPdf');
  pdfButton.handlers.click.call(pdfButton);
  assert.strictEqual(pdfButton.disabled, true);
  el('#eltaxPeriod')._val = '1';
  el('#eltaxPeriod').handlers.change();
  fetchResolve({ ok: true, headers: { get: () => 'attachment; filename="x.pdf"' },
    blob: () => Promise.resolve({}) });
  await new Promise(r => setTimeout(r, 10));
  assert.strictEqual(pdfButton.disabled, true, 'PDFのfinallyで誤って有効化した');
  // 新しい期間を読み終えれば有効化し、その後のPDF完了でも無効化しない
  lastCall('periodId=1').d.resolve({ companyName: '架空', offices: [], notes: [] });
  assert.strictEqual(pdfButton.disabled, false);
  pdfButton.handlers.click.call(pdfButton);
  el('#eltaxPeriod')._val = '2';
  el('#eltaxPeriod').handlers.change();
  lastCall('periodId=2').d.resolve({ companyName: '架空', offices: [], notes: [] });
  assert.strictEqual(pdfButton.disabled, false);
  fetchResolve({ ok: true, headers: { get: () => 'attachment; filename="x.pdf"' },
    blob: () => Promise.resolve({}) });
  await new Promise(r => setTimeout(r, 10));
  assert.strictEqual(pdfButton.disabled, false, 'PDFのfinallyで誤って無効化した');
}

screenTest().then(() => console.log('gl-eltax-test ok')).catch(e => {
  console.error(e);
  process.exit(1);
});
