// #1509: ロール別メニュー権限の設定で、そのロールでは開けないメニューを新しく選ばせない。
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

let html = '';
const container = { ready() {}, on() {}, empty() { html = ''; }, append(part) { html += part; } };
const sandbox = {
  console, window: {}, document: { addEventListener() {} },
  $: arg => (typeof arg === 'function' ? undefined : container),
  SES: { escapeHtml: s => String(s), i18n: { t: k => k } }
};
sandbox.$.fn = {};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/user.js', 'utf8'), sandbox);
vm.runInContext(`allMenus = [
  { id: 1, menuKey: 'project', menuName: '案件' },
  { id: 2, menuKey: 'work-calendar', menuName: '休日' },
  { id: 3, menuKey: 'management-report', menuName: 'レポート' },
  { id: 4, menuKey: 'compliance-gate', menuName: 'ゲート' }
]; renderRoleMenuCheckboxes(['project', 'management-report'], ['work-calendar', 'management-report']);`, sandbox);

const input = id => html.match(new RegExp(`<input[^>]*id="menu-${id}"[^>]*>`))[0];
assert(!/ disabled/.test(input(1)) && !input(1).includes('data-unopenable'), input(1));
assert(/ disabled/.test(input(2)) && input(2).includes('aria-describedby="menu-reason-2"'), input(2));
// すでに付いている行は消さない（チェックは残り、外すことはできる）
assert(/ checked/.test(input(3)) && !/ disabled/.test(input(3)) && input(3).includes('data-unopenable'), input(3));
assert(!/ disabled/.test(input(4)), input(4));
assert.strictEqual((html.match(/user\.permission\.menuUnopenable/g) || []).length, 2);
console.log('ok');
