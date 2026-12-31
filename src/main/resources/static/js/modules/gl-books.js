/* 帳簿（仕訳帳・総勘定元帳・補助簿・試算表）・CSV/PDF・照合点検 */
$(function () {
    'use strict';

    let entityId = null;
    let accounts = [];
    let currentBook = 'journal';
    let journalPage = 1;
    let queryTaxCode = null;
    const JOURNAL_PAGE_SIZE = 50;

    function filterParams() {
        const p = new URLSearchParams();
        if (entityId) p.set('legalEntityId', entityId);
        if ($('#bkFrom').val()) p.set('dateFrom', $('#bkFrom').val());
        if ($('#bkTo').val()) p.set('dateTo', $('#bkTo').val());
        if ($('#bkMinAmt').val()) p.set('minAmount', $('#bkMinAmt').val());
        if ($('#bkMaxAmt').val()) p.set('maxAmount', $('#bkMaxAmt').val());
        if ($('#bkPartner').val()) p.set('partnerName', $('#bkPartner').val());
        if ($('#bkSummary').val()) p.set('summary', $('#bkSummary').val());
        if ($('#bkAccount').val()) p.set('accountId', $('#bkAccount').val());
        if ($('#bkEntryNo').val()) p.set('entryNumber', $('#bkEntryNo').val());
        if ($('#bkEnteredFrom').val()) p.set('enteredFrom', $('#bkEnteredFrom').val());
        if ($('#bkEnteredTo').val()) p.set('enteredTo', $('#bkEnteredTo').val());
        if (queryTaxCode) p.set('taxCode', queryTaxCode);
        p.set('includeClosingAdj', $('#bkIncludeClosing').is(':checked'));
        if ($('#bkLateOnly').is(':checked')) p.set('lateOnly', 'true');
        return p;
    }

    function updateExportLinks() {
        if (!entityId) {
            $('#btnCsvUtf8,#btnCsvSjis,#btnPdfJournal,#btnPdfLedger,#btnPdfTb').attr('href', '#');
            return;
        }
        const p = filterParams();
        $('#btnCsvUtf8').attr('href', '/api/general-ledger/books/journal/export-csv?encoding=utf8bom&' + p.toString());
        $('#btnCsvSjis').attr('href', '/api/general-ledger/books/journal/export-csv?encoding=sjis&' + p.toString());
        $('#btnPdfJournal').attr('href', '/api/general-ledger/books/journal/pdf?' + p.toString());
        $('#btnPdfTb').attr('href', '/api/general-ledger/books/trial-balance/pdf?' + p.toString());
        if ($('#bkAccount').val()) {
            $('#btnPdfLedger').attr('href', '/api/general-ledger/books/general-ledger/pdf?' + p.toString());
        }
    }

    function loadAccounts() {
        return GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId + '&includeDisabled=true').then(function (list) {
            accounts = list || [];
            const $sel = $('#bkAccount').empty().append('<option value="">すべて</option>');
            accounts.forEach(function (a) {
                $sel.append('<option value="' + a.id + '">' + GL.esc(a.code + ' ' + a.name) + '</option>');
            });
        });
    }

    function loadDiagnostics() {
        const to = $('#bkTo').val() || GL.today();
        GL.api('/api/general-ledger/books/diagnostics?legalEntityId=' + entityId + '&dateTo=' + encodeURIComponent(to))
            .then(function (d) {
                const $b = $('#glDiagBanner').removeClass('alert-secondary alert-success alert-danger');
                const parts = [];
                parts.push('仕訳帳=試算表: ' + (d.journalTrialBalanceMatch ? 'OK' : '不一致'));
                parts.push('補助簿=元帳(売掛金): ' + (d.subledgerGlMatch ? 'OK' : '不一致'));
                parts.push('業務売掛=会計売掛: ' + (d.businessArMatch
                    ? 'OK'
                    : ('差額あり（業務 ¥' + GL.yen(d.businessArTotal) + ' / 会計 ¥' + GL.yen(d.glArBalance)
                        + ' / 請求書差異 ' + (d.arMismatches || []).length + '件）')));
                let html = '<strong>照合の点検 (' + GL.esc(d.dateTo) + '):</strong> ' + parts.join(' / ');
                if (d.arMismatches && d.arMismatches.length > 0) {
                    html += '<div class="mt-1">' + d.arMismatches.map(function (m) {
                        const invText = GL.esc(m.invoiceNo);
                        const link = GL.canOpenMenu('invoice')
                            ? '<a href="/invoice?highlight=' + m.invoiceId + '">' + invText + '</a>' : invText;
                        return link + ' (業務 ' + GL.yen(m.businessBalance) + ' / 会計 ' + GL.yen(m.glBalance) + ')';
                    }).join(', ') + '</div>';
                }
                $b.addClass(d.allOk ? 'alert-success' : 'alert-danger').html(html);
            }).fail(GL.notifyError);
    }

    function loadJournal() {
        const p = filterParams();
        p.set('page', journalPage);
        p.set('size', JOURNAL_PAGE_SIZE);
        GL.api('/api/general-ledger/books/journal?' + p.toString()).then(function (page) {
            const $b = $('#bkJournalBody').empty();
            const list = (page && page.items) ? page.items : [];
            if (list.length === 0) {
                $b.append('<tr><td colspan="7" class="text-center text-muted py-3">ありません</td></tr>');
                $('#bkJournalPager').empty();
                return;
            }
            list.forEach(function (e) {
                const debits = (e.lines || []).filter(function (l) { return l.side === 'DEBIT'; })
                    .map(function (l) { return GL.esc(l.accountCode + ' ' + l.accountName + ' ' + GL.yen(l.amount)); }).join('<br>');
                const credits = (e.lines || []).filter(function (l) { return l.side === 'CREDIT'; })
                    .map(function (l) { return GL.esc(l.accountCode + ' ' + l.accountName + ' ' + GL.yen(l.amount)); }).join('<br>');
                $b.append('<tr><td>' + GL.esc(e.entryNumber) + '</td><td>' + GL.esc(e.transactionDate) + '</td>'
                    + '<td>' + GL.esc(GL.label('entryType', e.entryType)) + '</td><td class="small">' + debits + '</td>'
                    + '<td class="small">' + credits + '</td><td>' + GL.esc(e.summary) + '</td>'
                    + '<td>' + GL.entryBadges(e) + '</td></tr>');
            });
            const total = Number(page.total || 0);
            const cur = Number(page.page || 1);
            const sz = Number(page.size || JOURNAL_PAGE_SIZE);
            const totalPages = Math.max(1, Math.ceil(total / sz));
            const start = (cur - 1) * sz + 1;
            const end = Math.min(total, cur * sz);
            $('#bkJournalPager').html(
                '<span class="small text-muted">' + start + '〜' + end + ' / ' + total + '件</span>'
                + '<div class="btn-group btn-group-sm">'
                + '<button type="button" class="btn btn-outline-secondary" id="bkJournalPrev"' + (cur <= 1 ? ' disabled' : '') + '>前へ</button>'
                + '<button type="button" class="btn btn-outline-secondary" id="bkJournalNext"' + (cur >= totalPages ? ' disabled' : '') + '>次へ</button>'
                + '</div>'
            );
        }).fail(GL.notifyError);
    }

    function loadLedger() {
        const acctId = $('#bkAccount').val();
        const $b = $('#bkLedgerBody').empty();
        if (!acctId) {
            $('#bkLedgerTitle').text('上の検索条件で科目を選択してください');
            $b.append('<tr><td colspan="7" class="text-center text-muted py-3">科目を選択してください</td></tr>');
            return;
        }
        const p = filterParams();
        GL.api('/api/general-ledger/books/general-ledger?' + p.toString()).then(function (gl) {
            $('#bkLedgerTitle').text(gl.accountCode + ' ' + gl.accountName + '（前期繰越: ' + GL.yen(gl.openingBalance) + '）');
            $b.append('<tr class="table-light"><td></td><td></td><td>前期繰越</td><td></td><td></td><td></td><td class="text-end">' + GL.yen(gl.openingBalance) + '</td></tr>');
            (gl.rows || []).forEach(function (r) {
                const srcLink = (r.sourceType === 'INVOICE' && r.sourceId && GL.canOpenMenu('invoice'))
                    ? ' <a href="/invoice?highlight=' + r.sourceId + '" class="small">[請求書]</a>' : '';
                $b.append('<tr><td>' + GL.esc(r.transactionDate) + '</td><td>' + GL.esc(r.entryNumber) + '</td>'
                    + '<td>' + GL.esc(r.counterpartAccount) + '</td><td>' + GL.esc(r.summary) + srcLink + '</td>'
                    + '<td class="text-end">' + (Number(r.debit) ? GL.yen(r.debit) : '') + '</td>'
                    + '<td class="text-end">' + (Number(r.credit) ? GL.yen(r.credit) : '') + '</td>'
                    + '<td class="text-end">' + GL.yen(r.balance) + '</td></tr>');
            });
            $b.append('<tr class="table-secondary fw-bold"><td colspan="4">合計</td>'
                + '<td class="text-end">' + GL.yen(gl.totalDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(gl.totalCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(gl.closingBalance) + '</td></tr>');
        }).fail(GL.notifyError);
    }

    function loadSubledger() {
        const p = filterParams();
        p.set('kind', $('#bkSubledgerKind').val());
        GL.api('/api/general-ledger/books/subledger?' + p.toString()).then(function (sub) {
            $('#bkSubledgerTotal').text('期末残高合計: ' + GL.yen(sub.closingBalance));
            const $c = $('#bkSubledgerContainer').empty();
            if (!sub.groups || sub.groups.length === 0) {
                $c.append('<div class="card"><div class="card-body text-center text-muted py-3">ありません</div></div>');
                return;
            }
            sub.groups.forEach(function (g) {
                let html = '<div class="card mb-2"><div class="card-header py-1 small fw-bold d-flex justify-content-between">'
                    + '<span>' + GL.esc(g.accountCode + ' ' + g.accountName + ' / ' + g.partnerName) + '</span>'
                    + '<span>期首 ' + GL.yen(g.openingBalance) + ' → 期末 ' + GL.yen(g.closingBalance) + '</span></div>'
                    + '<div class="card-body table-responsive p-0"><table class="table table-sm mb-0">'
                    + '<thead><tr><th>取引日</th><th>番号</th><th>摘要</th><th class="text-end">借方</th><th class="text-end">貸方</th><th class="text-end">残高</th></tr></thead><tbody>';
                (g.rows || []).forEach(function (r) {
                    html += '<tr><td>' + GL.esc(r.transactionDate) + '</td><td>' + GL.esc(r.entryNumber) + '</td>'
                        + '<td>' + GL.esc(r.summary) + (r.description ? ' / ' + GL.esc(r.description) : '') + '</td>'
                        + '<td class="text-end">' + (Number(r.debit) ? GL.yen(r.debit) : '') + '</td>'
                        + '<td class="text-end">' + (Number(r.credit) ? GL.yen(r.credit) : '') + '</td>'
                        + '<td class="text-end">' + GL.yen(r.balance) + '</td></tr>';
                });
                html += '</tbody></table></div></div>';
                $c.append(html);
            });
        }).fail(GL.notifyError);
    }

    function loadTrialBalance() {
        const p = filterParams();
        GL.api('/api/general-ledger/books/trial-balance?' + p.toString()).then(function (tb) {
            const $b = $('#bkTbBody').empty();
            if (!tb.rows || tb.rows.length === 0) {
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">ありません</td></tr>');
                return;
            }
            if (tb.provisionalOpening) {
                $b.append('<tr class="table-warning"><td colspan="8" class="small">前期が未確定のため、期首残高は<strong>「仮」</strong>表示です。前期確定後に自動で確定残高へ置き換わります。</td></tr>');
            }
            tb.rows.forEach(function (r) {
                $b.append('<tr><td><code>' + GL.esc(r.accountCode) + '</code></td>'
                    + '<td><a href="#" class="btn-open-ledger" data-acct="' + r.accountId + '">' + GL.esc(r.accountName) + '</a></td>'
                    + '<td class="text-end">' + GL.yen(r.openingDebit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.openingCredit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.periodDebit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.periodCredit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.closingDebit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.closingCredit) + '</td></tr>');
            });
            $b.append('<tr class="table-secondary fw-bold"><td colspan="2">合計</td>'
                + '<td class="text-end">' + GL.yen(tb.sumOpeningDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumOpeningCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumPeriodDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumPeriodCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumClosingDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumClosingCredit) + '</td></tr>');
        }).fail(GL.notifyError);
    }

    function refreshCurrent() {
        updateExportLinks();
        loadDiagnostics();
        if (currentBook === 'journal') loadJournal();
        else if (currentBook === 'ledger') loadLedger();
        else if (currentBook === 'subledger') loadSubledger();
        else if (currentBook === 'tb') loadTrialBalance();
    }

    $('button[data-book]').on('shown.bs.tab', function () {
        currentBook = $(this).data('book');
        refreshCurrent();
    });
    $(document).on('click', '.btn-open-ledger', function (e) {
        e.preventDefault();
        $('#bkAccount').val(String($(this).data('acct')));
        new bootstrap.Tab($('button[data-book="ledger"]')[0]).show();
    });
    $('#bkSubledgerKind').on('change', loadSubledger);
    $(document).on('click', '#bkJournalPrev', function () { if (journalPage > 1) { journalPage--; loadJournal(); } });
    $(document).on('click', '#bkJournalNext', function () { journalPage++; loadJournal(); });
    $('#searchForm').on('submit', function (e) { e.preventDefault(); journalPage = 1; refreshCurrent(); });
    $('#bkReset').on('click', function () {
        journalPage = 1;
        queryTaxCode = null;
        $('#bkMinAmt,#bkMaxAmt,#bkPartner,#bkSummary,#bkAccount,#bkEntryNo,#bkEnteredFrom,#bkEnteredTo').val('');
        $('#bkIncludeClosing').prop('checked', true);
        $('#bkLateOnly').prop('checked', false);
        refreshCurrent();
    });

    // freee比較の差行からの遷移（legalEntityId / accountId / dateFrom / dateTo）を受ける
    const query = new URLSearchParams(window.location.search);
    if (query.get('taxCode')) {
        queryTaxCode = query.get('taxCode');
    }
    if (query.get('legalEntityId')) {
        window.sessionStorage.setItem('gl_legal_entity_id', query.get('legalEntityId'));
    }
    $('#bkFrom').val(query.get('dateFrom') || (GL.currentMonth() + '-01'));
    $('#bkTo').val(query.get('dateTo') || GL.today());
    function applyQueryAccount() {
        if (query.get('accountId')) {
            $('#bkAccount').val(query.get('accountId'));
        }
    }

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        loadAccounts().then(function () { applyQueryAccount(); refreshCurrent(); });
    }).then(function (id) {
        entityId = id;
        loadAccounts().then(function () { applyQueryAccount(); refreshCurrent(); });
    }).fail(GL.notifyError);
});
