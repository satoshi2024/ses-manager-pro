/* 会計の月の締め・期の確定・履歴 */
$(function () {
    'use strict';
    const t = function (key, args) { return SES.i18n.t(key, args || []); };

    let entityId = null;
    let periods = [];
    let currentPeriod = null;
    let periodMonths = [];

    function loadPeriods() {
        if (!entityId) return;
        GL.api('/api/general-ledger/periods?legalEntityId=' + entityId).then(function (list) {
            periods = list || [];
            const $sel = $('#glClosingPeriodSelect').empty();
            if (periods.length === 0) {
                $sel.append('<option value="">' + GL.esc(t('gl.js.noPeriod')) + '</option>');
                $('#glPeriodSummary').text(t('gl.closing.js.noPeriodMsg'));
                $('#glClosingMonthsBody').empty();
                return;
            }
            periods.forEach(function (p) {
                $sel.append('<option value="' + p.id + '">' + GL.esc(p.name) + ' (' + GL.esc(p.startDate) + '〜' + GL.esc(p.endDate) + ')</option>');
            });
            currentPeriod = periods[0];
            $sel.val(String(currentPeriod.id));
            loadPeriodDetail();
        }).fail(GL.notifyError);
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
                        checks.push('<div class="text-danger small">✗ ' + GL.esc(blk.message) + '</div>');
                    });
                    (m.warnings || []).forEach(function (w) {
                        checks.push('<div class="text-warning small">△ ' + GL.esc(w.message) + ' (' + GL.yen(w.amount) + ')</div>');
                    });
                    if (checks.length === 0) checks.push('<span class="text-success small">OK</span>');
                    let action = '';
                    if (m.glStatus === 'OPEN') {
                        action = '<button type="button" data-gl-write class="btn btn-sm btn-primary btn-close-month" data-month="' + m.workMonth + '">' + GL.esc(t('gl.closing.js.closeMonth')) + '</button>';
                    } else if (m.glStatus === 'CLOSED') {
                        action = '<button type="button" data-gl-write class="btn btn-sm btn-outline-warning btn-reopen-month" data-month="' + m.workMonth + '">' + GL.esc(t('gl.closing.js.reopen')) + '</button>';
                    } else {
                        action = '<span class="text-muted small">' + GL.esc(t('gl.closing.js.periodFinalized')) + '</span>';
                    }
                    $b.append('<tr><td>' + GL.esc(m.workMonth) + '</td>'
                        + '<td>' + (m.businessMonthClosed ? '<span class="badge bg-success">' + GL.esc(t('gl.closing.js.businessClosed')) + '</span>' : '<span class="badge bg-light text-dark">' + GL.esc(t('gl.closing.js.businessOpen')) + '</span>') + '</td>'
                        + '<td><span class="badge bg-secondary">' + GL.esc(GL.label('periodStatus', m.glStatus)) + '</span></td>'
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
        const onlyArMismatch = blockers.length === 1 && blockers[0].code === 'BUSINESS_AR_MISMATCH';
        if (onlyArMismatch) {
            Swal.fire({
                title: t('gl.closing.js.closeArTitle', [ym]),
                text: t('gl.closing.js.closeArText'),
                input: 'text',
                inputPlaceholder: t('gl.closing.js.closeArPlaceholder'),
                showCancelButton: true,
                confirmButtonText: t('gl.closing.js.closeWithReason'),
                cancelButtonText: t('common.cancel'),
                inputValidator: function (v) { if (!v || !v.trim()) return t('gl.closing.js.reasonRequired'); }
            }).then(function (r) {
                if (!r.isConfirmed) return;
                GL.api('/api/general-ledger/closing/months/close', {
                    method: 'POST',
                    json: {
                        legalEntityId: entityId,
                        workMonth: ym,
                        reason: '月次会計締め',
                        businessArOverrideReason: r.value.trim()
                    }
                }).then(function () {
                    GL.notifyOk(t('gl.closing.js.closedMonth', [ym]));
                    loadPeriodDetail();
                }).fail(GL.notifyError);
            });
            return;
        }
        GL.api('/api/general-ledger/closing/months/close', {
            method: 'POST',
            json: { legalEntityId: entityId, workMonth: ym, reason: '月次会計締め' }
        }).then(function () {
            GL.notifyOk(t('gl.closing.js.closedMonth', [ym]));
            loadPeriodDetail();
        }).fail(GL.notifyError);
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
