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
        var fee = readFee($('#fee-' + depositId + '-' + invoiceId));
        if (fee === null) return;
        confirmAndApply(depositId, invoiceId, invoiceNo, Number($btn.data('amount') || 0),
            Number($btn.data('balance') || 0), fee);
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
        var fee = readFee($('#manualFee-' + depositId));
        if (fee === null) return;
        var invoiceLabel = $sel.find('option:selected').text() || invoiceId;
        confirmAndApply(depositId, invoiceId, invoiceLabel, Number($btn.data('amount') || 0), null, fee);
    });

    // 手数料欄の読み取り。0以上の整数（円）でなければエラーにして null を返す（#1709）
    function readFee($input) {
        var raw = $input && $input.length ? $.trim($input.val()) : '';
        if (raw === '') return 0;
        var fee = Number(raw);
        if (!Number.isInteger(fee) || fee < 0) {
            Toast.error(SES.i18n.t('reconciliation.feeInvalid', '手数料は0以上の整数（円）で入力してください'));
            return null;
        }
        return fee;
    }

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
                            // 会社名カナ未登録の顧客は振込名義と照合できないことを知らせる（#1712）
                            + (inv.customerNameKanaMissing
                                ? ' (' + SES.i18n.t('reconciliation.customerKanaMissing', '会社名カナ未登録') + ')' : '')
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

    function confirmAndApply(depositId, invoiceId, invoiceLabel, amount, balance, fee) {
        // 入金額＋手数料が残高を超える消込は受け付けない（#1709。サーバ側でも拒否する）
        if (balance !== null && balance !== undefined && amount + fee > balance) {
            Toast.error(SES.i18n.t('reconciliation.feeExceedsBalance', '入金額と手数料の合計が請求残高を超えています'));
            return;
        }
        var text = SES.i18n.t('reconciliation.confirmText', [invoiceLabel]);
        if (balance !== null && balance !== undefined) {
            // 確認画面に請求残高・入金額・手数料・消込後の残高を出す（#1709）
            text += '\n' + SES.i18n.t('reconciliation.confirmDetail',
                [formatCurrency(balance), formatCurrency(amount), formatCurrency(fee),
                    formatCurrency(balance - amount - fee)]);
        } else if (fee > 0) {
            text += '\n' + SES.i18n.t('reconciliation.fee', '振込手数料（円）') + ': ' + formatCurrency(fee);
        }
        Swal.fire({
            title: SES.i18n.t('reconciliation.confirmTitle'),
            text: text,
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('reconciliation.applyButton'),
            cancelButtonText: SES.i18n.t('common.btn.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) return;
            applyDeposit(depositId, invoiceId, fee);
        });
    }

    function applyDeposit(depositId, invoiceId, fee) {
        $.ajax({
            url: '/api/reconciliation/' + depositId + '/apply',
            type: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
            data: JSON.stringify({ invoiceId: Number(invoiceId), fee: fee || 0 }),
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
                '<div class="input-group input-group-sm mt-2" style="max-width: 560px;">' +
                '  <select class="form-select bg-dark text-white border-secondary" id="manualInvoiceId-' + escapeHtml(String(deposit.depositId)) + '">' +
                (invoiceOptionsHtml || ('<option value="">' + escapeHtml(SES.i18n.t('reconciliation.selectInvoice', '請求書を選択...')) + '</option>')) +
                '  </select>' +
                '  <input type="number" min="0" step="1" class="form-control bg-dark text-white border-secondary" style="max-width: 150px;" id="manualFee-' + escapeHtml(String(deposit.depositId)) + '" value="0" aria-label="' + escapeHtml(SES.i18n.t('reconciliation.fee', '振込手数料（円）')) + '" title="' + escapeHtml(SES.i18n.t('reconciliation.fee', '振込手数料（円）')) + '">' +
                '  <button type="button" class="btn btn-outline-primary text-nowrap btn-apply-manual" data-deposit-id="' + escapeHtml(String(deposit.depositId)) + '" data-amount="' + escapeHtml(String(deposit.amount || 0)) + '">' + escapeHtml(SES.i18n.t('reconciliation.apply')) + '</button>' +
                '</div>';
            var actionHtml;
            if (deposit.classification === 'candidate' && deposit.candidates && deposit.candidates.length > 0) {
                actionHtml = '<div class="d-flex flex-column gap-2">' + deposit.candidates.map(function (c) {
                    // 手数料候補は差額を手数料欄の初期値にして出す。自動では消し込まない（#1709）
                    var feeBadge = c.feeCandidate
                        ? '      <span class="status-badge status-warning text-nowrap ms-1">' + escapeHtml(SES.i18n.t('reconciliation.feeCandidate', '手数料の差の可能性')) + '</span>'
                        : '';
                    var learnedBadge = c.learnedNameMatch
                        ? '      <span class="status-badge status-info text-nowrap ms-1">' + escapeHtml(SES.i18n.t('reconciliation.learnedNameMatch', '学習済みの振込名義')) + '</span>'
                        : '';
                    var kanaMissingBadge = c.customerNameKanaMissing
                        ? '      <span class="status-badge status-secondary text-nowrap ms-1">' + escapeHtml(SES.i18n.t('reconciliation.customerKanaMissing', '会社名カナ未登録')) + '</span>'
                        : '';
                    return '' +
                        '<div class="d-flex justify-content-between align-items-center border border-secondary rounded p-2 gap-2">' +
                        '  <div class="small">' +
                        '    <div><span class="fw-bold">' + escapeHtml(c.invoiceNo) + '</span>' +
                        '      <span class="status-badge status-info text-nowrap ms-1">' + escapeHtml(SES.i18n.t('reconciliation.score', [c.score])) + '</span>' + feeBadge + learnedBadge + kanaMissingBadge + '</div>' +
                        '    <div class="text-muted">' + escapeHtml(c.customerName) + ' / ' + escapeHtml(SES.i18n.t('reconciliation.dueDate', [c.dueDate || '-'])) + ' / ' + escapeHtml(SES.i18n.t('reconciliation.balance', [formatCurrency(c.balance)])) + '</div>' +
                        '  </div>' +
                        '  <div class="d-flex align-items-center gap-1">' +
                        '    <input type="number" min="0" step="1" class="form-control form-control-sm bg-dark text-white border-secondary" style="width: 110px;" id="fee-' + escapeHtml(String(deposit.depositId)) + '-' + escapeHtml(String(c.invoiceId)) + '" value="' + escapeHtml(String(c.suggestedFee || 0)) + '" aria-label="' + escapeHtml(SES.i18n.t('reconciliation.fee', '振込手数料（円）')) + '" title="' + escapeHtml(SES.i18n.t('reconciliation.fee', '振込手数料（円）')) + '">' +
                        '    <button type="button" class="btn btn-sm btn-outline-primary text-nowrap btn-apply-candidate" ' +
                        '      data-deposit-id="' + escapeHtml(String(deposit.depositId)) + '" ' +
                        '      data-invoice-id="' + escapeHtml(String(c.invoiceId)) + '" ' +
                        '      data-amount="' + escapeHtml(String(deposit.amount || 0)) + '" ' +
                        '      data-balance="' + escapeHtml(String(c.balance || 0)) + '" ' +
                        '      data-invoice-no="' + escapeHtml(c.invoiceNo) + '">' + escapeHtml(SES.i18n.t('reconciliation.apply')) + '</button>' +
                        '  </div>' +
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
