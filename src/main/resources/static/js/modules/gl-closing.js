/* 会計の月の締め・期の確定・履歴 */
$(function () {
    'use strict';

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
                $sel.append('<option value="">（会計期間未登録）</option>');
                $('#glPeriodSummary').text('会計期間が未登録です。先に「会計設定」で登録してください。');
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
        const filedText = currentPeriod.taxFiledDate ? (' / 申告日: ' + GL.esc(currentPeriod.taxFiledDate)) : '';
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
                        action = '<button type="button" data-gl-write class="btn btn-sm btn-primary btn-close-month" data-month="' + m.workMonth + '">月を締める</button>';
                    } else if (m.glStatus === 'CLOSED') {
                        action = '<button type="button" data-gl-write class="btn btn-sm btn-outline-warning btn-reopen-month" data-month="' + m.workMonth + '">解除</button>';
                    } else {
                        action = '<span class="text-muted small">期確定済</span>';
                    }
                    $b.append('<tr><td>' + GL.esc(m.workMonth) + '</td>'
                        + '<td>' + (m.businessMonthClosed ? '<span class="badge bg-success">確定済</span>' : '<span class="badge bg-light text-dark">未確定</span>') + '</td>'
                        + '<td><span class="badge bg-secondary">' + GL.esc(GL.label('periodStatus', m.glStatus)) + '</span></td>'
                        + '<td>' + checks.join('') + '</td><td>' + action + '</td></tr>');
                });
            }).fail(GL.notifyError);

        GL.api('/api/general-ledger/closing/events?legalEntityId=' + entityId + '&periodId=' + currentPeriod.id)
            .then(function (events) {
                const $b = $('#glClosingEventsBody').empty();
                if (!events || events.length === 0) {
                    $b.append('<tr><td colspan="6" class="text-center text-muted py-3">ありません</td></tr>');
                    return;
                }
                events.forEach(function (ev) {
                    $b.append('<tr><td class="small text-nowrap">' + GL.esc((ev.eventAt || '').replace('T', ' ').slice(0, 19)) + '</td>'
                        + '<td>' + GL.esc(ev.workMonth || '期全体') + '</td>'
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
                title: ym + ' を例外理由付きで締めますか？',
                text: '業務売掛残高と会計売掛金に差額があります（貸倒れ等）。確認理由を入力してください。',
                input: 'text',
                inputPlaceholder: '業務売掛差の確認理由（必須）',
                showCancelButton: true,
                confirmButtonText: '理由付きで締める',
                cancelButtonText: 'キャンセル',
                inputValidator: function (v) { if (!v || !v.trim()) return '理由は必須です'; }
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
                    GL.notifyOk(ym + ' を締めました');
                    loadPeriodDetail();
                }).fail(GL.notifyError);
            });
            return;
        }
        GL.api('/api/general-ledger/closing/months/close', {
            method: 'POST',
            json: { legalEntityId: entityId, workMonth: ym, reason: '月次会計締め' }
        }).then(function () {
            GL.notifyOk(ym + ' を締めました');
            loadPeriodDetail();
        }).fail(GL.notifyError);
    });

    $(document).on('click', '.btn-reopen-month', function () {
        const ym = $(this).data('month');
        Swal.fire({
            title: ym + ' の会計締めを解除しますか？',
            input: 'text',
            inputPlaceholder: '解除理由（必須）',
            showCancelButton: true,
            confirmButtonText: '解除する',
            cancelButtonText: 'キャンセル',
            inputValidator: function (v) { if (!v || !v.trim()) return '理由は必須です'; }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/closing/months/reopen', {
                method: 'POST',
                json: { legalEntityId: entityId, workMonth: ym, reason: r.value.trim() }
            }).then(function () {
                GL.notifyOk(ym + ' を開きました');
                loadPeriodDetail();
            }).fail(GL.notifyError);
        });
    });

    $('#btnReopenPeriod').on('click', function () {
        if (!currentPeriod) return;
        Swal.fire({
            title: currentPeriod.name + ' を再開しますか？（管理者限定・申告前）',
            input: 'text',
            inputPlaceholder: '再開理由（必須）',
            showCancelButton: true,
            confirmButtonText: '再開',
            cancelButtonText: 'キャンセル',
            inputValidator: function (v) { if (!v || !v.trim()) return '理由は必須です'; }
        }).then(function (r) {
            if (!r.isConfirmed) return;
            GL.api('/api/general-ledger/closing/periods/' + currentPeriod.id + '/reopen', {
                method: 'POST',
                json: { reason: r.value.trim() }
            }).then(function () {
                GL.notifyOk('期を再開しました');
                loadPeriods();
            }).fail(GL.notifyError);
        });
    });

    $('#btnRecordTaxFiled').on('click', function () {
        if (!currentPeriod) return;
        Swal.fire({
            title: '確定申告日を記録（記録後は期を再開できません）',
            input: 'text',
            inputValue: GL.today(),
            inputPlaceholder: 'YYYY-MM-DD',
            showCancelButton: true,
            confirmButtonText: '記録する',
            cancelButtonText: 'キャンセル'
        }).then(function (r) {
            if (!r.isConfirmed || !r.value) return;
            GL.api('/api/general-ledger/closing/periods/' + currentPeriod.id + '/tax-filed', {
                method: 'POST',
                json: { taxFiledDate: r.value.trim(), reason: '確定申告提出日記録' }
            }).then(function () {
                GL.notifyOk('申告日を記録しました');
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
