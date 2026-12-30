/* 決算整理・決算書・消費税集計・次期繰越（AC-12 #1576） */
$(function () {
    'use strict';

    let entityId = null;
    let periods = [];
    let periodId = null;
    let accounts = [];
    let currentTaxSummary = null;

    const TAX_CAT_LABELS = {
        TAXABLE_SALES: '課税売上',
        SALES_REFUND: '売上返還',
        EXEMPT_EXPORT: '免税（輸出等）',
        NON_TAXABLE: '非課税',
        TAXABLE_PURCHASE: '課税仕入',
        PURCHASE_REFUND: '仕入返還',
        OUT_OF_SCOPE: '不課税（対象外）'
    };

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
                $ps.append('<option value="">（会計期間未登録）</option>');
                periodId = null;
                return;
            }
            periods.forEach(function (p) {
                $ps.append('<option value="' + p.id + '">' + GL.esc(p.name + ' [' + p.status + '] (' + p.startDate + '〜' + p.endDate + ')') + '</option>');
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
            $('#btnProvisionalCf,#btnFinalizeYe,#btnOpenAccrualModal,#btnOpenTaxSettleModal,#btnOpenIncomeTaxModal,#btnOpenDividendModal,#btnSaveNotes,#yeBankOverrideReason,#yeAbnormalOverrideReason,#yeBusinessArOverrideReason')
                .prop('disabled', isFinal);
            const items = c.items || [];
            const bankOver = items.some(function (it) { return it.code === 'BANK_RECONCILED' && !it.ok && it.overridable; });
            const abnOver = items.some(function (it) { return it.code === 'NO_ABNORMAL_BALANCE' && !it.ok && it.overridable; });
            const arOver = items.some(function (it) { return it.code === 'BUSINESS_AR_MATCH' && !it.ok && it.overridable; });
            $('#yeBankOverrideWrap').toggleClass('d-none', !bankOver || isFinal);
            $('#yeAbnormalOverrideWrap').toggleClass('d-none', !abnOver || isFinal);
            $('#yeBusinessArOverrideWrap').toggleClass('d-none', !arOver || isFinal);
            $('#glYePeriodMeta').removeClass('d-none').html(
                '<strong>' + GL.esc(c.periodName) + '</strong> (' + GL.esc(c.startDate) + '〜' + GL.esc(c.endDate) + ') / '
                + '状態: <span class="badge bg-secondary">' + GL.esc(c.periodStatus) + '</span> / '
                + '確定申告期限目安（法人税法74条）: <strong>' + GL.esc(c.taxFilingDeadline) + '</strong>'
            );
            const $b = $('#yeChecklistBody').empty();
            items.forEach(function (it) {
                const badge = it.ok ? '<span class="badge bg-success">OK</span>'
                    : (it.level === 'BLOCKER' ? '<span class="badge bg-danger">必須</span>' : '<span class="badge bg-warning text-dark">注意</span>');
                $b.append('<tr><td>' + GL.esc(it.label) + '</td><td>' + badge + '</td><td class="small">' + GL.esc(it.detail) + '</td>'
                    + '<td>' + (it.linkUrl ? '<a href="' + GL.esc(it.linkUrl) + '" class="btn btn-sm btn-link p-0">開く</a>' : '—') + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadUnbilled() {
        GL.api('/api/general-ledger/year-end/unbilled-revenue-candidates?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (list) {
            if (!list || list.length === 0) {
                $('#yeUnbilledBox').text('ありません');
                return;
            }
            const html = list.map(function (c) {
                return GL.esc(c.invoiceNo) + '（計上予定日 ' + GL.esc(c.revenueDate) + ' / 税込 ¥' + GL.yen(c.total) + '）';
            }).join(' / ');
            $('#yeUnbilledBox').html(html);
        }).fail(GL.notifyError);
    }

    function loadTrialBalance() {
        const inc = $('#yeTbIncludeClosing').is(':checked');
        GL.api('/api/general-ledger/year-end/trial-balance?legalEntityId=' + entityId + '&periodId=' + periodId + '&includeClosingAdj=' + inc).then(function (tb) {
            const $b = $('#yeTbBody').empty();
            if (!tb.rows || tb.rows.length === 0) {
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">ありません</td></tr>');
                return;
            }
            if (tb.provisionalOpening) {
                $b.append('<tr class="table-warning"><td colspan="8" class="small">前期未確定のため、期首残高は「仮」表示です。</td></tr>');
            }
            tb.rows.forEach(function (r) {
                $b.append('<tr><td><code>' + GL.esc(r.accountCode) + '</code></td><td>' + GL.esc(r.accountName) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.openingDebit) + '</td><td class="text-end">' + GL.yen(r.openingCredit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.periodDebit) + '</td><td class="text-end">' + GL.yen(r.periodCredit) + '</td>'
                    + '<td class="text-end">' + GL.yen(r.closingDebit) + '</td><td class="text-end">' + GL.yen(r.closingCredit) + '</td></tr>');
            });
            $b.append('<tr class="table-secondary fw-bold"><td colspan="2">合計</td>'
                + '<td class="text-end">' + GL.yen(tb.sumOpeningDebit) + '</td><td class="text-end">' + GL.yen(tb.sumOpeningCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumPeriodDebit) + '</td><td class="text-end">' + GL.yen(tb.sumPeriodCredit) + '</td>'
                + '<td class="text-end">' + GL.yen(tb.sumClosingDebit) + '</td><td class="text-end">' + GL.yen(tb.sumClosingCredit) + '</td></tr>');
        }).fail(GL.notifyError);
    }

    function loadVersions() {
        GL.api('/api/general-ledger/year-end/statements/versions?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (list) {
            const $sel = $('#yeVersionSelect').empty().append('<option value="">最新プレビュー</option>');
            (list || []).forEach(function (v) {
                $sel.append('<option value="' + v.id + '">v' + v.versionNo + ' [' + v.statementStatus + '] ' + (v.generatedAt || '').slice(0, 16).replace('T', ' ') + '</option>');
            });
        }).fail(GL.notifyError);
    }

    function renderRowsTable(sections) {
        let html = '<table class="table table-sm table-bordered mb-0"><thead><tr><th>コード</th><th>科目</th><th class="text-end">金額（円）</th></tr></thead><tbody>';
        sections.forEach(function (sec) {
            if (sec.header) html += '<tr class="table-light"><td colspan="3" class="fw-bold small">' + GL.esc(sec.header) + '</td></tr>';
            (sec.rows || []).forEach(function (r) {
                html += '<tr><td><code>' + GL.esc(r.accountCode) + '</code></td><td>' + GL.esc(r.accountName) + '</td><td class="text-end">' + GL.yen(r.amount) + '</td></tr>';
            });
            html += '<tr class="' + (sec.highlight ? 'table-primary fw-bold' : 'fw-bold') + '"><td colspan="2" class="text-end">' + GL.esc(sec.totalLabel) + '</td><td class="text-end">' + GL.yen(sec.total) + '</td></tr>';
        });
        html += '</tbody></table>';
        return html;
    }

    function loadStatements() {
        const sid = $('#yeVersionSelect').val();
        const url = sid
            ? '/api/general-ledger/year-end/statements/' + sid
            : '/api/general-ledger/year-end/statements/preview?legalEntityId=' + entityId + '&periodId=' + periodId;
        GL.api(url).then(function (b) {
            // 4等式検証
            const eqs = (b.validation && b.validation.equations) ? b.validation.equations : [];
            let vHtml = '<div class="alert ' + (b.validation && b.validation.allValid ? 'alert-success' : 'alert-danger') + ' py-2 small mb-0">';
            vHtml += '<strong>検証4式: ' + (b.validation && b.validation.allValid ? 'すべて一致' : '不一致あり（確定不可）') + '</strong><ul class="mb-0 ps-3 mt-1">';
            eqs.forEach(function (e) {
                vHtml += '<li>' + (e.valid ? '✅ ' : '❌ ') + '<strong>' + GL.esc(e.label) + '</strong> — ' + GL.esc(e.detail) + '</li>';
            });
            vHtml += '</ul></div>';
            $('#yeValidationBox').html(vHtml);

            const bs = b.balanceSheet;
            $('#yeBsBox').html(renderRowsTable([
                { header: '流動資産', rows: bs.currentAssets, totalLabel: '流動資産合計', total: bs.totalCurrentAssets },
                { header: '固定資産', rows: bs.fixedAssets, totalLabel: '固定資産合計', total: bs.totalFixedAssets },
                { header: '繰延資産', rows: bs.deferredAssets, totalLabel: '繰延資産合計', total: bs.totalDeferredAssets },
                { header: '', rows: [], totalLabel: '資産合計', total: bs.totalAssets, highlight: true },
                { header: '流動負債', rows: bs.currentLiabilities, totalLabel: '流動負債合計', total: bs.totalCurrentLiabilities },
                { header: '固定負債', rows: bs.fixedLiabilities, totalLabel: '固定負債合計', total: bs.totalFixedLiabilities },
                { header: '', rows: [], totalLabel: '負債合計', total: bs.totalLiabilities },
                { header: '純資産', rows: bs.equityRows, totalLabel: '純資産合計', total: bs.totalEquity },
                { header: '', rows: [], totalLabel: '負債・純資産合計', total: bs.totalLiabilitiesAndEquity, highlight: true }
            ]));

            const pl = b.incomeStatement;
            $('#yePlBox').html('<div class="small text-muted mb-2">外注費の表示区分: <strong>' + (pl.outsourcingDisplaySection === 'SGA' ? '販管費' : '売上原価') + '</strong></div>' + renderRowsTable([
                { header: '売上高', rows: pl.revenueRows, totalLabel: '売上高合計', total: pl.totalRevenue },
                { header: '売上原価', rows: pl.costOfSalesRows, totalLabel: '売上原価合計', total: pl.totalCostOfSales },
                { header: '', rows: [], totalLabel: '売上総利益', total: pl.grossProfit },
                { header: '販売費及び一般管理費（内訳）', rows: pl.sgaRows, totalLabel: '販管費合計', total: pl.totalSga },
                { header: '', rows: [], totalLabel: '営業利益', total: pl.operatingIncome, highlight: true },
                { header: '営業外収益', rows: pl.nonOperatingIncomeRows, totalLabel: '営業外収益合計', total: pl.totalNonOperatingIncome },
                { header: '営業外費用', rows: pl.nonOperatingExpenseRows, totalLabel: '営業外費用合計', total: pl.totalNonOperatingExpense },
                { header: '', rows: [], totalLabel: '経常利益', total: pl.ordinaryIncome, highlight: true },
                { header: '特別利益', rows: pl.extraordinaryIncomeRows, totalLabel: '特別利益合計', total: pl.totalExtraordinaryIncome },
                { header: '特別損失', rows: pl.extraordinaryExpenseRows, totalLabel: '特別損失合計', total: pl.totalExtraordinaryExpense },
                { header: '', rows: [], totalLabel: '税引前当期純利益', total: pl.incomeBeforeTax },
                { header: '法人税等', rows: pl.incomeTaxRows, totalLabel: '法人税等合計', total: pl.totalIncomeTax },
                { header: '', rows: [], totalLabel: '当期純利益', total: pl.netIncome, highlight: true }
            ]));

            const sce = b.equityChanges;
            let sHtml = '<table class="table table-sm table-bordered mb-0"><thead><tr><th>項目</th>';
            (sce.columns || []).forEach(function (c) { sHtml += '<th class="text-end">' + GL.esc(c.accountName) + '</th>'; });
            sHtml += '<th class="text-end">合計</th></tr></thead><tbody>';
            (sce.rows || []).forEach(function (r) {
                sHtml += '<tr><td>' + GL.esc(r.label) + '</td>';
                (sce.columns || []).forEach(function (c) {
                    sHtml += '<td class="text-end">' + GL.yen((r.values || {})[c.accountCode] || 0) + '</td>';
                });
                sHtml += '<td class="text-end fw-bold">' + GL.yen(r.total) + '</td></tr>';
            });
            sHtml += '</tbody></table>';
            $('#yeSceBox').html(sHtml);

            if (b.notes) {
                $('#noteDepr').val(b.notes.depreciationPolicy || '');
                $('#noteDeferred').val(b.notes.deferredAssetPolicy || '');
                $('#noteTax').val(b.notes.consumptionTaxPolicy || '');
                $('#noteEquity').val(b.notes.equityChangesNote || '');
                $('#noteOther').val(b.notes.otherNotes || '');
            }
        }).fail(GL.notifyError);
    }

    function loadTaxSummary() {
        GL.api('/api/general-ledger/year-end/consumption-tax-summary?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (s) {
            currentTaxSummary = s;
            const e = s.estimate;
            const $el = $('#yeTaxEligibility');
            if (e.fullDeductionEligible) {
                $el.html('<div class="alert alert-success py-2 small mb-0">'
                    + '<strong>全額控除判定: 適格</strong>（' + e.periodMonths + 'か月 / 課税売上高 ¥' + GL.yen(e.netTaxableSales)
                    + ' / 年換算 ¥' + GL.yen(e.annualizedTaxableSales) + ' / 課税売上割合 ' + e.taxableSalesRatioPercent + '% / 非課税売上 ¥' + GL.yen(e.nonTaxableSales) + '）<br>'
                    + '納付見込（一般課税）: 国税 <strong>¥' + GL.yen(e.estimatedNationalTax) + '</strong> ＋ 地方消費税 <strong>¥' + GL.yen(e.estimatedLocalTax)
                    + '</strong> ＝ 合計 <strong>¥' + GL.yen(e.estimatedTotalTax) + '</strong>'
                    + '（仮受残 ¥' + GL.yen(s.outputLedgerBalance) + ' / 仮払残 ¥' + GL.yen(s.inputLedgerBalance) + '）'
                    + '</div>');
            } else {
                $el.html('<div class="alert alert-warning py-2 small mb-0">'
                    + '<strong>全額控除の対象外:</strong> ' + GL.esc(e.ineligibleReason)
                    + '（課税売上高 ¥' + GL.yen(e.netTaxableSales) + ' / 年換算 ¥' + GL.yen(e.annualizedTaxableSales) + ' / 課税売上割合 ' + e.taxableSalesRatioPercent + '%）'
                    + '</div>');
            }
            const $b = $('#yeTaxBody').empty();
            if (!s.rows || s.rows.length === 0) {
                $b.append('<tr><td colspan="8" class="text-center text-muted py-3">ありません</td></tr>');
                return;
            }
            s.rows.forEach(function (r) {
                const link = '/general-ledger/books?legalEntityId=' + entityId
                    + '&dateFrom=' + encodeURIComponent(s.startDate)
                    + '&dateTo=' + encodeURIComponent(s.endDate)
                    + '&taxCode=' + encodeURIComponent(r.taxCode);
                $b.append('<tr>'
                    + '<td>' + GL.esc(TAX_CAT_LABELS[r.taxCategory] || r.taxCategory) + '</td>'
                    + '<td><a href="' + link + '">' + GL.esc(r.taxCodeName) + ' (<code>' + GL.esc(r.taxCode) + '</code>)</a></td>'
                    + '<td class="text-end">' + (Number(r.taxRate) * 100).toFixed(2).replace(/\.00$/, '') + '%</td>'
                    + '<td class="text-end">' + (Number(r.deductibleRatio) * 100).toFixed(0) + '%</td>'
                    + '<td>' + (r.bookOnlyException ? '<span class="badge bg-info text-dark">特例</span>' : '—') + '</td>'
                    + '<td class="text-end">¥' + GL.yen(r.baseAmount) + '</td>'
                    + '<td class="text-end">¥' + GL.yen(r.taxAmount) + '</td>'
                    + '<td class="text-end">' + r.lineCount + '</td></tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadCarryForward() {
        GL.api('/api/general-ledger/year-end/carry-forward?legalEntityId=' + entityId + '&periodId=' + periodId).then(function (cf) {
            if (!cf) {
                $('#yeCfStatus').html('<span class="text-muted">繰越は未実行です。</span>');
                return;
            }
            $('#yeCfStatus').html(
                (cf.provisional ? '<span class="badge bg-warning text-dark">仮繰越</span> ' : '<span class="badge bg-success">確定繰越</span> ')
                + '実行日時: ' + GL.esc((cf.executedAt || '').replace('T', ' ').slice(0, 19))
                + (cf.closingEntryId ? (' / 損益振替仕訳 #' + cf.closingEntryId) : '')
                + (cf.statementId ? (' / 確定決算書 #' + cf.statementId) : '')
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
                otherNotes: $('#noteOther').val()
            }
        }).then(function () { GL.notifyOk('個別注記表を保存しました'); }).fail(GL.notifyError);
    });

    $('#btnSaveSnapshot').on('click', function () {
        GL.api('/api/general-ledger/year-end/statements/snapshot?legalEntityId=' + entityId + '&periodId=' + periodId, { method: 'POST' })
            .then(function (v) {
                GL.notifyOk('決算書 v' + v.versionNo + ' を保存しました');
                loadVersions();
            }).fail(GL.notifyError);
    });

    $('#btnExportStmtCsv').on('click', function () {
        const sid = $('#yeVersionSelect').val();
        window.location.href = '/api/general-ledger/year-end/statements/export/csv?legalEntityId=' + entityId + '&periodId=' + periodId + (sid ? '&statementId=' + sid : '');
    });
    $('#btnExportStmtPdf').on('click', function () {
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
            GL.notifyOk('下書き #' + d.id + ' を作成しました');
            loadChecklist();
        }).fail(GL.notifyError);
    });

    $('#btnOpenTaxSettleModal').on('click', function () {
        $('#taxSettleOverride').val('');
        if (currentTaxSummary) {
            const est = currentTaxSummary.estimate.estimatedTotalTax;
            $('#yeTaxSettleInfo').html('仮受消費税等残: ¥' + GL.yen(currentTaxSummary.outputLedgerBalance)
                + ' / 仮払消費税等残: ¥' + GL.yen(currentTaxSummary.inputLedgerBalance)
                + ' / 見積納付額: ' + (est !== null ? ('¥' + GL.yen(est)) : '算出対象外（個別対応等）'));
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
            GL.notifyOk('消費税精算の下書き #' + d.id + ' を作成しました');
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
            GL.notifyOk('法人税等の下書き #' + d.id + ' を作成しました');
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
            GL.notifyOk(SES.i18n.t('gl.ye.dividendDraftCreated', [d.id]));
            loadChecklist();
        }).fail(GL.notifyError);
    });

    $('#btnProvisionalCf').on('click', function () {
        GL.api('/api/general-ledger/year-end/carry-forward/provisional?legalEntityId=' + entityId + '&periodId=' + periodId, { method: 'POST' })
            .then(function () {
                GL.notifyOk('仮繰越を保存しました');
                loadCarryForward();
            }).fail(GL.notifyError);
    });

    $('#btnFinalizeYe').on('click', function () {
        Swal.fire({
            title: '期を確定し、次期へ繰越しますか？',
            text: '確定後はこの期の仕訳を追加・変更できません。',
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: '確定・繰越'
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
                GL.notifyOk('期を確定しました（決算書 v' + stmt.versionNo + '）');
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
