document.addEventListener('DOMContentLoaded', () => {
    const urlParams = new URLSearchParams(window.location.search);
    const month = urlParams.get('month');
    if (month) {
        const el = document.getElementById('billingMonth');
        if (el) el.value = month;
    }
    window.invoicePrefillCustomerId = urlParams.get('customerId') || '';
    // 承認詳細からの遷移（#746）: openId は対象請求書の行を強調する（督促モーダルは開かない）。
    // bpPaymentId はBP支払タブの対象行を強調する。対象月が分からないため月は絞らない。
    const openIdParam = urlParams.get('openId');
    if (openIdParam && /^\d+$/.test(openIdParam)) window.invoiceHighlightId = openIdParam;
    const bpPaymentIdParam = urlParams.get('bpPaymentId');
    if (bpPaymentIdParam && /^\d+$/.test(bpPaymentIdParam)) window.bpPaymentHighlightId = bpPaymentIdParam;
    // 月次締め明細からの遷移（#225）: tab=bp-payment はBP支払タブ＋対象月、invoiceId は対象請求書の督促モーダルを開く
    const tabParam = urlParams.get('tab');
    const invoiceIdParam = urlParams.get('invoiceId');
    if (tabParam === 'bp-payment') {
        const bpMonth = document.getElementById('bpWorkMonth');
        if (bpMonth && month) bpMonth.value = month;
        const bpTab = document.getElementById('bp-payment-tab');
        if (bpTab) new bootstrap.Tab(bpTab).show();
        loadBpPayments();
    }
    if (invoiceIdParam && /^\d+$/.test(invoiceIdParam)) {
        fetch('/api/invoices/' + encodeURIComponent(invoiceIdParam)).then(res => res.json()).then(data => {
            if (data.code !== 200 || !data.data) {
                SES.toast.error(data.message || SES.i18n.t('error.getDataFailed', '請求書の取得に失敗しました。'));
                return;
            }
            const billingMonthEl = document.getElementById('billingMonth');
            if (billingMonthEl && data.data.billingMonth) billingMonthEl.value = data.data.billingMonth;
            loadInvoices(1);
            openReminderModal(data.data.id, data.data.invoiceNo);
        }).catch(() => SES.toast.error(SES.i18n.t('error.getDataFailed', '請求書の取得に失敗しました。')));
    }
    if (window.invoiceHighlightId) {
        // 対象の請求月で絞ってから一覧を出し直し、対象行を強調する（#746）。
        fetch('/api/invoices/' + encodeURIComponent(window.invoiceHighlightId)).then(res => res.json()).then(data => {
            if (data.code !== 200 || !data.data) {
                SES.focusTarget.notice('notFound');
                return;
            }
            const billingMonthEl = document.getElementById('billingMonth');
            if (billingMonthEl && data.data.billingMonth) billingMonthEl.value = data.data.billingMonth;
            // 対象が1ページ目に無いと強調できないため、この遷移では表示件数を広げる。
            window.invoicePageSize = 100;
            loadInvoices(1);
        }).catch(() => SES.toast.error(SES.i18n.t('error.getDataFailed', '請求書の取得に失敗しました。')));
    }

    // Pagination state
    window.invoiceCurrentPage = SES.listState.page();
    window.invoicePageSize = 20;
    
    loadInvoiceCustomerFilterOptions();
    loadInvoices();
    
    document.getElementById('btnGenerateInvoice').addEventListener('click', () => {
        loadGenerateCustomerOptions().then(() => {
            new bootstrap.Modal(document.getElementById('generateModal')).show();
        });
    });

    document.getElementById('btnSubmitGenerate').addEventListener('click', (e) => {
        const btn = e.currentTarget;
        if (btn.disabled) return;
        const customerId = document.querySelector('#generateForm [name="customerId"]').value;
        const billingMonth = document.querySelector('#generateForm [name="billingMonth"]').value;

        if (!customerId || !billingMonth) {
            SES.toast.error(SES.i18n.t('invoice.alert.inputRequired'));
            return;
        }

        const generateNotice = document.getElementById('generateNotice');
        const showGenerateNotice = text => {
            if (!generateNotice) return;
            generateNotice.textContent = text || '';
            generateNotice.classList.toggle('d-none', !text);
        };
        showGenerateNotice('');
        btn.disabled = true;
        fetch('/api/invoices/generate', {
            method: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({ customerId, billingMonth })
        }).then(res => res.json()).then(data => {
            if (data.code === 200) {
                SES.toast.success(SES.i18n.t('invoice.alert.generateSuccess'));
                bootstrap.Modal.getInstance(document.getElementById('generateModal')).hide();
                loadInvoices();
            } else {
                // トーストは消えるため、作れなかった理由を窓の中にも残す（#1807）
                const reason = data.message || SES.i18n.t('invoice.alert.generateFail');
                showGenerateNotice(reason);
                SES.toast.error(reason);
            }
        }).catch(error => {
            console.error(error);
            const reason = SES.errorText(error, SES.i18n.t('invoice.alert.generateFail'));
            showGenerateNotice(reason);
            SES.toast.error(reason);
        }).finally(() => { btn.disabled = false; });
    });

    // URL に customerId がある場合は生成モーダルを開き顧客を事前選択
    if (window.invoicePrefillCustomerId) {
        const genMonth = document.querySelector('#generateForm [name="billingMonth"]');
        if (genMonth && month) genMonth.value = month;
        loadGenerateCustomerOptions().then(() => {
            new bootstrap.Modal(document.getElementById('generateModal')).show();
        });
    }

    document.getElementById('searchForm')?.addEventListener('submit', (e) => {
        e.preventDefault();
        loadInvoices(1);
    });

    // Enterキーでも検索できるようform送信で受ける（#406）
    document.getElementById('bpSearchForm')?.addEventListener('submit', (e) => {
        e.preventDefault();
        loadBpPayments();
    });
    // タブ表示時に自動読込する（エイジングタブと同様。#406）
    document.getElementById('bp-payment-tab')?.addEventListener('shown.bs.tab', loadBpPayments);
});

function invoiceStatusBadge(status) {
    let cls = 'status-secondary';
    if (status === '入金済' || status === '支払済') cls = 'status-success';
    else if (status === '一部入金' || status === '一部返還') cls = 'status-warning';
    else if (status === '送付済') cls = 'status-info';
    else if (status === '取消' || status === '取消済') cls = 'status-danger';
    return `<span class="status-badge ${cls} text-nowrap">${SES.escapeHtml(SES.i18n.t('invoice.status.' + status, status))}</span>`;
}

// 送付済の請求書のうち、最後の送付メールが失敗しているもの（#1266）。
function invoiceDeliveryFailed(inv) {
    return inv.deliveryStatus === 'FAILED'
        && ['送付済', '一部入金', '入金済', '一部返還'].includes(inv.status);
}

