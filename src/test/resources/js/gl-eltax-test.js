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

// 資産（AssetView）＋提出先（Group）から編集初期値: 資産の値を優先し、無い項目は提出先で補う。
const fields = E.eltFieldsOf(
  {
    assetId: 7, assetCode: 'FA-7', name: '架空PC', report: false, reason: '対象外の理由',
    depreciableType: 6, submissionGroupCode: null, submissionOfficeCode: null, submissionName: null,
    eltReportFlag: 0, eltReportReason: '対象外', quantity: 3, ownerCode: null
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

console.log('gl-eltax-test ok');
