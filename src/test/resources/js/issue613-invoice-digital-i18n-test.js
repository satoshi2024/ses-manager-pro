const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'invoice.digital.send': 'Send invoice',
  'invoice.digital.deliveryPreference': 'Customer delivery preference',
  'invoice.digital.emailPdf': 'The PDF will be attached to an email and sent.',
  'invoice.digital.sendButton': 'Send',
  'common.cancel': 'Cancel'
};
const swalCalls = [];
let apiData = null;
const sandbox = {
  console, URL,
  window: { location: { origin: 'http://localhost', search: '' } },
  document: { addEventListener: () => {}, getElementById: () => null, querySelectorAll: () => [] },
  Swal: { fire: (opts) => { swalCalls.push(opts); return Promise.resolve({ isConfirmed: false }); } },
  SES: {
    escapeHtml: s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'),
    i18n: { t: (k, fb) => labels[k] || fb || k },
    api: { get: () => Promise.resolve(apiData), post: () => Promise.resolve({}) },
    swal: { themeConfig: () => ({}) },
    toast: { success: () => {}, error: () => {} },
    csrf: { header: () => ({}) },
    // #1673: common.js の SES.errorText と同じ作法。
    errorText: (e, fb, net) => typeof e === 'string' && e ? e : (e && (e.networkError || e.name === 'TypeError' || e.name === 'SyntaxError') ? (net || 'error.networkCheck') : ((e && e.message) || fb || 'error.processFailed'))
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/invoice.js', 'utf8'), sandbox);
const tick = () => new Promise(r => setImmediate(r));

(async () => {
  // #613: 送付モーダルが英語で出る
  apiData = { deliveryPreference: 'EMAIL', canSend: true };
  sandbox.openDigitalInvoiceModal(1);
  await tick(); await tick();
  const send = swalCalls[swalCalls.length - 1];
  assert.strictEqual(send.title, 'Send invoice');
  assert.strictEqual(send.confirmButtonText, 'Send');
  assert.strictEqual(send.cancelButtonText, 'Cancel');
  assert(send.html.includes('Customer delivery preference: <strong>EMAIL</strong>'), send.html);
  assert(send.html.includes('The PDF will be attached to an email and sent.'), send.html);
  assert(!/[ぁ-んァ-ヶ一-龠]/.test(send.html), send.html);

  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