// 承認済みの請求書メールを送り直す。承認は済んでいるため、改めて申請はしない。
function resendInvoiceMail(invoiceId, invoiceNo) {
    Swal.fire({
        title: SES.i18n.t('invoice.delivery.resend'),
        text: SES.i18n.t('invoice.delivery.resendConfirm', [invoiceNo]),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('invoice.delivery.resend'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.once('invoice.resend.' + invoiceId, () =>
            SES.api.post(`/api/digital-invoices/dispatch/${encodeURIComponent(invoiceId)}`, {}).then(() => {
                SES.toast.success(SES.i18n.t('invoice.delivery.resent'));
                return loadInvoices();
            }).catch(error => {
                SES.toast.error((error && error.message) || SES.i18n.t('invoice.digital.dispatchFailed'));
            }));
    });
}

// ステータス更新はSES.apiではなくfetchのレスポンスラッパーなので、HTTPとAPIコードをここで検証する。
async function updateInvoiceSentStatus(invoiceId) {
    const response = await fetch(`/api/invoices/${encodeURIComponent(invoiceId)}/status`, {
        method: 'PUT',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({ status: '送付済', paidDate: null })
    });
    const result = await response.json();
    if (!response.ok) throw new Error(SES.i18n.t('invoice.msg.statusUpdateFailed'));
    if (result.code !== 200) throw new Error(result.message || SES.i18n.t('invoice.msg.statusUpdateFailed'));
}

// 顧客ポータルで登録された受領確認・支払予定日・問い合わせを社内でも見えるようにする（#652）。
// 一覧API（InvoiceListDto は Invoice を継承）は3項目を返しているが、画面に出していなかった。
function invoicePortalRegistrationCell(inv) {
    const parts = [];
    if (inv.receivedConfirmedAt) {
        parts.push(`<div class="text-nowrap">${SES.escapeHtml(SES.i18n.t('invoice.portal.receivedConfirmedAt', '受領確認'))}: ${SES.escapeHtml(String(inv.receivedConfirmedAt).replace('T', ' ').slice(0, 16))}</div>`);
    }
    if (inv.paymentExpectedDate) {
        parts.push(`<div class="text-nowrap">${SES.escapeHtml(SES.i18n.t('invoice.portal.paymentExpectedDate', '支払予定日'))}: ${SES.escapeHtml(inv.paymentExpectedDate)}</div>`);
    }
    if (inv.portalInquiry) {
        parts.push(`<div class="text-break" style="white-space: pre-wrap; min-width: 12rem;">${SES.escapeHtml(SES.i18n.t('invoice.portal.inquiry', '問い合わせ'))}: ${SES.escapeHtml(inv.portalInquiry)}</div>`);
    }
    return parts.length ? `<td>${parts.join('')}</td>` : '<td class="text-nowrap">-</td>';
}

// 件数表示は共通のページング文言を使う（日本語を直書きすると英語表示でも残る。#669）。
function invoicePaginationInfo(pageData) {
    const total = Number(pageData.total) || 0;
    const current = Number(pageData.current) || 1;
    const size = Number(pageData.size) || (pageData.records || []).length || 1;
    const start = total === 0 ? 0 : (current - 1) * size + 1;
    const end = total === 0 ? 0 : Math.min((current - 1) * size + (pageData.records || []).length, total);
    return SES.pagination.infoText(total, start, end);
}

function loadInvoices(page = window.invoiceCurrentPage) {
    window.invoiceCurrentPage = page;
    const month = document.getElementById('billingMonth').value;
    const status = document.getElementById('invoiceStatusFilter')?.value || '';
    const customerId = document.getElementById('invoiceCustomerFilter')?.value || '';
    const overdueEl = document.getElementById('filterOverdue');
    let url = `/api/invoices?current=${page}&size=${window.invoicePageSize}`;
    if (month) url += `&month=${encodeURIComponent(month)}`;
    if (status) url += `&status=${encodeURIComponent(status)}`;
    if (customerId) url += `&customerId=${encodeURIComponent(customerId)}`;
    if (overdueEl && overdueEl.checked) url += '&overdue=true';

    let failureReason = null;
    fetch(url).then(async res => {
        if (!res.ok) {
            failureReason = SES.listLoadError.reasonOfResponse(res);
            if (!failureReason && res.status === 403) {
                // 法人が2種類以上の時など、サーバーが返す理由と直し方をそのまま出す（#1851）
                const body = await res.json().catch(() => null);
                failureReason = (body && body.message) || null;
            }
            throw new Error(failureReason || SES.i18n.t('invoice.msg.listFetchFailed'));
        }
        return res.json();
    }).then(data => {
        if (data.code === 200) {
            const tbody = document.querySelector('#invoiceTable tbody');
            tbody.innerHTML = '';
            
            if (SES.pagination) {
                SES.pagination.render(
                    'pagination',
                    data.data.current,
                    data.data.pages,
                    (p) => loadInvoices(p)
                );
                const info = document.getElementById('pagination-info');
                if (info) info.textContent = invoicePaginationInfo(data.data);
            }
            
            const todayStr = getLocalDateString();
            // 1件も無い時は押せても何も起きないため、一括督促を止める（#1798）
            const bulkReminder = document.getElementById('btnBulkReminder');
            if (bulkReminder) bulkReminder.disabled = data.data.records.length === 0;
            const bulkSend = document.getElementById('btnBulkSend');
            if (bulkSend) bulkSend.disabled = data.data.records.length === 0;
            if (data.data.records.length === 0) {
                tbody.innerHTML = SES.emptyRowHtml(13, SES.i18n.t('invoice.empty'));
                return;
            }
            data.data.records.forEach(inv => {
                const tr = document.createElement('tr');
                tr.dataset.invoiceId = String(inv.id);
                if (window.invoiceHighlightId && String(inv.id) === window.invoiceHighlightId) {
                    tr.classList.add('table-warning');
                }
                // 未入金かつ支払期限を過ぎている場合は期限を赤字で強調する
                const overdue = ['送付済', '一部入金', '一部返還'].includes(inv.status) && inv.invoiceType !== 'RETURN' && inv.dueDate && inv.dueDate < todayStr;
                const dueCell = inv.dueDate
                    ? `<td class="text-nowrap ${overdue ? 'text-danger fw-bold' : ''}">${SES.escapeHtml(inv.dueDate)}</td>`
                    : '<td class="text-nowrap">-</td>';
                tr.innerHTML = `
                    <td class="text-center"><input type="checkbox" class="invoice-select" value="${inv.id}"></td>
                    <td class="text-nowrap font-monospace">${SES.escapeHtml(inv.invoiceNo)}${inv.invoiceType === 'RETURN' ? ` <span class="badge bg-warning text-dark">${SES.escapeHtml(SES.i18n.t('invoice.type.return', '返還'))}</span>` : ''}</td>
                    <td class="name-cell">${SES.escapeHtml(inv.customerName || '-')}</td>
                    <td class="text-nowrap">${SES.escapeHtml(inv.billingMonth)}</td>
                    <td class="text-end text-nowrap">￥${inv.subtotal.toLocaleString()}</td>
                    <td class="text-end text-nowrap">￥${inv.tax.toLocaleString()}</td>
                    <td class="text-end text-nowrap">￥${inv.total.toLocaleString()}</td>
                    <td class="text-nowrap">${invoiceStatusBadge(inv.status)}${invoiceDeliveryFailed(inv) ? ` <span class="status-badge status-danger text-nowrap" title="${SES.escapeHtml(SES.i18n.t('invoice.delivery.failedHint'))}">${SES.escapeHtml(SES.i18n.t('invoice.delivery.failed'))}</span>` : ''}</td>
                    <td class="text-nowrap">${inv.issuedDate || ''}</td>
                    ${dueCell}
                    <td class="text-nowrap">${inv.paidDate || ''}</td>
                    ${invoicePortalRegistrationCell(inv)}
                    <td class="text-end text-nowrap"><div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1"><a href="/invoice/${inv.id}/print" target="_blank" class="btn btn-sm btn-outline-secondary text-nowrap">${SES.escapeHtml(SES.i18n.t('common.btn.print'))}</a>
                        ${inv.status === '未送付' ? `<button type="button" class="btn btn-sm btn-outline-secondary text-nowrap" onclick="openInvoiceEditModal(${inv.id})">${SES.escapeHtml(SES.i18n.t('common.edit', '編集'))}</button>` : ''}
                        ${inv.status === '未送付' ? `<button type="button" class="btn btn-sm btn-outline-primary text-nowrap" onclick="openDigitalInvoiceModal(${inv.id})">${SES.escapeHtml(SES.i18n.t('invoice.digital.send', '請求書送付'))}</button>` : ''}
                        ${['送付済', '一部入金', '入金済', '一部返還'].includes(inv.status) && inv.invoiceType !== 'RETURN' ? `<button type="button" class="btn btn-sm btn-outline-warning text-nowrap" onclick="createReturnInvoice(${inv.id}, '${SES.escapeHtml(inv.invoiceNo)}')">${SES.escapeHtml(SES.i18n.t('invoice.btn.return', '返還請求書'))}</button>` : ''}
                        ${['送付済', '一部入金', '入金済', '一部返還'].includes(inv.status) ? `<button type="button" class="btn btn-sm btn-outline-success text-nowrap invoice-action-payment" data-invoice-id="${inv.id}" data-invoice-no="${SES.escapeHtml(inv.invoiceNo)}" data-invoice-total="${inv.effectiveTotal != null ? inv.effectiveTotal : inv.total}">${SES.escapeHtml(inv.status === '入金済' ? SES.i18n.t('invoice.btn.paymentHistory') : SES.i18n.t('invoice.btn.payment'))}</button>` : ''}
                        ${inv.status === '送付済' ? `<button type="button" class="btn btn-sm btn-outline-secondary text-nowrap" onclick="unsendInvoice(${inv.id}, '${SES.escapeHtml(inv.invoiceNo)}')">${SES.escapeHtml(SES.i18n.t('invoice.btn.unsendRequest', '未送付へ戻す申請'))}</button>` : ''}
                        ${isGlLedgerVisible() && inv.glEntryExists ? `<a href="/general-ledger/entries?invoiceId=${inv.id}" class="btn btn-sm btn-outline-info text-nowrap">${SES.escapeHtml(SES.i18n.t('invoice.btn.viewJournal', '仕訳'))}</a>` : ''}
                        ${invoiceDeliveryFailed(inv) ? `<button type="button" class="btn btn-sm btn-outline-danger text-nowrap invoice-action-resend">${SES.escapeHtml(SES.i18n.t('invoice.delivery.resend'))}</button>` : ''}
                        ${overdue && ['送付済', '一部入金', '一部返還'].includes(inv.status) ? `<button type="button" class="btn btn-sm btn-outline-warning text-nowrap invoice-action-reminder" data-invoice-id="${inv.id}" data-invoice-no="${SES.escapeHtml(inv.invoiceNo)}">${SES.escapeHtml(SES.i18n.t('invoice.btn.reminder'))}</button>` : ''}
                        ${inv.status === '未送付' ? `<button type="button" class="btn btn-sm btn-outline-danger text-nowrap invoice-action-void" data-invoice-id="${inv.id}" data-invoice-no="${SES.escapeHtml(inv.invoiceNo)}">${SES.escapeHtml(SES.i18n.t('invoice.btn.voidRequest', '取消を申請'))}</button>` : ''}
                    </div></td>
                `;
                tbody.appendChild(tr);
                const resendButton = tr.querySelector('.invoice-action-resend');
                if (resendButton) {
                    resendButton.addEventListener('click', () => resendInvoiceMail(inv.id, inv.invoiceNo));
                }
                const paymentButton = tr.querySelector('.invoice-action-payment');
                if (paymentButton) {
                    paymentButton.addEventListener('click', () => openPaymentModal(
                        paymentButton.dataset.invoiceId,
                        paymentButton.dataset.invoiceNo,
                        Number(paymentButton.dataset.invoiceTotal)
                    ));
                }
                const reminderButton = tr.querySelector('.invoice-action-reminder');
                if (reminderButton) {
                    reminderButton.addEventListener('click', () => openReminderModal(
                        reminderButton.dataset.invoiceId,
                        reminderButton.dataset.invoiceNo
                    ));
                }
                const voidButton = tr.querySelector('.invoice-action-void');
                if (voidButton) {
                    voidButton.addEventListener('click', () => voidInvoice(
                        voidButton.dataset.invoiceId,
                        voidButton.dataset.invoiceNo
                    ));
                }
            });
            const highlighted = tbody.querySelector('tr.table-warning');
            if (highlighted) highlighted.scrollIntoView({ behavior: 'smooth', block: 'center' });
        } else {
            SES.listLoadError.show('#invoiceTable tbody', 13, function() { loadInvoices(page); });
        }
    }).catch(error => {
        console.error(error);
        SES.toast.error(SES.errorText(error, SES.i18n.t('invoice.msg.listFetchFailed')));
        // 空の表のままにせず失敗と再試行を残す（#1232）
        SES.listLoadError.show('#invoiceTable tbody', 13, function() { loadInvoices(page); }, failureReason);
    });
}

function updateInvoiceStatus(id, status, requireDate = false) {
    // 標準の prompt / confirm はページ全体を止めるため、画面内の他の確認と同じ SweetAlert2 で尋ねる（#530）
    const ask = requireDate
        ? Swal.fire({
            title: SES.i18n.t('invoice.prompt.paidDate'),
            input: 'date',
            inputValue: getLocalDateString(),
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.btn.cancel'),
            inputValidator: (value) => {
                const normalized = window.SesDatePicker ? SesDatePicker.normalize('date', value) : value;
                if (!normalized) return SES.i18n.t('datePicker.invalid');
                const input = document.querySelector('.swal2-input');
                if (input) input.value = normalized;
                return undefined;
            }
        })
        : Swal.fire({
            title: SES.i18n.t('common.title.confirm'),
            text: SES.i18n.t('invoice.confirm.changeStatus', { status: SES.i18n.t('invoice.status.' + status, status) }),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.btn.cancel')
        });
    ask.then(result => {
        if (!result.isConfirmed) return;
        const paidDate = requireDate ? result.value : null;
        if (requireDate && !paidDate) return;
        fetch(`/api/invoices/${id}/status`, {
            method: 'PUT',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({ status, paidDate })
        }).then(res => res.json()).then(data => {
            if (data.code === 200) {
                SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
                loadInvoices();
            } else {
                SES.toast.error(data.message);
            }
        });
    });
}

// 金額を誤って送付済にした請求書を取り下げ、直して送り直せるようにする（#1825）。入金・返還のある行では出さない。
function unsendInvoice(id, invoiceNo) {
    Swal.fire({
        title: SES.i18n.t('common.title.confirm'),
        text: SES.i18n.t('invoice.confirm.unsend', { invoiceNo }),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('invoice.btn.unsendRequest', '未送付へ戻す申請'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.once('invoice.unsend.' + id, () =>
            SES.api.put(`/api/invoices/${encodeURIComponent(id)}/status`, { status: '未送付', paidDate: null }).then(() => {
                SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
                return loadInvoices();
            }).catch(error => console.error(error)));
    });
}

function voidInvoice(id, invoiceNo) {
    Swal.fire({
        title: SES.i18n.t('common.title.confirm'),
        text: SES.i18n.t('invoice.confirm.void', { invoiceNo }),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('invoice.btn.void'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            fetch(`/api/invoices/${id}/void`, {
                method: 'PUT',
                headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header())
            }).then(res => res.json()).then(data => {
                if (data.code === 200) {
                    SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
                    loadInvoices();
                } else {
                    SES.toast.error(data.message);
                }
            });
        }
    });
}

function isGlEnabled() {
    const el = document.getElementById('invoicePageFlags');
    return Boolean(el && el.dataset && el.dataset.glEnabled === 'true');
}

function isGlLedgerVisible() {
    return isGlEnabled() && Boolean(window.SES && SES.menu && typeof SES.menu.can === 'function' && SES.menu.can('general-ledger'));
}

let cachedGlBankAccounts = null;
function loadGlBankAccountsInto(selectEl) {
    if (!selectEl || !isGlLedgerVisible()) return Promise.resolve();
    const fill = (list) => {
        selectEl.innerHTML = '<option value="">' + SES.escapeHtml(SES.i18n.t('invoice.payment.bankAccountDefault', '法人の既定口座')) + '</option>';
        (list || []).forEach(a => {
            const opt = document.createElement('option');
            opt.value = String(a.id);
            opt.textContent = (a.bankName || '') + (a.branchName ? ' ' + a.branchName : '') + (a.accountNumber ? ' ' + a.accountNumber : '');
            selectEl.appendChild(opt);
        });
    };
    if (cachedGlBankAccounts) {
        fill(cachedGlBankAccounts);
        return Promise.resolve();
    }
    return fetch('/api/general-ledger/bank-accounts').then(r => r.json()).then(d => {
        if (d.code === 200) {
            cachedGlBankAccounts = d.data || [];
            fill(cachedGlBankAccounts);
        }
    }).catch(() => {});
}

let bpPaymentRowMap = new Map();
function loadBpCapWarnings() {
    const banner = document.getElementById('bpCapWarningBanner');
    if (!banner || !isGlLedgerVisible()) return;
    fetch('/api/general-ledger/bp-payments/cap-warnings').then(r => r.json()).then(d => {
        if (d.code !== 200 || !Array.isArray(d.data)) return;
        const warnings = d.data.filter(w => w.warning || w.exceeded);
        if (!warnings.length) {
            banner.classList.add('d-none');
            return;
        }
        banner.classList.remove('d-none', 'alert-warning', 'alert-danger');
        banner.classList.add(warnings.some(w => w.exceeded) ? 'alert-danger' : 'alert-warning');
        banner.textContent = warnings.map(w =>
            SES.i18n.t('invoice.bpCap.warning', [w.bpCompanyName || '', Number(w.cumulativeGrossAmount || 0).toLocaleString(), Number(w.capAmount || 0).toLocaleString(), w.usagePercent],
                (w.bpCompanyName || '') + ': 年間税込累計 ¥' + Number(w.cumulativeGrossAmount || 0).toLocaleString() + ' / 上限 ¥' + Number(w.capAmount || 0).toLocaleString() + ' (' + w.usagePercent + '%)')
        ).join(' / ');
    }).catch(() => {});
}

function loadBpPayments() {
    const showGl = isGlLedgerVisible();
    document.querySelectorAll('.gl-only-col').forEach(el => el.classList.toggle('d-none', !showGl));
    if (showGl) loadBpCapWarnings();
    const month = document.getElementById('bpWorkMonth').value;
    const status = document.getElementById('bpPaymentStatusFilter')?.value || '';
    let url = '/api/invoices/bp-payments?month=' + encodeURIComponent(month);
    if (status) url += '&status=' + encodeURIComponent(status);

    fetch(url).then(res => res.json()).then(data => {
        if (data.code === 200) {
            const tbody = document.querySelector('#bpPaymentTable tbody');
            tbody.innerHTML = '';
            bpPaymentRowMap.clear();
            if (!data.data || data.data.length === 0) {
                const tr = document.createElement('tr');
                const td = document.createElement('td');
                td.colSpan = showGl ? 8 : 7;
                td.className = 'text-center text-muted';
                td.textContent = SES.i18n.t('invoice.bpPayment.empty', '該当するBP支払はありません');
                tr.appendChild(td);
                tbody.appendChild(tr);
                return;
            }
            data.data.forEach(bp => {
                bpPaymentRowMap.set(String(bp.id), bp);
                const tr = document.createElement('tr');
                tr.dataset.bpPaymentId = String(bp.id);
                if (window.bpPaymentHighlightId && String(bp.id) === window.bpPaymentHighlightId) {
                    tr.classList.add('table-warning');
                }
                let indentStyle = '';
                let prefix = '';
                if (bp.layerOrder && bp.layerOrder > 1) {
                    indentStyle = `padding-left: ${(bp.layerOrder - 1) * 20}px; border-left: 3px solid #ccc;`;
                    prefix = '└ ';
                }
                const taxCell = showGl ? `<td class="small text-nowrap">${bpTaxSummaryHtml(bp)}</td>` : '';
                const taxBtn = showGl ? `<button type="button" class="btn btn-sm btn-outline-primary text-nowrap" onclick="openBpTaxModal(${bp.id})">${SES.escapeHtml(SES.i18n.t('invoice.bpTax.btn', '税・口座'))}</button>` : '';
                const journalBtn = showGl && bp.glEntryExists ? `<a href="/general-ledger/entries?bpPaymentId=${bp.id}" class="btn btn-sm btn-outline-info text-nowrap">${SES.escapeHtml(SES.i18n.t('invoice.btn.viewJournal', '仕訳'))}</a>` : '';
                tr.innerHTML = `
                    <td class="text-nowrap" style="${indentStyle}">${prefix}${bp.workMonth}</td>
                    <td class="name-cell">${SES.escapeHtml(bp.engineerName)}<br><small class="text-muted">${bp.payeeCompanyName ? SES.escapeHtml(bp.payeeCompanyName) : ''}</small></td>
                    <td class="name-cell">${SES.escapeHtml(bp.projectName)}</td>
                    <td class="text-end text-nowrap">￥${Number(bp.amount || 0).toLocaleString()}</td>
                    ${taxCell}
                    <td class="text-nowrap">${invoiceStatusBadge(bp.status)}</td>
                    <td class="text-nowrap">${bp.paidDate || ''}</td>
                    <td class="text-end text-nowrap"><div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1">${journalBtn}${taxBtn}${bp.status === '未払' ? `<button type="button" class="btn btn-sm btn-outline-success text-nowrap" onclick="updateBpPaymentStatus(${bp.id}, '支払済')">${SES.escapeHtml(SES.i18n.t('invoice.btn.bpConfirmPaymentRequest', '支払確定を申請'))}</button>` : ''}
                        ${bp.status === '支払済' ? `<button type="button" class="btn btn-sm btn-outline-warning text-nowrap" onclick="updateBpPaymentStatus(${bp.id}, '未払')">${SES.escapeHtml(SES.i18n.t('invoice.btn.bpChangePaymentRequest', '支払状態変更を申請'))}</button>` : ''}
                        <button type="button" class="btn btn-sm btn-outline-info text-nowrap" onclick="openBpPaymentLayerModal(${bp.workRecordId}, ${bp.id}, ${bp.layerOrder ? bp.layerOrder + 1 : 2})">${SES.escapeHtml(SES.i18n.t('invoice.bpPayment.layerAdd', '階層追加'))}</button>
                    </div></td>
                `;
                tbody.appendChild(tr);
            });
            const highlighted = tbody.querySelector('tr.table-warning');
            if (highlighted) highlighted.scrollIntoView({ behavior: 'smooth', block: 'center' });
        } else {
            SES.toast.error(data.message || SES.i18n.t('error.getDataFailed', 'BP支払一覧の取得に失敗しました。'));
        }
    }).catch(error => {
        console.error(error);
        SES.toast.error(SES.errorText(error, SES.i18n.t('error.getDataFailed', 'BP支払一覧の取得に失敗しました。')));
    });
}

function bpTaxSummaryHtml(bp) {
    if (bp.taxConfirmedFlag !== 1) {
        return `<span class="badge bg-warning text-dark">${SES.escapeHtml(SES.i18n.t('invoice.bpTax.unconfirmed', '税未確認'))}</span>`;
    }
    const tax = Number(bp.taxAmount || 0).toLocaleString();
    const gross = Number(bp.taxInclusiveAmount || (Number(bp.amount || 0) + Number(bp.taxAmount || 0))).toLocaleString();
    const invBadge = bp.invoiceRegisteredFlag === 1
        ? `<span class="badge bg-success">${SES.escapeHtml(SES.i18n.t('invoice.bpTax.registered', '登録有'))}</span>`
        : `<span class="badge bg-secondary">${SES.escapeHtml(SES.i18n.t('invoice.bpTax.transitional', [Math.round(Number(bp.deductibleRatio || 0) * 100)], '経過' + Math.round(Number(bp.deductibleRatio || 0) * 100) + '%'))}</span>`;
    const bearBadge = bp.companyBearsPaymentFlag === 0
        ? ` <span class="badge bg-light text-muted">${SES.escapeHtml(SES.i18n.t('invoice.bpTax.excluded', '支払外'))}</span>` : '';
    const taxLabel = SES.escapeHtml(SES.i18n.t('invoice.bpTax.summaryTax', '税'));
    const totalLabel = SES.escapeHtml(SES.i18n.t('invoice.bpTax.summaryTotal', '計'));
    return `${taxLabel}￥${tax} / ${totalLabel}￥${gross}<br>${invBadge}${bearBadge}`;
}

/** 税抜金額と消費税額から税込金額を出す。税額が空欄なら、保存の時にサーバーが計算する（#1906）。 */
function refreshBpTaxInclusive() {
    const base = document.getElementById('bpTaxExclusiveAmount').value;
    const tax = document.getElementById('bpTaxAmount').value;
    document.getElementById('bpTaxInclusiveAmount').textContent = base === '' ? ''
        : tax === '' ? SES.i18n.t('invoice.bpTax.autoCalc', '保存時に計算')
            : '￥' + (Number(base) + Number(tax)).toLocaleString();
}

/** 税抜金額を手で変えた時、計算で出した前の税額は古い。請求書から転記した税額は残す（#1906）。 */
function onBpTaxExclusiveInput() {
    if (!document.getElementById('bpTaxFromInvoice').checked) {
        document.getElementById('bpTaxAmount').value = '';
    }
    refreshBpTaxInclusive();
}

/** 1円以上の整数でなければ知らせる。空欄のまま「変えない」として保存しない（#1906）。 */
function isBpTaxAmountValid(amount) {
    if (Number.isInteger(amount) && amount > 0) return true;
    SES.toast.error(SES.i18n.t('error.bpPayment.amountInvalid', '金額は1円以上999,999,999,999円以下の整数で入力してください'));
    return false;
}

/** 税込で入っている金額を、合計を変えずに税抜と消費税へ分ける。請求書から転記した税額はそのまま使う（#1906）。 */
function splitBpTaxInclusive() {
    const gross = Number(document.getElementById('bpTaxExclusiveAmount').value);
    if (!isBpTaxAmountValid(gross)) return;
    const rate = Math.round(Number(document.getElementById('bpTaxRate').value) * 10000);
    const taxInput = document.getElementById('bpTaxAmount');
    const keepTax = document.getElementById('bpTaxFromInvoice').checked && taxInput.value !== '';
    const tax = keepTax ? Number(taxInput.value) : Math.floor(gross * rate / (10000 + rate));
    if (!isBpTaxAmountValid(gross - tax)) return;
    document.getElementById('bpTaxExclusiveAmount').value = String(gross - tax);
    taxInput.value = String(tax);
    // 続けて押して、二度引かないようにする。開き直すか、金額を入れ直すと押せる。
    document.getElementById('btnBpTaxSplit').disabled = true;
    refreshBpTaxInclusive();
}

function openBpTaxModal(id) {
    const bp = bpPaymentRowMap.get(String(id));
    if (!bp) return;
    document.getElementById('bpTaxPaymentId').value = String(bp.id);
    document.getElementById('bpTaxPaymentId').dataset.version = bp.version != null ? String(bp.version) : '';
    document.getElementById('bpTaxServiceEndDate').value = bp.serviceEndDate || '';
    document.getElementById('bpTaxRate').value = bp.taxRate != null ? Number(bp.taxRate).toFixed(4) : '0.1000';
    document.getElementById('bpTaxAmount').value = bp.taxAmount != null ? bp.taxAmount : '';
    document.getElementById('bpTaxExclusiveAmount').value = bp.amount != null ? bp.amount : '';
    document.getElementById('btnBpTaxSplit').disabled = false;
    refreshBpTaxInclusive();
    document.getElementById('bpTaxTransferFee').value = bp.bankTransferFee != null ? bp.bankTransferFee : '0';
    document.getElementById('bpTaxFromInvoice').checked = bp.taxAmountFromInvoice === 1;
    document.getElementById('bpTaxCompanyBears').checked = bp.companyBearsPaymentFlag !== 0;
    document.getElementById('bpTaxRecheck').checked = false;
    loadGlBankAccountsInto(document.getElementById('bpTaxBankAccount')).then(() => {
        document.getElementById('bpTaxBankAccount').value = bp.paidBankAccountId ? String(bp.paidBankAccountId) : '';
        bootstrap.Modal.getOrCreateInstance(document.getElementById('bpTaxModal')).show();
    });
}

document.addEventListener('DOMContentLoaded', () => {
    document.getElementById('btnBpTaxSplit')?.addEventListener('click', splitBpTaxInclusive);
    document.getElementById('bpTaxAmount')?.addEventListener('input', refreshBpTaxInclusive);
    document.getElementById('bpTaxExclusiveAmount')?.addEventListener('input', () => {
        document.getElementById('btnBpTaxSplit').disabled = false;
        onBpTaxExclusiveInput();
    });
    document.getElementById('btnSaveBpTax')?.addEventListener('click', () => {
        const id = document.getElementById('bpTaxPaymentId').value;
        const shownVersion = document.getElementById('bpTaxPaymentId').dataset.version;
        const amount = Number(document.getElementById('bpTaxExclusiveAmount').value);
        if (!isBpTaxAmountValid(amount)) return;
        const body = {
            version: shownVersion ? Number(shownVersion) : null,
            serviceEndDate: document.getElementById('bpTaxServiceEndDate').value || null,
            amount: amount,
            taxRate: Number(document.getElementById('bpTaxRate').value),
            taxAmount: document.getElementById('bpTaxAmount').value === '' ? null : Number(document.getElementById('bpTaxAmount').value),
            taxAmountFromInvoice: document.getElementById('bpTaxFromInvoice').checked,
            companyBearsPayment: document.getElementById('bpTaxCompanyBears').checked,
            recheckRegistration: document.getElementById('bpTaxRecheck').checked,
            paidBankAccountId: document.getElementById('bpTaxBankAccount').value ? Number(document.getElementById('bpTaxBankAccount').value) : null,
            bankTransferFee: document.getElementById('bpTaxTransferFee').value ? Number(document.getElementById('bpTaxTransferFee').value) : 0
        };
        fetch(`/api/general-ledger/bp-payments/${id}/tax`, {
            method: 'PUT',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify(body)
        }).then(r => r.json()).then(d => {
            if (d.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('bpTaxModal'))?.hide();
                SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
                loadBpPayments();
            } else {
                SES.toast.error(d.message || SES.i18n.t('common.error', '処理に失敗しました'));
            }
        });
    });
});

