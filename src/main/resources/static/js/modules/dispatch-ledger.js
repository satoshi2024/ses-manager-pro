/**
 * 派遣管理「台帳」タブ（#1023）。
 * 派遣元事業所・無期／有期・派遣先・期間で絞り、1人（1契約）ずつ台帳PDFを出す。
 * 「今の内容を表示・印刷」は保存せず、「確定して保管」で文書台帳に入る。
 * 権限はAPI側でも確かめる（管理者・HRだけ）。
 */
const DispatchLedger = (function () {
    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    function esc(value) {
        return SES.escapeHtml(value == null ? '' : String(value));
    }

    function errorMessage(err) {
        return (err && err.responseJSON && err.responseJSON.message)
            || t('js.common.error_network', '通信エラー');
    }

    function init() {
        if (!document.getElementById('dispatch-ledger-pane')) {
            return;
        }
        loadFilterOptions();
        loadList();
    }

    function loadFilterOptions() {
        $.ajax({
            url: '/api/dispatch-management/offices',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) return;
                const select = $('#dl-filter-office');
                (res.data || []).forEach(function (office) {
                    select.append($('<option>').val(String(office.id)).text(office.name || ''));
                });
            }
        });
        $.ajax({
            url: '/api/dispatch-management/records/options',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200 || !res.data) return;
                const select = $('#dl-filter-customer');
                (res.data.customers || []).forEach(function (customer) {
                    select.append($('<option>').val(String(customer.id)).text(customer.name || ''));
                });
            }
        });
    }

    function loadList() {
        const params = new URLSearchParams();
        const officeId = $('#dl-filter-office').val();
        const term = $('#dl-filter-term').val();
        const customerId = $('#dl-filter-customer').val();
        const from = $('#dl-filter-from').val();
        const to = $('#dl-filter-to').val();
        if (officeId) params.set('dispatchOfficeId', officeId);
        if (term) params.set('employmentTermType', term);
        if (customerId) params.set('customerId', customerId);
        if (from) params.set('from', from);
        if (to) params.set('to', to);
        $.ajax({
            url: '/api/dispatch-management/ledgers?' + params.toString(),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    render(res.data || []);
                } else {
                    Toast.error(res.message || t('js.common.error_network', '通信エラー'));
                }
            },
            error: function (err) {
                Toast.error(errorMessage(err));
            }
        });
    }

    function termLabel(termType) {
        if (termType === 'INDEFINITE') return t('dispatchLedger.term.indefinite', '無期雇用');
        if (termType === 'FIXED_TERM') return t('dispatchLedger.term.fixedTerm', '有期雇用');
        return '—';
    }

    function render(rows) {
        const body = $('#dl-table-body');
        body.empty();
        if (!rows.length) {
            body.append('<tr><td colspan="8" class="text-center text-muted py-4">'
                + esc(t('dispatchLedger.empty', '条件に合う台帳がありません')) + '</td></tr>');
            return;
        }
        rows.forEach(function (row) {
            const retention = row.ongoing
                ? esc(t('dispatchLedger.ongoing', '派遣中'))
                : esc(row.retentionDueDate || '—');
            let stored = esc(t('dispatchLedger.notStored', '未保管'));
            if (row.latestLedgerDeliveryId) {
                stored = esc(String(row.latestLedgerStoredAt || '').substring(0, 16));
                if (row.contentChangedAfterStored) {
                    stored += ' <span class="badge bg-warning text-dark">'
                        + esc(t('dispatchLedger.changed', '保管後に内容が変わっています')) + '</span>';
                }
            }
            const downloadButton = row.latestLedgerDeliveryId
                ? '<button type="button" class="btn btn-sm btn-outline-secondary" onclick="DispatchLedger.download('
                    + row.contractId + ',' + row.latestLedgerDeliveryId + ')">'
                    + esc(t('dispatchLedger.btn.download', '保管済みPDF')) + '</button>'
                : '';
            body.append(
                '<tr>'
                + '<td class="px-3 py-2">' + esc(row.workerName || '—')
                + '<div class="text-muted small">' + esc(row.contractNo || '') + '</div></td>'
                + '<td class="py-2">' + esc(row.customerName || '—') + '</td>'
                + '<td class="py-2">' + esc(row.dispatchOfficeName || '—') + '</td>'
                + '<td class="py-2">' + esc(termLabel(row.employmentTermType)) + '</td>'
                // 期間と操作は列幅の中で折り返す。nowrap のままだと「派遣先」列が
                // 潰れて会社名が読めず、操作も横スクロールしないと押せない（#1122）。
                + '<td class="py-2">' + esc(row.dispatchFrom || '—')
                + ' 〜 ' + esc(row.dispatchTo || '—') + '</td>'
                + '<td class="py-2 text-nowrap">' + retention + '</td>'
                + '<td class="py-2">' + stored + '</td>'
                + '<td class="px-3 py-2"><div class="d-flex flex-wrap gap-1 justify-content-end">'
                + '<button type="button" class="btn btn-sm btn-outline-primary" onclick="DispatchLedger.current('
                + row.contractId + ')">' + esc(t('dispatchLedger.btn.current', '今の内容を表示・印刷')) + '</button>'
                + '<button type="button" class="btn btn-sm btn-primary" onclick="DispatchLedger.store('
                + row.contractId + ')">' + esc(t('dispatchLedger.btn.store', '確定して保管')) + '</button>'
                + downloadButton
                + '</div></td></tr>');
        });
    }

    /** 今の内容を表示・印刷する（保存しない）。 */
    function current(contractId) {
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-documents/preview',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ documentType: 'DISPATCH_LEDGER', deliveryMethod: 'NONE' }),
            xhrFields: { responseType: 'blob' },
            success: function (blob) {
                const url = URL.createObjectURL(blob);
                window.open(url, '_blank');
                setTimeout(function () { URL.revokeObjectURL(url); }, 60000);
            },
            error: function (err) {
                Toast.error(errorMessage(err));
            }
        });
    }

    /** 確定して保管する（文書台帳に入り、保存期限が付く）。 */
    function store(contractId) {
        $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-documents/generate',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ documentType: 'DISPATCH_LEDGER', deliveryMethod: 'INTERNAL' }),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('dispatchLedger.storedToast', '台帳を確定して保管しました'));
                    loadList();
                } else {
                    Toast.error(res.message || t('js.common.error_network', '通信エラー'));
                }
            },
            error: function (err) {
                Toast.error(errorMessage(err));
            }
        });
    }

    function download(contractId, deliveryId) {
        window.open('/api/contracts/' + contractId + '/compliance-documents/'
            + deliveryId + '/download', '_blank');
    }

    $(document).ready(init);

    return { loadList: loadList, current: current, store: store, download: download };
})();
