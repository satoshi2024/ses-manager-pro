document.addEventListener('DOMContentLoaded', function () {
    var fromDate = document.getElementById('fromDate');
    var toDate = document.getElementById('toDate');
    var btnFetch = document.getElementById('btnFetch');
    var fetchSummary = document.getElementById('fetchSummary');
    var tableBody = document.getElementById('pendingTableBody');
    var invoiceOptionsHtml = '';

    loadDepositAccounts();
    loadInvoiceOptions(function () {
        loadPending();
    });

    btnFetch.addEventListener('click', fetchDeposits);

    // 候補請求書への消込ボタン（動的に生成される要素なのでイベント委譲）
    $(tableBody).on('click', '.btn-apply-candidate', function () {
        var $btn = $(this);
        var depositId = $btn.data('deposit-id');
        var invoiceId = $btn.data('invoice-id');
        var invoiceNo = $btn.data('invoice-no');
        confirmAndApply(depositId, invoiceId, invoiceNo);
    });

    // 手動選択（候補なし）からの消込ボタン
    $(tableBody).on('click', '.btn-apply-manual', function () {
        var $btn = $(this);
        var depositId = $btn.data('deposit-id');
        var $sel = $('#manualInvoiceId-' + depositId);
        var invoiceId = $.trim($sel.val());
        if (!invoiceId) {
            Toast.error(SES.i18n.t('reconciliation.invoiceRequired', '請求書を選択してください'));
            return;
        }
        var invoiceLabel = $sel.find('option:selected').text() || invoiceId;
        confirmAndApply(depositId, invoiceId, invoiceLabel);
    });

    function loadInvoiceOptions(done) {
        $.ajax({
            // 入金済・残高0を除いた未回収請求書だけを、顧客名・残高付きで取得する（#422）
            url: '/api/reconciliation/invoice-options',
            type: 'GET',
            success: function (res) {
                var placeholder = '<option value="">' + escapeHtml(SES.i18n.t('reconciliation.selectInvoice', '請求書を選択...')) + '</option>';
                if (res && res.code === 200) {
                    var records = res.data || [];
                    invoiceOptionsHtml = placeholder + records.map(function (inv) {
                        var label = (inv.invoiceNo || ('#' + inv.invoiceId))
                            + (inv.customerName ? ' / ' + inv.customerName : '')
                            + (inv.billingMonth ? ' / ' + inv.billingMonth : '')
                            + ' / ' + SES.i18n.t('reconciliation.balance', [formatCurrency(inv.balance)]);
                        return '<option value="' + escapeHtml(String(inv.invoiceId)) + '">' + escapeHtml(label) + '</option>';
                    }).join('');
                } else {
                    invoiceOptionsHtml = placeholder;
                }
                if (done) done();
            },
            error: function () {
                invoiceOptionsHtml = '<option value="">' + escapeHtml(SES.i18n.t('reconciliation.selectInvoice', '請求書を選択...')) + '</option>';
                if (done) done();
            }
        });
    }

    // 口座ごとの取込元（freee/CSV）で取得経路を切り替える（#1573）
    function loadDepositAccounts() {
        var select = document.getElementById('depositAccountId');
        if (!select) return;
        $.ajax({
            url: '/api/reconciliation/accounts',
            type: 'GET',
            success: function (res) {
                select.innerHTML = '<option value=""></option>';
                if (res && res.code === 200) {
                    (res.data || []).forEach(function (account) {
                        var option = document.createElement('option');
                        option.value = account.bankAccountId;
                        option.textContent = (account.label || '') + ' (' + (account.depositSource || 'FREEE') + ')';
                        select.appendChild(option);
                    });
                }
            }
        });
    }

    function fetchDeposits() {
        var body = {};
        if (fromDate.value) body.from = fromDate.value;
        if (toDate.value) body.to = toDate.value;
        var accountSelect = document.getElementById('depositAccountId');
        if (accountSelect && accountSelect.value) body.bankAccountId = Number(accountSelect.value);

        btnFetch.disabled = true;
        $.ajax({
            url: '/api/reconciliation/fetch',
            type: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            data: JSON.stringify(body),
            success: function (res) {
                if (res && res.code === 200) {
                    var d = res.data || {};
                    var msg = SES.i18n.t('reconciliation.fetchSummary',
                        [d.fetchedCount || 0, d.newCount || 0, d.autoMatchedCount || 0, d.pendingCount || 0]);
                    fetchSummary.textContent = msg;
                    fetchSummary.style.display = '';
                    Toast.success(msg);
                    loadPending();
                } else {
                    Toast.error((res && res.message) || SES.i18n.t('reconciliation.fetchFailed'));
                }
            },
            error: function (xhr) {
                var msg = SES.i18n.t('reconciliation.fetchFailed');
                if (xhr && xhr.responseJSON && xhr.responseJSON.message) msg = xhr.responseJSON.message;
                Toast.error(msg);
            },
            complete: function () {
                btnFetch.disabled = false;
            }
        });
    }

    function loadPending() {
        $.ajax({
            url: '/api/reconciliation/pending',
            type: 'GET',
            success: function (res) {
                if (res && res.code === 200) {
                    renderTable(res.data || []);
                } else {
                    Toast.error((res && res.message) || SES.i18n.t('reconciliation.pendingFailed'));
                }
            },
            error: function (xhr) {
                Toast.error(SES.listLoadError.reasonOf(xhr.getResponseHeader('X-SES-Error-Code'))
                    || SES.i18n.t('reconciliation.pendingFailed'));
            }
        });
    }

    function confirmAndApply(depositId, invoiceId, invoiceLabel) {
        Swal.fire({
            title: SES.i18n.t('reconciliation.confirmTitle'),
            text: SES.i18n.t('reconciliation.confirmText', [invoiceLabel]),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('reconciliation.applyButton'),
            cancelButtonText: SES.i18n.t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            applyDeposit(depositId, invoiceId);
        });
    }

    function applyDeposit(depositId, invoiceId) {
        $.ajax({
            url: '/api/reconciliation/' + depositId + '/apply',
            type: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            data: JSON.stringify({ invoiceId: Number(invoiceId) }),
            success: function (res) {
                if (res && res.code === 200) {
                    Toast.success(SES.i18n.t('reconciliation.applied'));
                    loadPending();
                } else {
                    Toast.error((res && res.message) || SES.i18n.t('reconciliation.applyFailed'));
                }
            },
            error: function (xhr) {
                var msg = SES.i18n.t('reconciliation.applyFailed');
                if (xhr && xhr.responseJSON && xhr.responseJSON.message) msg = xhr.responseJSON.message;
                Toast.error(msg);
            }
        });
    }

    function renderTable(data) {
        tableBody.innerHTML = '';
        if (!data || data.length === 0) {
            tableBody.innerHTML = '<tr><td colspan="5" class="text-center text-muted py-4">' + escapeHtml(SES.i18n.t('reconciliation.noPending')) + '</td></tr>';
            return;
        }

        data.forEach(function (deposit) {
            var tr = document.createElement('tr');

            var statusBadge = deposit.classification === 'candidate'
                ? '<span class="status-badge status-info text-nowrap">' + escapeHtml(SES.i18n.t('reconciliation.hasCandidate')) + '</span>'
                : '<span class="status-badge status-secondary text-nowrap">' + escapeHtml(SES.i18n.t('reconciliation.needsReview')) + '</span>';

            // 自動候補がある行でも、候補以外の請求書へ手動消込できるよう手動選択を常に出す（#421）
            var manualHtml = '' +
                '<div class="input-group input-group-sm mt-2" style="max-width: 420px;">' +
                '  <select class="form-select bg-dark text-white border-secondary" id="manualInvoiceId-' + escapeHtml(String(deposit.depositId)) + '">' +
                (invoiceOptionsHtml || ('<option value="">' + escapeHtml(SES.i18n.t('reconciliation.selectInvoice', '請求書を選択...')) + '</option>')) +
                '  </select>' +
                '  <button type="button" class="btn btn-outline-primary text-nowrap btn-apply-manual" data-deposit-id="' + escapeHtml(String(deposit.depositId)) + '">' + escapeHtml(SES.i18n.t('reconciliation.apply')) + '</button>' +
                '</div>';
            var actionHtml;
            if (deposit.classification === 'candidate' && deposit.candidates && deposit.candidates.length > 0) {
                actionHtml = '<div class="d-flex flex-column gap-2">' + deposit.candidates.map(function (c) {
                    return '' +
                        '<div class="d-flex justify-content-between align-items-center border border-secondary rounded p-2 gap-2">' +
                        '  <div class="small">' +
                        '    <div><span class="fw-bold">' + escapeHtml(c.invoiceNo) + '</span>' +
                        '      <span class="status-badge status-info text-nowrap ms-1">' + escapeHtml(SES.i18n.t('reconciliation.score', [c.score])) + '</span></div>' +
                        '    <div class="text-muted">' + escapeHtml(c.customerName) + ' / ' + escapeHtml(SES.i18n.t('reconciliation.dueDate', [c.dueDate || '-'])) + ' / ' + escapeHtml(SES.i18n.t('reconciliation.balance', [formatCurrency(c.balance)])) + '</div>' +
                        '  </div>' +
                        '  <button type="button" class="btn btn-sm btn-outline-primary text-nowrap btn-apply-candidate" ' +
                        '    data-deposit-id="' + escapeHtml(String(deposit.depositId)) + '" ' +
                        '    data-invoice-id="' + escapeHtml(String(c.invoiceId)) + '" ' +
                        '    data-invoice-no="' + escapeHtml(c.invoiceNo) + '">' + escapeHtml(SES.i18n.t('reconciliation.apply')) + '</button>' +
                        '</div>';
                }).join('') + '</div>' + manualHtml;
            } else {
                actionHtml = manualHtml;
            }

            tr.className = 'align-top';
            tr.innerHTML =
                '<td class="text-nowrap">' + escapeHtml(deposit.depositDate || '') + '</td>' +
                '<td class="text-end text-nowrap">' + formatCurrency(deposit.amount) + '</td>' +
                '<td class="text-nowrap">' + escapeHtml(deposit.payerName || '') + '</td>' +
                '<td class="text-nowrap">' + statusBadge + '</td>' +
                '<td>' + actionHtml + '</td>';
            tableBody.appendChild(tr);
        });
    }

    function escapeHtml(str) {
        if (str === null || str === undefined) return '';
        return String(str).replace(/[&<>'"]/g,
            function (tag) {
                return {
                    '&': '&amp;',
                    '<': '&lt;',
                    '>': '&gt;',
                    "'": '&#39;',
                    '"': '&quot;'
                }[tag] || tag;
            }
        );
    }

    function formatCurrency(num) {
        if (num === null || num === undefined) return '¥0';
        return '¥' + Number(num).toLocaleString();
    }
});