function openBpPaymentLayerModal(workRecordId, parentPaymentId, nextLayerOrder) {
    document.querySelector('#bpPaymentLayerForm [name="workRecordId"]').value = workRecordId;
    document.querySelector('#bpPaymentLayerForm [name="parentPaymentId"]').value = parentPaymentId;
    document.querySelector('#bpPaymentLayerForm [name="layerOrder"]').value = nextLayerOrder;
    document.querySelector('#bpPaymentLayerForm [name="amount"]').value = '';
    document.querySelector('#bpPaymentLayerForm [name="remarks"]').value = '';
    loadBpCompanySelector().then(() => {
        new bootstrap.Modal(document.getElementById('bpPaymentLayerModal')).show();
    });
}

/** BPマスタから支払先セレクタを構築する（会社名自由入力は禁止）。 */
function loadBpCompanySelector() {
    const select = document.getElementById('bpPaymentBpCompanyId');
    if (!select) {
        return Promise.resolve();
    }
    select.innerHTML = '<option value="">' + SES.escapeHtml(SES.i18n.t('common.select', '選択してください')) + '</option>';
    return fetch('/api/bp-companies?status=ACTIVE&page=1&size=500')
        .then(res => res.json())
        .then(resData => {
            if (resData.code !== 200 || !resData.data || !resData.data.records) {
                return;
            }
            resData.data.records.forEach(company => {
                const opt = document.createElement('option');
                opt.value = company.id;
                opt.textContent = company.legalName || ('BP#' + company.id);
                select.appendChild(opt);
            });
        })
        .catch(() => {
            /* 選択肢取得失敗時は空のまま。submit側でID必須を再検証する */
        });
}

