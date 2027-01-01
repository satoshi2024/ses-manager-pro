/**
 * 派遣管理「台帳」タブ（#1023、#1243でページ送り・名前検索・遅延読み込み）。
 * 派遣元事業所・無期／有期・派遣先・期間・キーワード（要員名・契約番号・派遣先名）で
 * 絞り、1人（1契約）ずつ台帳PDFを出す。
 * 「今の内容を表示・印刷」は保存せず、「確定して保管」で文書台帳に入る。
 * 権限はAPI側でも確かめる（管理者・HRだけ）。
 * 台帳タブを開くまでは一覧も絞り込み選択肢も読まない（派遣管理画面を開いただけで
 * 重い台帳一覧を呼ばない、#1243）。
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

    let loaded = false;
    let currentPage = 1;

    function init() {
        const pane = document.getElementById('dispatch-ledger-pane');
        if (!pane) {
            return;
        }
        const tab = document.getElementById('dispatch-ledger-tab');
        if (tab && tab.addEventListener) {
            tab.addEventListener('shown.bs.tab', ensureLoaded);
        }
        // 最初から台帳タブが開いている場合だけ即座に読む。
        if (pane.classList && pane.classList.contains('active')) {
            ensureLoaded();
        }
    }

    function ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        loadFilterOptions();
        loadList();
    }

    function loadOfficeOptions() {
        $.ajax({
            url: '/api/dispatch-management/offices',
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) return;
                const select = $('#dl-filter-office');
                const previous = select.val();
                const offices = res.data || [];
                select.find('option[value!=""]').remove();
                offices.forEach(function (office) {
                    select.append($('<option>').val(String(office.id)).text(office.name || ''));
                });
                if (offices.some(function (office) { return String(office.id) === previous; })) {
                    select.val(previous);
                }
            }
        });
    }

    // 「派遣元事業所」タブで変わったときに選択肢を取り直す（#1742）。台帳をまだ開いていなければ、開いたときに読む。
    function refreshOffices() {
        if (loaded) loadOfficeOptions();
    }

    function loadFilterOptions() {
        loadOfficeOptions();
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

    /** 一覧を読む。page を渡さなければ1ページ目（絞り込みの変更時）。 */
    function loadList(page) {
        loaded = true;
        currentPage = page || 1;
        const params = new URLSearchParams();
        const keyword = ($('#dl-filter-keyword').val() || '').trim();
        const officeId = $('#dl-filter-office').val();
        const term = $('#dl-filter-term').val();
        const customerId = $('#dl-filter-customer').val();
        const from = $('#dl-filter-from').val();
        const to = $('#dl-filter-to').val();
        if (keyword) params.set('keyword', keyword);
        if (officeId) params.set('dispatchOfficeId', officeId);
        if (term) params.set('employmentTermType', term);
        if (customerId) params.set('customerId', customerId);
        if (from) params.set('from', from);
        if (to) params.set('to', to);
        params.set('current', currentPage);
        params.set('size', 20);
        $.ajax({
            url: '/api/dispatch-management/ledgers?' + params.toString(),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    const data = res.data || {};
                    const records = Array.isArray(data) ? data : (data.records || []);
                    if (!records.length && data.pages > 0 && currentPage > data.pages) {
                        // 絞り込み等で最後のページが空になったら残っている最後のページへ戻す。
                        loadList(data.pages);
                        return;
                    }
                    render(records);
                    const total = document.getElementById('dl-total');
                    if (total) {
                        total.textContent = SES.i18n.t('dispatchLedger.total',
                            [data.total != null ? data.total : records.length],
                            '全{0}件');
                    }
                    if (SES.pagination) {
                        SES.pagination.render('dl-pagination', data.current || 1,
                            data.pages || 0, loadList);
                    }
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

    /* 応答を blob で受ける要求は、失敗したときの理由も blob に入る。読み出してから出す（#1739）。 */
    function blobErrorMessage(nativeXhr) {
        const fallback = t('js.common.error_network', '通信エラー');
        const body = nativeXhr && nativeXhr.response;
        if (!body || typeof body.text !== 'function') return Promise.resolve(fallback);
        return body.text().then(function (text) {
            return JSON.parse(text).message || fallback;
        }).catch(function () { return fallback; });
    }

    /** 今の内容を表示・印刷する（保存しない）。 */
    function current(contractId) {
        // jQuery は失敗時に blob の中身を渡さないため、元の応答を持っておく
        const nativeXhr = $.ajaxSettings.xhr();
        $.ajax({
            xhr: function () { return nativeXhr; },
            sesErrorHandledByScreen: true,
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
            error: function () {
                blobErrorMessage(nativeXhr).then(function (message) { Toast.error(message); });
            }
        });
    }

    /** 確定して保管する（文書台帳に入り、保存期限が付く）。 */
    function store(contractId) {
        SES.once('dispatch-ledger.store.' + contractId, () => $.ajax({
            url: '/api/contracts/' + contractId + '/compliance-documents/generate',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ documentType: 'DISPATCH_LEDGER', deliveryMethod: 'INTERNAL' }),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(t('dispatchLedger.storedToast', '台帳を確定して保管しました'));
                    loadList(currentPage);
                } else {
                    Toast.error(res.message || t('js.common.error_network', '通信エラー'));
                }
            },
            error: function (err) {
                Toast.error(errorMessage(err));
            }
        }));
    }

    function download(contractId, deliveryId) {
        window.open('/api/contracts/' + contractId + '/compliance-documents/'
            + deliveryId + '/download', '_blank');
    }

    $(document).ready(init);

    return { loadList: loadList, refreshOffices: refreshOffices, current: current, store: store, download: download };
})();
