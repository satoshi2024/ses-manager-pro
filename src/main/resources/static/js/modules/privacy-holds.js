/**
 * NF07 保全 hold 画面（/privacy/holds）。表示は GET /api/privacy/holds、開始は POST /api/privacy/holds。
 *
 * - subject 参照は要求本文だけで送る（URL に入れない）。
 * - SUBJECT hold では、帰属できない data element ごとに「DATA_ELEMENT hold を追加」か「守られないことを受理」を
 *   明示して選ぶ（既定値なし。C-2）。「追加」を選んだ element は、本人の hold と同じ1つの要求で開始する
 *   （#394。別要求で先に始めると、本人の検査で拒否されたときに tenant 全体の hold だけが残るため。
 *   その element の purge が解除の開放まで止まることを確認させる）。
 * - 解除（NF07-REL）は POST /api/privacy/holds/{holdId}/release。発行者・承認者が system の外で署名した proof
 *   （binding・issuer・approver の JSON）を貼り付けて送る。画面は束縛の全項目（理由の hash は同じ正規形で計算し、
 *   command ID は画面で発行する）と署名依頼の JSON を表示するだけで、署名・鍵を扱わない。解除の鍵の登録など技術の条件が揃うまでは入口が
 *   閉じている（releaseReady=false）。
 */