document.addEventListener('DOMContentLoaded', () => {
    // ... existing init ...
    const btnSubmitLayer = document.getElementById('btnSubmitBpPaymentLayer');
    if (btnSubmitLayer) {
        btnSubmitLayer.addEventListener('click', () => {
            const form = document.getElementById('bpPaymentLayerForm');
            const workRecordId = form.querySelector('[name="workRecordId"]').value;
            const bpCompanyIdRaw = form.querySelector('[name="bpCompanyId"]').value;
            const bpCompanyId = bpCompanyIdRaw ? Number(bpCompanyIdRaw) : null;
            if (!bpCompanyId) {
                SES.toast.error(SES.i18n.t('error.bpPayment.bpCompanyRequired',
                    '支払先はBP会社IDで指定してください（会社名の自由入力は廃止されています）'));
                return;
            }
            const amountRaw = form.querySelector('[name="amount"]').value;
            const amount = Number(amountRaw);
            if (!amountRaw || !Number.isFinite(amount) || amount <= 0
                    || amount > 999999999999 || !Number.isInteger(amount)) {
                SES.toast.error(SES.i18n.t('error.bpPayment.amountInvalid',
                    '金額は1円以上999,999,999,999円以下の整数で入力してください'));
                return;
            }
            const remarks = form.querySelector('[name="remarks"]').value;
            if (remarks.length > 500) {
                SES.toast.error(SES.i18n.t('error.bpPayment.remarksTooLong', '備考は500文字以内で入力してください'));
                return;
            }
            const data = {
                parentPaymentId: form.querySelector('[name="parentPaymentId"]').value,
                layerOrder: parseInt(form.querySelector('[name="layerOrder"]').value, 10),
                bpCompanyId: bpCompanyId,
                amount: amount,
                remarks: remarks,
                status: '未払'
            };

            fetch(`/api/work-records/${workRecordId}/bp-payments`, {
                method: 'POST',
                headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
                body: JSON.stringify(data)
            }).then(res => res.json()).then(resData => {
                if (resData.code === 200) {
                    bootstrap.Modal.getInstance(document.getElementById('bpPaymentLayerModal')).hide();
                    loadBpPayments();
                } else {
                    SES.toast.error(resData.message || SES.i18n.t('common.msg.saveFail', '保存に失敗しました'));
                }
            });
        });
    }
});

async function updateBpPaymentStatus(id, status) {
    // ブラウザ標準prompt/confirmではなくSwalで日付形式を検証してから申請する（#407）
    let paidDate = null;
    const theme = (SES.swal && typeof SES.swal.themeConfig === 'function') ? SES.swal.themeConfig() : {};
    if (status === '支払済') {
        const result = await Swal.fire({
            title: SES.i18n.t('invoice.prompt.paymentDate', '支払日を入力してください'),
            input: 'date',
            inputValue: getLocalDateString(),
            inputAttributes: { max: getLocalDateString() },
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
            inputValidator: (value) => {
                const normalized = window.SesDatePicker ? SesDatePicker.normalize('date', value) : value;
                if (!normalized || !/^\d{4}-\d{2}-\d{2}$/.test(normalized)) {
                    return SES.i18n.t('invoice.bpPayment.paymentDateInvalid', '支払日を正しい日付で入力してください');
                }
                const input = document.querySelector('.swal2-input');
                if (input) input.value = normalized;
                return undefined;
            },
            ...theme
        });
        if (!result.isConfirmed) return;
        paidDate = result.value;
    } else {
        const result = await Swal.fire({
            title: SES.i18n.t('common.title.confirm', '確認'),
            text: SES.i18n.t('invoice.confirm.changeStatus', { status: SES.i18n.t('invoice.status.' + status, status) }),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
            ...theme
        });
        if (!result.isConfirmed) return;
    }

    fetch(`/api/invoices/bp-payments/${id}`, {
        method: 'PUT',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({ status, paidDate })
    }).then(res => res.json()).then(data => {
        if (data.code === 200) {
            SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
            loadBpPayments();
        } else {
            SES.toast.error(data.message || SES.i18n.t('error.getDataFailed', '支払状態の変更申請に失敗しました。'));
        }
    }).catch(error => {
        console.error(error);
        SES.toast.error(SES.errorText(error, SES.i18n.t('error.getDataFailed', '支払状態の変更申請に失敗しました。')));
    });
}

// ===== 債権管理（ar-management / P2） =====

let currentPaymentInvoiceId = null;
// 入金残高の基準は原請求額ではなく実効請求額（返還分を差し引いた額。#999）。
let currentPaymentInvoiceTotal = 0;

function openPaymentModal(invoiceId, invoiceNo, total) {
    currentPaymentInvoiceId = invoiceId;
    currentPaymentInvoiceTotal = total;
    document.getElementById('paymentInvoiceNo').textContent = invoiceNo;
    const paidDateInput = document.querySelector('#paymentForm [name="paidDate"]');
    paidDateInput.max = getLocalDateString();
    paidDateInput.value = getLocalDateString();
    document.querySelector('#paymentForm [name="amount"]').value = '';
    document.querySelector('#paymentForm [name="fee"]').value = '0';
    document.querySelector('#paymentForm [name="remarks"]').value = '';
    const bankWrap = document.getElementById('paymentBankAccountWrap');
    if (bankWrap) {
        const showBank = isGlLedgerVisible();
        bankWrap.classList.toggle('d-none', !showBank);
        if (showBank) loadGlBankAccountsInto(document.getElementById('paymentBankAccountSelect'));
    }
    loadPayments();
    new bootstrap.Modal(document.getElementById('paymentModal')).show();
}

function loadPayments() {
    const includeCancelled = isGlEnabled();
    fetch(`/api/invoices/${currentPaymentInvoiceId}/payments${includeCancelled ? '?includeCancelled=true' : ''}`)
        .then(res => res.json()).then(data => {
            if (data.code !== 200) return;
            const tbody = document.querySelector('#paymentHistoryTable tbody');
            tbody.innerHTML = '';
            let paid = 0;
            data.data.forEach(p => {
                const cancelled = p.cancelledFlag === 1;
                if (!cancelled) {
                    paid += Number(p.amount) + Number(p.fee || 0);
                }
                const tr = document.createElement('tr');
                if (cancelled) tr.className = 'text-muted text-decoration-line-through';
                const cancelBadge = cancelled
                    ? ` <span class="badge bg-secondary">${SES.escapeHtml(SES.i18n.t('invoice.payment.cancelled', '取消済'))}</span>${p.cancelReason ? ' ' + SES.escapeHtml(p.cancelReason) : ''}` : '';
                const journalLink = isGlLedgerVisible() && p.glEntryExists
                    ? `<a href="/general-ledger/entries?invoicePaymentId=${p.id}" class="btn btn-sm btn-outline-info text-nowrap me-1">${SES.escapeHtml(SES.i18n.t('invoice.btn.viewJournal', '仕訳'))}</a>` : '';
                const actionCell = journalLink + (cancelled ? ''
                    : `<button class="btn btn-sm btn-outline-danger" onclick="deletePayment(${p.id})">${SES.escapeHtml(SES.i18n.t('invoice.payment.cancelBtn', '取消'))}</button>`);
                tr.innerHTML = `
                    <td class="text-nowrap">${SES.escapeHtml(p.paidDate)}</td>
                    <td class="text-end text-nowrap">￥${Number(p.amount).toLocaleString()}</td>
                    <td class="text-end text-nowrap">￥${Number(p.fee || 0).toLocaleString()}</td>
                    <td>${p.remarks ? SES.escapeHtml(p.remarks) : ''}${cancelBadge}</td>
                    <td>${actionCell}</td>`;
                tbody.appendChild(tr);
            });
            if (!data.data.length) tbody.innerHTML = SES.emptyRowHtml(5);
            const balance = currentPaymentInvoiceTotal - paid;
            const balanceEl = document.getElementById('paymentBalance');
            balanceEl.textContent = '￥' + balance.toLocaleString();
            document.getElementById('paymentRemaining').textContent =
                balance > 0 ? SES.i18n.t('invoice.payment.remaining', [balance.toLocaleString()], 'あと {0} 円で入金済') : '';
            
            const disableForm = balance <= 0;
            document.querySelector('#paymentForm [name="amount"]').disabled = disableForm;
            document.querySelector('#paymentForm [name="fee"]').disabled = disableForm;
            document.querySelector('#paymentForm [name="paidDate"]').disabled = disableForm;
            document.querySelector('#paymentForm [name="remarks"]').disabled = disableForm;
            document.getElementById('btnSubmitPayment').disabled = disableForm;
        });
}

