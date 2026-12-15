const fs = require('fs');
const vm = require('vm');
const assert = require('assert');
const labels = {
  'invoice.digital.send': 'Send invoice',
  'invoice.digital.status': 'Delivery status',
  'invoice.digital.statusTitle': 'Digital invoice delivery status',
  'invoice.digital.deliveryPreference': 'Customer delivery preference',
  'invoice.digital.emailPdf': 'The PDF will be attached to an email and sent.',
  'invoice.digital.sendButton': 'Send',
  'invoice.digital.currentStatus': 'Current status',
  'invoice.digital.eventAt': 'Date/time',
  'invoice.digital.eventStatus': 'Status',
  'invoice.digital.downloadXml': 'Download XML data',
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
    csrf: { header: () => ({}) }
  }
};
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync('src/main/resources/static/js/modules/invoice.js', 'utf8'), sandbox);
const tick = () => new Promise(r => setImmediate(r));

(async () => {
  // #613: 送付モーダルが英語で出る
  apiData = { alreadySent: false, deliveryPreference: 'EMAIL', canSend: true };
  sandbox.openDigitalInvoiceModal(1);
  await tick(); await tick();
  const send = swalCalls[swalCalls.length - 1];
  assert.strictEqual(send.title, 'Send invoice');
  assert.strictEqual(send.confirmButtonText, 'Send');
  assert.strictEqual(send.cancelButtonText, 'Cancel');
  assert(send.html.includes('Customer delivery preference: <strong>EMAIL</strong>'), send.html);
  assert(send.html.includes('The PDF will be attached to an email and sent.'), send.html);
  assert(!/[ぁ-んァ-ヶ一-龠]/.test(send.html), send.html);

  // #613: 送信状況モーダル（見出し・履歴表・XMLリンク）が英語で出る
  apiData = {
    digitalInvoiceId: 9, status: 'SENT', canViewXml: true, xmlUrl: 'http://localhost/xml/9',
    events: [{ eventAt: '2026-12-01 10:00', eventType: 'SENT' }]
  };
  sandbox.viewDigitalInvoiceStatus(1);
  await tick(); await tick();
  const status = swalCalls[swalCalls.length - 1];
  assert.strictEqual(status.title, 'Digital invoice delivery status');
  assert(status.html.includes('Current status: <strong>SENT</strong>'), status.html);
  assert(status.html.includes('<th>Date/time</th><th>Status</th>'), status.html);
  assert(status.html.includes('Download XML data'), status.html);
  assert(!/[ぁ-んァ-ヶ一-龠]/.test(status.html), status.html);
  console.log('ok');
})().catch(e => { console.error(e); process.exit(1); });