(function () {
    'use strict';

    var CHOICE_ADD = 'DATA_ELEMENT_HOLD';
    var CHOICE_ACCEPT = 'ACCEPT_RISK';
    var DATA_ELEMENT_PARTITION_PREFIX = 'DATA_ELEMENT#';
    var UNKNOWN_STARTER = 'sys_user:0';
    /** server（PrivacyHoldService）の理由コード・ticket 参照の形式と同じ規則（#393。確認の前に欄の下で知らせる）。 */
    var REASON_CODE = /^[A-Z][A-Z0-9_]{1,49}$/;
    var TICKET_REF = /^[A-Za-z0-9][A-Za-z0-9._:#\/-]{0,99}$/;
    var REASON_DOMAIN = 'NF07-HOLD-RELEASE-REASON-V1';
    var overview = null;
    var releaseCommandId = null;
    var reasonHashSeq = 0;

    function t(key) {
        return SES.i18n.t.apply(SES.i18n, arguments);
    }

    function esc(value) {
        return SES.escapeHtml(value === null || value === undefined ? '' : String(value));
    }

    /** データの種類の表示名（内部コードは小さく併記して照合できるようにする。#385）。 */
    function elementLabel(id) {
        if (!id) {
            return '-';
        }
        return t('privacyDataElement.' + String(id).replace(':', '.'), t('privacyDataElement.unknown'));
    }

    function elementHtml(id) {
        return esc(elementLabel(id)) + ' <code class="text-secondary small">' + esc(id) + '</code>';
    }

    /** 本人の参照（ENGINEER:307 等）の表示名。 */
    function subjectLabel(ref) {
        var match = /^([A-Z_]+):([0-9]+)$/.exec(ref || '');
        if (!match) {
            return ref || '-';
        }
        return t('privacyHold.subjectRef', t('privacyHold.subjectType.' + match[1], match[1]), match[2]);
    }

    /** 担当者の参照（sys_user:2 等）の表示名。 */
    function userLabel(ref) {
        var match = /^sys_user:([0-9]+)$/.exec(ref || '');
        if (!match || match[1] === '0') {
            return t('privacyHold.userRef.unknown');
        }
        return t('privacyHold.userRef', match[1]);
    }

    function targetHtml(hold) {
        return hold.targetType === 'SUBJECT' ? esc(subjectLabel(hold.subjectRef)) : elementHtml(hold.dataElementId);
    }

    function errorMessage(xhr) {
        return (xhr && xhr.responseJSON && xhr.responseJSON.message) || t('privacyHold.error.load');
    }

    function load() {
        $.ajax({
            url: '/api/privacy/holds',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    overview = res.data;
                    // 再描画で入力を消さない（#393。開始が拒否された後の読み直しでも種別・ID・選択を残す）
                    var preserved = snapshotForm();
                    render();
                    restoreForm(preserved);
                } else {
                    SES.toast.error(res.message || t('privacyHold.error.load'));
                }
            },
            error: function (xhr) {
                SES.toast.error(errorMessage(xhr));
            }
        });
    }

    function render() {
        renderStatus();
        renderHolds();
        renderForm();
        renderRelease();
        renderNotes();
    }

    /** 開始・解除フォームの入力（再描画で作り直される選択肢と radio を含む）。 */
    function snapshotForm() {
        var choices = {};
        $('#hold-unattributable-body tr[data-element]').each(function () {
            var value = $(this).find('input[type="radio"]:checked').val();
            if (value) {
                choices[$(this).attr('data-element')] = value;
            }
        });
        return {
            targetType: $('#hold-target-type').val(),
            subjectType: $('#hold-subject-type').val(),
            subjectId: $('#hold-subject-id').val(),
            dataElement: $('#hold-data-element').val(),
            reasonCode: $('#hold-reason-code').val(),
            ticketRef: $('#hold-ticket-ref').val(),
            reasonText: $('#hold-reason-text').val(),
            acknowledge: $('#hold-acknowledge').is(':checked'),
            choices: choices,
            releaseTarget: $('#hold-release-target').val()
        };
    }

    function restoreForm(state) {
        if (!state) {
            return;
        }
        // 選択肢に無い現在値は黙って別の値に変えない（残っている選択肢のときだけ戻す）
        if (state.targetType && $('#hold-target-type option[value="' + state.targetType + '"]').length) {
            $('#hold-target-type').val(state.targetType);
        }
        if (state.subjectType) {
            $('#hold-subject-type').val(state.subjectType);
        }
        $('#hold-subject-id').val(state.subjectId || '');
        if (state.dataElement && $('#hold-data-element option').filter(function () {
            return $(this).val() === state.dataElement;
        }).length) {
            $('#hold-data-element').val(state.dataElement);
        }
        $('#hold-reason-code').val(state.reasonCode || '');
        $('#hold-ticket-ref').val(state.ticketRef || '');
        $('#hold-reason-text').val(state.reasonText || '');
        $('#hold-acknowledge').prop('checked', !!state.acknowledge);
        $('#hold-unattributable-body tr[data-element]').each(function () {
            var value = state.choices[$(this).attr('data-element')];
            if (value) {
                $(this).find('input[type="radio"][value="' + value + '"]').prop('checked', true);
            }
        });
        if (state.releaseTarget && $('#hold-release-target option').filter(function () {
            return $(this).val() === state.releaseTarget;
        }).length) {
            $('#hold-release-target').val(state.releaseTarget);
            renderBinding();
        }
        toggleTargetFields();
    }

    /** 欄の下の誤り表示（message が空なら消す）。 */
    function fieldError(inputId, message) {
        $('#' + inputId).toggleClass('is-invalid', !!message);
        $('#' + inputId + '-error').text(message || '').toggleClass('d-none', !message);
        return !message;
    }

    /** 理由コード・ticket 参照の形式（server と同じ規則）。誤りがあれば欄の下に出して false。 */
    function validateReasonAndTicket(prefix) {
        var reasonCode = $.trim($('#' + prefix + 'reason-code').val());
        var ticketRef = $.trim($('#' + prefix + 'ticket-ref').val());
        var ok = fieldError(prefix + 'reason-code',
            REASON_CODE.test(reasonCode) && reasonCode !== 'RECONCILED'
                ? '' : t('privacyHold.validation.reasonCode'));
        ok = fieldError(prefix + 'ticket-ref',
            TICKET_REF.test(ticketRef) && ticketRef !== 'RECONCILED'
                ? '' : t('privacyHold.validation.ticketRef')) && ok;
        return ok;
    }

    function renderStatus() {
        var gate = overview.gateState === 'UNAVAILABLE'
            ? t('privacyHold.gate.UNAVAILABLE',
                t('privacyHold.gateReason.' + (overview.gateReason || 'unknown'), t('privacyHold.gateReason.unknown')))
            : t('privacyHold.gate.' + overview.gateState);
        $('#privacy-hold-gate').text(gate);
        $('#privacy-hold-journal').text(t('privacyHold.journal.' + overview.journalAvailability));
        if (overview.startReady) {
            $('#privacy-hold-prerequisites').text(t('privacyHold.prereq.ready'));
        } else {
            var missing = (overview.missingPrerequisites || []).map(function (code) {
                return t('privacyHold.prereq.' + code.replace('.', '_'));
            });
            $('#privacy-hold-prerequisites').text(t('privacyHold.prereq.missing', missing.join(', ')));
        }
    }

    function renderHolds() {
        var holds = overview.holds || [];
        if (holds.length === 0) {
            $('#privacy-hold-body').html('<tr><td colspan="9" class="text-center text-secondary">'
                + esc(t('privacyHold.empty')) + '</td></tr>');
            return;
        }
        var rows = holds.map(function (hold) {
            var reason = hold.reconciled
                ? '<span class="badge bg-warning text-dark">' + esc(t('privacyHold.reconciled')) + '</span>'
                : esc(hold.reasonCode);
            return '<tr>'
                + '<td class="text-break"><code>' + esc(hold.holdId) + '</code></td>'
                + '<td class="text-nowrap">' + esc(t('privacyHold.target.' + hold.targetType)) + '</td>'
                + '<td class="text-break">' + targetHtml(hold) + '</td>'
                + '<td><span class="badge ' + (hold.status === 'ACTIVE' ? 'bg-success' : 'bg-secondary') + '">'
                + esc(t('privacyHold.status.' + hold.status)) + '</span></td>'
                + '<td class="text-break">' + reason + '</td>'
                + '<td class="text-break">' + esc(hold.reconciled ? '' : hold.ticketRef) + '</td>'
                + '<td class="text-nowrap">' + esc(hold.requestedAt) + '</td>'
                + '<td>' + esc(hold.journalRevision) + '</td>'
                + '<td class="text-nowrap">' + esc(hold.releasedAt) + '</td>'
                + '</tr>';
        });
        $('#privacy-hold-body').html(rows.join(''));
    }

    function renderForm() {
        var allowed = overview.allowedTargetTypes || [];
        var select = $('#hold-target-type').empty();
        allowed.forEach(function (type) {
            select.append($('<option>').val(type).text(t('privacyHold.target.' + type)));
        });
        var elements = $('#hold-data-element').empty();
        (overview.holdableElements || []).forEach(function (id) {
            elements.append($('<option>').val(id).text(elementLabel(id) + ' (' + id + ')'));
        });
        var rows = (overview.unattributableElements || []).map(function (element, index) {
            var name = 'hold-choice-' + index;
            var count = element.tenantRowCount === null || element.tenantRowCount === undefined
                ? t('privacyHold.countUnknown') : element.tenantRowCount;
            var held = element.dataElementHoldActive ? t('privacyHold.elementHeld') : t('privacyHold.elementNotHeld');
            return '<tr data-element="' + esc(element.dataElementId) + '" data-held="' + (element.dataElementHoldActive ? '1' : '0') + '">'
                + '<td class="text-break">' + elementHtml(element.dataElementId) + '</td>'
                + '<td class="text-end tabular-nums">' + esc(count) + '</td>'
                + '<td>' + esc(held) + '</td>'
                + '<td>'
                + '<div class="form-check"><input class="form-check-input" type="radio" name="' + name + '" id="' + name + '-add" value="' + CHOICE_ADD + '">'
                + '<label class="form-check-label" for="' + name + '-add">' + esc(t('privacyHold.choice.' + CHOICE_ADD)) + '</label></div>'
                + '<div class="form-check"><input class="form-check-input" type="radio" name="' + name + '" id="' + name + '-accept" value="' + CHOICE_ACCEPT + '">'
                + '<label class="form-check-label" for="' + name + '-accept">' + esc(t('privacyHold.choice.' + CHOICE_ACCEPT)) + '</label></div>'
                + '</td></tr>';
        });
        $('#hold-unattributable-body').html(rows.length ? rows.join('')
            : '<tr><td colspan="4" class="text-secondary">' + esc(t('privacyHold.unattributable.none')) + '</td></tr>');
        $('#hold-submit').prop('disabled', !overview.startReady || allowed.length === 0);
        toggleTargetFields();
    }

    function activeHolds() {
        return (overview && overview.holds ? overview.holds : []).filter(function (hold) {
            return hold.status === 'ACTIVE';
        });
    }

    function partitionOf(hold) {
        return hold.partitionRef
            || (hold.targetType === 'DATA_ELEMENT' ? DATA_ELEMENT_PARTITION_PREFIX + hold.dataElementId : hold.subjectRef);
    }

    function hex(bytes) {
        return Array.prototype.map.call(bytes, function (b) {
            return ('0' + b.toString(16)).slice(-2);
        }).join('');
    }

    /** 解除の command ID（hr- + 32桁 hex）。署名の対象に入るため、hold を選ぶたびに画面で発行する。 */
    function newCommandId() {
        var bytes = new Uint8Array(16);
        window.crypto.getRandomValues(bytes);
        return 'hr-' + hex(bytes);
    }

    /** 長さ付き field（UTF-8 の byte 長と ':' と値）。HoldReleaseBinding と同じ正規形。 */
    function field(value) {
        return new TextEncoder().encode(value).length + ':' + value;
    }

    /** 理由の hash（HoldReleaseBinding.reasonHash と同じ正規形の SHA-256）。計算できない環境では null。 */
    function reasonHash(code, ticket, text) {
        if (!window.crypto || !window.crypto.subtle || typeof TextEncoder === 'undefined') {
            return Promise.resolve(null);
        }
        var canonical = field(REASON_DOMAIN) + field(code) + field(ticket) + field(text);
        return window.crypto.subtle.digest('SHA-256', new TextEncoder().encode(canonical)).then(function (digest) {
            return hex(new Uint8Array(digest));
        });
    }

    function selectedHold() {
        var holdId = $('#hold-release-target').val();
        return activeHolds().filter(function (h) {
            return h.holdId === holdId;
        })[0];
    }

    function renderRelease() {
        var ready = !!overview.releaseReady;
        var holds = activeHolds();
        $('#hold-release-closed').toggleClass('d-none', ready);
        var select = $('#hold-release-target').empty();
        if (holds.length === 0) {
            select.append($('<option>').val('').text(t('privacyHold.release.none')));
        }
        holds.forEach(function (hold) {
            var target = hold.targetType === 'SUBJECT' ? subjectLabel(hold.subjectRef) : elementLabel(hold.dataElementId);
            select.append($('<option>').val(hold.holdId).text(target + ' (' + hold.holdId + ')'));
        });
        $('#privacy-hold-release-form :input').prop('disabled', !ready);
        $('#hold-release-submit').prop('disabled', !ready || holds.length === 0);
        releaseCommandId = newCommandId();
        renderBinding();
    }

    /**
     * 署名の対象（束縛の全項目）と署名依頼の JSON を表示する。解除の時点の journal head は、gate が Journal と一致している間は
     * 有効な hold の開始 event と同じ（後続の event があれば server が 409 で拒否するので、署名し直す）。
     */
    /** 署名の対象の区分（読みやすい名前と、署名に使う正確な値を併記する）。 */
    function bindingTargetHtml(hold) {
        var partition = partitionOf(hold);
        var readable = hold.targetType === 'SUBJECT' ? subjectLabel(hold.subjectRef) : elementLabel(hold.dataElementId);
        return esc(readable) + ' <code class="text-secondary small">' + esc(partition) + '</code>';
    }

    function renderBinding() {
        var hold = selectedHold();
        var starter = hold ? (hold.holdStarterRef || '') : '';
        $('#hold-release-binding-tenant').text(hold ? (overview.tenantId || '') : '');
        $('#hold-release-binding-subject').html(hold ? bindingTargetHtml(hold) : '');
        $('#hold-release-binding-hold').text(hold ? hold.holdId : '');
        $('#hold-release-binding-revision').text(hold ? hold.journalRevision : '');
        $('#hold-release-binding-command').text(hold ? releaseCommandId : '');
        $('#hold-release-binding-journal-revision').text(hold ? hold.journalRevision : '');
        $('#hold-release-binding-hash').text(hold ? (hold.journalEventHash || '') : '');
        $('#hold-release-binding-requester').html(hold
            ? esc(userLabel(overview.requesterRef)) + ' <code class="text-secondary small">'
                + esc(overview.requesterRef || '') + '</code>' : '');
        $('#hold-release-binding-starter').html(hold
            ? esc(userLabel(starter)) + ' <code class="text-secondary small">' + esc(starter) + '</code>' : '');
        $('#hold-release-starter-unknown').toggleClass('d-none', !hold || starter !== UNKNOWN_STARTER);
        var seq = ++reasonHashSeq;
        var code = $.trim($('#hold-release-reason-code').val());
        var ticket = $.trim($('#hold-release-ticket-ref').val());
        var text = $('#hold-release-reason-text').val();
        if (!hold || !code || !ticket || !$.trim(text)) {
            $('#hold-release-binding-reason').text(hold ? t('privacyHold.release.reasonHashPending') : '');
            renderTemplate(hold, null);
            return;
        }
        reasonHash(code, ticket, text).then(function (hash) {
            if (seq !== reasonHashSeq) {
                return;
            }
            $('#hold-release-binding-reason').text(hash || t('privacyHold.release.reasonHashUnavailable'));
            renderTemplate(hold, hash);
        }).catch(function () {
            if (seq === reasonHashSeq) {
                $('#hold-release-binding-reason').text(t('privacyHold.release.reasonHashUnavailable'));
                renderTemplate(hold, null);
            }
        });
    }

    function renderTemplate(hold, hash) {
        if (!hold) {
            $('#hold-release-template').val('');
            return;
        }
        var claim = {authorityId: '', keyId: '', issuedAt: '', expiresAt: '', signature: ''};
        var binding = {
            tenantId: overview.tenantId,
            subjectRef: partitionOf(hold),
            holdId: hold.holdId,
            expectedHoldRevision: hold.journalRevision,
            reasonHash: hash,
            commandId: releaseCommandId,
            expectedJournalRevision: hold.journalRevision,
            expectedJournalHash: hold.journalEventHash,
            requesterRef: overview.requesterRef,
            holdStarterRef: hold.holdStarterRef
        };
        $('#hold-release-template').val(JSON.stringify({binding: binding, issuer: claim, approver: $.extend({}, claim)},
            null, 2));
    }

    function postRelease(holdId, payload) {
        return new Promise(function (resolve, reject) {
            $.ajax({
                url: '/api/privacy/holds/' + encodeURIComponent(holdId) + '/release',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(payload),
                headers: SES.csrf.header(),
                success: function (res) {
                    if (res.code === 200) {
                        resolve(res.data);
                    } else {
                        reject(res.message || t('privacyHold.error.load'));
                    }
                },
                error: function (xhr) {
                    reject(errorMessage(xhr));
                }
            });
        });
    }

    function submitRelease(event) {
        event.preventDefault();
        var holdId = $('#hold-release-target').val();
        var base = {
            reasonCode: $.trim($('#hold-release-reason-code').val()),
            reasonText: $('#hold-release-reason-text').val(),
            ticketRef: $.trim($('#hold-release-ticket-ref').val())
        };
        if (!holdId || !base.reasonCode || !$.trim(base.reasonText) || !base.ticketRef) {
            SES.toast.error(t('privacyHold.validation.required'));
            return;
        }
        if (!validateReasonAndTicket('hold-release-')) {
            return;
        }
        var proof;
        try {
            proof = JSON.parse($('#hold-release-proof').val());
        } catch (e) {
            proof = null;
        }
        if (!proof || typeof proof !== 'object' || !proof.binding || !proof.issuer || !proof.approver) {
            SES.toast.error(t('privacyHold.validation.proof'));
            return;
        }
        var payload = $.extend({}, base, {binding: proof.binding, issuer: proof.issuer, approver: proof.approver});
        Swal.fire({
            title: t('privacyHold.release.confirm.title'),
            text: t('privacyHold.release.confirm.text'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('privacyHold.release.confirm.ok'),
            cancelButtonText: t('common.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) {
                return;
            }
            $('#hold-release-submit').prop('disabled', true);
            postRelease(holdId, payload).then(function (data) {
                SES.toast.success(t(data && data.replayed ? 'privacyHold.toast.releaseReplayed' : 'privacyHold.toast.released'));
                $('#privacy-hold-release-form')[0].reset();
            }).catch(function (message) {
                SES.toast.error(message);
            }).then(function () {
                load();
            });
        });
    }

    function renderNotes() {
        var related = (overview.relatedElements || []).map(function (pair) {
            return '<li class="text-break">' + esc(t(pair.noteKey)) + ' (' + elementHtml(pair.dataElementId)
                + ' / ' + elementHtml(pair.relatedDataElementId) + ')</li>';
        });
        $('#hold-related-list').html(related.join(''));
        var unclassified = (overview.unclassifiedElements || []).map(function (id) {
            return '<span class="me-3 d-inline-block">' + elementHtml(id) + '</span>';
        });
        $('#hold-unclassified-list').html(unclassified.length ? unclassified.join(' ')
            : '<span class="text-secondary">' + esc(t('privacyHold.unclassified.none')) + '</span>');
    }

    function toggleTargetFields() {
        var subject = $('#hold-target-type').val() === 'SUBJECT';
        $('.hold-subject-field').toggleClass('d-none', !subject);
        $('.hold-element-field').toggleClass('d-none', subject);
    }

    function collectChoices() {
        var choices = [];
        var complete = true;
        $('#hold-unattributable-body tr[data-element]').each(function () {
            var row = $(this);
            var value = row.find('input[type="radio"]:checked').val();
            if (!value) {
                complete = false;
                return;
            }
            choices.push({dataElementId: row.data('element'), choice: value, held: row.data('held') === 1});
        });
        return complete ? choices : null;
    }

    function postHold(payload) {
        return new Promise(function (resolve, reject) {
            $.ajax({
                url: '/api/privacy/holds',
                method: 'POST',
                contentType: 'application/json',
                data: JSON.stringify(payload),
                headers: SES.csrf.header(),
                success: function (res) {
                    if (res.code === 200) {
                        resolve(res.data);
                    } else {
                        reject(res.message || t('privacyHold.error.load'));
                    }
                },
                error: function (xhr) {
                    reject(errorMessage(xhr));
                }
            });
        });
    }

    function submit(event) {
        event.preventDefault();
        var targetType = $('#hold-target-type').val();
        var base = {
            reasonCode: $.trim($('#hold-reason-code').val()),
            reasonText: $('#hold-reason-text').val(),
            ticketRef: $.trim($('#hold-ticket-ref').val())
        };
        if (!targetType || !base.reasonCode || !$.trim(base.reasonText) || !base.ticketRef) {
            SES.toast.error(t('privacyHold.validation.required'));
            return;
        }
        if (!validateReasonAndTicket('hold-')) {
            return;
        }
        var request;
        var elementsToStart = [];
        if (targetType === 'SUBJECT') {
            var subjectId = $.trim($('#hold-subject-id').val());
            if (!fieldError('hold-subject-id', /^[1-9][0-9]{0,17}$/.test(subjectId)
                    ? '' : t('privacyHold.validation.subjectId'))) {
                return;
            }
            var choices = collectChoices();
            if (choices === null) {
                SES.toast.error(t('privacyHold.validation.choices'));
                return;
            }
            elementsToStart = choices.filter(function (c) {
                return c.choice === CHOICE_ADD && !c.held;
            }).map(function (c) {
                return c.dataElementId;
            });
            request = $.extend({}, base, {
                targetType: 'SUBJECT',
                subjectRef: $('#hold-subject-type').val() + ':' + subjectId,
                // 追加する DATA_ELEMENT hold は同じ要求で開始する（#394。server が全て検査してから開始する）
                startAdditionalDataElementHolds: elementsToStart.length > 0,
                acknowledgePurgeStop: elementsToStart.length > 0,
                unattributableChoices: choices.map(function (c) {
                    return {dataElementId: c.dataElementId, choice: c.choice};
                })
            });
        } else {
            if (!$('#hold-acknowledge').is(':checked')) {
                SES.toast.error(t('privacyHold.validation.acknowledge'));
                return;
            }
            request = $.extend({}, base, {
                targetType: 'DATA_ELEMENT',
                dataElementId: $('#hold-data-element').val(),
                acknowledgePurgeStop: true
            });
        }
        var stopped = targetType === 'DATA_ELEMENT' ? [request.dataElementId] : elementsToStart;
        var text = t('privacyHold.confirm.text');
        if (stopped.length > 0) {
            text += '\n' + t('privacyHold.confirm.elements', stopped.map(elementLabel).join(', '));
        }
        Swal.fire({
            title: t('privacyHold.confirm.title'),
            text: text,
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: t('privacyHold.confirm.ok'),
            cancelButtonText: t('common.cancel')
        }).then(function (result) {
            if (!result.isConfirmed) {
                return;
            }
            $('#hold-submit').prop('disabled', true);
            postHold(request).then(function () {
                SES.toast.success(t('privacyHold.toast.started'));
                $('#privacy-hold-form')[0].reset();
            }).catch(function (message) {
                SES.toast.error(message);
            }).then(function () {
                load();
            });
        });
    }

    // 理由の hash の正規形を test（src/test/resources/js/privacy-hold-release-hash-test.js）が test vector と照合する
    if (window.SES) {
        window.SES.privacyHoldRelease = {reasonHash: reasonHash};
    }

    $(function () {
        $('#hold-target-type').on('change', toggleTargetFields);
        $('#privacy-hold-form').on('submit', submit);
        $('#hold-release-target').on('change', function () {
            releaseCommandId = newCommandId();
            renderBinding();
        });
        $('#hold-release-reason-code, #hold-release-ticket-ref, #hold-release-reason-text').on('input', renderBinding);
        $('#privacy-hold-release-form').on('submit', submitRelease);
        $('#privacy-hold-reload').on('click', load);
        $('#hold-reason-code, #hold-ticket-ref, #hold-subject-id, #hold-release-reason-code, #hold-release-ticket-ref')
            .on('input', function () {
                fieldError(this.id, '');
            });
        load();
    });
})();