function submitPayment() {
    const btnPay = document.getElementById('btnSubmitPayment');
    if (btnPay && btnPay.disabled) return;
    const amount = parseFloat(document.querySelector('#paymentForm [name="amount"]').value);
    const fee = parseFloat(document.querySelector('#paymentForm [name="fee"]').value) || 0;
    const paidDate = document.querySelector('#paymentForm [name="paidDate"]').value;
    const remarks = document.querySelector('#paymentForm [name="remarks"]').value;
    const bankAccountEl = document.getElementById('paymentBankAccountSelect');
    const bankAccountId = (bankAccountEl && bankAccountEl.value) ? Number(bankAccountEl.value) : null;
    if (!amount || amount <= 0 || !paidDate) {
        // 生成モーダル用の「顧客IDと対象月」ではなく、入金の入力項目を示す（#530）
        SES.toast.error(SES.i18n.t('invoice.payment.inputRequired', '入金額（0より大きい金額）と入金日を入力してください'));
        return;
    }
    if (btnPay) btnPay.disabled = true;
    fetch(`/api/invoices/${currentPaymentInvoiceId}/payments`, {
        method: 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({ amount, fee, paidDate, remarks, bankAccountId })
    }).then(res => res.json()).then(data => {
        if (data.code === 200) {
            document.querySelector('#paymentForm [name="amount"]').value = '';
            document.querySelector('#paymentForm [name="fee"]').value = '0';
            document.querySelector('#paymentForm [name="remarks"]').value = '';
            loadPayments();
            loadInvoices();
        } else {
            SES.toast.error(data.message);
        }
    }).finally(() => { if (btnPay) btnPay.disabled = false; });
}

function deletePayment(paymentId) {
    Swal.fire({
        title: SES.i18n.t('common.title.confirm', '確認'),
        text: SES.i18n.t('invoice.payment.deleteConfirm', 'この入金記録を取り消しますか？（履歴は残ります）'),
        input: 'text',
        inputPlaceholder: SES.i18n.t('invoice.payment.cancelReasonPlaceholder', '取消理由（任意）'),
        icon: 'warning',
        showCancelButton: true
    }).then(result => {
        if (!result.isConfirmed) return;
        const reason = result.value ? result.value.trim() : '';
        const qs = reason ? ('?reason=' + encodeURIComponent(reason)) : '';
        fetch(`/api/invoices/${currentPaymentInvoiceId}/payments/${paymentId}${qs}`, {
            method: 'DELETE',
            headers: SES.csrf.header()
        }).then(res => res.json()).then(data => {
            if (data.code === 200) {
                loadPayments();
                loadInvoices();
                // 入金消込の取消でfreee側に消込が残る場合は、削除は済んでいるがfreeeで手動の取消が必要な旨を警告する
                const warnings = (data.data && Array.isArray(data.data.warnings)) ? data.data.warnings : [];
                if (warnings.length > 0) {
                    Swal.fire({
                        title: SES.i18n.t('accounting.job.actionRequired', '要対応'),
                        text: warnings.map(key => SES.i18n.t(key)).join('\n'),
                        icon: 'warning'
                    });
                }
            } else {
                SES.toast.error(data.message);
            }
        });
    });
}

// ----- エイジング -----
function loadAging() {
    const asOf = document.getElementById('agingAsOf').value;
    let url = '/api/invoices/aging';
    if (asOf) url += '?asOf=' + asOf;
    let failureReason = null;
    // 空の表のままにせず失敗と再試行を残す。前の基準日の合計も消す
    const showFailure = () => {
        document.querySelector('#agingTable tfoot').innerHTML = '';
        SES.listLoadError.show('#agingTable tbody', 9, loadAging, failureReason);
    };
    fetch(url).then(res => {
        failureReason = SES.listLoadError.reasonOfResponse(res);
        return res.json();
    }).then(data => {
        if (data.code !== 200) {
            showFailure();
            return;
        }
        const tbody = document.querySelector('#agingTable tbody');
        tbody.innerHTML = '';
        const cols = ['unsent', 'notDue', 'd1to30', 'd31to60', 'd61to90', 'd91plus', 'noDueDate', 'balance'];
        (data.data.rows || []).forEach(r => {
            const tr = document.createElement('tr');
            let cells = `<td class="name-cell">${SES.escapeHtml(r.customerName || '')}</td>`;
            cols.forEach(c => {
                const val = Number(r[c] || 0);
                const str = `￥${val.toLocaleString()}`;
                // 合計列(balance)は区分ではないためドリルダウン対象外。区分セルのみ明細を開ける（R3R-22）。
                if (val > 0 && r.customerId && c !== 'balance') {
                    cells += `<td class="text-end text-nowrap"><a href="#" class="aging-cell text-info" data-customer-id="${SES.escapeHtml(String(r.customerId))}" data-bucket="${SES.escapeHtml(c)}">${str}</a></td>`;
                } else {
                    cells += `<td class="text-end text-nowrap">${str}</td>`;
                }
            });
            tr.innerHTML = cells;
            tbody.appendChild(tr);
        });
        if (!(data.data.rows || []).length) tbody.innerHTML = SES.emptyRowHtml(9, SES.i18n.t('invoice.empty'));
        tbody.querySelectorAll('.aging-cell').forEach(a => {
            a.addEventListener('click', (e) => {
                e.preventDefault();
                showAgingDetail(a.dataset.customerId, a.dataset.bucket);
            });
        });
        const t = data.data.total || {};
        const tfoot = document.querySelector('#agingTable tfoot');
        let tcells = `<td><strong>${SES.i18n.t('common.total', '合計')}</strong></td>`;
        cols.forEach(c => { tcells += `<td class="text-end text-nowrap"><strong>￥${Number(t[c] || 0).toLocaleString()}</strong></td>`; });
        tfoot.innerHTML = `<tr>${tcells}</tr>`;
    }).catch(error => {
        console.error(error);
        showFailure();
    });
}

// エイジングのセルを構成する請求書明細をmodalで表示する（R3R-22）。
function showAgingDetail(customerId, bucket) {
    const asOf = document.getElementById('agingAsOf').value;
    let url = `/api/invoices/aging/detail?customerId=${encodeURIComponent(customerId)}&bucket=${encodeURIComponent(bucket)}`;
    if (asOf) url += '&asOf=' + encodeURIComponent(asOf);
    fetch(url).then(res => res.json()).then(data => {
        if (data.code !== 200) { SES.toast.error(data.message); return; }
        const rows = data.data || [];
        const today = asOf ? new Date(asOf) : new Date();
        let html = '<div class="table-responsive"><table class="table table-sm table-dark table-bordered"><thead><tr>'
            + '<th>' + SES.escapeHtml(SES.i18n.t('invoice.agingDetail.invoiceNo')) + '</th>'
            + '<th class="text-end">' + SES.escapeHtml(SES.i18n.t('invoice.payment.balance')) + '</th>'
            + '<th>' + SES.escapeHtml(SES.i18n.t('invoice.table.dueDate')) + '</th>'
            + '<th class="text-end">' + SES.escapeHtml(SES.i18n.t('invoice.agingDetail.overdueDays')) + '</th></tr></thead><tbody>';
        rows.forEach(r => {
            let days = '';
            if (r.dueDate) {
                const d = Math.floor((today - new Date(r.dueDate)) / 86400000);
                days = d > 0 ? SES.escapeHtml(SES.i18n.t('invoice.agingDetail.days', [d])) : '-';
            }
            html += `<tr><td>${SES.escapeHtml(r.invoiceNo || '')}</td>`
                + `<td class="text-end">￥${Number(r.balance || 0).toLocaleString()}</td>`
                + `<td>${SES.escapeHtml(r.dueDate || '')}</td>`
                + `<td class="text-end">${days}</td></tr>`;
        });
        html += '</tbody></table></div>';
        if (rows.length === 0) html = '<div class="text-muted">' + SES.escapeHtml(SES.i18n.t('invoice.empty')) + '</div>';
        Swal.fire({ title: SES.i18n.t('invoice.agingDetail.title'), html: html, width: 640, ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {}) });
    }).catch(err => SES.toast.error(SES.errorText(err)));
}

function exportAging() {
    const asOf = document.getElementById('agingAsOf').value;
    let url = '/api/invoices/aging-export';
    if (asOf) url += '?asOf=' + asOf;
    window.location.href = url;
}

// ----- 督促メール -----
let currentReminderInvoiceId = null;
let isBulkReminder = false;
let selectedInvoiceIds = [];

/**
 * 督促に使える雛形だけに絞り、初期選択を決める（#1217）。
 * サーバーも種別「請求督促」だけを返すが、画面側でも絞って要員提案メール等を並べない。
 * 初期選択はシードの「請求督促メール」、無ければ先頭。使える雛形が無ければ null。
 */
function reminderTemplatesOnly(templates) {
    return (templates || []).filter(t => t && (t.templateType === '請求督促' || t.templateName === '請求督促メール'));
}

function pickReminderTemplateId(templates) {
    const usable = reminderTemplatesOnly(templates);
    if (usable.length === 0) return null;
    const seed = usable.find(t => t.templateName === '請求督促メール');
    return (seed || usable[0]).id;
}

/** 送信先担当者の初期選択（#1217）。主担当（★）でメールのある担当者、居なければ ''（旧連絡先）。 */
function pickReminderRecipientId(candidates) {
    const primary = (candidates || []).find(c => c && c.primaryFlag === 1 && c.email);
    return primary ? String(primary.id) : '';
}

/** 督促ステータスの表示名（#1217。SENT 等を英語のまま出さない）。 */
function reminderStatusLabel(status) {
    if (!status) return '';
    if (SES.i18n && typeof SES.i18n.e === 'function') {
        return SES.i18n.e('mailDeliveryStatus', status);
    }
    return status;
}

/** 一括督促の理由（i18nキー）の表示名（#1217。キーをそのまま出さない）。 */
function reminderReasonLabel(reason) {
    if (!reason) return '';
    const messages = (typeof window !== 'undefined' && window.SES_MESSAGES) || {};
    if (messages[reason]) return SES.i18n.t(reason);
    return SES.i18n.t('error.invoice.reminderFailed', '督促メールの送信に失敗しました');
}

/** 督促雛形を読み込み、請求督促メールを初期選択する（行督促・一括督促で共通）。 */
function loadReminderTemplates() {
    const sel = document.getElementById('reminderTemplate');
    sel.innerHTML = '';
    fetch('/api/invoices/reminder-templates').then(res => res.json()).then(data => {
        if (data.code !== 200) return;
        const usable = reminderTemplatesOnly(data.data);
        if (usable.length === 0) {
            const opt = document.createElement('option');
            opt.value = '';
            opt.textContent = SES.i18n.t('invoice.reminder.noTemplate',
                '請求督促のテンプレートがありません。メールテンプレートで種別「請求督促」の雛形を作成してください');
            sel.appendChild(opt);
            return;
        }
        usable.forEach(t => {
            const opt = document.createElement('option');
            opt.value = t.id;
            opt.textContent = t.templateName;
            sel.appendChild(opt);
        });
        sel.value = String(pickReminderTemplateId(usable));
    });
}

/**
 * 督促の対象請求書の請求額・入金済み・残高を表に出す（#1512）。
 * 残高はサーバー（エイジングと同じ計算）の値をそのまま出し、画面で計算しない。
 * 合計だけは表示中の残高の足し算（一括の時に出す）。
 */
