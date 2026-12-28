/*
 * 契約ガント（Month表示）の月ラベル位置と初期スクロール先の検査（Node.jsで実行、#1168）。
 *
 * Frappe Ganttの棒・縦線は30日=120px（1日=4px）の日付比例だが、月ラベルは
 * 列index×120pxで置かれるため暦月とずれていく。contract-gantt.js の純関数が
 * ラベルを暦月の中央へ置くことと、初期表示が期間先頭/今日になることを固定する。
 *
 * 実行: node src/test/resources/js/contract-gantt-label-test.js
 */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '../../../..');
const GANTT_JS = path.join(ROOT, 'src/main/resources/static/js/modules/contract-gantt.js');

function loadHelpers() {
    const noop = function () {};
    // $(document).ready(...) は実行せず、純関数だけ取り出す
    const jquery = function () { return { ready: noop }; };
    const sandbox = { console: console, $: jquery, document: {} };
    vm.createContext(sandbox);
    vm.runInContext(fs.readFileSync(GANTT_JS, 'utf8'), sandbox);
    return sandbox;
}

const g = loadHelpers();
// 会計年度の初期期間: 4月始まりと10月始まり、うるう年の末日、1月始まり
const period = (y, m, d, start) => { const p = g.ganttFiscalPeriod(new Date(y, m - 1, d), start); return p.from + '~' + p.to; };
assert.strictEqual(period(2026, 3, 31, 4), '2025-04-01~2026-03-31');
assert.strictEqual(period(2026, 9, 30, 10), '2025-10-01~2026-09-30');
assert.strictEqual(period(2026, 12, 28, 10), '2026-10-01~2027-09-30');
assert.strictEqual(period(2027, 5, 1, 3), '2027-03-01~2028-02-29');
assert.strictEqual(period(2026, 6, 1, 1), '2026-01-01~2026-12-31');
const CW = 120; // Month表示のcolumn_width
const start = new Date(2025, 0, 1); // Month表示のgantt_start（最古タスクの年の1/1）

// 1月の中央: 31日の半分 × 4px
assert.strictEqual(g.ganttMonthLabelCenterX(new Date(2025, 0, 1), start, CW), 15.5 * 4);
// 12月の中央: ライブラリ既定（11×120+60=1380）より右。1〜11月=334日 + 15.5日
const dec = g.ganttMonthLabelCenterX(new Date(2025, 11, 1), start, CW);
assert.strictEqual(dec, (334 + 15.5) * 4);
assert.ok(dec > 11 * CW + CW / 2, '12月ラベルは列index基準より右（暦どおり）');
// 翌々年でもずれが累積しない: 2027-01中央 = 730日 + 15.5日
assert.strictEqual(g.ganttMonthLabelCenterX(new Date(2027, 0, 1), start, CW), (730 + 15.5) * 4);
// 2月（うるう年2028）: 2025〜2027=1095日 + 31日 + 29/2日
assert.strictEqual(g.ganttMonthLabelCenterX(new Date(2028, 1, 1), start, CW), (1095 + 31 + 14.5) * 4);
// 年ラベル: 2025年の中央 = 365/2日
assert.strictEqual(g.ganttYearLabelCenterX(2025, start, CW), 182.5 * 4);
assert.strictEqual(g.ganttYearLabelCenterX(2026, start, CW), (365 + 182.5) * 4);

// 日付→xは棒と同じ縮尺（Month: step=720）
assert.strictEqual(g.ganttDateToX(new Date(2026, 3, 1), start, 720, CW), 455 * 4);
// Day表示（step=24, column_width=38）
assert.strictEqual(g.ganttDateToX(new Date(2025, 0, 11), start, 24, 38), 10 * 38);

// 初期スクロール先: 期間内なら今日、期間外なら期間先頭（2025年の空の月を出さない）
const fmt = d => [d.getFullYear(), d.getMonth() + 1, d.getDate()].join('-');
assert.strictEqual(fmt(g.ganttInitialScrollDate('2026-04-01', '2027-03-31', new Date(2026, 11, 24))), '2026-12-24');
assert.strictEqual(fmt(g.ganttInitialScrollDate('2026-04-01', '2027-03-31', new Date(2025, 5, 1))), '2026-4-1');
assert.strictEqual(fmt(g.ganttInitialScrollDate('2026-04-01', '2027-03-31', new Date(2027, 5, 1))), '2026-4-1');

console.log('contract-gantt-label-test: OK');
