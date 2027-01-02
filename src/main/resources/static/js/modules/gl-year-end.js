/* 決算整理・決算書・消費税集計・次期繰越（AC-12 #1576） */
$(function () {
    'use strict';

    const t = function (key, args) { return SES.i18n.t(key, args || []); };
    let entityId = null;
    let periods = [];
    let periodId = null;
    let notesVersion = null;
    let accounts = [];
    let currentTaxSummary = null;

    const TAX_CATEGORIES = ['TAXABLE_SALES', 'SALES_REFUND', 'EXEMPT_EXPORT', 'NON_TAXABLE', 'TAXABLE_PURCHASE', 'PURCHASE_REFUND', 'OUT_OF_SCOPE'];

    const PERIOD_ACTIONS = '#btnProvisionalCf,#btnFinalizeYe,#btnOpenAccrualModal,#btnOpenTaxSettleModal,#btnOpenIncomeTaxModal,#btnOpenDividendModal,'
        + '#btnSaveNotes,#yeBankOverrideReason,#yeAbnormalOverrideReason,#yeBusinessArOverrideReason';

    function loadBase() {
        if (!entityId) return;
        $.when(
            GL.api('/api/general-ledger/periods?legalEntityId=' + entityId),
            GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId + '&includeDisabled=true')
        ).done(function (perList, acctList) {
            periods = perList || [];
            accounts = acctList || [];
            const $ps = $('#glYePeriodSelect').empty();
            if (periods.length === 0) {
                $ps.append(GL.noPeriodOption());
                periodId = null;
                // 期が無い間は、期に対する操作を押せないままにする（#1727）
                $(PERIOD_ACTIONS).prop('disabled', true);
                $('#glYePeriodMeta').removeClass('d-none').html(GL.noticeHtml(t('gl.closing.js.noPeriodMsg'),
                    'general-ledger', '/general-ledger/settings', 'gl.link.settings', '会計設定を開く'));
                return;
            }
            periods.forEach(function (p) {
                $ps.append('<option value="' + p.id + '">' + GL.esc(GL.periodLabel(p)) + '</option>');
            });
            if (!periodId || !periods.some(function (p) { return String(p.id) === String(periodId); })) {
                periodId = periods[periods.length - 1].id;
            }
            $ps.val(String(periodId));

            const fillAccts = function ($s) {
                $s.empty();
                accounts.forEach(function (a) {
                    $s.append('<option value="' + a.id + '">' + GL.esc(a.code + ' ' + a.name) + '</option>');
                });
            };
            fillAccts($('#accDebit'));
            fillAccts($('#accCredit'));
            loadAll();
        }).fail(GL.notifyError);
    }

    function loadAll() {
        if (!entityId || !periodId) return;
        const pObj = periods.find(function (p) { return String(p.id) === String(periodId); });
        if (pObj) {
            $('#yeCompareLink').attr('href', '/general-ledger/comparison?month=' + encodeURIComponent(pObj.endDate.slice(0, 7)));
        }
        loadChecklist();
        loadUnbilled();
        loadTrialBalance();
        loadVersions();
        loadStatements();
        loadTaxSummary();
        loadCarryForward();
    }

    function loadChecklist() {
        GL.api('/api/general-ledger/year-end/checklist?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (c) {
            const isFinal = c.periodStatus === 'FINALIZED';
            $(PERIOD_ACTIONS).prop('disabled', isFinal);
            const items = c.items || [];
            const bankOver = items.some(function (it) { return it.code === 'BANK_RECONCILED' && !it.ok && it.overridable; });
            const abnOver = items.some(function (it) { return it.code === 'NO_ABNORMAL_BALANCE' && !it.ok && it.overridable; });
            const arOver = items.some(function (it) { return it.code === 'BUSINESS_AR_MATCH' && !it.ok && it.overridable; });
            $('#yeBankOverrideWrap').toggleClass('d-none', !bankOver || isFinal);
            $('#yeAbnormalOverrideWrap').toggleClass('d-none', !abnOver || isFinal);
            $('#yeBusinessArOverrideWrap').toggleClass('d-none', !arOver || isFinal);
            $('#glYePeriodMeta').removeClass('d-none').html(
                '<strong>' + GL.esc(c.periodName) + '</strong> (' + GL.esc(c.startDate) + '〜' + GL.esc(c.endDate) + ') / '
                + t('gl.ye.js.status', ['<span class="badge bg-secondary">' + GL.esc(GL.label('periodStatus', c.periodStatus)) + '</span>']) + ' / '
                + t('gl.ye.js.filingDeadline', ['<strong>' + GL.esc(c.taxFilingDeadline) + '</strong>'])
            );
            const $b = $('#yeChecklistBody').empty();
            items.forEach(function (it) {
                const badge = it.ok ? '<span class="badge bg-success">OK</span>'
                    : (it.level === 'BLOCKER' ? '<span class="badge bg-danger">' + GL.esc(t('gl.ye.js.blocker')) + '</span>' : '<span class="badge bg-warning text-dark">' + GL.esc(t('gl.ye.js.warning')) + '</span>');
                $b.append('<tr><td>' + GL.esc(it.label) + '</td><td>' + badge + '</td><td class="small">' + GL.esc(it.detail) + '</td>'
                    + '<td>' + (it.linkUrl ? '<a href="' + GL.esc(it.linkUrl) + '" class="btn btn-sm btn-link p-0">' + GL.esc(t('gl.ye.js.open')) + '</a>' : '—') + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadUnbilled() {
        GL.api('/api/general-ledger/year-end/unbilled-revenue-candidates?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (list) {
            if (!list || list.length === 0) {
                $('#yeUnbilledBox').text(t('gl.js.empty'));
                return;
            }
            const html = list.map(function (c) {
                return GL.esc(t('gl.ye.js.unbilled', [c.invoiceNo, c.revenueDate, GL.yen(c.total)]));
            }).join(' / ');
            $('#yeUnbilledBox').html(html);
        }).fail(GL.notifyError);
    }

    function loadTrialBalance() {
        const inc = $('#yeTbIncludeClosing').is(':checked');
        GL.api('/api/general-ledger/year-end/trial-balance?legalEntityId=' + entityId + '&periodId=' + periodId + '&includeClosingAdj=' + inc).then(function (tb) {
            const $b = $('#yeTbBody').empty();
            if (!tb.rows || tb.rows.length === 0) {
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                return;
            }
            if (tb.provisionalOpening) {
                $b.append('<tr class="table-warning"><td colspan="8" class="small">' + GL.esc(t('gl.ye.js.provisionalOpening')) + '</td></tr>');
            }
            tb.rows.forEach(function (r) {
                $b.append('<tr><td><code>' + GL.esc(r.accountCode) + '</code></td><td>' + GL.esc(r.accountName) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.openingDebit) + '</td><td class="text-end">' + GL.yen(r.openingCredit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.periodDebit) + '</td><td class="text-end">' + GL.yen(r.periodCredit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.closingDebit) + '</td><td class="text-end">' + GL.yen(r.closingCredit) + '</td></tr>');
            });
            $b.append('<tr class="table-secondary fw-bold"><td colspan="2">' + GL.esc(t('gl.js.total')) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumOpeningDebit) + '</td><td class="text-end">' + GL.yen(tb.sumOpeningCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumPeriodDebit) + '</td><td class="text-end">' + GL.yen(tb.sumPeriodCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumClosingDebit) + '</td><td class="text-end">' + GL.yen(tb.sumClosingCredit) + '</td></tr>');
        }).fail(GL.notifyError);
    }

    /* 版の種類。e-Tax の画面と同じ言葉で出す（#1728） */
    function versionStatus(status) {
        return status === 'FINALIZED' ? t('gl.etax.finalizedVersion')
            : status === 'SNAPSHOT' ? t('gl.etax.snapshotVersion') : status;
    }

    function loadVersions() {
        GL.api('/api/general-ledger/year-end/statements/versions?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (list) {
            const $sel = $('#yeVersionSelect').empty().append('<option value="">' + GL.esc(t('gl.ye.latestPreview')) + '</option>');
            (list || []).forEach(function (v) {
                $sel.append('<option value="' + v.id + '">v' + v.versionNo + ' ' + GL.esc(versionStatus(v.statementStatus)) + ' ' + (v.generatedAt || '').slice(0, 16).replace('T', ' ') + '</option>');
            });
        }).fail(GL.notifyError);
    }

    function renderRowsTable(sections) {
        let html = '<div class="table-responsive"><table class="table table-sm table-bordered mb-0"><thead><tr><th>' + GL.esc(t('gl.ye.code')) + '</th><th>' + GL.esc(t('gl.ye.account')) + '</th><th class="text-end">' + GL.esc(t('gl.ye.js.amountYen')) + '</th></tr></thead><tbody>';
        sections.forEach(function (sec) {
            if (sec.header) html += '<tr class="table-light"><td colspan="3" class="fw-bold small">' + GL.esc(sec.header) + '</td></tr>';
            (sec.rows || []).forEach(function (r) {
                html += '<tr><td><code>' + GL.esc(r.accountCode) + '</code></td><td>' + GL.esc(r.accountName) + '</td><td class="text-end">' + GL.yen(r.amount) + '</td></tr>';
            });
            html += '<tr class="' + (sec.highlight ? 'table-primary fw-bold' : 'fw-bold') + '"><td colspan="2" class="text-end">' + GL.esc(sec.totalLabel) + '</td><td class="text-end">' + GL.yen(sec.total) + '</td></tr>';
        });
        html += '</tbody></table></div>';
        return html;
    }

    /* 保存済みの版の detail は日本語の文なので、code・値から訳す。detailCode の無い古い版は「一致・差額」だけを出す */
    function equationDetail(e) {
        const text = e.detailCode ? t('gl.ye.js.eqDetail.' + e.detailCode)
            : e.valid ? t('gl.js.match') : t('gl.ye.js.eqDetail.MISMATCH', [GL.yen(e.difference)]);
        return text + ((e.detailAccounts || []).length > 0 ? ' ' + t('gl.ye.js.eqDetail.accounts', [e.detailAccounts.join(', ')]) : '');
    }

    function loadStatements() {
        const st = function (key) { return t('gl.ye.js.st.' + key); };
        const totalOf = function (key) { return t('gl.ye.js.st.totalOf', [st(key)]); };
        const sid = $('#yeVersionSelect').val();
        const url = sid
            ? '/api/general-ledger/year-end/statements/' + sid
            : '/api/general-ledger/year-end/statements/preview?legalEntityId=' + entityId + '&periodId=' + periodId;
        GL.api(url).then(function (b) {
            // 4等式検証
            const eqs = (b.validation && b.validation.equations) ? b.validation.equations : [];
            let vHtml = '<div class="alert ' + (b.validation && b.validation.allValid ? 'alert-success' : 'alert-danger') + ' py-2 small mb-0">';
            vHtml += '<strong>' + GL.esc(t('gl.ye.js.equations', [t(b.validation && b.validation.allValid ? 'gl.ye.js.equationsOk' : 'gl.ye.js.equationsNg')])) + '</strong><ul class="list-unstyled mb-0 mt-1">';
            eqs.forEach(function (e) {
                vHtml += '<li>' + (e.valid ? '✅ ' : '❌ ') + '<strong>' + GL.esc(t('gl.ye.js.eq.' + e.code)) + '</strong> — ' + GL.esc(equationDetail(e)) + '</li>';
            });
            vHtml += '</ul></div>';
            $('#yeValidationBox').html(vHtml);

            const bs = b.balanceSheet;
            $('#yeBsBox').html(renderRowsTable([
                { header: st('currentAssets'), rows: bs.currentAssets, totalLabel: totalOf('currentAssets'), total: bs.totalCurrentAssets },
                { header: st('fixedAssets'), rows: bs.fixedAssets, totalLabel: totalOf('fixedAssets'), total: bs.totalFixedAssets },
                { header: st('deferredAssets'), rows: bs.deferredAssets, totalLabel: totalOf('deferredAssets'), total: bs.totalDeferredAssets },
                { header: '', rows: [], totalLabel: st('totalAssets'), total: bs.totalAssets, highlight: true },
                { header: st('currentLiabilities'), rows: bs.currentLiabilities, totalLabel: totalOf('currentLiabilities'), total: bs.totalCurrentLiabilities },
                { header: st('fixedLiabilities'), rows: bs.fixedLiabilities, totalLabel: totalOf('fixedLiabilities'), total: bs.totalFixedLiabilities },
                { header: '', rows: [], totalLabel: st('totalLiabilities'), total: bs.totalLiabilities },
                { header: st('equity'), rows: bs.equityRows, totalLabel: totalOf('equity'), total: bs.totalEquity },
                { header: '', rows: [], totalLabel: st('totalLiabilitiesAndEquity'), total: bs.totalLiabilitiesAndEquity, highlight: true }
            ]));

            const pl = b.incomeStatement;
            $('#yePlBox').html('<div class="small text-muted mb-2">' + t('gl.ye.js.outsourcingSection', ['<strong>' + GL.esc(st(pl.outsourcingDisplaySection === 'SGA' ? 'sgaShort' : 'costOfSales')) + '</strong>']) + '</div>' + renderRowsTable([
                { header: st('revenue'), rows: pl.revenueRows, totalLabel: totalOf('revenue'), total: pl.totalRevenue },
                { header: st('costOfSales'), rows: pl.costOfSalesRows, totalLabel: totalOf('costOfSales'), total: pl.totalCostOfSales },
                { header: '', rows: [], totalLabel: st('grossProfit'), total: pl.grossProfit },
                { header: st('sga'), rows: pl.sgaRows, totalLabel: totalOf('sgaShort'), total: pl.totalSga },
                { header: '', rows: [], totalLabel: st('operatingIncome'), total: pl.operatingIncome, highlight: true },
                { header: st('nonOpIncome'), rows: pl.nonOperatingIncomeRows, totalLabel: totalOf('nonOpIncome'), total: pl.totalNonOperatingIncome },
                { header: st('nonOpExpense'), rows: pl.nonOperatingExpenseRows, totalLabel: totalOf('nonOpExpense'), total: pl.totalNonOperatingExpense },
                { header: '', rows: [], totalLabel: st('ordinaryIncome'), total: pl.ordinaryIncome, highlight: true },
                { header: st('extraIncome'), rows: pl.extraordinaryIncomeRows, totalLabel: totalOf('extraIncome'), total: pl.totalExtraordinaryIncome },
                { header: st('extraExpense'), rows: pl.extraordinaryExpenseRows, totalLabel: totalOf('extraExpense'), total: pl.totalExtraordinaryExpense },
                { header: '', rows: [], totalLabel: st('beforeTax'), total: pl.incomeBeforeTax },
                { header: st('incomeTax'), rows: pl.incomeTaxRows, totalLabel: totalOf('incomeTax'), total: pl.totalIncomeTax },
                { header: '', rows: [], totalLabel: st('netIncome'), total: pl.netIncome, highlight: true }
            ]));

            const sce = b.equityChanges;
            let sHtml = '<div class="table-responsive"><table class="table table-sm table-bordered mb-0"><thead><tr><th>' + GL.esc(t('gl.ye.js.sceItem')) + '</th>';
            (sce.columns || []).forEach(function (c) { sHtml += '<th class="text-end">' + GL.esc(c.accountName) + '</th>'; });
            sHtml += '<th class="text-end">' + GL.esc(t('gl.js.total')) + '</th></tr></thead><tbody>';
            (sce.rows || []).forEach(function (r) {
                sHtml += '<tr><td>' + GL.esc(r.code ? t('gl.ye.js.sce.' + r.code) : r.label) + '</td>';
                (sce.columns || []).forEach(function (c) {
                    sHtml += '<td class="text-end">' + GL.yen((r.values || {})[c.accountCode] || 0) + '</td>';
                });
                sHtml += '<td class="text-end fw-bold">' + GL.yen(r.total) + '</td></tr>';
            });
            sHtml += '</tbody></table></div>';
            $('#yeSceBox').html(sHtml);

            if (b.notes) {
                // 編集の元の版は、今の内容（過去の版でない方）を読んだ時だけ取り直す（#1780）
                if (!$('#yeVersionSelect').val()) notesVersion = b.notes.version == null ? null : b.notes.version;
                $('#noteDepr').val(b.notes.depreciationPolicy || '');
                $('#noteDeferred').val(b.notes.deferredAssetPolicy || '');
                $('#noteTax').val(b.notes.consumptionTaxPolicy || '');
                $('#noteEquity').val(b.notes.equityChangesNote || '');
                $('#noteOther').val(b.notes.otherNotes || '');
            }
        }).fail(GL.notifyError);
    }

    function strongYen(v) { return '<strong>¥' + GL.yen(v) + '</strong>'; }

    function ineligibleReason(e) {
        const key = !e.within500Million && !e.atLeast95Percent ? 'both' : !e.within500Million ? 'over500m' : 'under95';
        return t('gl.ye.js.reason.' + key) + ' ' + t('gl.ye.js.reason.method');
    }

    function loadTaxSummary() {
        GL.api('/api/general-ledger/year-end/consumption-tax-summary?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (s) {
            currentTaxSummary = s;
            const e = s.estimate;
            const $el = $('#yeTaxEligibility');
            if (e.fullDeductionEligible) {
                $el.html('<div class="alert alert-success py-2 small mb-0">'
                    + '<strong>' + GL.esc(t('gl.ye.js.fullDeductionOk')) + '</strong> (' + GL.esc(t('gl.ye.js.fullDeductionBasis',
                        [e.periodMonths, GL.yen(e.netTaxableSales), GL.yen(e.annualizedTaxableSales), e.taxableSalesRatioPercent, GL.yen(e.nonTaxableSales)])) + ')<br>'
                    + t('gl.ye.js.taxEstimate', [strongYen(e.estimatedNationalTax), strongYen(e.estimatedLocalTax), strongYen(e.estimatedTotalTax)])
                    + ' (' + GL.esc(t('gl.ye.js.ledgerBalances', [GL.yen(s.outputLedgerBalance), GL.yen(s.inputLedgerBalance)])) + ')'
                    + '</div>');
            } else {
                $el.html('<div class="alert alert-warning py-2 small mb-0">'
                    + '<strong>' + GL.esc(t('gl.ye.js.fullDeductionNg')) + '</strong> ' + GL.esc(ineligibleReason(e))
                    + ' (' + GL.esc(t('gl.ye.js.fullDeductionNgBasis', [GL.yen(e.netTaxableSales), GL.yen(e.annualizedTaxableSales), e.taxableSalesRatioPercent])) + ')'
                    + '</div>');
            }
            const $b = $('#yeTaxBody').empty();
            if (!s.rows || s.rows.length === 0) {
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                return;
            }
            s.rows.forEach(function (r) {
                const link = '/general-ledger/books?legalEntityId=' + entityId
                    + '&dateFrom=' + encodeURIComponent(s.startDate)
                    + '&dateTo=' + encodeURIComponent(s.endDate)
                    + '&taxCode=' + encodeURIComponent(r.taxCode);
                $b.append('<tr>'
                    + '<td>' + GL.esc(TAX_CATEGORIES.indexOf(r.taxCategory) >= 0 ? t('gl.ye.js.cat.' + r.taxCategory) : r.taxCategory) + '</td>'
                    + '<td><a href="' + link + '">' + GL.esc(r.taxCodeName) + ' (<code>' + GL.esc(r.taxCode) + '</code>)</a></td>'
                    + '<td class="text-end">' + (Number(r.taxRate) * 100).toFixed(2).replace(/\.00$/, '') + '%</td>'
                    + '<td class="text-end">' + (Number(r.deductibleRatio) * 100).toFixed(0) + '%</td>'
                    + '<td>' + (r.bookOnlyException ? '<span class="badge bg-info text-dark">' + GL.esc(t('gl.ye.js.bookOnly')) + '</span>' : '—') + '</td>'
                    + '<td class="text-end">' + GL.yen(r.baseAmount) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.taxAmount) + '</td>'
                    + '<td class="text-end">' + r.lineCount + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadCarryForward() {
        GL.api('/api/general-ledger/year-end/carry-forward?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (cf) {
            if (!cf) {
                $('#yeCfStatus').html('<span class="text-muted">' + GL.esc(t('gl.ye.js.cfNone')) + '</span>');
                return;
            }
            $('#yeCfStatus').html(
                (cf.provisional ? '<span class="badge bg-warning text-dark">' + GL.esc(t('gl.ye.js.cfProvisional')) + '</span> ' : '<span class="badge bg-success">' + GL.esc(t('gl.ye.js.cfFinal')) + '</span> ')
                + GL.esc(t('gl.ye.js.cfExecutedAt', [(cf.executedAt || '').replace('T', ' ').slice(0, 19)]))
                + (cf.closingEntryId ? (' / ' + GL.esc(t('gl.ye.js.cfClosingEntry', [cf.closingEntryId]))) : '')
                + (cf.statementId ? (' / ' + GL.esc(t('gl.ye.js.cfStatement', [cf.statementId]))) : '')
            );
        }).fail(GL.notifyError);
    }

    $('#btnReloadYe').on('click', loadAll);
    $('#yeTbIncludeClosing').on('change', loadTrialBalance);
    $('#yeVersionSelect').on('change', loadStatements);
    $('#glYePeriodSelect').on('change', function () {
        periodId = $(this).val() ? Number($(this).val()) : null;
        $('#yeVersionSelect').val('');
        loadAll();
    });

    $('#btnSaveNotes').on('click', function () {
        GL.api('/api/general-ledger/year-end/statements/notes?legalEntityId=' + entityId + '&periodId=' + periodId, {
            method: 'PUT',
            json: {
                depreciationPolicy: $('#noteDepr').val(),
                deferredAssetPolicy: $('#noteDeferred').val(),
                consumptionTaxPolicy: $('#noteTax').val(),
                equityChangesNote: $('#noteEquity').val(),
                otherNotes: $('#noteOther').val(),
                version: notesVersion
            }
        }).then(function (saved) {
            notesVersion = saved && saved.version != null ? saved.version : notesVersion;
            GL.notifyOk(t('gl.ye.js.notesSaved'));
        }).fail(GL.notifyError);
    });

    $('#btnSaveSnapshot').on('click', function () {
        GL.api('/api/general-ledger/year-end/statements/snapshot?legalEntityId=' + entityId + '&periodId=' + periodId, { method: 'POST' })
            .then(function (v) {
                GL.notifyOk(t('gl.ye.js.snapshotSaved', [v.versionNo]));
                loadVersions();
            }).fail(GL.notifyError);
    });

    $('#btnExportStmtCsv').on('click', function () {
        if (!GL.requireEntityId(entityId)) return;
        const sid = $('#yeVersionSelect').val();
        window.location.href = '/api/general-ledger/year-end/statements/export/csv?legalEntityId=' + entityId + '&periodId=' + periodId + (sid ? '&statementId=' + sid : '');
    });
    $('#btnExportStmtPdf').on('click', function () {
        if (!GL.requireEntityId(entityId)) return;
        const sid = $('#yeVersionSelect').val();
        window.location.href = '/api/general-ledger/year-end/statements/export/pdf?legalEntityId=' + entityId + '&periodId=' + periodId + (sid ? '&statementId=' + sid : '');
    });

    function applyAccrualDefaults(kind) {
        const findCode = function (code) {
            return accounts.find(function (a) { return a.code === code; });
        };
        if (kind === 'UNBILLED_REVENUE') {
            const dr = findCode('1135') || findCode('1130');
            const cr = findCode('4110');
            if (dr) $('#accDebit').val(String(dr.id));
            if (cr) $('#accCredit').val(String(cr.id));
        } else {
            const dr = findCode('6120') || accounts.find(function (a) { return a.category === 'EXPENSE'; });
            const cr = findCode('2130') || findCode('2120');
            if (dr) $('#accDebit').val(String(dr.id));
            if (cr) $('#accCredit').val(String(cr.id));
        }
    }

    $('#accKind').on('change', function () { applyAccrualDefaults($(this).val()); });

    $('#btnOpenAccrualModal').on('click', function () {
        $('#accAmount,#accPartner,#accSummary').val('');
        applyAccrualDefaults($('#accKind').val());
        new bootstrap.Modal('#yeAccrualModal').show();
    });
    $('#btnSaveAccrual').on('click', function () {
        GL.api('/api/general-ledger/year-end/adjustments/accrual-draft', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                periodId: Number(periodId),
                kind: $('#accKind').val(),
                debitAccountId: Number($('#accDebit').val()),
                creditAccountId: Number($('#accCredit').val()),
                amount: Number($('#accAmount').val()),
                partnerName: $('#accPartner').val() || null,
                summary: $('#accSummary').val()
            }
        }).then(function (d) {
            bootstrap.Modal.getInstance(document.getElementById('yeAccrualModal')).hide();
            GL.notifyOk(t('gl.ye.js.draftCreated', [d.id]));
            loadChecklist();
        }).fail(GL.notifyError);
    });

    $('#btnOpenTaxSettleModal').on('click', function () {
        $('#taxSettleOverride').val('');
        if (currentTaxSummary) {
            const est = currentTaxSummary.estimate.estimatedTotalTax;
            $('#yeTaxSettleInfo').html(GL.esc(t('gl.ye.js.taxSettleInfo', [GL.yen(currentTaxSummary.outputLedgerBalance),
                GL.yen(currentTaxSummary.inputLedgerBalance), est !== null ? ('¥' + GL.yen(est)) : t('gl.ye.js.notEstimated')])));
        }
        new bootstrap.Modal('#yeTaxSettleModal').show();
    });
    $('#btnSaveTaxSettle').on('click', function () {
        GL.api('/api/general-ledger/year-end/adjustments/tax-settlement-draft', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                periodId: Number(periodId),
                overridePayableAmount: $('#taxSettleOverride').val() !== '' ? Number($('#taxSettleOverride').val()) : null
            }
        }).then(function (d) {
            bootstrap.Modal.getInstance(document.getElementById('yeTaxSettleModal')).hide();
            GL.notifyOk(t('gl.ye.js.taxSettleCreated', [d.id]));
            loadChecklist();
        }).fail(GL.notifyError);
    });

    $('#btnOpenIncomeTaxModal').on('click', function () {
        $('#incTaxAmount,#incTaxSummary').val('');
        new bootstrap.Modal('#yeIncomeTaxModal').show();
    });
    $('#btnSaveIncomeTax').on('click', function () {
        GL.api('/api/general-ledger/year-end/adjustments/income-tax-draft', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                periodId: Number(periodId),
                taxAmount: Number($('#incTaxAmount').val()),
                summary: $('#incTaxSummary').val() || null
            }
        }).then(function (d) {
            bootstrap.Modal.getInstance(document.getElementById('yeIncomeTaxModal')).hide();
            GL.notifyOk(t('gl.ye.js.incomeTaxCreated', [d.id]));
            loadChecklist();
        }).fail(GL.notifyError);
    });

    $('#btnOpenDividendModal').on('click', function () {
        const p = periods.find(function (x) { return String(x.id) === String(periodId); });
        $('#divAmount,#divSummary').val('');
        $('#divDate').val('').attr({ min: p ? p.startDate : '', max: p ? p.endDate : '' });
        const $credit = $('#divCredit').empty();
        accounts.filter(function (a) { return a.category === 'ASSET' || a.category === 'LIABILITY'; }).forEach(function (a) {
            $credit.append('<option value="' + a.id + '"' + (a.code === '2120' ? ' selected' : '') + '>' + GL.esc(a.code + ' ' + a.name) + '</option>');
        });
        new bootstrap.Modal('#yeDividendModal').show();
    });
    $('#btnSaveDividend').on('click', function () {
        GL.api('/api/general-ledger/year-end/adjustments/dividend-draft', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                periodId: Number(periodId),
                transactionDate: $('#divDate').val() || null,
                amount: $('#divAmount').val() !== '' ? Number($('#divAmount').val()) : null,
                creditAccountId: Number($('#divCredit').val()) || null,
                summary: $('#divSummary').val() || null
            }
        }).then(function (d) {
            bootstrap.Modal.getInstance(document.getElementById('yeDividendModal')).hide();
            GL.notifyOk(t('gl.ye.dividendDraftCreated', [d.id]));
            loadChecklist();
        }).fail(GL.notifyError);
    });

    $('#btnProvisionalCf').on('click', function () {
        GL.api('/api/general-ledger/year-end/carry-forward/provisional?legalEntityId=' + entityId + '&periodId=' + periodId, { method: 'POST' })
            .then(function () {
                GL.notifyOk(t('gl.ye.js.provisionalSaved'));
                loadCarryForward();
            }).fail(GL.notifyError);
    });

    $('#btnFinalizeYe').on('click', function () {
        const period = periods.find(function (p) { return String(p.id) === String(periodId); });
        Swal.fire({
            title: t('gl.ye.js.finalizeTitle'),
            // どの法人のどの期を確定するかを、確定の前に見てもらう（#1844）
            html: '<div class="fw-bold mb-2">' + GL.esc($('#glLegalEntitySelect option:selected').text()) + '<br>'
                + GL.esc(period ? GL.periodLabel(period) : '') + '</div>' + GL.esc(t('gl.ye.js.finalizeText')),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('gl.ye.js.finalizeConfirm'),
            cancelButtonText: t('common.cancel')
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/year-end/finalize', {
                method: 'POST',
                json: {
                    legalEntityId: entityId,
                    periodId: Number(periodId),
                    reason: $('#yeFinalizeReason').val() || '決算確定・繰越',
                    bankOverrideReason: $('#yeBankOverrideReason').val() || null,
                    abnormalBalanceOverrideReason: $('#yeAbnormalOverrideReason').val() || null,
                    businessArOverrideReason: $('#yeBusinessArOverrideReason').val() || null
                }
            }).then(function (stmt) {
                GL.notifyOk(t('gl.ye.js.finalized', [stmt.versionNo]));
                loadBase();
            }).fail(GL.notifyError);
        });
    });

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        periodId = null;
        loadBase();
    }).then(function (id) {
        entityId = id;
        loadBase();
    }).fail(GL.notifyError);
});