let reminderBalanceRequestSeq = 0;
function loadReminderBalances(invoiceIds) {
    const wrap = document.getElementById('reminderBalanceWrap');
    const tbody = document.querySelector('#reminderBalanceTable tbody');
    const totalRow = document.getElementById('reminderBalanceTotalRow');
    if (!tbody) return;
    // 別の請求書で開き直した後に古い応答が届いても、前の残高を出さない。
    const seq = ++reminderBalanceRequestSeq;
    tbody.innerHTML = '';
    if (wrap) wrap.style.display = 'none';
    if (totalRow) totalRow.style.display = 'none';
    const ids = (invoiceIds || []).filter(id => id != null);
    if (ids.length === 0) return;
    fetch('/api/invoices/reminder-balances?invoiceIds=' + ids.map(encodeURIComponent).join(','))
        .then(res => res.json()).then(data => {
            if (seq !== reminderBalanceRequestSeq || data.code !== 200) return;
            if (!(data.data || []).length) return;
            if (wrap) wrap.style.display = '';
            let balanceTotal = 0;
            (data.data || []).forEach(r => {
                // 未収残高の合計なので、負の残高（過入金・返還超過）で相殺しない。
                balanceTotal += Math.max(Number(r.balance || 0), 0);
                const tr = document.createElement('tr');
                tr.innerHTML = `
                    <td class="text-nowrap font-monospace">${SES.escapeHtml(r.invoiceNo || '')}</td>
                    <td>${SES.escapeHtml(r.customerName || '-')}</td>
                    <td class="text-nowrap">${SES.escapeHtml(r.dueDate || '-')}</td>
                    <td class="text-end text-nowrap">￥${Number(r.total || 0).toLocaleString()}</td>
                    <td class="text-end text-nowrap">￥${Number(r.paidTotal || 0).toLocaleString()}</td>
                    <td class="text-end text-nowrap fw-bold">￥${Number(r.balance || 0).toLocaleString()}</td>
                `;
                tbody.appendChild(tr);
            });
            if (totalRow && ids.length > 1) {
                document.getElementById('reminderBalanceTotal').textContent =
                    '￥' + balanceTotal.toLocaleString();
                totalRow.style.display = '';
            }
        }).catch(() => { /* 残高が取れなくても督促自体は続けられる */ });
}

function openReminderModal(invoiceId, invoiceNo) {
    currentReminderInvoiceId = invoiceId;
    isBulkReminder = false;
    document.getElementById('reminderInvoiceNo').textContent = invoiceNo;
    document.getElementById('history-reminder-li').style.display = 'block';

    loadReminderTemplates();
    loadReminderBalances([invoiceId]);
    const recipientBlock = document.getElementById('reminderRecipientBlock');
    if (recipientBlock) recipientBlock.style.display = 'block';
    const bulkNote = document.getElementById('reminderBulkRecipientNote');
    if (bulkNote) bulkNote.style.display = 'none';

    const recipient = document.getElementById('reminderRecipient');
    if (recipient) {
        recipient.innerHTML = `<option value="">${SES.i18n.t('invoice.reminder.legacyRecipient', '顧客の旧連絡先を使用')}</option>`;
        fetch(`/api/invoices/${invoiceId}/recipient-candidates`).then(res => res.json()).then(data => {
            if (data.code === 200) {
                data.data.forEach(c => {
                    const opt = document.createElement('option');
                    opt.value = c.id;
                    opt.textContent = `${c.name} (${c.email || '-'})${c.primaryFlag === 1 ? ' ★' : ''}`;
                    recipient.appendChild(opt);
                });
                // 初期選択は主担当（★）。旧連絡先は明示的に選んだときだけ使う（#1217）。
                recipient.value = pickReminderRecipientId(data.data);
            }
        });
    }

    fetch(`/api/invoices/${invoiceId}/reminders`).then(res => res.json()).then(data => {
        if (data.code === 200) {
            const tbody = document.querySelector('#reminderHistoryTable tbody');
            tbody.innerHTML = '';
            data.data.forEach(r => {
                const tr = document.createElement('tr');
                tr.innerHTML = `
                    <td>${SES.escapeHtml(r.sentAt || r.failedAt || r.queuedAt || '')}</td>
                    <td>${SES.escapeHtml(r.recipient || '')}</td>
                    <td>${SES.escapeHtml(r.subject || '')}</td>
                    <td>${SES.escapeHtml(reminderStatusLabel(r.status))}</td>
                    <td>${SES.escapeHtml(r.errorMessage || '')}</td>
                `;
                tbody.appendChild(tr);
            });
            if (!data.data.length) tbody.innerHTML = SES.emptyRowHtml(5);
        }
    });

    const sendTab = document.getElementById('send-reminder-tab');
    if(sendTab) new bootstrap.Tab(sendTab).show();

    new bootstrap.Modal(document.getElementById('reminderModal')).show();
}

/**
 * 一括督促の行結果を数える。メール送信は非同期のため、サーバーは送信の受付（QUEUED）を返し、送信の結果は履歴で確かめる。
 * QUEUED（とドライランのDRY_RUN）は失敗ではなく「送信受付」に数える（失敗と数えると利用者が再送し、督促が重複する。
 * RB-PRERUN 追加 P2-1）。SENT・SKIPPED 以外で受付でもない状態（FAILED 等）だけを失敗に数える。
 */
function countBulkReminderResults(rows) {
    const counts = { sent: 0, accepted: 0, skipped: 0, failed: 0 };
    (rows || []).forEach(r => {
        const status = r ? r.status : null;
        if (status === 'SENT') counts.sent++;
        else if (status === 'QUEUED' || status === 'DRY_RUN') counts.accepted++;
        else if (status === 'SKIPPED') counts.skipped++;
        else counts.failed++;
    });
    return counts;
}

function submitReminder() {
    const templateId = document.getElementById('reminderTemplate').value;
    if (!templateId) {
        SES.toast.error(SES.i18n.t('invoice.reminder.noTemplate',
            '請求督促のテンプレートがありません。メールテンプレートで種別「請求督促」の雛形を作成してください'));
        return;
    }

    // 送信中はボタンを無効化して二重督促を防ぎ、成功・失敗どちらでも finally で戻す。
    const submitButton = document.getElementById('btnSubmitReminder');
    if (submitButton && submitButton.disabled) return;
    if (submitButton) submitButton.disabled = true;
    const reenableSubmitButton = () => { if (submitButton) submitButton.disabled = false; };

    if (isBulkReminder) {
        fetch('/api/invoices/reminders', {
            method: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            body: JSON.stringify({ invoiceIds: selectedInvoiceIds, templateId: Number(templateId) })
        }).then(res => res.json()).then(data => {
            if (data.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('reminderModal')).hide();
                const counts = countBulkReminderResults(data.data);
                const tbody = document.querySelector('#bulkReminderResultTable tbody');
                tbody.innerHTML = '';
                data.data.forEach(r => {
                    const tr = document.createElement('tr');
                    tr.innerHTML = `
                        <td>${SES.escapeHtml(r.invoiceNo || '—')}</td>
                        <td>${SES.escapeHtml(reminderStatusLabel(r.status))}</td>
                        <td>${SES.escapeHtml(reminderReasonLabel(r.reason))}</td>
                    `;
                    tbody.appendChild(tr);
                });
                document.getElementById('bulkSentCount').textContent = counts.sent;
                document.getElementById('bulkAcceptedCount').textContent = counts.accepted;
                document.getElementById('bulkSkippedCount').textContent = counts.skipped;
                document.getElementById('bulkFailedCount').textContent = counts.failed;
                new bootstrap.Modal(document.getElementById('bulkReminderResultModal')).show();
            } else {
                SES.toast.error(data.message);
            }
        }).finally(reenableSubmitButton);
        return;
    }

    const contactId = document.getElementById('reminderRecipient')?.value || null;
    fetch(`/api/invoices/${currentReminderInvoiceId}/reminder`, {
        method: 'POST',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({
            templateId: Number(templateId),
            contactId: contactId ? Number(contactId) : null,
            // 担当者を選ばずに送るのは「旧連絡先を使用」の明示選択（主担当への自動切替と区別する。#1217）
            useLegacyRecipient: !contactId
        })
    }).then(res => res.json()).then(data => {
        if (data.code === 200) {
            bootstrap.Modal.getInstance(document.getElementById('reminderModal')).hide();
            if (data.data && data.data.status === 'FAILED') {
                SES.toast.error(SES.i18n.t('invoice.reminder.sendFailed', 'メール送信に失敗しました'));
            } else {
                // 送信は非同期のため、成功の応答は送信の受付（QUEUED / DRY_RUN）で送信の完了ではない（RB-POSTLAUNCH E-1）
                SES.toast.success(SES.i18n.t('invoice.reminder.sent', '督促メールの送信を受け付けました。送信結果は督促履歴で確認できます'));
            }
        } else {
            SES.toast.error(data.message);
        }
    }).finally(reenableSubmitButton);
}

document.addEventListener('DOMContentLoaded', () => {
    const selectAll = document.getElementById('selectAllInvoices');
    if (selectAll) {
        selectAll.addEventListener('change', function() {
            const checked = this.checked;
            document.querySelectorAll('.invoice-select').forEach(cb => cb.checked = checked);
        });
    }

    const btnBulk = document.getElementById('btnBulkReminder');
    if (btnBulk) {
        btnBulk.addEventListener('click', () => {
            const checkedCbs = document.querySelectorAll('.invoice-select:checked');
            if (checkedCbs.length === 0) {
                SES.toast.error(SES.i18n.t('invoice.alert.selectRequired', '請求書を選択してください'));
                return;
            }
            selectedInvoiceIds = Array.from(checkedCbs).map(cb => Number(cb.value));
            isBulkReminder = true;
            currentReminderInvoiceId = null;
            document.getElementById('reminderInvoiceNo').textContent =
                SES.i18n.t('invoice.reminder.bulkTitle', [selectedInvoiceIds.length], '一括 {0}件')
                    .replace('{0}', selectedInvoiceIds.length);
            document.getElementById('history-reminder-li').style.display = 'none';
            // 一括は顧客ごとに主担当→旧連絡先で宛先が決まる。単一の送信先担当者は選ばせない（#1217）。
            const recipientBlock = document.getElementById('reminderRecipientBlock');
            if (recipientBlock) recipientBlock.style.display = 'none';
            const bulkNote = document.getElementById('reminderBulkRecipientNote');
            if (bulkNote) bulkNote.style.display = 'block';

            loadReminderTemplates();
            loadReminderBalances(selectedInvoiceIds);

            const sendTab = document.getElementById('send-reminder-tab');
            if(sendTab) new bootstrap.Tab(sendTab).show();

            new bootstrap.Modal(document.getElementById('reminderModal')).show();
        });
    }

    const btnBulkSend = document.getElementById('btnBulkSend');
    if (btnBulkSend) btnBulkSend.addEventListener('click', openBulkSendModal);
    const btnSubmitBulkSend = document.getElementById('btnSubmitBulkSend');
    if (btnSubmitBulkSend) btnSubmitBulkSend.addEventListener('click', submitBulkSend);

    const btnPay = document.getElementById('btnSubmitPayment');
    if (btnPay) btnPay.addEventListener('click', submitPayment);
    const btnAging = document.getElementById('btnLoadAging');
    if (btnAging) btnAging.addEventListener('click', loadAging);
    const btnAgingExport = document.getElementById('btnExportAging');
    if (btnAgingExport) btnAgingExport.addEventListener('click', exportAging);
    const btnReminder = document.getElementById('btnSubmitReminder');
    if (btnReminder) btnReminder.addEventListener('click', submitReminder);
    const agingTab = document.getElementById('aging-tab');
    if (agingTab) agingTab.addEventListener('shown.bs.tab', loadAging);
});

function getLocalDateString() {
    return SES.util.getLocalDateString();
}

// 請求書一覧の顧客絞り込み用選択肢（#252）
function loadInvoiceCustomerFilterOptions() {
    const sel = document.getElementById('invoiceCustomerFilter');
    if (!sel) return;
    fetch('/api/customers/options').then(res => res.json()).then(data => {
        if (data.code !== 200) return;
        (data.data || []).forEach(c => {
            const opt = document.createElement('option');
            opt.value = c.id;
            opt.textContent = c.name || '';
            sel.appendChild(opt);
        });
        if (window.invoicePrefillCustomerId) sel.value = String(window.invoicePrefillCustomerId);
    }).catch(() => { /* 絞り込み選択肢が取れなくても一覧表示は続ける */ });
}

