/* 固定資産・減価償却・前払費用・繰延資産（AC-11 #1575） */
$(function () {
    'use strict';
    const t = function (key, args) { return SES.i18n.t(key, args || []); };

    let entityId = null;
    let periods = [];
    let periodId = null;
    let accounts = [];
    let assets = [];
    let deferrals = [];
    let lastPreview = [];

    const KIND_LABELS = {
        TANGIBLE: t('gl.fa.js.kind.TANGIBLE'),
        INTANGIBLE: t('gl.fa.js.kind.INTANGIBLE'),
        DEFERRED: t('gl.fa.js.kind.DEFERRED')
    };
    const TREATMENT_LABELS = {
        NORMAL: t('gl.fa.js.treatment.NORMAL'),
        LUMP_SUM_3Y: t('gl.fa.js.treatment.LUMP_SUM_3Y'),
        SME_IMMEDIATE: t('gl.fa.js.treatment.SME_IMMEDIATE'),
        EXPENSE: t('gl.fa.js.treatment.EXPENSE'),
        DEFERRED_ARBITRARY: t('gl.fa.js.treatment.DEFERRED_ARBITRARY')
    };
    const METHOD_LABELS = {
        DECLINING_BALANCE_200: t('gl.fa.js.method.DECLINING_BALANCE_200'),
        STRAIGHT_LINE: t('gl.fa.js.method.STRAIGHT_LINE'),
        LUMP_SUM_3Y: t('gl.fa.js.method.LUMP_SUM_3Y'),
        IMMEDIATE: t('gl.fa.js.method.IMMEDIATE'),
        ARBITRARY: t('gl.fa.js.method.ARBITRARY')
    };
    const SCOPE_LABELS = {
        YEAR_END: t('gl.fa.js.scope.YEAR_END'),
        MONTHLY: t('gl.fa.js.scope.MONTHLY'),
        DISPOSAL: t('gl.fa.js.scope.DISPOSAL')
    };
    const HIST_STATUS_LABELS = {
        DRAFT: t('gl.fa.js.hist.DRAFT'),
        POSTED: t('gl.fa.js.hist.POSTED'),
        REVERSED: t('gl.fa.js.hist.REVERSED')
    };

    function labelOf(map, key) {
        return map[key] || key || '';
    }

    /* 償却資産申告（eLTAX）の項目（#1580）。保存APIの elt* 項目名は
       GlFixedAssetDtos.FixedAssetSaveRequest / FixedAssetView と同じ。
       申告に出すかは eltReportFlag（null=初期値判定、1=出す、0=出さない）。 */
    function eltModeOf(a) {
        if (!a || a.eltReportFlag == null) return 'DEFAULT';
        return a.eltReportFlag === 1 ? 'INCLUDE' : 'EXCLUDE';
    }

    function eltCellHtml(a) {
        const hasElt = a.eltDepreciableType != null || a.eltSubmissionGroupCode || a.eltSubmissionName
            || a.eltReportFlag != null;
        if (!hasElt) return '<span class="text-muted">—</span>';
        const mode = eltModeOf(a);
        const badge = mode === 'EXCLUDE' ? 'bg-secondary' : mode === 'INCLUDE' ? 'bg-success' : 'bg-light text-dark';
        const where = a.eltSubmissionName || a.eltSubmissionGroupCode || '';
        return '<span class="badge ' + badge + '">' + GL.esc(SES.i18n.t('gl.eltax.declaration.' + mode)) + '</span>'
            + (where ? ' <span class="small text-nowrap">' + GL.esc(where) + '</span>' : '');
    }

    function fillEltFields(a) {
        const v = a || {};
        $('#faEltAssetType').val(v.eltDepreciableType != null ? String(v.eltDepreciableType) : '');
        $('#faEltGroupCode').val(v.eltSubmissionGroupCode || '');
        $('#faEltOfficeCode').val(v.eltSubmissionOfficeCode || '');
        $('#faEltSubmissionName').val(v.eltSubmissionName || '');
        $('#faEltDeclarationMode').val(eltModeOf(a));
        $('#faEltDeclarationReason').val(v.eltReportReason || '');
        $('#faEltQuantity').val(v.eltQuantity != null ? v.eltQuantity : 1);
        $('#faEltOwnerCode').val(v.eltOwnerCode || '');
    }

    function eltPayload() {
        const mode = $('#faEltDeclarationMode').val();
        return {
            eltDepreciableType: $('#faEltAssetType').val() ? Number($('#faEltAssetType').val()) : null,
            eltSubmissionGroupCode: $('#faEltGroupCode').val().trim() || null,
            eltSubmissionOfficeCode: $('#faEltOfficeCode').val().trim() || null,
            eltSubmissionName: $('#faEltSubmissionName').val().trim() || null,
            eltReportFlag: mode === 'INCLUDE' ? 1 : mode === 'EXCLUDE' ? 0 : null,
            eltReportReason: $('#faEltDeclarationReason').val().trim() || null,
            eltQuantity: $('#faEltQuantity').val() ? Number($('#faEltQuantity').val()) : null,
            eltOwnerCode: $('#faEltOwnerCode').val().trim() || null
        };
    }

    function eltValidationError(body) {
        if (body.eltSubmissionGroupCode && !/^\d{5}$/.test(body.eltSubmissionGroupCode)) return 'gl.eltax.validation.groupCode';
        if (body.eltSubmissionOfficeCode && !/^\d{3}$/.test(body.eltSubmissionOfficeCode)) return 'gl.eltax.validation.officeCode';
        if (!body.eltSubmissionGroupCode !== !body.eltSubmissionOfficeCode) {
            return body.eltSubmissionGroupCode ? 'gl.eltax.validation.officeCode' : 'gl.eltax.validation.groupCode';
        }
        if (!Number.isInteger(body.eltQuantity) || body.eltQuantity < 1 || body.eltQuantity > 999) {
            return 'gl.eltax.validation.quantity';
        }
        return null;
    }

    /* 科目は無効分も読み込む。選択肢には有効な科目だけを出すが、編集中の資産・前払費用が
       使っている科目は無効でも現在値として残す（出さないと選択が空になり、保存で
       「科目が見つからない」になったり累計額科目の設定が消えたりする）。 */
    function isEnabledAccount(a) {
        return a.enabled !== 0;
    }

    function accountLabel(a) {
        return a.code + ' ' + a.name + (isEnabledAccount(a) ? '' : '（' + t('gl.account.disabled') + '）');
    }

    /* 既定科目の自動選択は有効な科目だけ（無効科目を新規作成へ持ち込まない） */
    function findAccountByCode(code) {
        return accounts.find(function (a) { return a.code === code && isEnabledAccount(a); });
    }

    function fillAccountSelect($sel, filterFn, allowEmpty, currentId) {
        $sel.empty();
        if (allowEmpty) $sel.append('<option value="">' + GL.esc(t('gl.fa.js.none')) + '</option>');
        accounts.forEach(function (a) {
            const isCurrent = currentId != null && String(a.id) === String(currentId);
            if (!isCurrent && !(filterFn(a) && isEnabledAccount(a))) return;
            $sel.append('<option value="' + GL.esc(a.id) + '">' + GL.esc(accountLabel(a)) + '</option>');
        });
    }

    /* 新規作成では現在値を渡さないので、前回編集した無効科目の選択肢も残らない */
    function fillAssetAccountSelects(a) {
        fillAccountSelect($('#faAccountId'), function (x) { return x.category === 'ASSET'; }, false, a ? a.accountId : null);
        fillAccountSelect($('#faAccumAccountId'), function (x) { return x.category === 'ASSET'; }, true, a ? a.accumDeprAccountId : null);
        fillAccountSelect($('#faExpenseAccountId'), function (x) { return x.category === 'EXPENSE'; }, false, a ? a.expenseAccountId : null);
    }

    function fillDeferralAccountSelects(s) {
        fillAccountSelect($('#defPrepaidAcct'), function (x) { return x.category === 'ASSET'; }, false, s ? s.prepaidAccountId : null);
        fillAccountSelect($('#defExpenseAcct'), function (x) { return x.category === 'EXPENSE'; }, false, s ? s.expenseAccountId : null);
    }

    function loadAll() {
        if (!entityId) return;
        $.when(
            GL.api('/api/general-ledger/periods?legalEntityId=' + entityId),
            GL.api('/api/general-ledger/accounts?legalEntityId=' + entityId + '&includeDisabled=true'),
            GL.api('/api/general-ledger/fixed-assets/m-assets?legalEntityId=' + entityId)
        ).done(function (perList, acctList, mAssets) {
            periods = perList || [];
            accounts = acctList || [];
            const $ps = $('#glFaPeriodSelect').empty();
            if (periods.length === 0) {
                $ps.append(GL.noPeriodOption());
                periodId = null;
            } else {
                periods.forEach(function (p) {
                    $ps.append('<option value="' + GL.esc(p.id) + '">' + GL.esc(GL.periodLabel(p)) + '</option>');
                });
                if (!periodId || !periods.some(function (p) { return String(p.id) === String(periodId); })) {
                    periodId = periods[periods.length - 1].id;
                }
                $ps.val(String(periodId));
            }
            fillAssetAccountSelects(null);
            fillAccountSelect($('#dispRecvAccountId'), function (a) { return a.category === 'ASSET'; }, false, null);
            fillDeferralAccountSelects(null);

            const $ma = $('#faMAssetId').empty().append('<option value="">' + GL.esc(t('gl.fa.js.noLink')) + '</option>');
            (mAssets || []).forEach(function (m) {
                $ma.append('<option value="' + GL.esc(m.id) + '">' + GL.esc(m.assetTag + ' ' + m.assetName) + '</option>');
            });
            loadAssets();
            loadDeferrals();
            if (periodId) {
                loadHistory();
                loadReconcileAndBeppyo();
            }
        }).fail(GL.notifyError);
    }

    function loadAssets() {
        GL.api('/api/general-ledger/fixed-assets?legalEntityId=' + entityId).then(function (list) {
            assets = list || [];
            const $b = $('#glFaListBody').empty();
            if (assets.length === 0) {
                $b.append('<tr><td colspan="11" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                return;
            }
            assets.forEach(function (a) {
                const statusBadgeCls = a.status === 'ACTIVE' ? 'bg-success'
                    : a.status === 'FULLY_DEPRECIATED' ? 'bg-secondary'
                        : a.status === 'SOLD' ? 'bg-info text-dark' : 'bg-dark';
                const statusBadge = '<span class="badge ' + statusBadgeCls + '">'
                    + GL.esc(GL.label('fixedAssetStatus', a.status)) + '</span>';
                const years = displayYears(a);
                const lifeStr = years ? (' / ' + t('gl.fa.js.years', [years])) : '';
                const acts = [];
                acts.push('<button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-edit-fa" data-id="' + a.id + '">' + GL.esc(t('common.edit')) + '</button>');
                if (a.status === 'ACTIVE' && !a.disposalDraftId) {
                    acts.push('<button type="button" data-gl-write class="btn btn-sm btn-outline-warning btn-dispose-fa" data-id="' + a.id + '">' + GL.esc(t('gl.fa.js.dispose')) + '</button>');
                }
                if (!a.hasPostedDepreciation && !a.disposalDraftId && !a.disposalEntryId) {
                    acts.push('<button type="button" data-gl-write class="btn btn-sm btn-outline-danger btn-del-fa" data-id="' + a.id + '">' + GL.esc(t('common.delete')) + '</button>');
                }
                $b.append('<tr>'
                    + '<td><code>' + GL.esc(a.assetCode) + '</code></td>'
                    + '<td>' + GL.esc(a.name) + (a.mAssetTag ? ' <span class="badge bg-light text-dark">' + GL.esc(a.mAssetTag) + '</span>' : '') + '</td>'
                    + '<td>' + GL.esc(labelOf(KIND_LABELS, a.assetKind)) + '</td>'
                    + '<td>' + GL.esc(a.inServiceDate) + '</td>'
                    + '<td class="text-end">' + GL.yen(a.acquisitionCost) + '</td>'
                    + '<td class="text-end">' + GL.yen(a.accumulatedDepreciation) + '</td>'
                    + '<td class="text-end fw-bold">' + GL.yen(a.currentBookValue) + '</td>'
                    + '<td class="small">' + GL.esc(labelOf(TREATMENT_LABELS, a.depreciationTreatment)) + ' / ' + GL.esc(labelOf(METHOD_LABELS, a.depreciationMethod)) + lifeStr + '</td>'
                    + '<td>' + eltCellHtml(a) + '</td>'
                    + '<td>' + statusBadge + '</td>'
                    + '<td class="text-nowrap"><div class="d-inline-flex flex-wrap gap-1">' + acts.join('') + '</div></td>'
                    + '</tr>');
            });
        }).fail(GL.notifyError);
    }

    function loadHistory() {
        if (!periodId) return;
        GL.api('/api/general-ledger/fixed-assets/depreciation/history?legalEntityId=' + entityId + '&periodId=' + periodId)
            .then(function (list) {
                const $b = $('#glDeprHistoryBody').empty();
                if (!list || list.length === 0) {
                    $b.append('<tr><td colspan="8" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                    return;
                }
                list.forEach(function (h) {
                    const link = h.entryId ? GL.entryLink(h.entryId, t('gl.js.entryNo', [h.entryNumber != null ? h.entryNumber : '—']), entityId)
                        : (h.draftId ? ('<a href="/general-ledger/entries">' + GL.esc(t('gl.js.draftNo', [h.draftId])) + '</a>') : '—');
                    $b.append('<tr>'
                        + '<td>' + GL.esc(h.periodName || h.periodId) + '</td>'
                        + '<td>' + GL.esc(labelOf(SCOPE_LABELS, h.runScope) + (h.targetMonthKey && h.targetMonthKey !== h.runScope ? (' / ' + h.targetMonthKey) : '')) + '</td>'
                        + '<td>' + GL.esc((h.assetCode || '') + ' ' + (h.assetName || '')) + '</td>'
                        + '<td class="text-end">' + GL.yen(h.openingBookValue) + '</td>'
                        + '<td class="text-end">' + GL.yen(h.depreciationAmount) + '</td>'
                        + '<td class="text-end">' + GL.yen(h.closingBookValue) + '</td>'
                        + '<td><span class="badge ' + (h.status === 'POSTED' ? 'bg-success' : h.status === 'DRAFT' ? 'bg-warning text-dark' : 'bg-secondary') + '">' + GL.esc(labelOf(HIST_STATUS_LABELS, h.status)) + '</span></td>'
                        + '<td>' + link + '</td></tr>');
                });
            }).fail(GL.notifyError);
    }

    function loadReconcileAndBeppyo() {
        if (!periodId) return;
        GL.api('/api/general-ledger/fixed-assets/reconcile?legalEntityId=' + entityId + '&periodId=' + periodId)
            .then(function (r) {
                const $banner = $('#glFaReconcileBanner').removeClass('d-none alert-success alert-danger alert-secondary');
                if (r.allMatched) {
                    $banner.addClass('alert-success').html(t('gl.fa.js.reconcile', ['<strong>' + GL.esc(t('gl.js.match')) + '</strong>', GL.yen(r.totalLedgerBookValue), GL.yen(r.totalGlBalance)]));
                } else {
                    $banner.addClass('alert-danger').html(t('gl.fa.js.reconcile', ['<strong>' + GL.esc(t('gl.fa.js.hasDiff')) + '</strong>', GL.yen(r.totalLedgerBookValue), GL.yen(r.totalGlBalance)]));
                }
                const $b = $('#glFaReconcileBody').empty();
                if (!r.rows || r.rows.length === 0) {
                    $b.append('<tr><td colspan="5" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                    return;
                }
                r.rows.forEach(function (row) {
                    $b.append('<tr><td><code>' + GL.esc(row.accountCode) + '</code> ' + GL.esc(row.accountName) + '</td>'
                        + '<td class="text-end">' + GL.yen(row.ledgerBookValue) + '</td>'
                        + '<td class="text-end">' + GL.yen(row.glBalance) + '</td>'
                        + '<td class="text-end ' + (row.matched ? '' : 'text-danger fw-bold') + '">' + GL.yen(row.difference) + '</td>'
                        + '<td>' + (row.matched ? '<span class="badge bg-success">' + GL.esc(t('gl.js.match')) + '</span>' : '<span class="badge bg-danger">' + GL.esc(t('gl.fa.js.mismatch')) + '</span>') + '</td></tr>');
                });
            }).fail(GL.notifyError);

        GL.api('/api/general-ledger/fixed-assets/beppyo16-summary?legalEntityId=' + entityId + '&periodId=' + periodId)
            .then(function (b) {
                $('#glSmeCapSummary').html(t('gl.fa.js.smeSummary', ['<strong>' + GL.esc(b.periodName) + '</strong>', b.periodMonths,
                    '<strong>¥' + GL.yen(b.smePeriodCap) + '</strong>', '¥' + GL.yen(b.smeUsedInPeriod), '<strong>¥' + GL.yen(b.smeRemainingCap) + '</strong>']));
                const $t = $('#glBeppyo16Body').empty();
                (b.groups || []).forEach(function (g) {
                    $t.append('<tr><td>' + GL.esc(t('gl.fa.js.beppyo.' + g.groupKey)) + '</td>'
                        + '<td class="text-end">' + g.assetCount + '</td>'
                        + '<td class="text-end">' + GL.yen(g.acquisitionCostTotal) + '</td>'
                        + '<td class="text-end">' + GL.yen(g.openingBookValueTotal) + '</td>'
                        + '<td class="text-end">' + GL.yen(g.depreciationLimitTotal) + '</td>'
                        + '<td class="text-end">' + GL.yen(g.depreciationAmountTotal) + '</td>'
                        + '<td class="text-end">' + GL.yen(g.closingBookValueTotal) + '</td></tr>');
                });
            }).fail(GL.notifyError);
    }

    /* 警告は台帳に日本語で保存されている。前回と扱いが違うときだけ付くので、今の扱いから前回の扱いが決まる */
    function consistencyWarning(s) {
        return t(s.shortTermExpenseFlag === 1 ? 'gl.fa.js.warnWasProrated' : 'gl.fa.js.warnWasShortTerm');
    }

    function loadDeferrals() {
        GL.api('/api/general-ledger/fixed-assets/deferrals?legalEntityId=' + entityId).then(function (list) {
            deferrals = list || [];
            const $c = $('#glDeferralContainer').empty();
            if (deferrals.length === 0) {
                $c.append('<div class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</div>');
                return;
            }
            deferrals.forEach(function (s) {
                const warn = s.consistencyWarningNote
                    ? '<div class="alert alert-warning py-1 px-2 small mb-2">' + GL.esc(consistencyWarning(s)) + '</div>' : '';
                const hasActive = (s.lines || []).some(function (l) { return l.status === 'DRAFT' || l.status === 'POSTED'; });
                const badge = s.shortTermExpenseFlag === 1
                    ? '<span class="badge bg-info text-dark">' + GL.esc(t('gl.fa.js.shortTerm')) + '</span>'
                    : '<span class="badge bg-secondary">' + GL.esc(s.status === 'ACTIVE' && !hasActive
                        ? t('gl.fa.js.deferralNotStarted') : GL.label('deferralStatus', s.status)) + '</span>';
                const btns = '<div class="d-inline-flex flex-wrap gap-1">'
                    + '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-edit-def" data-id="' + s.id + '">' + GL.esc(t('common.edit')) + '</button>'
                    + (hasActive ? '' : '<button type="button" data-gl-write class="btn btn-sm btn-outline-danger btn-del-def" data-id="' + s.id + '">' + GL.esc(t('common.delete')) + '</button>')
                    + '</div>';
                let html = '<div class="border rounded p-2 mb-3">'
                    + '<div class="d-flex flex-wrap justify-content-between align-items-center mb-1 gap-2">'
                    + '<div><strong>' + GL.esc(s.name) + '</strong> ' + badge
                    + ' <span class="text-muted small">(' + GL.esc(s.startMonth) + '〜' + GL.esc(s.endMonth) + ' / ' + GL.esc(t('gl.fa.js.deferralAmounts', [GL.yen(s.totalAmount), GL.yen(s.remainingBalance)])) + ')</span></div>'
                    + btns + '</div>' + warn;
                if (s.lines && s.lines.length > 0) {
                    html += '<div class="table-responsive"><table class="table table-sm mb-0"><thead><tr><th>' + GL.esc(t('gl.fa.targetMonth')) + '</th><th class="text-end">' + GL.esc(t('gl.fa.js.transferAmount')) + '</th><th class="text-end">' + GL.esc(t('gl.fa.js.balance')) + '</th><th>' + GL.esc(t('gl.fa.status')) + '</th><th>' + GL.esc(t('gl.fa.draftEntry')) + '</th></tr></thead><tbody>';
                    s.lines.forEach(function (l) {
                        const lk = l.entryId ? GL.entryLink(l.entryId, t('gl.js.entryNo', [l.entryNumber != null ? l.entryNumber : '—']), entityId) : (l.draftId ? '<a href="/general-ledger/entries">' + GL.esc(t('gl.js.draftNo', [l.draftId])) + '</a>' : '—');
                        html += '<tr><td>' + GL.esc(l.workMonth) + '</td><td class="text-end">' + GL.yen(l.amount) + '</td><td class="text-end">' + GL.yen(l.remainingAfter) + '</td>'
                            + '<td>' + GL.esc(GL.label('deferralLineStatus', l.status)) + '</td><td>' + lk + '</td></tr>';
                    });
                    html += '</tbody></table></div>';
                }
                html += '</div>';
                $c.append(html);
            });
        }).fail(GL.notifyError);
    }

    /* 貸借対照表との照合は固定資産の話なので、前払費用のタブでは出さない（#1728） */
    $('#glFaTabs').on('shown.bs.tab', function (e) {
        const target = e.target && e.target.getAttribute('data-bs-target');
        $('#glFaReconcileWrap').toggleClass('d-none', target === '#tab-fa-deferral');
    });

    /** 一覧に出す年数。任意償却の繰延資産は、償却額の計算に使う繰延の償却年数（帳票と同じ。#1888）。 */
    function displayYears(a) {
        if (a.depreciationTreatment === 'DEFERRED_ARBITRARY') return a.deferredAmortYears;
        return a.assetKind === 'DEFERRED' && a.depreciationTreatment !== 'NORMAL' ? null : a.usefulLifeYears;
    }

    function applyDefaultAccountsForKind(kind) {
        const assetAcct = kind === 'INTANGIBLE' ? findAccountByCode('1230')
            : kind === 'DEFERRED' ? findAccountByCode('1310') : findAccountByCode('1210');
        const accumAcct = kind === 'TANGIBLE' ? findAccountByCode('1219') : null;
        const expAcct = kind === 'DEFERRED' ? findAccountByCode('7120') : findAccountByCode('6250');
        if (assetAcct) $('#faAccountId').val(String(assetAcct.id));
        $('#faAccumAccountId').val(accumAcct ? String(accumAcct.id) : '');
        if (expAcct) $('#faExpenseAccountId').val(String(expAcct.id));
        $('#faPostingMode').val(kind === 'TANGIBLE' ? 'INDIRECT' : 'DIRECT');
        if (kind === 'INTANGIBLE') {
            $('#faMethod').val('STRAIGHT_LINE');
            $('#faUsefulLife').val('5');
        } else if (kind === 'DEFERRED') {
            $('#faTreatment').val('DEFERRED_ARBITRARY');
            $('#faMethod').val('ARBITRARY');
            $('#faUsefulLife').val(''); // 繰延資産に耐用年数は無い（#1888）
        } else {
            $('#faTreatment').val('NORMAL');
            $('#faMethod').val('DECLINING_BALANCE_200');
            $('#faUsefulLife').val('4');
        }
    }

    $('#faKind').on('change', function () {
        if (!$('#faId').val()) applyDefaultAccountsForKind($(this).val());
    });

    $('#faTreatment').on('change', function () {
        if ($('#faId').val()) return;
        const treat = $(this).val();
        if (treat === 'LUMP_SUM_3Y') {
            $('#faMethod').val('LUMP_SUM_3Y');
            const lump = findAccountByCode('1220');
            if (lump) $('#faAccountId').val(String(lump.id));
            $('#faAccumAccountId').val('');
            $('#faPostingMode').val('DIRECT');
        } else if (treat === 'SME_IMMEDIATE' || treat === 'EXPENSE') {
            $('#faMethod').val('IMMEDIATE');
        } else if (treat === 'DEFERRED_ARBITRARY') {
            $('#faMethod').val('ARBITRARY');
            $('#faAccumAccountId').val('');
            $('#faPostingMode').val('DIRECT');
        }
    });

    $('#faPostingMode').on('change', function () {
        if ($(this).val() === 'DIRECT') {
            $('#faAccumAccountId').val('');
        }
    });

    function optionKey(o, kind) {
        if (o.treatmentCode === 'NORMAL') return o.recommendedMethod === 'STRAIGHT_LINE' ? 'NORMAL_SL' : 'NORMAL_DB';
        return o.treatmentCode === 'EXPENSE' && kind === 'DEFERRED' ? 'EXPENSE_DEFERRED' : o.treatmentCode;
    }

    function optionNote(o, ev, kind) {
        if (o.treatmentCode !== 'SME_IMMEDIATE') return t('gl.fa.js.optionNote.' + optionKey(o, kind));
        if (!ev.smeWithinTerm) return t('gl.fa.js.optionNote.SME_EXPIRED');
        if (!o.eligible) return t('gl.fa.js.optionNote.SME_OVER', [GL.yen(ev.smeRemainingCap)]);
        return t('gl.fa.js.optionNote.SME_OK', [GL.yen(ev.smeThreshold), GL.yen(ev.smePeriodCap), GL.yen(ev.smeRemainingCap)]);
    }

    $('#btnEvalTreatments').on('click', function () {
        const cost = $('#faCost').val();
        const acq = $('#faAcqDate').val();
        const svc = $('#faInServiceDate').val() || acq;
        const kind = $('#faKind').val();
        if (!cost || !acq) { GL.notifyWarn(t('gl.fa.js.needCostAndDate')); return; }
        GL.api('/api/general-ledger/fixed-assets/evaluate-treatments?legalEntityId=' + entityId
            + '&acquisitionCost=' + encodeURIComponent(cost)
            + '&acquisitionDate=' + encodeURIComponent(acq)
            + '&inServiceDate=' + encodeURIComponent(svc)
            + '&assetKind=' + encodeURIComponent(kind)
            + ($('#faId').val() ? '&excludeAssetId=' + $('#faId').val() : '')
        ).then(function (ev) {
            let html = '<div class="border rounded p-2 bg-light small">';
            html += '<div class="fw-bold mb-1">' + GL.esc(t('gl.fa.js.treatmentCandidates', [GL.yen(ev.smePeriodCap), GL.yen(ev.smeRemainingCap), GL.yen(ev.smeThreshold)])) + '</div><ul class="mb-0 ps-3">';
            (ev.options || []).forEach(function (o) {
                html += '<li class="' + (o.eligible ? '' : 'text-muted') + '"><strong>' + GL.esc(t('gl.fa.js.option.' + optionKey(o, kind))) + '</strong> ['
                    + GL.esc(t(o.eligible ? 'gl.fa.js.selectable' : 'gl.fa.js.notEligible')) + '] — ' + GL.esc(optionNote(o, ev, kind)) + '</li>';
            });
            html += '</ul></div>';
            $('#faTreatmentHint').html(html);
        }).fail(GL.notifyError);
    });

    $('#btnNewFixedAsset').on('click', function () {
        $('#faId').val('');
        $('#faVersion').val('');
        const maxNo = assets.reduce(function (m, a) {
            const match = /^FA-(\d+)$/.exec(a.assetCode || '');
            return match ? Math.max(m, Number(match[1])) : m;
        }, 0);
        $('#faCode').val('FA-' + String(maxNo + 1).padStart(3, '0'));
        $('#faName').val('');
        $('#faKind').val('TANGIBLE');
        $('#faCategory').val('TOOLS_EQUIPMENT');
        $('#faCost').val('');
        $('#faAcqDate').val(GL.today());
        $('#faInServiceDate').val(GL.today());
        $('#faLocation').val('');
        $('#faMAssetId').val('');
        $('#faNote').val('');
        fillEltFields(null);
        $('#faTreatmentHint').empty();
        fillAssetAccountSelects(null);
        applyDefaultAccountsForKind('TANGIBLE');
        new bootstrap.Modal('#glFaModal').show();
    });

    $(document).on('click', '.btn-edit-fa', function () {
        const id = Number($(this).data('id'));
        const a = assets.find(function (x) { return x.id === id; });
        if (!a) return;
        $('#faId').val(a.id);
        $('#faVersion').val(a.version);
        $('#faCode').val(a.assetCode);
        $('#faName').val(a.name);
        $('#faKind').val(a.assetKind);
        $('#faCategory').val(a.assetCategory);
        $('#faCost').val(a.acquisitionCost);
        $('#faAcqDate').val(a.acquisitionDate);
        $('#faInServiceDate').val(a.inServiceDate);
        $('#faTreatment').val(a.depreciationTreatment);
        $('#faMethod').val(a.depreciationMethod);
        $('#faUsefulLife').val(a.usefulLifeYears || '');
        $('#faDeferredYears').val(a.deferredAmortYears || 5);
        $('#faPostingMode').val(a.postingMode);
        fillAssetAccountSelects(a);
        $('#faAccountId').val(String(a.accountId));
        $('#faAccumAccountId').val(a.accumDeprAccountId ? String(a.accumDeprAccountId) : '');
        $('#faExpenseAccountId').val(String(a.expenseAccountId));
        $('#faLocation').val(a.location || '');
        $('#faMAssetId').val(a.mAssetId ? String(a.mAssetId) : '');
        $('#faNote').val(a.note || '');
        fillEltFields(a);
        $('#faTreatmentHint').empty();
        new bootstrap.Modal('#glFaModal').show();
    });

    $('#btnSaveFixedAsset').on('click', function () {
        const id = $('#faId').val();
        const body = {
            legalEntityId: entityId,
            assetCode: $('#faCode').val(),
            name: $('#faName').val(),
            assetKind: $('#faKind').val(),
            assetCategory: $('#faCategory').val(),
            acquisitionDate: $('#faAcqDate').val(),
            inServiceDate: $('#faInServiceDate').val(),
            acquisitionCost: Number($('#faCost').val()),
            accountId: Number($('#faAccountId').val()),
            accumDeprAccountId: $('#faAccumAccountId').val() ? Number($('#faAccumAccountId').val()) : null,
            expenseAccountId: Number($('#faExpenseAccountId').val()),
            depreciationTreatment: $('#faTreatment').val(),
            depreciationMethod: $('#faMethod').val(),
            usefulLifeYears: $('#faUsefulLife').val() ? Number($('#faUsefulLife').val()) : null,
            deferredAmortYears: $('#faDeferredYears').val() ? Number($('#faDeferredYears').val()) : 5,
            postingMode: $('#faPostingMode').val(),
            location: $('#faLocation').val() || null,
            mAssetId: $('#faMAssetId').val() ? Number($('#faMAssetId').val()) : null,
            note: $('#faNote').val() || null,
            version: $('#faVersion').val() ? Number($('#faVersion').val()) : null
        };
        Object.assign(body, eltPayload());
        const eltError = eltValidationError(body);
        if (eltError) { GL.notifyWarn(SES.i18n.t(eltError)); return; }
        GL.api(id ? '/api/general-ledger/fixed-assets/' + id : '/api/general-ledger/fixed-assets', {
            method: id ? 'PUT' : 'POST',
            json: body
        }).then(function () {
            bootstrap.Modal.getInstance(document.getElementById('glFaModal')).hide();
            GL.notifyOk(t('gl.fa.js.saved'));
            loadAssets();
            if (periodId) loadReconcileAndBeppyo();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-del-fa', function () {
        const id = Number($(this).data('id'));
        Swal.fire({ title: t('gl.fa.js.deleteConfirm'), icon: 'warning', showCancelButton: true, confirmButtonText: t('common.delete'), cancelButtonText: t('common.cancel') })
            .then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/fixed-assets/' + id, { method: 'DELETE' }).then(function () {
                    GL.notifyOk(t('gl.fa.js.deleted'));
                    loadAssets();
                    if (periodId) loadReconcileAndBeppyo();
                }).fail(GL.notifyError);
            });
    });

    $(document).on('click', '.btn-dispose-fa', function () {
        const id = Number($(this).data('id'));
        const a = assets.find(function (x) { return x.id === id; });
        if (!a) return;
        $('#dispAssetId').val(id);
        $('#dispAssetLabel').text(t('gl.fa.js.currentBook', [a.assetCode + ' ' + a.name, GL.yen(a.currentBookValue)]));
        $('#dispType').val('RETIREMENT').trigger('change');
        $('#dispDate').val(GL.today());
        $('#dispSalePrice').val('');
        $('#dispNote').val('');
        const bank = findAccountByCode('1120');
        if (bank) $('#dispRecvAccountId').val(String(bank.id));
        new bootstrap.Modal('#glFaDisposeModal').show();
    });

    $('#dispType').on('change', function () {
        $('#dispSaleFields').toggle($(this).val() === 'SALE');
    });

    $('#btnConfirmDispose').on('click', function () {
        const id = $('#dispAssetId').val();
        const type = $('#dispType').val();
        GL.api('/api/general-ledger/fixed-assets/' + id + '/dispose', {
            method: 'POST',
            json: {
                disposalType: type,
                disposalDate: $('#dispDate').val(),
                salePriceExclTax: type === 'SALE' ? Number($('#dispSalePrice').val()) : null,
                saleTaxCode: $('#dispTaxCode').val(),
                receivableAccountId: $('#dispRecvAccountId').val() ? Number($('#dispRecvAccountId').val()) : null,
                note: $('#dispNote').val() || null
            }
        }).then(function (res) {
            bootstrap.Modal.getInstance(document.getElementById('glFaDisposeModal')).hide();
            GL.notifyOk(t('gl.fa.js.disposalCreated', [res.disposalDraftId]));
            loadAssets();
            loadHistory();
        }).fail(GL.notifyError);
    });

    $('#deprScope').on('change', function () {
        $('#deprMonthWrap').toggle($(this).val() === 'MONTHLY');
    });
    $('#deprMonth').val(GL.currentMonth());
    $('#defRunMonth').val(GL.currentMonth());

    function collectCustomDeferred() {
        const map = {};
        $('.js-deferred-amt').each(function () {
            const aid = $(this).data('asset-id');
            const val = $(this).val();
            if (val !== '') map[aid] = Number(val);
        });
        return map;
    }

    $('#btnPreviewDepr').on('click', function () {
        if (!periodId) { GL.notifyWarn(t('gl.fa.js.selectPeriod')); return; }
        GL.api('/api/general-ledger/fixed-assets/depreciation/preview', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                periodId: Number(periodId),
                runScope: $('#deprScope').val(),
                targetMonth: $('#deprScope').val() === 'MONTHLY' ? $('#deprMonth').val() : null
            }
        }).then(function (items) {
            lastPreview = items || [];
            const $b = $('#glDeprPreviewBody').empty();
            if (lastPreview.length === 0) {
                $b.append('<tr><td colspan="9" class="text-center text-muted py-3">' + GL.esc(t('gl.fa.js.noTarget')) + '</td></tr>');
                return;
            }
            lastPreview.forEach(function (it) {
                const amtCell = (!it.alreadyExists && it.treatment === 'DEFERRED_ARBITRARY')
                    ? '<input type="number" class="form-control form-control-sm text-end js-deferred-amt" data-asset-id="' + it.fixedAssetId + '" min="0" max="' + it.openingBookValue + '" value="' + it.depreciationAmount + '">'
                    : GL.yen(it.depreciationAmount);
                const note = it.skipReason ? GL.esc(it.skipReason) : GL.esc(t(it.revisedRateApplied ? 'gl.fa.js.revisedRate' : 'gl.fa.js.willCreate'));
                $b.append('<tr>'
                    + '<td><code>' + GL.esc(it.assetCode) + '</code></td>'
                    + '<td>' + GL.esc(it.assetName) + '</td>'
                    + '<td class="small">' + GL.esc(labelOf(TREATMENT_LABELS, it.treatment) + ' / ' + labelOf(METHOD_LABELS, it.method)) + '</td>'
                    + '<td class="text-end">' + GL.yen(it.openingBookValue) + '</td>'
                    + '<td class="text-end">' + GL.yen(it.depreciationLimit) + '</td>'
                    + '<td class="text-end">' + amtCell + '</td>'
                    + '<td class="text-end">' + GL.yen(it.closingBookValue) + '</td>'
                    + '<td class="small">' + (it.appliedRate || '—') + '</td>'
                    + '<td class="small">' + note + '</td></tr>');
            });
        }).fail(GL.notifyError);
    });

    $('#btnRunDepr').on('click', function () {
        if (!periodId) { GL.notifyWarn(t('gl.fa.js.selectPeriod')); return; }
        GL.api('/api/general-ledger/fixed-assets/depreciation/run', {
            method: 'POST',
            json: {
                legalEntityId: entityId,
                periodId: Number(periodId),
                runScope: $('#deprScope').val(),
                targetMonth: $('#deprScope').val() === 'MONTHLY' ? $('#deprMonth').val() : null,
                customDeferredAmounts: collectCustomDeferred()
            }
        }).then(function (res) {
            GL.notifyOk(t('gl.fa.js.runResult', [res.createdCount, res.skippedCount]));
            loadHistory();
            loadReconcileAndBeppyo();
            $('#btnPreviewDepr').trigger('click');
        }).fail(GL.notifyError);
    });

    function setDeferralCoreDisabled(disabled) {
        $('#defPrepaidAcct, #defExpenseAcct, #defTotal, #defStartMonth, #defEndMonth, #defPayDate, #defShortTerm')
            .prop('disabled', disabled);
    }

    $('#btnNewDeferral').on('click', function () {
        $('#defId').val('');
        $('#defVersion').val('');
        setDeferralCoreDisabled(false);
        fillDeferralAccountSelects(null);
        const prepaid = findAccountByCode('1140');
        const ins = findAccountByCode('6230');
        if (prepaid) $('#defPrepaidAcct').val(String(prepaid.id));
        if (ins) $('#defExpenseAcct').val(String(ins.id));
        $('#defName').val('');
        $('#defTotal').val('');
        $('#defPayDate').val(GL.today());
        $('#defStartMonth').val(GL.currentMonth());
        $('#defEndMonth').val(GL.currentMonth());
        $('#defGroupKey').val('');
        $('#defShortTerm').prop('checked', false);
        $('#defNote').val('');
        new bootstrap.Modal('#glDeferralModal').show();
    });

    $(document).on('click', '.btn-edit-def', function () {
        const id = Number($(this).data('id'));
        const s = deferrals.find(function (x) { return x.id === id; });
        if (!s) return;
        const hasActive = (s.lines || []).some(function (l) { return l.status === 'DRAFT' || l.status === 'POSTED'; });
        $('#defId').val(s.id);
        $('#defVersion').val(s.version);
        $('#defName').val(s.name);
        fillDeferralAccountSelects(s);
        $('#defPrepaidAcct').val(String(s.prepaidAccountId));
        $('#defExpenseAcct').val(String(s.expenseAccountId));
        $('#defTotal').val(s.totalAmount);
        $('#defPayDate').val(s.paymentDate || '');
        $('#defStartMonth').val(s.startMonth);
        $('#defEndMonth').val(s.endMonth);
        $('#defGroupKey').val(s.contractGroupKey || '');
        $('#defShortTerm').prop('checked', s.shortTermExpenseFlag === 1);
        $('#defNote').val(s.note || '');
        setDeferralCoreDisabled(hasActive);
        new bootstrap.Modal('#glDeferralModal').show();
    });

    $(document).on('click', '.btn-del-def', function () {
        const id = Number($(this).data('id'));
        Swal.fire({ title: t('gl.fa.js.deleteConfirm'), icon: 'warning', showCancelButton: true, confirmButtonText: t('common.delete'), cancelButtonText: t('common.cancel') })
            .then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/fixed-assets/deferrals/' + id, { method: 'DELETE' }).then(function () {
                    GL.notifyOk(t('gl.fa.js.deleted'));
                    loadDeferrals();
                }).fail(GL.notifyError);
            });
    });

    $('#btnSaveDeferral').on('click', function () {
        const id = $('#defId').val();
        GL.api(id ? '/api/general-ledger/fixed-assets/deferrals/' + id : '/api/general-ledger/fixed-assets/deferrals', {
            method: id ? 'PUT' : 'POST',
            json: {
                legalEntityId: entityId,
                name: $('#defName').val(),
                prepaidAccountId: Number($('#defPrepaidAcct').val()),
                expenseAccountId: Number($('#defExpenseAcct').val()),
                totalAmount: Number($('#defTotal').val()),
                startMonth: $('#defStartMonth').val(),
                endMonth: $('#defEndMonth').val(),
                paymentDate: $('#defPayDate').val() || null,
                shortTermExpenseFlag: $('#defShortTerm').is(':checked') ? 1 : 0,
                contractGroupKey: $('#defGroupKey').val() || null,
                note: $('#defNote').val() || null,
                version: $('#defVersion').val() ? Number($('#defVersion').val()) : null
            }
        }).then(function (res) {
            bootstrap.Modal.getInstance(document.getElementById('glDeferralModal')).hide();
            if (res.consistencyWarningNote) GL.notifyWarn(consistencyWarning(res));
            else GL.notifyOk(t(id ? 'gl.fa.js.updated' : 'gl.fa.js.deferralSaved'));
            loadDeferrals();
        }).fail(GL.notifyError);
    });

    $('#btnRunDeferralDrafts').on('click', function () {
        const ym = $('#defRunMonth').val();
        if (!ym) { GL.notifyWarn(t('gl.fa.js.selectMonth')); return; }
        GL.api('/api/general-ledger/fixed-assets/deferrals/generate-drafts?legalEntityId=' + entityId + '&workMonth=' + encodeURIComponent(ym), {
            method: 'POST'
        }).then(function (res) {
            GL.notifyOk(t('gl.fa.js.deferralRunResult', [res.createdCount, res.skippedCount]));
            loadDeferrals();
        }).fail(GL.notifyError);
    });

    $('#btnExportFaCsvUtf8').on('click', function () {
        if (!GL.requireEntityId(entityId)) return;
        window.location.href = '/api/general-ledger/fixed-assets/export/csv?legalEntityId=' + entityId + (periodId ? '&periodId=' + periodId : '') + '&encoding=utf8';
    });
    $('#btnExportFaCsvSjis').on('click', function () {
        if (!GL.requireEntityId(entityId)) return;
        window.location.href = '/api/general-ledger/fixed-assets/export/csv?legalEntityId=' + entityId + (periodId ? '&periodId=' + periodId : '') + '&encoding=sjis';
    });
    $('#btnExportFaPdf').on('click', function () {
        if (!GL.requireEntityId(entityId)) return;
        window.location.href = '/api/general-ledger/fixed-assets/export/pdf?legalEntityId=' + entityId + (periodId ? '&periodId=' + periodId : '');
    });

    $('#glFaPeriodSelect').on('change', function () {
        periodId = $(this).val() ? Number($(this).val()) : null;
        loadHistory();
        loadReconcileAndBeppyo();
    });

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        periodId = null;
        loadAll();
    }).then(function (id) {
        entityId = id;
        loadAll();
    }).fail(GL.notifyError);
});
