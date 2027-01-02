/* 帳簿（仕訳帳・総勘定元帳・補助簿・試算表）・CSV/PDF・照合点検 */
$(function () {
    'use strict';
    const t = function (key, args) { return SES.i18n.t(key, args || []); };

    let entityId = null;
    let accounts = [];
    let currentBook = 'journal';
    let journalPage = 1;
    let queryTaxCode = null;
    let initialFrom = null;
    let initialTo = null;
    let periodsCache = {};
    const JOURNAL_PAGE_SIZE = 50;

    /* タブで効く条件だけ出す（#1729）。効かない条件は値が残っていても各APIが無視するので、
       タブを戻したときに前の条件がそのまま使えるよう値は消さない。 */
    function applyBookFilters() {
        $('[data-book-filter]').each(function () {
            const books = String($(this).data('book-filter')).split(' ');
            $(this).toggleClass('d-none', books.indexOf(currentBook) === -1);
        });
        // 詳細条件は補助簿では1件も効かないため、ボタンごと隠す（開いていたら畳む）
        const detailBooks = String($('#bkDetailToggle').data('detail-books') || 'journal ledger tb').split(' ');
        const showDetail = detailBooks.indexOf(currentBook) !== -1;
        $('#bkDetailToggle').toggleClass('d-none', !showDetail)
            .attr('aria-expanded', showDetail && $('#bkDetailFilters').hasClass('show') ? 'true' : 'false');
        if (!showDetail) $('#bkDetailFilters').removeClass('show');
        updateDetailBadge();
    }

    /* 畳んだ詳細条件が効いている件数。畳んだまま忘れると「明細が無い」と誤解するため件数を出す。 */
    function updateDetailBadge() {
        let count = 0;
        if (currentBook === 'journal') {
            ['#bkMinAmt', '#bkMaxAmt', '#bkSummary', '#bkEntryNo', '#bkEnteredFrom', '#bkEnteredTo']
                .forEach(function (sel) { if ($(sel).val()) count++; });
            if ($('#bkLateOnly').is(':checked')) count++;
        }
        if (currentBook !== 'subledger' && !$('#bkIncludeClosing').is(':checked')) count++;
        $('#bkDetailBadge').text(count).toggleClass('d-none', count === 0);
    }

    function formatDate(d) {
        return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0')
            + '-' + String(d.getDate()).padStart(2, '0');
    }

    function applyPreset(preset) {
        const now = new Date();
        if (preset === 'thisMonth' || preset === 'lastMonth') {
            const offset = preset === 'thisMonth' ? 0 : -1;
            $('#bkFrom').val(formatDate(new Date(now.getFullYear(), now.getMonth() + offset, 1)));
            $('#bkTo').val(formatDate(new Date(now.getFullYear(), now.getMonth() + offset + 1, 0)));
            journalPage = 1;
            refreshCurrent();
            return;
        }
        if (preset === 'currentPeriod' && entityId) {
            const cached = periodsCache[entityId];
            const load = cached ? $.Deferred().resolve(cached).promise()
                : GL.api('/api/general-ledger/periods?legalEntityId=' + entityId);
            load.then(function (list) {
                periodsCache[entityId] = list || [];
                const today = GL.today();
                const period = (list || []).filter(function (p) {
                    return p.startDate <= today && today <= p.endDate;
                })[0];
                if (!period) {
                    GL.notifyWarn(t('gl.book.presetNoPeriod'));
                    return;
                }
                $('#bkFrom').val(period.startDate);
                $('#bkTo').val(period.endDate);
                journalPage = 1;
                refreshCurrent();
            }).fail(GL.notifyError);
        }
    }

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
            const $sel = $('#bkAccount').empty().append('<option value="">' + GL.esc(t('common.all')) + '</option>');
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
                parts.push(t('gl.books.js.diagJournalTb') + ': ' + (d.journalTrialBalanceMatch ? 'OK' : t('gl.js.mismatch')));
                parts.push(t('gl.books.js.diagSubledger') + ': ' + (d.subledgerGlMatch ? 'OK' : t('gl.js.mismatch')));
                parts.push(t('gl.books.js.diagBusinessAr') + ': ' + (d.businessArMatch
                    ? 'OK'
                    : t('gl.books.js.diagArDiff', [GL.yen(d.businessArTotal), GL.yen(d.glArBalance),
                        (d.arMismatches || []).length])));
                let html = '<strong>' + GL.esc(t('gl.books.js.diagTitle', [d.dateTo])) + '</strong> ' + parts.join(' / ');
                if (d.arMismatches && d.arMismatches.length > 0) {
                    html += '<div class="mt-1">' + d.arMismatches.map(function (m) {
                        const invText = GL.esc(m.invoiceNo);
                        const link = GL.canOpenMenu('invoice')
                            ? '<a href="/invoice?highlight=' + m.invoiceId + '">' + invText + '</a>' : invText;
                        return link + ' ' + GL.esc(t('gl.books.js.diagArItem', [GL.yen(m.businessBalance), GL.yen(m.glBalance)]));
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
                $b.append('<tr><td colspan="7" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                $('#bkJournalPager').empty();
                return;
            }
            list.forEach(function (e) {
                const debits = (e.lines || []).filter(function (l) { return l.side === 'DEBIT'; })
                    .map(function (l) { return GL.esc(l.accountCode + ' ' + l.accountName + ' ' + GL.yen(l.amount)); }).join('<br>');
                const credits = (e.lines || []).filter(function (l) { return l.side === 'CREDIT'; })
                    .map(function (l) { return GL.esc(l.accountCode + ' ' + l.accountName + ' ' + GL.yen(l.amount)); }).join('<br>');
                $b.append('<tr><td>' + GL.entryLink(e.id, e.entryNumber, e.legalEntityId || entityId) + '</td><td>' + GL.esc(e.transactionDate) + '</td>'
                    + '<td>' + GL.esc(GL.label('entryType', e.entryType)) + '</td><td class="small">' + debits + '</td>'
                    + '<td class="small">' + credits + '</td><td><span>' + GL.esc(e.summary) + GL.sourceLink(e.sourceType, e.sourceId) + '</span></td>'
                    + '<td>' + GL.entryBadges(e) + '</td></tr>');
            });
            const total = Number(page.total || 0);
            const cur = Number(page.page || 1);
            const sz = Number(page.size || JOURNAL_PAGE_SIZE);
            const totalPages = Math.max(1, Math.ceil(total / sz));
            const start = (cur - 1) * sz + 1;
            const end = Math.min(total, cur * sz);
            $('#bkJournalPager').html(
                '<span class="small text-muted">' + GL.esc(t('gl.js.pager', [start, end, total])) + '</span>'
                + '<div class="btn-group btn-group-sm">'
                + '<button type="button" class="btn btn-outline-secondary" id="bkJournalPrev"' + (cur <= 1 ? ' disabled' : '') + '>' + GL.esc(t('gl.js.prev')) + '</button>'
                + '<button type="button" class="btn btn-outline-secondary" id="bkJournalNext"' + (cur >= totalPages ? ' disabled' : '') + '>' + GL.esc(t('gl.js.next')) + '</button>'
                + '</div>'
            );
        }).fail(GL.notifyError);
    }

    function loadLedger() {
        const acctId = $('#bkAccount').val();
        const $b = $('#bkLedgerBody').empty();
        if (!acctId) {
            $('#bkLedgerTitle').text(t('gl.books.js.selectAccountTitle'));
            $b.append('<tr><td colspan="7" class="text-center text-muted py-3">' + GL.esc(t('gl.books.js.selectAccount')) + '</td></tr>');
            return;
        }
        const p = filterParams();
        GL.api('/api/general-ledger/books/general-ledger?' + p.toString()).then(function (gl) {
            $('#bkLedgerTitle').text(t('gl.books.js.ledgerTitle', [gl.accountCode + ' ' + gl.accountName, GL.yen(gl.openingBalance)]));
            $b.append('<tr class="table-light"><td></td><td></td><td>' + GL.esc(t('gl.books.js.openingCarry')) + '</td><td></td><td></td><td></td><td class="text-end">' + GL.yen(gl.openingBalance) + '</td></tr>');
            (gl.rows || []).forEach(function (r) {
                const srcLink = GL.sourceLink(r.sourceType, r.sourceId);
                $b.append('<tr><td>' + GL.esc(r.transactionDate) + '</td><td>' + GL.entryLink(r.entryId, r.entryNumber, entityId) + '</td>'
                    + '<td>' + GL.esc(r.counterpartAccount) + '</td><td><span>' + GL.esc(r.summary) + srcLink + '</span></td>'
                    + '<td class="text-end">' + (Number(r.debit) ? GL.yen(r.debit) : '') + '</td>'
                    + '<td class="text-end">' + (Number(r.credit) ? GL.yen(r.credit) : '') + '</td>'
                    + '<td class="text-end">' + GL.yen(r.balance) + '</td></tr>');
            });
            $b.append('<tr class="table-secondary fw-bold"><td colspan="4">' + GL.esc(t('gl.js.total')) + '</td>'
                + '<td class="text-end">' + GL.yen(gl.totalDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(gl.totalCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(gl.closingBalance) + '</td></tr>');
        }).fail(GL.notifyError);
    }

    function loadSubledger() {
        const p = filterParams();
        p.set('kind', $('#bkSubledgerKind').val());
        GL.api('/api/general-ledger/books/subledger?' + p.toString()).then(function (sub) {
            $('#bkSubledgerTotal').text(t('gl.books.js.subledgerTotal', [GL.yen(sub.closingBalance)]));
            const $c = $('#bkSubledgerContainer').empty();
            if (!sub.groups || sub.groups.length === 0) {
                $c.append('<div class="card"><div class="card-body text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</div></div>');
                return;
            }
            sub.groups.forEach(function (g) {
                let html = '<div class="card mb-2"><div class="card-header py-1 small fw-bold d-flex justify-content-between">'
                    + '<span>' + GL.esc(g.accountCode + ' ' + g.accountName + ' / ' + g.partnerName) + '</span>'
                    + '<span>' + GL.esc(t('gl.books.js.subledgerGroup', [GL.yen(g.openingBalance), GL.yen(g.closingBalance)])) + '</span></div>'
                    + '<div class="card-body table-responsive p-0"><table class="table table-sm mb-0">'
                    + '<thead><tr><th>' + GL.esc(t('gl.books.js.colDate')) + '</th><th>' + GL.esc(t('gl.books.js.colNumber')) + '</th><th>' + GL.esc(t('gl.books.js.colSummary')) + '</th><th class="text-end">' + GL.esc(t('gl.books.js.colDebit')) + '</th><th class="text-end">' + GL.esc(t('gl.books.js.colCredit')) + '</th><th class="text-end">' + GL.esc(t('gl.books.js.colBalance')) + '</th></tr></thead><tbody>';
                (g.rows || []).forEach(function (r) {
                    html += '<tr><td>' + GL.esc(r.transactionDate) + '</td><td>' + GL.entryLink(r.entryId, r.entryNumber, entityId) + '</td>'
                        + '<td>' + GL.esc(r.summary) + (r.description ? ' / ' + GL.esc(r.description) : '') + GL.sourceLink(r.sourceType, r.sourceId) + '</td>'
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
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                return;
            }
            if (tb.provisionalOpening) {
                $b.append('<tr class="table-warning"><td colspan="8" class="small">' + GL.esc(t('gl.books.js.provisionalOpening')) + '</td></tr>');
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
            $b.append('<tr class="table-secondary fw-bold"><td colspan="2">' + GL.esc(t('gl.js.total')) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumOpeningDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumOpeningCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumPeriodDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumPeriodCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumClosingDebit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumClosingCredit) + '</td></tr>');
        }).fail(GL.notifyError);
    }

    /** 取引日・入力日・金額の範囲が逆なら、その理由の文言keyを返す（#1808・#1820）。 */
    function rangeErrorKey(v) {
        if ((v.from && v.to && v.from > v.to) || (v.enteredFrom && v.enteredTo && v.enteredFrom > v.enteredTo)) {
            return 'error.gl.validation.dateOrder';
        }
        if (v.min && v.max && Number(v.min) > Number(v.max)) return 'error.document.amountRange';
        return null;
    }

    /** 範囲が逆なら理由を出し、前の結果を残さない（#1808）。入力日と金額は仕訳帳だけの条件。 */
    function periodReversed() {
        const journal = currentBook === 'journal';
        const key = rangeErrorKey({
            from: $('#bkFrom').val(), to: $('#bkTo').val(),
            enteredFrom: journal && $('#bkEnteredFrom').val(), enteredTo: journal && $('#bkEnteredTo').val(),
            min: journal && $('#bkMinAmt').val(), max: journal && $('#bkMaxAmt').val()
        });
        if (!key) return false;
        const text = t(key);
        GL.notifyWarn(text);
        $('#bkJournalBody, #bkLedgerBody, #bkTbBody').html(
            '<tr><td colspan="12" class="text-center text-warning py-3">' + GL.esc(text) + '</td></tr>');
        $('#bkJournalPager, #bkSubledgerTotal, #bkLedgerTitle').empty();
        $('#bkSubledgerContainer').html('<div class="text-warning">' + GL.esc(text) + '</div>');
        $('#btnCsvUtf8,#btnCsvSjis,#btnPdfJournal,#btnPdfLedger,#btnPdfTb').attr('href', '#');
        return true;
    }

    function refreshCurrent() {
        updateDetailBadge();
        if (periodReversed()) return;
        updateExportLinks();
        loadDiagnostics();
        if (currentBook === 'journal') loadJournal();
        else if (currentBook === 'ledger') loadLedger();
        else if (currentBook === 'subledger') loadSubledger();
        else if (currentBook === 'tb') loadTrialBalance();
    }

    $('button[data-book]').on('shown.bs.tab', function () {
        currentBook = $(this).data('book');
        applyBookFilters();
        refreshCurrent();
    });
    $('button[data-preset]').on('click', function () { applyPreset($(this).data('preset')); });
    $('#bkDetailFilters').on('input change', 'input', updateDetailBadge);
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
        // 開始日・終了日も開いた時の値へ戻す（#1666。残すと前の範囲のまま検索してしまう）
        $('#bkFrom').val(initialFrom || (GL.currentMonth() + '-01'));
        $('#bkTo').val(initialTo || GL.today());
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
    initialFrom = query.get('dateFrom') || (GL.currentMonth() + '-01');
    initialTo = query.get('dateTo') || GL.today();
    $('#bkFrom').val(initialFrom);
    $('#bkTo').val(initialTo);
    applyBookFilters();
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