function loadGenerateCustomerOptions() {
    const sel = document.querySelector('#generateForm [name="customerId"]');
    if (!sel) return Promise.resolve();
    const preselect = window.invoicePrefillCustomerId || sel.value || '';
    return fetch('/api/customers/options')
        .then(res => res.json())
        .then(data => {
            if (data.code !== 200) {
                throw new Error(data.message || SES.i18n.t('error.getDataFailed', '顧客一覧の取得に失敗しました。'));
            }
            const list = data.data || [];
            sel.innerHTML = '<option value="">' + SES.escapeHtml(SES.i18n.t('contract.customer.select')) + '</option>';
            list.forEach(c => {
                const opt = document.createElement('option');
                opt.value = c.id;
                opt.textContent = c.name || '';
                sel.appendChild(opt);
            });
            if (preselect) sel.value = String(preselect);
        })
        .catch(error => {
            console.error(error);
            SES.toast.error(SES.errorText(error, SES.i18n.t('invoice.msg.customerListFetchFailed')));
        });
}

function openDigitalInvoiceModal(invoiceId) {
    SES.api.get(`/api/digital-invoices/preview/${encodeURIComponent(invoiceId)}`).then(data => {
        let html = `<p>${SES.escapeHtml(SES.i18n.t('invoice.digital.deliveryPreference', '顧客の送付設定'))}: <strong>${SES.escapeHtml(data.deliveryPreference || '-')}</strong></p>`;

        (data.warnings || []).forEach(key => {
            html += `<p class="text-danger"><i class="bi bi-exclamation-triangle"></i> ${SES.escapeHtml(SES.i18n.t(key, key))}</p>`;
        });
        if (data.deliveryPreference === 'EMAIL') {
            html += `<p class="text-info"><i class="bi bi-envelope"></i> ${SES.escapeHtml(SES.i18n.t('invoice.digital.emailPdf', 'メールにPDFを添付して送信します。'))}</p>`;
        } else {
            html += `<p class="text-warning"><i class="bi bi-file-pdf"></i> ${SES.escapeHtml(SES.i18n.t('invoice.digital.manual', '手動で送付済みにマークします。（自動送信は行われません）'))}</p>`;
        }

        Swal.fire({
            title: SES.i18n.t('invoice.digital.send', '請求書送付'),
            html: html,
            icon: 'info',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('invoice.digital.sendButton', '送付する'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
            showConfirmButton: data.canSend,
            ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
        }).then((result) => {
            if (result.isConfirmed) {
                dispatchDigitalInvoice(invoiceId);
            }
        });
    }).catch(error => {
        console.error(error);
        SES.toast.error(SES.errorText(error, SES.i18n.t('invoice.digital.previewFailed', '請求書送付情報の取得に失敗しました。')));
    });
}

function dispatchDigitalInvoice(invoiceId) {
    // #1126: ここでは顧客へメールを送らない。送付の承認申請（invoice.send）だけを行い、
    // 承認完了後にサーバー側（InvoiceApprovalAdapter）がPDF添付メールを送る。
    // 以前は dispatch（メール送信）を先に呼んでいたため、承認前・却下後でも顧客へ届いていた。
    updateInvoiceSentStatus(invoiceId).then(() => {
        SES.toast.success(SES.i18n.t('approval.requestSubmitted', '申請を受け付けました。承認完了後に反映されます。'));
        return loadInvoices();
    }).catch(error => {
        console.error(error);
        SES.toast.error(SES.errorText(error, SES.i18n.t('invoice.digital.dispatchFailed', '請求書の送付処理に失敗しました。')));
    });
}

// ===== #1867 請求書の一括送付 =====
// 1枚ずつの送付と同じく、ここでは承認の申請だけを行い、メールは承認の後にサーバーが請求書ごとに送る。
let bulkSendRows = [];

function bulkSendMoney(value) {
    return '￥' + Number(value || 0).toLocaleString();
}

function openBulkSendModal() {
    const ids = Array.from(document.querySelectorAll('.invoice-select:checked')).map(cb => Number(cb.value));
    if (ids.length === 0) {
        SES.toast.error(SES.i18n.t('invoice.alert.selectRequired'));
        return;
    }
    SES.once('invoice.bulkSend.preview', () =>
        SES.api.get(`/api/invoices/bulk-send/preview?invoiceIds=${ids.join(',')}`).then(rows => {
            bulkSendRows = rows || [];
            renderBulkSendPreview();
            new bootstrap.Modal(document.getElementById('bulkSendModal')).show();
        }).catch(error => {
            console.error(error);
            SES.toast.error(SES.errorText(error, SES.i18n.t('invoice.bulkSend.previewFailed')));
        }));
}

function renderBulkSendPreview() {
    const targets = bulkSendRows.filter(row => row.sendable);
    const total = targets.reduce((sum, row) => sum + Number(row.total || 0), 0);
    document.getElementById('bulkSendSummary').textContent = SES.i18n.t('invoice.bulkSend.summary',
        [bulkSendRows.length, targets.length, bulkSendMoney(total), bulkSendRows.length - targets.length]);
    renderBulkSendRows(row => {
        const lines = [`<span class="status-badge ${row.sendable ? 'status-info' : 'status-danger'} text-nowrap">${SES.escapeHtml(SES.i18n.t(row.sendable ? 'invoice.bulkSend.ok' : 'invoice.bulkSend.ng'))}</span>`];
        if (row.reason) lines.push(`<div class="text-danger">${SES.escapeHtml(row.reason)}</div>`);
        (row.warnings || []).forEach(key => lines.push(`<div class="text-warning-emphasis small"><i class="bi bi-exclamation-triangle"></i> ${SES.escapeHtml(SES.i18n.t(key, key))}</div>`));
        return lines.join('');
    });
    const submit = document.getElementById('btnSubmitBulkSend');
    submit.textContent = SES.i18n.t('invoice.bulkSend.submit', [targets.length]);
    submit.disabled = targets.length === 0;
    submit.classList.remove('d-none');
}

function renderBulkSendRows(stateHtml) {
    document.querySelector('#bulkSendTable tbody').innerHTML = bulkSendRows.map(row => {
        const known = row.invoiceNo != null;
        const method = !known ? '-' : row.email ? (row.recipient || '-') : SES.i18n.t('invoice.bulkSend.manual');
        return `<tr>
            <td class="text-nowrap font-monospace">${SES.escapeHtml(row.invoiceNo || '-')}</td>
            <td>${SES.escapeHtml(row.customerName || '-')}</td>
            <td class="text-end text-nowrap">${known ? bulkSendMoney(row.total) : '-'}</td>
            <td class="text-break">${SES.escapeHtml(method)}</td>
            <td>${stateHtml(row)}</td>
        </tr>`;
    }).join('');
}

function submitBulkSend() {
    const targets = bulkSendRows.filter(row => row.sendable);
    const submit = document.getElementById('btnSubmitBulkSend');
    if (targets.length === 0 || submit.disabled) return Promise.resolve();
    submit.disabled = true;
    return SES.api.put('/api/invoices/bulk-send', {
        invoices: targets.map(row => ({ invoiceId: row.invoiceId, version: row.version }))
    }).then(results => {
        const byId = new Map((results || []).map(result => [String(result.invoiceId), result]));
        const count = status => (results || []).filter(result => result.status === status).length;
        document.getElementById('bulkSendSummary').textContent = SES.i18n.t('invoice.bulkSend.result',
            [count('REQUESTED'), count('SKIPPED'), count('FAILED')]);
        bulkSendRows = targets;
        renderBulkSendRows(row => {
            const result = byId.get(String(row.invoiceId)) || { status: 'FAILED' };
            const cls = { REQUESTED: 'status-success', SKIPPED: 'status-secondary' }[result.status] || 'status-danger';
            return `<span class="status-badge ${cls} text-nowrap">${SES.escapeHtml(SES.i18n.t('invoice.bulkSend.status.' + result.status))}</span>`
                + (result.reason ? `<div>${SES.escapeHtml(result.reason)}</div>` : '');
        });
        submit.classList.add('d-none');
        loadInvoices();
    }).catch(error => {
        // 通信が切れた時は、申請が済んだか分からない。押し直しを勧めず、確かめ方を伝える。
        console.error(error);
        const unknown = SES.i18n.t('invoice.bulkSend.unknown');
        document.getElementById('bulkSendSummary').textContent = SES.errorText(error, unknown, unknown);
        loadInvoices();
    });
}

// ===== #824 請求書編集（未送付のみ: 件名・備考・手入力行）と返還請求書 =====
let invoiceEditId = null;
let invoiceEditVersion = null; // 編集画面を開いた時の版（#1696）

function invoiceTaxCategoryLabel(category) {
    if (category === '8R') return SES.i18n.t('invoice.print.taxReduced', '8%（軽減）');
    if (category === 'EXEMPT') return SES.i18n.t('invoice.edit.taxExempt', '対象外');
    if (category === 'NONTAX') return SES.i18n.t('invoice.edit.taxNonTaxable', '非課税');
    return '10%';
}

// 負額はPDF版と同じ符号位置（-¥1,234）。#871
function invoiceEditYen(value) {
    const amount = Math.round(Number(value || 0));
    return (amount < 0 ? '-' : '') + '¥' + Math.abs(amount).toLocaleString('en-US');
}

// 明細の見出し（品目＋要員表示名）。編集画面と返還画面で同じ形にする（#1000）。
// 旧データは description に要員名が埋め込まれているため、二重に付けない。
function invoiceItemTitle(item) {
    const display = (item.engineerDisplayName || '').trim();
    let title = item.itemName || item.description || '';
    if (display) {
        for (const suffix of [` ${display} 様`, `　${display} 様`, ` ${display}`, `　${display}`]) {
            if (title.endsWith(suffix)) { title = title.slice(0, -suffix.length).trim(); break; }
        }
        title += ' ' + display + ' ' + SES.i18n.t('invoice.print.honorific', '様');
    }
    return title;
}

// 明細の補足（案件・期間）。返還画面で同じ品目の行を見分けるために出す（#1000）。
// 基本行は detailText に案件、超過/控除行は description の末尾に案件が入っている。
function invoiceItemMeta(item) {
    const meta = [];
    const detail = (item.detailText || '').trim();
    if (detail) meta.push(detail);
    const description = item.description || '';
    const projectAt = description.lastIndexOf(' / ');
    if (projectAt >= 0) {
        const project = description.slice(projectAt + 3).trim();
        if (project && !detail.includes(project) && !(item.itemName || '').includes(project)) {
            meta.push(project);
        }
    }
    if ((item.workPeriodFrom || item.workPeriodTo)
            && !/(^| \/ )期間 \d{4}\/\d{1,2}\/\d{1,2}〜/.test(detail)) {
        meta.push(`${item.workPeriodFrom || ''}〜${item.workPeriodTo || ''}`);
    }
    return meta;
}

function renderInvoiceEdit(data) {
    invoiceEditVersion = data.version;
    document.getElementById('invoiceEditNo').textContent = data.invoiceNo || '';
    document.getElementById('invoiceEditSubject').value = data.subject || '';
    document.getElementById('invoiceEditRemarks').value = data.remarks || '';
    const tbody = document.querySelector('#invoiceEditItemsTable tbody');
    tbody.innerHTML = '';
    (data.items || []).forEach(item => {
        const tr = document.createElement('tr');
        const manual = !item.workRecordId && ['EXPENSE', 'ADJUST'].includes(item.lineType);
        // #863: 要員名・期間・実績・精算幅は専用列から1回だけ描く（旧データの埋込みと重複させない）。
        const itemTitle = invoiceItemTitle(item);
        const detail = item.detailText || '';
        const meta = [];
        if ((item.workPeriodFrom || item.workPeriodTo) && !/(^| \/ )期間 \d{4}\/\d{1,2}\/\d{1,2}〜/.test(detail)) {
            meta.push(`${item.workPeriodFrom || ''}〜${item.workPeriodTo || ''}`);
        }
        const range = (item.settlementMin != null || item.settlementMax != null)
            ? `${SES.i18n.t('invoice.print.settlementRange', '精算幅')} ${Number(item.settlementMin || 0)}h〜${Number(item.settlementMax || 0)}h` : null;
        if (item.actualHours != null && !/(^| \/ )実績 \d+(\.\d+)?h(（| − 上限 |$)|^下限 \d+(\.\d+)?h − 実績 \d+(\.\d+)?h$/.test(detail)) {
            meta.push(`${SES.i18n.t('invoice.print.actual', '実績')} ${Number(item.actualHours).toFixed(2)}h`
                + (range && !/（精算幅 \d+(\.\d+)?h〜\d+(\.\d+)?h）/.test(detail) ? `（${range}）` : ''));
        } else if (range && !/（精算幅 \d+(\.\d+)?h〜\d+(\.\d+)?h）/.test(detail)) {
            meta.push(range);
        }
        tr.innerHTML = `
            <td>${SES.escapeHtml(itemTitle)}
                ${detail ? `<div class="small text-muted">${SES.escapeHtml(detail)}</div>` : ''}
                ${meta.length ? `<div class="small text-muted">${SES.escapeHtml(meta.join(' / '))}</div>` : ''}</td>
            <td class="text-end">${item.quantity != null ? SES.escapeHtml(String(item.quantity)) : ''}</td>
            <td>${SES.escapeHtml(item.unit || '')}</td>
            <td class="text-end">${item.unitPrice != null ? invoiceEditYen(item.unitPrice) : ''}</td>
            <td>${SES.escapeHtml(invoiceTaxCategoryLabel(item.taxCategory))}</td>
            <td class="text-end">${invoiceEditYen(item.amount)}</td>
            <td class="text-end">${manual ? `<button type="button" class="btn btn-sm btn-outline-danger" onclick="deleteInvoiceItem(${item.id})">${SES.escapeHtml(SES.i18n.t('common.delete', '削除'))}</button>` : ''}</td>`;
        tbody.appendChild(tr);
    });
    const totals = [];
    if (data.taxable10 != null && Number(data.taxable10) !== 0) {
        totals.push(`${SES.i18n.t('invoice.print.taxableSubtotal', ['10'], '{0}%対象 小計')}: ${invoiceEditYen(data.taxable10)} / ${SES.i18n.t('invoice.print.taxWithRate', ['10'], '消費税({0}%)')}: ${invoiceEditYen(data.tax10)}`);
    }
    if (data.taxable8 != null && Number(data.taxable8) !== 0) {
        totals.push(`${SES.i18n.t('invoice.print.taxableSubtotal', ['8'], '{0}%対象 小計')}: ${invoiceEditYen(data.taxable8)} / ${SES.i18n.t('invoice.print.taxWithRate', ['8'], '消費税({0}%)')}: ${invoiceEditYen(data.tax8)}`);
    }
    // #1682: 対象外（不課税）と非課税は分けて出す。内訳が無い旧データは従来の一括表示。
    if (data.outOfScopeAmount != null || data.nonTaxableAmount != null) {
        if (Number(data.outOfScopeAmount || 0) !== 0) {
            totals.push(`${SES.i18n.t('invoice.edit.taxExempt', '対象外')}: ${invoiceEditYen(data.outOfScopeAmount)}`);
        }
        if (Number(data.nonTaxableAmount || 0) !== 0) {
            totals.push(`${SES.i18n.t('invoice.edit.taxNonTaxable', '非課税')}: ${invoiceEditYen(data.nonTaxableAmount)}`);
        }
    } else if (data.exemptAmount != null && Number(data.exemptAmount) !== 0) {
        totals.push(`${SES.i18n.t('invoice.edit.taxExempt', '対象外')}: ${invoiceEditYen(data.exemptAmount)}`);
    }
    totals.push(`${SES.i18n.t('invoice.table.total', '合計')}: ${invoiceEditYen(data.total)}`);
    document.getElementById('invoiceEditTotals').innerHTML =
        totals.map(line => `<div>${SES.escapeHtml(line)}</div>`).join('');
}

function reloadInvoiceEdit() {
    return fetch(`/api/invoices/${encodeURIComponent(invoiceEditId)}`)
        .then(res => res.json())
        .then(data => {
            if (data.code === 200) {
                renderInvoiceEdit(data.data);
            } else {
                SES.toast.error(data.message || SES.i18n.t('error.getDataFailed', '請求書の取得に失敗しました。'));
            }
        });
}

function openInvoiceEditModal(invoiceId) {
    invoiceEditId = invoiceId;
    reloadInvoiceEdit().then(() => {
        bootstrap.Modal.getOrCreateInstance(document.getElementById('invoiceEditModal')).show();
    }).catch(() => SES.toast.error(SES.i18n.t('error.getDataFailed', '請求書の取得に失敗しました。')));
}

function invoiceEditRequest(url, method, body) {
    return fetch(url, {
        method: method,
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: body != null ? JSON.stringify(body) : undefined
    }).then(res => res.json()).then(data => {
        if (data.code !== 200) {
            throw new Error(data.message || SES.i18n.t('common.msg.saveFail', '保存に失敗しました'));
        }
        return data;
    });
}

document.addEventListener('DOMContentLoaded', () => {
    document.getElementById('btnSaveInvoiceSubject')?.addEventListener('click', () => {
        if (!invoiceEditId) return;
        invoiceEditRequest(`/api/invoices/${encodeURIComponent(invoiceEditId)}/subject`, 'PUT', {
            subject: document.getElementById('invoiceEditSubject').value,
            remarks: document.getElementById('invoiceEditRemarks').value,
            version: invoiceEditVersion
        }).then((data) => {
            // 続けて保存できるよう、保存後の版へ進める（#1696）。
            if (data && data.data && data.data.version != null) invoiceEditVersion = data.data.version;
            SES.toast.success(SES.i18n.t('common.msg.saveSuccess', '保存しました'));
            loadInvoices();
        }).catch(error => SES.toast.error(SES.errorText(error)));
    });
    document.getElementById('btnAddInvoiceItem')?.addEventListener('click', () => {
        if (!invoiceEditId) return;
        const form = document.getElementById('invoiceItemForm');
        const value = name => form.querySelector(`[name="${name}"]`).value;
        if (!value('itemName').trim() || !value('quantity') || !value('unitPrice')) {
            SES.toast.error(SES.i18n.t('invoice.edit.itemRequired', '品目・数量・単価を入力してください'));
            return;
        }
        invoiceEditRequest(`/api/invoices/${encodeURIComponent(invoiceEditId)}/items`, 'POST', {
            lineType: value('lineType'),
            itemName: value('itemName'),
            detailText: value('detailText'),
            quantity: Number(value('quantity')),
            unit: value('unit'),
            unitPrice: Number(value('unitPrice')),
            taxCategory: value('taxCategory')
        }).then(() => {
            form.reset();
            form.querySelector('[name="quantity"]').value = '1';
            form.querySelector('[name="unit"]').value = '式';
            return reloadInvoiceEdit();
        }).then(() => loadInvoices())
            .catch(error => SES.toast.error(SES.errorText(error)));
    });
});

function deleteInvoiceItem(itemId) {
    if (!invoiceEditId) return;
    invoiceEditRequest(
        `/api/invoices/${encodeURIComponent(invoiceEditId)}/items/${encodeURIComponent(itemId)}`, 'DELETE')
        .then(() => reloadInvoiceEdit())
        .then(() => loadInvoices())
        .catch(error => SES.toast.error(SES.errorText(error)));
}

let invoiceReturnId = null;
let invoiceReturnItems = [];

function createReturnInvoice(invoiceId, invoiceNo) {
    invoiceReturnId = invoiceId;
    document.getElementById('invoiceReturnNo').textContent = invoiceNo || '';
    document.getElementById('invoiceReturnRebillExcluded').checked = false;
    fetch(`/api/invoices/${encodeURIComponent(invoiceId)}`)
        .then(res => res.json())
        .then(data => {
            if (data.code !== 200) {
                SES.toast.error(data.message || SES.i18n.t('error.getDataFailed', '請求書の取得に失敗しました。'));
                return;
            }
            // #1145: 入金済みの原請求書を全額返還すると、入金は再請求した請求書へ
            // 自動で振り替えられる。再請求しない（純粋取消）場合は返金が別途必要。
            const paidWarning = document.getElementById('invoiceReturnPaidWarning');
            const paidTotal = Number(data.data.paidTotal || 0);
            if (paidWarning) {
                if (paidTotal > 0) {
                    paidWarning.textContent = SES.i18n.t('invoice.return.paidWarning',
                        { amount: '¥' + paidTotal.toLocaleString() });
                    paidWarning.classList.remove('d-none');
                } else {
                    paidWarning.textContent = '';
                    paidWarning.classList.add('d-none');
                }
            }
            invoiceReturnItems = data.data.items || [];
            const tbody = document.querySelector('#invoiceReturnItemsTable tbody');
            tbody.innerHTML = '';
            invoiceReturnItems.forEach(item => {
                const returnable = Number(item.returnableAmount != null ? item.returnableAmount : item.amount || 0);
                const tr = document.createElement('tr');
                const meta = invoiceItemMeta(item);
                tr.innerHTML = `
                    <td>${SES.escapeHtml(invoiceItemTitle(item))}
                        ${meta.length ? `<div class="small text-muted">${SES.escapeHtml(meta.join(' / '))}</div>` : ''}</td>
                    <td class="text-end">${invoiceEditYen(item.amount)}</td>
                    <td class="text-end">${invoiceEditYen(item.returnedAmount || 0)}</td>
                    <td class="text-end">${invoiceEditYen(returnable)}</td>
                    <td class="text-end"><input type="number" class="form-control form-control-sm text-end invoice-return-amount"
                        data-item-id="${item.id}" data-returnable="${returnable}"
                        min="0" max="${Math.abs(returnable)}" step="1" value="${Math.abs(returnable)}"
                        ${returnable === 0 ? 'disabled' : ''}></td>`;
                tbody.appendChild(tr);
            });
            bootstrap.Modal.getOrCreateInstance(document.getElementById('invoiceReturnModal')).show();
        })
        .catch(error => SES.toast.error(SES.errorText(error)));
}

document.addEventListener('DOMContentLoaded', () => {
    document.getElementById('btnSubmitInvoiceReturn')?.addEventListener('click', () => {
        if (!invoiceReturnId) return;
        const lines = [];
        let invalid = false;
        document.querySelectorAll('.invoice-return-amount').forEach(input => {
            const returnable = Number(input.dataset.returnable || 0);
            const amount = Number(input.value || 0);
            if (!Number.isInteger(amount) || amount < 0 || amount > Math.abs(returnable)) {
                invalid = true;
                return;
            }
            if (amount > 0) {
                // APIは原明細と同じ符号方向で受ける（控除行は負）。
                lines.push({
                    originalItemId: Number(input.dataset.itemId),
                    amount: returnable < 0 ? -amount : amount
                });
            }
        });
        if (invalid || lines.length === 0) {
            SES.toast.error(SES.i18n.t('invoice.return.amountInvalid',
                '返還額は0円以上で、残り返還可能額以下にしてください'));
            return;
        }
        invoiceEditRequest(`/api/invoices/${encodeURIComponent(invoiceReturnId)}/return`, 'POST', {
            lines: lines,
            rebillExcluded: document.getElementById('invoiceReturnRebillExcluded').checked
        }).then(data => {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('invoiceReturnModal')).hide();
            SES.toast.success(SES.i18n.t('invoice.alert.returnSuccess', '返還請求書を発行しました。')
                + (data.data && data.data.invoiceNo ? ' ' + data.data.invoiceNo : ''));
            loadInvoices();
        }).catch(error => SES.toast.error(SES.errorText(error)));
    });
});
