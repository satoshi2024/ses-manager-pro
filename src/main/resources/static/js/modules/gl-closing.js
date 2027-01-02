/* 会計の月の締め・期の確定・履歴 */
$(function () {
    'use strict';
    const t = function (key, args) { return SES.i18n.t(key, args || []); };

    let entityId = null;
    let periods = [];
    let currentPeriod = null;
    let periodMonths = [];

    function emptyRow(cols) {
        return '<tr><td colspan="' + cols + '" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>';
    }

    function loadPeriods() {
        if (!entityId) return;
        GL.api('/api/general-ledger/periods?legalEntityId=' + entityId).then(function (list) {
            periods = list || [];
            const $sel = $('#glClosingPeriodSelect').empty();
            if (periods.length === 0) {
                currentPeriod = null;
                $sel.append(GL.noPeriodOption());
                $('#glPeriodSummary').html('<div class="alert alert-warning py-2 mb-0">' + GL.noticeHtml(t('gl.closing.js.noPeriodMsg'),
                    'general-ledger', '/general-ledger/settings', 'gl.link.settings', '会計設定を開く') + '</div>');
                $('#btnReopenPeriod,#btnRecordTaxFiled').prop('disabled', true);
                $('#glClosingMonthsBody').html(emptyRow(5));
                $('#glClosingEventsBody').html(emptyRow(6));
                return;
            }
            periods.forEach(function (p) {
                $sel.append('<option value="' + p.id + '">' + GL.esc(GL.periodLabel(p)) + '</option>');
            });
            currentPeriod = periods[0];
            $sel.val(String(currentPeriod.id));
            loadPeriodDetail();
        }).fail(GL.notifyError);
    }

    /** 理由を書けば締められる差か（業務売掛・銀行の残高）。 */
    function isOverridable(blocker) {
        return blocker.code === 'BUSINESS_AR_MISMATCH' || blocker.code === 'BANK_BALANCE_MISMATCH';
    }

    function loadPeriodDetail() {
        if (!currentPeriod) return;
        const filedText = currentPeriod.taxFiledDate ? (' / ' + GL.esc(t('gl.closing.js.filedDate', [currentPeriod.taxFiledDate]))) : '';
        $('#glPeriodSummary').html('<strong>' + GL.esc(currentPeriod.name) + '</strong> '
            + GL.esc(currentPeriod.startDate) + ' 〜 ' + GL.esc(currentPeriod.endDate)
            + ' <span class="badge bg-secondary ms-1">' + GL.esc(GL.label('periodStatus', currentPeriod.status)) + '</span>' + filedText);
        $('#btnReopenPeriod').prop('disabled', currentPeriod.status !== 'FINALIZED' || Boolean(currentPeriod.taxFiledDate));
        $('#btnRecordTaxFiled').prop('disabled', currentPeriod.status !== 'FINALIZED' || Boolean(currentPeriod.taxFiledDate));

        GL.api('/api/general-ledger/closing/period-months?legalEntityId=' + entityId + '&periodId=' + currentPeriod.id)
            .then(function (months) {
                periodMonths = months || [];
                const $b = $('#glClosingMonthsBody').empty();
                periodMonths.forEach(function (m) {
                    const checks = [];
                    (m.blockers || []).forEach(function (blk) {
                        checks.push('<div class="text-danger small">✗ ' + (blk.code === 'BUSINESS_NOT_CLOSED'
                            ? GL.noticeHtml(blk.message, 'monthly-closing', '/monthly-closing', 'gl.link.monthlyClosing', '業務の月次締めを開く')
                            : GL.esc(blk.message)) + '</div>');
                    });
                    (m.warnings || []).forEach(function (w) {
                        checks.push('<div class="text-warning small">△ ' + GL.esc(w.message) + ' (' + GL.yen(w.amount) + ')</div>');
                    });
                    if (checks.length === 0) checks.push('<span class="text-success small">OK</span>');
                    let action = '';
                    if (m.glStatus === 'OPEN') {
                        // 止める理由が残る月は押せないようにし、理由を示す。業務売掛と銀行の残高の差は、理由付きで締められる（#1727 / #1859）
                        const blockers = m.blockers || [];
                        const blocked = blockers.some(function (blk) { return !isOverridable(blk); });
                        action = '<button type="button" data-gl-write class="btn btn-sm ' + (blocked ? 'btn-outline-secondary' : 'btn-primary') + ' btn-close-month" data-month="' + m.workMonth + '"'
                            + (blocked ? ' disabled title="' + GL.esc(t('gl.closing.js.blockedHint')) + '"' : '') + '>' + GL.esc(t('gl.closing.js.closeMonth')) + '</button>';
                    } else if (m.glStatus === 'CLOSED') {
                        action = '<button type="button" data-gl-write class="btn btn-sm btn-outline-warning btn-reopen-month" data-month="' + m.workMonth + '">' + GL.esc(t('gl.closing.js.reopen')) + '</button>';
                    } else {
                        action = '<span class="text-muted small">' + GL.esc(t('gl.closing.js.periodFinalized')) + '</span>';
                    }
                    $b.append('<tr><td>' + GL.esc(m.workMonth) + '</td>'
                        + '<td>' + (m.businessMonthClosed ? '<span class="badge bg-success">' + GL.esc(t('gl.closing.js.businessClosed')) + '</span>' : '<span class="badge bg-secondary">' + GL.esc(t('gl.closing.js.businessOpen')) + '</span>') + '</td>'
                        + '<td><span class="badge ' + (m.glStatus === 'OPEN' ? 'bg-secondary' : 'bg-success') + '">' + GL.esc(GL.label('periodStatus', m.glStatus)) + '</span></td>'
                        + '<td>' + checks.join('') + '</td><td>' + action + '</td></tr>');
                });
            }).fail(GL.notifyError);

        GL.api('/api/general-ledger/closing/events?legalEntityId=' + entityId + '&periodId=' + currentPeriod.id)
            .then(function (events) {
                const $b = $('#glClosingEventsBody').empty();
                if (!events || events.length === 0) {
                    $b.append('<tr><td colspan="6" class="text-center text-muted py-3">' + GL.esc(t('gl.js.empty')) + '</td></tr>');
                    return;
                }
                events.forEach(function (ev) {
                    $b.append('<tr><td class="small text-nowrap">' + GL.esc((ev.eventAt || '').replace('T', ' ').slice(0, 19)) + '</td>'
                        + '<td>' + GL.esc(ev.workMonth || t('gl.closing.js.wholePeriod')) + '</td>'
                        + '<td>' + GL.esc(GL.label('closingEventType', ev.eventType)) + '</td>'
                        + '<td class="small">' + GL.esc(GL.label('periodStatus', ev.fromStatus)) + ' → ' + GL.esc(GL.label('periodStatus', ev.toStatus)) + '</td>'
                        + '<td>' + GL.esc(ev.actorName || '') + '</td>'
                        + '<td>' + GL.esc(ev.reason || '') + '</td></tr>');
                });
            }).fail(GL.notifyError);
    }

    $('#glClosingPeriodSelect').on('change', function () {
        const id = Number($(this).val());
        currentPeriod = periods.find(function (p) { return p.id === id; }) || null;
        loadPeriodDetail();
    });

    $(document).on('click', '.btn-close-month', function () {
        const ym = $(this).data('month');
        const mObj = periodMonths.find(function (m) { return m.workMonth === ym; });
        const blockers = (mObj && mObj.blockers) ? mObj.blockers : [];
        if (blockers.length > 0 && blockers.every(isOverridable)) {
            const arDiff = blockers.some(function (b) { return b.code === 'BUSINESS_AR_MISMATCH'; });
            const bankDiff = blockers.some(function (b) { return b.code === 'BANK_BALANCE_MISMATCH'; });
            const reasonField = function (id, label) {
                return '<label class="form-label small mt-2 d-block text-start" for="' + id + '">' + GL.esc(label) + '</label>'
                    + '<input type="text" class="form-control" id="' + id + '" maxlength="400">';
            };
            Swal.fire({
                title: t('gl.closing.js.closeArTitle', [ym]),
                html: blockers.map(function (b) { return '<div class="small text-start">' + GL.esc(b.message) + '</div>'; }).join('')
                    + (arDiff ? reasonField('glCloseArReason', t('gl.closing.js.closeArPlaceholder')) : '')
                    + (bankDiff ? reasonField('glCloseBankReason', t('gl.closing.js.bankDiffReason')) : ''),
                showCancelButton: true,
                confirmButtonText: t('gl.closing.js.closeWithReason'),
                cancelButtonText: t('common.cancel'),
                preConfirm: function () {
                    const ar = arDiff ? String($('#glCloseArReason').val() || '').trim() : null;
                    const bank = bankDiff ? String($('#glCloseBankReason').val() || '').trim() : null;
                    if (ar === '' || bank === '') {
                        Swal.showValidationMessage(GL.esc(t('gl.closing.js.reasonRequired')));
                        return false;
                    }
                    return { ar: ar, bank: bank };
                }
            }).then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/closing/months/close', {
                    method: 'POST',
                    json: {
                        legalEntityId: entityId,
                        workMonth: ym,
                        reason: '月次会計締め',
                        businessArOverrideReason: r.value.ar,
                        bankDiffOverrideReason: r.value.bank
                    }
                }).then(function () {
                    GL.notifyOk(t('gl.closing.js.closedMonth', [ym]));
                    loadPeriodDetail();
                }).fail(GL.notifyError);
            });
            return;
        }
        // 締めると仕訳を直せなくなるため、他の締め操作と同じく内容を確かめてから送る（#1844）
        Swal.fire({
            title: t('gl.closing.js.closeMonthTitle', [ym]),
            text: t('gl.closing.js.closeMonthText'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: t('gl.closing.js.closeMonthConfirm'),
            cancelButtonText: t('common.cancel')
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/closing/months/close', {
                method: 'POST',
                json: { legalEntityId: entityId, workMonth: ym, reason: '月次会計締め' }
            }).then(function () {
                GL.notifyOk(t('gl.closing.js.closedMonth', [ym]));
                loadPeriodDetail();
            }).fail(GL.notifyError);
        });
    });

    $(document).on('click', '.btn-reopen-month', function () {
        const ym = $(this).data('month');
        Swal.fire({
            title: t('gl.closing.js.reopenMonthTitle', [ym]),
            input: 'text',
            inputPlaceholder: t('gl.closing.js.reopenReasonPlaceholder'),
            showCancelButton: true,
            confirmButtonText: t('gl.closing.js.reopenConfirm'),
            cancelButtonText: t('common.cancel'),
            inputValidator: function (v) { if (!v || !v.trim()) return t('gl.closing.js.reasonRequired'); }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/closing/months/reopen', {
                method: 'POST',
                json: { legalEntityId: entityId, workMonth: ym, reason: r.value.trim() }
            }).then(function () {
                GL.notifyOk(t('gl.closing.js.reopenedMonth', [ym]));
                loadPeriodDetail();
            }).fail(GL.notifyError);
        });
    });

    $('#btnReopenPeriod').on('click', function () {
        if (!currentPeriod) return;
        Swal.fire({
            title: t('gl.closing.js.reopenPeriodTitle', [currentPeriod.name]),
            input: 'text',
            inputPlaceholder: t('gl.closing.js.reopenPeriodReasonPlaceholder'),
            showCancelButton: true,
            confirmButtonText: t('gl.closing.js.reopenPeriodConfirm'),
            cancelButtonText: t('common.cancel'),
            inputValidator: function (v) { if (!v || !v.trim()) return t('gl.closing.js.reasonRequired'); }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/closing/periods/' + currentPeriod.id + '/reopen', {
                method: 'POST',
                json: { reason: r.value.trim() }
            }).then(function () {
                GL.notifyOk(t('gl.closing.js.reopenedPeriod'));
                loadPeriods();
            }).fail(GL.notifyError);
        });
    });

    $('#btnRecordTaxFiled').on('click', function () {
        if (!currentPeriod) return;
        Swal.fire({
            title: t('gl.closing.js.recordFiledTitle'),
            input: 'text',
            inputValue: GL.today(),
            inputPlaceholder: 'YYYY-MM-DD',
            showCancelButton: true,
            confirmButtonText: t('gl.closing.js.recordConfirm'),
            cancelButtonText: t('common.cancel')
        }).then(function (r) {
            if (!r.isConfirmed || !r.value) return;
            GL.api('/api/general-ledger/closing/periods/' + currentPeriod.id + '/tax-filed', {
                method: 'POST',
                json: { taxFiledDate: r.value.trim(), reason: '確定申告提出日記録' }
            }).then(function () {
                GL.notifyOk(t('gl.closing.js.recordedFiled'));
                loadPeriods();
            }).fail(GL.notifyError);
        });
    });

    GL.loadLegalEntities('#glLegalEntitySelect', function (id) {
        entityId = id;
        loadPeriods();
    }).then(function (id) {
        entityId = id;
        loadPeriods();
    }).fail(GL.notifyError);
});
