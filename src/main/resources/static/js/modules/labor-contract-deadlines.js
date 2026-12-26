/** 雇用契約の期限（#1259）。90・60・30日以内、予告が要る人、無期転換が近い人で絞る。 */
(function () {
    'use strict';
    function t(key, fallback) { return SES.i18n.t(key, fallback); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }

    // 判断・申込みを記録できるのは管理者・HRだけ（#1394）。テンプレートが
    // そのロールにだけ目印を出すので、マネージャーにはボタンも列も出さない。
    function canRecord() {
        return !!document.getElementById('labor-deadline-can-record');
    }

    // 保存後も絞り込みを保つため、今の絞り込みを覚えておく（#1396）。
    let currentFilter = '';
    let lastItems = [];
    let submitting = false;

    function load(filter) {
        currentFilter = filter || '';
        document.querySelectorAll('#labor-deadline-filters button').forEach(function (button) {
            const active = (button.getAttribute('data-filter') || '') === currentFilter;
            button.classList.toggle('active', active);
            button.setAttribute('aria-pressed', active ? 'true' : 'false');
        });
        $.ajax({
            url: '/api/labor-conditions/deadlines' + (currentFilter ? '?' + currentFilter : ''),
            method: 'GET',
            success: function (res) {
                if (res.code === 200) render(res.data || []);
                else Toast.error(res.message);
            },
            error: failed
        });
    }

    function render(items) {
        lastItems = items;
        const record = canRecord();
        const body = document.getElementById('labor-deadline-body');
        if (!items.length) {
            body.innerHTML = '<tr><td colspan="' + (record ? 7 : 3)
                + '" class="text-center py-4 text-muted">'
                + esc(t('laborDeadline.empty', '対象者はいません')) + '</td></tr>';
            return;
        }
        body.innerHTML = items.map(function (item) {
            const overdue = item.overdue
                ? ' <span class="badge bg-danger">' + esc(t('laborDeadline.overdue', '期限を過ぎています')) + '</span>' : '';
            const decision = item.decision
                ? esc(t('laborDeadline.decision.' + item.decision, item.decision)) : '-';
            // 申込み済みならその旨を出し、対象でないと計算された人も分かるようにする
            // （#1392・#1393）。申込み自体は対象かどうかで断らない。
            let conversion = '-';
            if (item.conversionApplied) {
                conversion = '<span class="badge bg-success">'
                    + esc(t('laborDeadline.conversionApplied', '申込み済み')) + '</span>'
                    + (item.conversionAppliedDate
                        ? ' ' + esc(item.conversionAppliedDate) : '');
            } else if (item.conversionApplicable) {
                conversion = esc(item.conversionEligibleFrom || '');
            } else if (item.conversionApplicable === false) {
                conversion = '<span class="text-muted">'
                    + esc(t('laborDeadline.conversionNotApplicableShort', '対象外')) + '</span>';
            }
            const cooling = item.coolingNeedsConfirmation
                ? '<span class="badge bg-warning text-dark">'
                    + esc(t('laborDeadline.coolingNeedsConfirmation', '確認が必要')) + '</span>' : '-';
            // 行き先の画面を開けない閲覧者には、氏名だけを出す（#1508）
            const personName = esc((item.candidateId ? item.candidateName : item.engineerName) || '-');
            const personUrl = item.candidateId
                ? (SES.menu.can('candidate') ? '/candidate/detail?id=' + item.candidateId : null)
                : (SES.menu.can('engineer') ? '/engineer/detail?id=' + item.engineerId : null);
            const person = personUrl ? '<a href="' + personUrl + '">' + personName + '</a>' : personName;
            let row = '<tr' + (item.overdue ? ' class="labor-deadline-overdue"' : '') + '>'
                + '<td class="px-3 py-2 small">' + person + overdue + '</td>'
                + '<td class="py-2 small">' + esc(item.contractEndDate || '-') + '</td>'
                + '<td class="py-2 small">' + decision + '</td>';
            if (!record) {
                return row + '</tr>';
            }
            row += '<td class="py-2 small">' + esc(item.nonRenewalNoticeDeadline || '-') + '</td>'
                + '<td class="py-2 small">' + conversion + '</td>'
                + '<td class="py-2 small">' + cooling + '</td>'
                + '<td class="px-3 py-2 text-end">';
            if (!item.candidateId) {
                row += '<button type="button" class="btn btn-sm btn-outline-info py-0 px-2" '
                    + 'onclick="LaborDeadlines.decide(' + item.laborConditionId + ')">'
                    + esc(t('laborDeadline.saveDecision', '判断を記録')) + '</button> ';
                // 対象でない・クーリング確認が必要な人から申込みがあっても記録できる
                // よう、申込み済みの人を除いて常に出す（#1393）。
                if (!item.conversionApplied && item.termType !== 'INDEFINITE') {
                    row += '<button type="button" class="btn btn-sm btn-outline-success py-0 px-2" '
                        + 'onclick="LaborDeadlines.convert(' + item.laborConditionId + ')">'
                        + esc(t('laborDeadline.applyConversion', '無期転換の申込みを記録')) + '</button>';
                }
            }
            return row + '</td></tr>';
        }).join('');
    }

    let modalMode = null;
    let modalConditionId = null;
    let assigneeUserId = null;
    let expectedLatestDecisionId = null;
    // 画面の欄の id と、判断の項目名。最新の判断を欄へ入れ、全部まとめて送る（送らない項目は消えるため）。
    const DECISION_FIELDS = {
        'ld-decision': 'decision', 'ld-wish': 'workerWish', 'ld-reason': 'reason',
        'ld-notified-date': 'notifiedDate', 'ld-notified-method': 'notifiedMethod',
        'ld-nonrenewal-date': 'nonRenewalNoticeDate', 'ld-cert-requested': 'certificateRequestedDate',
        'ld-cert-delivered': 'certificateDeliveredDate', 'ld-cooling': 'coolingJudgment',
        'ld-cooling-detail': 'coolingJudgmentDetail'
    };

    function todayLocal() {
        const now = new Date();
        const pad = function (n) { return String(n).padStart(2, '0'); };
        return now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate());
    }

    // 窓にだれの・どの契約の記録かを出す（#1397）。隣の行を押した誤りに気付けるようにする。
    function fillTarget(item) {
        const target = document.getElementById('ld-target');
        if (!target) return;
        if (!item) { target.textContent = ''; return; }
        const name = item.candidateId ? (item.candidateName || '-') : (item.engineerName || '-');
        const end = item.contractEndDate
            || (item.termType === 'INDEFINITE'
                ? t('laborCondition.term.INDEFINITE', '無期') : '-');
        target.textContent = name + ' / ' + t('laborDeadline.contractPeriod', '契約期間')
            + ': ' + (item.contractStartDate || '-') + ' 〜 ' + end;
    }

    // 対象でない・クーリング確認が必要と計算されていることを窓でも知らせる（#1393）。
    function fillConversionNote(item) {
        const note = document.getElementById('ld-conversion-note');
        if (!note) return;
        const messages = [];
        if (item && item.conversionApplicable === false) {
            messages.push(t('laborDeadline.conversionNotApplicable',
                '無期転換の対象でないと計算されています。申込みがあった場合はそのまま記録できます。'));
        }
        if (item && item.coolingNeedsConfirmation) {
            messages.push(t('laborDeadline.conversionCoolingNote',
                'クーリングの確認が必要と計算されています。申込みがあった場合はそのまま記録できます。'));
        }
        note.textContent = messages.join(' ');
        note.classList.toggle('d-none', !messages.length);
    }

    function openModal(mode, conditionId) {
        modalMode = mode;
        modalConditionId = conditionId;
        const decide = mode === 'decide';
        const item = lastItems.find(function (row) {
            return row.laborConditionId === conditionId;
        }) || null;
        document.getElementById('labor-deadline-modal-title').textContent = decide
            ? t('laborDeadline.saveDecision', '判断を記録')
            : t('laborDeadline.applyConversion', '無期転換の申込みを記録');
        document.getElementById('ld-decision-fields').classList.toggle('d-none', !decide);
        document.getElementById('ld-applied-row').classList.toggle('d-none', decide);
        fillTarget(item);
        fillConversionNote(decide ? null : item);
        fillDecision(null);
        document.getElementById('ld-applied-date').value = todayLocal();
        // 本人へ伝えた日に未来の日を入れられないようにする（#1395。サーバーでも断る）。
        document.getElementById('ld-notified-date').max = todayLocal();
        const modal = bootstrap.Modal.getOrCreateInstance(document.getElementById('labor-deadline-modal'));
        if (!decide) { modal.show(); return; }
        // 前の判断を読めないまま保存すると日付が消えるので、読めたときだけ開く。
        $.ajax({
            url: '/api/labor-conditions/decisions/latest?laborConditionId=' + conditionId,
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                fillDecision(res.data);
                modal.show();
            },
            error: failed
        });
    }

    function fillDecision(latest) {
        Object.keys(DECISION_FIELDS).forEach(function (id) {
            document.getElementById(id).value = (latest && latest[DECISION_FIELDS[id]]) || '';
        });
        if (!latest) document.getElementById('ld-decision').value = 'UNDER_REVIEW';
        assigneeUserId = latest ? latest.assigneeUserId : null;
        // 0は「開いた時点で判断が未記録」を表す（#1496）。
        expectedLatestDecisionId = latest && latest.id != null ? latest.id : 0;
    }

    function failed(xhr) {
        Toast.error((xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError'));
    }

    function decisionBody() {
        const body = {
            laborConditionId: modalConditionId,
            assigneeUserId: assigneeUserId,
            expectedLatestDecisionId: expectedLatestDecisionId
        };
        Object.keys(DECISION_FIELDS).forEach(function (id) {
            body[DECISION_FIELDS[id]] = document.getElementById(id).value || null;
        });
        return body;
    }

    window.LaborDeadlines = {
        decide: function (conditionId) { openModal('decide', conditionId); },
        convert: function (conditionId) { openModal('convert', conditionId); },
        submit: function () {
            // 二度押しで申込み・判断が二重にできないよう、送信中は止める（#1392）。
            if (submitting) return;
            submitting = true;
            const submitButton = document.getElementById('ld-submit');
            if (submitButton) submitButton.disabled = true;
            const decide = modalMode === 'decide';
            const body = decide
                ? decisionBody()
                : {
                    laborConditionId: modalConditionId,
                    appliedDate: document.getElementById('ld-applied-date').value
                };
            $.ajax({
                url: decide ? '/api/labor-conditions/decisions'
                    : '/api/labor-conditions/conversions',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(body),
                success: function (res) {
                    if (res.code === 200) {
                        bootstrap.Modal.getInstance(
                            document.getElementById('labor-deadline-modal')).hide();
                        Toast.success(t('common.msg.saved'));
                        // 絞り込んだまま次の人の記録に進めるようにする（#1396）。
                        load(currentFilter);
                    } else Toast.error(res.message);
                },
                error: failed,
                complete: function () {
                    submitting = false;
                    if (submitButton) submitButton.disabled = false;
                }
            });
        }
    };

    $(document).ready(function () {
        document.querySelectorAll('#labor-deadline-filters button').forEach(function (button) {
            button.addEventListener('click', function () {
                load(button.getAttribute('data-filter'));
            });
        });
        load('');
    });
})();
