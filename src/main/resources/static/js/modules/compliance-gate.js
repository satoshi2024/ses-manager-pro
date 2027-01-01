// 派遣コンプライアンス管理 gate（R23-P1-01 §5）
// capabilityはserver計算（/api/compliance-gate/capabilities）し、JS role判定をauthorizationに使わない。
$(document).ready(function () {
    loadCapabilities();
});

let gateCapabilities = {};

// 確認ダイアログに対象名を出すための表示名控え（#1743）。一覧・選択欄の読込時に埋める。
const gateMappingLabels = {};
const gateReviewerTypeLabels = {};

function gateRememberMappingLabels(rows) {
    (rows || []).forEach(function (r) {
        gateMappingLabels[r.id] = (r.mappingCode || '') + ' / ' + (r.mappingVersion || '');
    });
}

function gateMappingLabelFor(id) {
    const label = gateMappingLabels[id];
    if (label) return label;
    const $option = $('#policyMappingSelect option[value="' + id + '"], #activeMappingId option[value="' + id + '"]').first();
    return $option.length ? $option.text() : ('#' + id);
}

// 状態遷移は誤クリックの影響が大きいため、実行前に必ず確認する（#1743）
function gateConfirm(title, text, confirmText, onConfirm) {
    // 共通の確認ダイアログへ寄せ、テーマ・ボタン文言を全画面でそろえる
    SES.util.confirm(text, onConfirm, { title: title, confirmButtonText: confirmText });
}

// 業務エラー（400/403/409等）は応答の message に理由が入る。応答が無い時だけ通信エラーと出す。
function gateErrorMessage(xhr) {
    const message = xhr && xhr.responseJSON && xhr.responseJSON.message;
    return message || SES.i18n.t('js.common.error_network');
}

function gateAjaxError(xhr) {
    Toast.error(gateErrorMessage(xhr));
}

function localDateTimeString(d) {
    const dt = d || new Date();
    return SES.util.getLocalDateString(dt) + 'T'
        + String(dt.getHours()).padStart(2, '0') + ':'
        + String(dt.getMinutes()).padStart(2, '0') + ':'
        + String(dt.getSeconds()).padStart(2, '0');
}

function loadCapabilities() {
    // 再試行時も含め、取得中は読み込み中バッジに戻す（#1444）
    $('#gateCapabilityNote').html('<span class="badge bg-secondary">'
        + SES.escapeHtml(SES.i18n.t('compliance.gate.capabilityLoading')) + '</span>');
    $.ajax({
        url: '/api/compliance-gate/capabilities',
        method: 'GET',
        success: function (res) {
            if (res.code === 200 && res.data) {
                gateCapabilities = res.data;
                applyCapabilities();
                initGate();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_fetch'));
                showCapabilityLoadError();
            }
        },
        error: function (xhr) {
            gateAjaxError(xhr);
            showCapabilityLoadError();
        }
    });
}

// 権限取得の失敗をバッジ位置に残す（#1444）。トーストだけでは消えた後に
// 「権限情報読み込み中...」が残り続け、失敗したことが分からなくなる。
// 再試行は画面再読み込みではなく権限取得だけをやり直す。
function showCapabilityLoadError() {
    const $note = $('#gateCapabilityNote');
    $note.html('<span class="badge bg-danger" role="alert">'
        + SES.escapeHtml(SES.i18n.t('compliance.gate.capabilityLoadFailed')) + '</span>'
        + SES.listLoadError.buttonHtml());
    const button = $note.find('[data-ses-list-retry]')[0];
    if (button) button._sesRetry = loadCapabilities;
}

function applyCapabilities() {
    const $note = $('#gateCapabilityNote');
    $note.html(capabilityLabel());
    // server計算capabilityでUIを制御する（authorization自体はserverが強制）
    $('#btnCreateMapping').toggle(!!gateCapabilities.canManageMapping);
    $('#btnCreateReviewerType').toggle(!!gateCapabilities.canManageReviewerType);
    const canViewApprove = !!gateCapabilities.canApprove;
    const canManage = !!gateCapabilities.canManageMapping;
    const hidden = !(canViewApprove || canManage);
    if (hidden) {
        $('#tab-approval').hide();
    }
}

function capabilityLabel() {
    // 権限名は内部キーから表示名へ変換する（#674）。未知の権限はキーをそのまま出す。
    const labelKeys = {
        canManageMapping: 'compliance.gate.capability.canManageMapping',
        canManageReviewerType: 'compliance.gate.capability.canManageReviewerType',
        canManagePolicy: 'compliance.gate.capability.canManagePolicy',
        canManageAssignment: 'compliance.gate.capability.canManageAssignment',
        canApprove: 'compliance.gate.capability.canApprove',
        canManageExternalReview: 'compliance.gate.capability.canManageExternalReview',
        canVerify: 'compliance.gate.capability.canVerify',
        canManageActive: 'compliance.gate.capability.canManageActive',
        canViewEventHistory: 'compliance.gate.capability.canViewEventHistory'
    };
    const active = Object.entries(gateCapabilities).filter(function (e) { return e[1]; });
    const names = active.map(function (e) { return labelKeys[e[0]] ? SES.i18n.t(labelKeys[e[0]]) : e[0]; });
    const summaryText = names.length > 0
        ? SES.i18n.t('compliance.gate.capability.summary', [names.length])
        : SES.i18n.t('compliance.gate.capability.summaryNone', '付与権限: なし');
    const popoverHtml = names.length > 0
        ? '<div class="gate-capability-popover"><div class="small fw-bold mb-2">'
            + SES.escapeHtml(SES.i18n.t('compliance.gate.capability.popoverTitle', [names.length])) + '</div>'
            + '<div class="d-flex flex-wrap gap-1">'
            + names.map(function (n) { return '<span class="badge bg-info">' + SES.escapeHtml(n) + '</span>'; }).join('')
            + '</div></div>'
        : '';
    return '<details class="gate-capability-details">'
        + '<summary class="badge bg-info text-nowrap"><i class="bi bi-shield-check me-1" aria-hidden="true"></i>'
        + SES.escapeHtml(summaryText)
        + (names.length > 0 ? ' <i class="bi bi-chevron-down ms-1" aria-hidden="true"></i>' : '')
        + '</summary>' + popoverHtml + '</details>';
}

// 内部コードから表示名への変換（#674）。未知のコードはそのまま出す。
function gateCodeLabel(keys, code) {
    return keys[code] ? SES.i18n.t(keys[code]) : (code || '-');
}

function gateStatusLabel(status) {
    return gateCodeLabel({
        DRAFT: 'compliance.gate.status.draft',
        PROVISIONAL_REVIEWED: 'compliance.gate.status.provisionalReviewed',
        ACTIVE: 'compliance.gate.status.active',
        SUPERSEDED: 'compliance.gate.status.superseded',
        ARCHIVED: 'compliance.gate.status.archived'
    }, status);
}

function gateReviewActionLabel(action) {
    return gateCodeLabel({
        SUBMITTED: 'compliance.gate.history.actionSubmitted',
        APPROVED: 'compliance.gate.history.actionApproved',
        REJECTED: 'compliance.gate.history.actionRejected',
        REVOKED: 'compliance.gate.history.actionRevoked'
    }, action);
}

function gateVerificationKindLabel(kind) {
    return gateCodeLabel({
        IDENTITY: 'compliance.gate.verificationKind.identity',
        QUALIFICATION: 'compliance.gate.verificationKind.qualification',
        ACTIVE_STATUS: 'compliance.gate.verificationKind.activeStatus',
        REVIEW_AUTHORSHIP: 'compliance.gate.verificationKind.reviewAuthorship'
    }, kind);
}

function gateVerificationResultLabel(result) {
    return gateCodeLabel({
        VERIFIED: 'compliance.gate.verificationResult.verified',
        FAILED: 'compliance.gate.verificationResult.failed',
        INCONCLUSIVE: 'compliance.gate.verificationResult.inconclusive'
    }, result);
}

function initGate() {
    loadMappings();
    loadReviewerTypes();
    // tabs表示時に遅延読み込み
    // 他のタブの有効化で状態が変わるため、一覧は開くたびに読み直す
    $('#tab-mapping').on('shown.bs.tab', loadMappings);
    $('#tab-policy').on('shown.bs.tab', loadPolicyTab);
    $('#tab-assignment').on('shown.bs.tab', loadAssignmentTab);
    $('#tab-approval').on('shown.bs.tab', loadApprovalTab);
    $('#tab-external-review').on('shown.bs.tab', loadExternalReviewTab);
    $('#tab-verification').on('shown.bs.tab', loadVerificationTab);
    $('#tab-adoption').on('shown.bs.tab', loadAdoptionTab);
    $('#tab-active').on('shown.bs.tab', loadActiveTab);
    $('#tab-event-history').on('shown.bs.tab', loadEventHistoryTab);
}

// ===== Mapping =====

function loadMappings() {
    $.ajax({
        url: '/api/compliance-gate/mappings',
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                renderMappings(res.data || []);
            }
        },
        error: gateAjaxError
    });
}

function renderMappings(rows) {
    gateRememberMappingLabels(rows);
    const $body = $('#mappingTableBody');
    if (!rows.length) {
        $body.html(`<tr><td colspan="6" class="text-center text-muted py-4">${SES.i18n.t('compliance.gate.noData')}</td></tr>`);
        return;
    }
    let html = '';
    rows.forEach(function (r) {
        const effective = (r.effectiveFrom || '') + ' ~ ' + (r.effectiveTo || '∞');
        html += `<tr>
            <td>${SES.escapeHtml(r.mappingCode || '')}</td>
            <td>${SES.escapeHtml(r.mappingVersion || '')}</td>
            <td><span class="badge ${statusBadge(r.status)}">${SES.escapeHtml(gateStatusLabel(r.status))}</span></td>
            <td>${SES.escapeHtml(effective)}</td>
            <td><code class="small">${SES.escapeHtml((r.mappingHash || '').slice(0, 12))}…</code></td>
            <td class="text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                ${r.status === 'DRAFT' ? `<button class="btn btn-sm btn-outline-warning" onclick="transitionMapping(${r.id}, 'PROVISIONAL_REVIEWED')">${SES.escapeHtml(SES.i18n.t('compliance.gate.mapping.freeze', '凍結'))}</button>` : ''}
                ${gateCanPromote(r) ? `<button class="btn btn-sm btn-outline-success" onclick="promoteMapping(${r.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.mapping.promote', '昇格'))}</button>` : ''}
                ${r.futureSlot === 1 ? `<button class="btn btn-sm btn-outline-secondary" onclick="cancelReservation(${r.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.mapping.cancelReservation', '予約を取り消す'))}</button>` : ''}
                <button class="btn btn-sm btn-outline-info" onclick="openMappingHistory(${r.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.history.open', '履歴'))}</button>
            </div></td>
        </tr>`;
    });
    $body.html(html);
}

// 昇格できるのは、審査を終えて予約した次の版だけ
function gateCanPromote(mapping) {
    return mapping.status === 'PROVISIONAL_REVIEWED' && mapping.futureSlot === 1;
}

function statusBadge(status) {
    if (status === 'ACTIVE') return 'bg-success';
    if (status === 'PROVISIONAL_REVIEWED') return 'bg-warning text-dark';
    if (status === 'DRAFT') return 'bg-secondary';
    return 'bg-dark';
}

// 出典5行（公式資料）を集める。有効期間はマッピング本体と同じにする。
function collectMappingSources(effectiveFrom, effectiveTo) {
    return $('#mappingSources [data-source-code]').map(function () {
        const $row = $(this);
        return {
            sourceCode: $row.data('sourceCode'),
            sourceUrl: $row.find('.source-url').val().trim(),
            sourceVersion: $row.find('.source-version').val().trim(),
            confirmedOn: $row.find('.source-confirmed-on').val() || null,
            effectiveFrom: effectiveFrom,
            effectiveTo: effectiveTo
        };
    }).get();
}

function saveMapping() {
    const effectiveFrom = $('#mappingEffectiveFromInput').val() || null;
    const effectiveTo = $('#mappingEffectiveToInput').val() || null;
    const body = {
        mappingCode: $('#mappingCodeInput').val().trim(),
        mappingVersion: $('#mappingVersionInput').val().trim(),
        effectiveFrom: effectiveFrom,
        effectiveTo: effectiveTo,
        sources: collectMappingSources(effectiveFrom, effectiveTo)
    };
    if (!body.mappingCode || !body.mappingVersion || !body.effectiveFrom) {
        Toast.warning(SES.i18n.t('compliance.gate.requiredFields'));
        return;
    }
    const incomplete = body.sources.find(function (src) {
        return !src.sourceUrl || !src.sourceVersion || !src.confirmedOn;
    });
    if (incomplete) {
        const name = $(`#mappingSources [data-source-code="${incomplete.sourceCode}"] .source-name`).text();
        Toast.warning(SES.i18n.t('compliance.gate.source.incomplete', [name]));
        return;
    }
    $.ajax({
        url: '/api/compliance-gate/mappings',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(body),
        success: function (res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('mappingModal')).hide();
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadMappings();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

function transitionMapping(id, toStatus) {
    gateConfirm(
        SES.i18n.t('compliance.gate.confirm.freeze.title', '凍結しますか？'),
        SES.i18n.t('compliance.gate.confirm.freeze.text', [gateMappingLabelFor(id)],
            '「' + gateMappingLabelFor(id) + '」を凍結しますか？凍結後は編集できません。変更する場合は新しいバージョンを登録してください。'),
        SES.i18n.t('compliance.gate.mapping.freeze', '凍結'),
        function () { transitionMappingConfirmed(id, toStatus); });
}

function transitionMappingConfirmed(id, toStatus) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${id}/transition?toStatus=${toStatus}`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadMappings();
                if ($('#pane-policy').hasClass('active')) loadPolicyTab();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

function promoteMapping(id) {
    gateConfirm(
        SES.i18n.t('compliance.gate.confirm.promote.title', '昇格しますか？'),
        SES.i18n.t('compliance.gate.confirm.promote.text', [gateMappingLabelFor(id)],
            '「' + gateMappingLabelFor(id) + '」を有効版へ昇格しますか？今の有効なバージョンと入れ替わります。'),
        SES.i18n.t('compliance.gate.mapping.promote', '昇格'),
        function () { promoteMappingConfirmed(id); });
}

function promoteMappingConfirmed(id) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${id}/promote`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadMappings();
                loadPolicyTab();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

function cancelReservation(id) {
    gateConfirm(
        SES.i18n.t('compliance.gate.confirm.cancelReservation.title', '予約を取り消しますか？'),
        SES.i18n.t('compliance.gate.confirm.cancelReservation.text', [gateMappingLabelFor(id)],
            '「' + gateMappingLabelFor(id) + '」の次版予約を取り消しますか？'),
        SES.i18n.t('compliance.gate.mapping.cancelReservation', '予約を取り消す'),
        function () { cancelReservationConfirmed(id); });
}

function cancelReservationConfirmed(id) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${id}/cancel-reservation`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadMappings();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

// ===== Reviewer Type =====

function loadReviewerTypes() {
    $.ajax({
        url: '/api/compliance-gate/reviewer-types',
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                renderReviewerTypes(res.data || []);
            }
        },
        error: gateAjaxError
    });
}

function renderReviewerTypes(rows) {
    (rows || []).forEach(function (t) {
        gateReviewerTypeLabels[t.id] = (t.typeCode || '') + ' / ' + (t.displayName || '');
    });
    const $body = $('#reviewerTypeTableBody');
    if (!rows.length) {
        $body.html(`<tr><td colspan="6" class="text-center text-muted py-4">${SES.i18n.t('compliance.gate.noData')}</td></tr>`);
        return;
    }
    let html = '';
    rows.forEach(function (t) {
        html += `<tr>
            <td><code>${SES.escapeHtml(t.typeCode || '')}</code></td>
            <td>${SES.escapeHtml(t.displayName || '')}</td>
            <td>${SES.escapeHtml(t.credentialLabel || '')}</td>
            <td>${t.credentialRequired ? '<span class="badge bg-danger">' + SES.escapeHtml(SES.i18n.t('compliance.gate.common.required', '必須')) + '</span>' : '<span class="badge bg-secondary">' + SES.escapeHtml(SES.i18n.t('compliance.gate.common.optional', '任意')) + '</span>'}</td>
            <td>${t.enabled ? '<span class="badge bg-success">' + SES.escapeHtml(SES.i18n.t('compliance.gate.common.enabled', '有効')) + '</span>' : '<span class="badge bg-secondary">' + SES.escapeHtml(SES.i18n.t('compliance.gate.common.disabled', '無効')) + '</span>'}</td>
            <td class="text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                <button class="btn btn-sm btn-outline-secondary" onclick="toggleReviewerType(${t.id}, ${!t.enabled})">${t.enabled ? SES.escapeHtml(SES.i18n.t('compliance.gate.common.disable', '無効化')) : SES.escapeHtml(SES.i18n.t('compliance.gate.common.enable', '有効化'))}</button>
            </div></td>
        </tr>`;
    });
    $body.html(html);
}

function saveReviewerType() {
    const body = {
        typeCode: $('#reviewerTypeCodeInput').val().trim(),
        displayName: $('#reviewerTypeNameInput').val().trim(),
        description: $('#reviewerTypeDescriptionInput').val().trim() || null,
        credentialLabel: $('#reviewerTypeCredentialInput').val().trim(), // 列がNOT NULLのため、未入力でも空文字で送る
        credentialRequired: $('#reviewerTypeCredentialRequired').prop('checked')
    };
    if (!body.typeCode || !body.displayName || (body.credentialRequired && !body.credentialLabel)) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    gatePost('/api/compliance-gate/reviewer-types', body, function () {
        bootstrap.Modal.getInstance(document.getElementById('reviewerTypeModal')).hide();
        loadReviewerTypes();
    });
}

function toggleReviewerType(id, enabled) {
    const label = gateReviewerTypeLabels[id] || ('#' + id);
    // i18nキーは連結せず、有効化・無効化で分けて書く（静的検査で拾えるように）
    if (enabled) {
        gateConfirm(
            SES.i18n.t('compliance.gate.confirm.reviewerType.enable.title', '有効化しますか？'),
            SES.i18n.t('compliance.gate.confirm.reviewerType.enable.text', [label],
                '「' + label + '」を有効化しますか？'),
            SES.i18n.t('compliance.gate.common.enable', '有効化'),
            function () { toggleReviewerTypeConfirmed(id, enabled); });
    } else {
        gateConfirm(
            SES.i18n.t('compliance.gate.confirm.reviewerType.disable.title', '無効化しますか？'),
            SES.i18n.t('compliance.gate.confirm.reviewerType.disable.text', [label],
                '「' + label + '」を無効化しますか？無効化すると、審査要件グループへの追加や外部確認の提出に使えなくなります。'),
            SES.i18n.t('compliance.gate.common.disable', '無効化'),
            function () { toggleReviewerTypeConfirmed(id, enabled); });
    }
}

function toggleReviewerTypeConfirmed(id, enabled) {
    $.ajax({
        url: `/api/compliance-gate/reviewer-types/${id}/enabled?enabled=${enabled}`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadReviewerTypes();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

// ===== Policy（group/type/freeze操作・P0-1） =====

function loadPolicyTab() {
    $.ajax({
        url: '/api/compliance-gate/mappings',
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                const rows = res.data || [];
                gateRememberMappingLabels(rows);
                const $select = $('#policyMappingSelect');
                const prev = $select.val();
                $select.empty();
                rows.forEach(function (r) {
                    $select.append(`<option value="${r.id}">${SES.escapeHtml(r.mappingCode)} / ${SES.escapeHtml(r.mappingVersion)} (${SES.escapeHtml(gateStatusLabel(r.status))})</option>`);
                });
                if (rows.length) {
                    if (rows.some(function (r) { return String(r.id) === prev; })) $select.val(prev);
                    $select.trigger('change');
                } else {
                    $('#policyContent').html(`<p class="text-muted small">${SES.i18n.t('compliance.gate.noData')}</p>`);
                }
            }
        },
        error: gateAjaxError
    });
}

$('#policyMappingSelect').on('change', function () {
    const mappingId = $(this).val();
    if (!mappingId) return;
    $('#policyContent').html('<p class="text-muted small">' + SES.i18n.t('js.common.loading') + '</p>');
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}`,
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                const m = res.data;
                renderPolicy(mappingId, m);
            }
        },
        error: gateAjaxError
    });
});

function renderPolicy(mappingId, m) {
    const canManage = !!gateCapabilities.canManagePolicy;
    const isDraft = m.status === 'DRAFT';
    let html = `<div class="small text-light">
        <p><strong>${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.hash', '審査ポリシーハッシュ'))}: </strong> <code>${SES.escapeHtml((m.reviewPolicyHash || '').slice(0, 16))}…</code></p>
        <p><strong>${SES.escapeHtml(SES.i18n.t('compliance.gate.mapping.status', 'ステータス'))}: </strong> <span class="badge ${statusBadge(m.status)}">${SES.escapeHtml(gateStatusLabel(m.status))}</span></p>
        <div id="policyGroups" class="mt-2"></div>`;
    if (canManage && isDraft) {
        html += `<div class="mt-3 d-flex gap-2 flex-wrap">
            <input id="newGroupCode" maxlength="100" class="form-control form-control-sm bg-dark text-light" placeholder="${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.groupCode', 'グループコード'))}" style="max-width:180px">
            <input id="newGroupName" maxlength="200" class="form-control form-control-sm bg-dark text-light" placeholder="${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.displayName', '表示名'))}" style="max-width:180px">
            <button class="btn btn-sm btn-outline-primary" onclick="createPolicyGroup(${mappingId})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.addGroup', 'グループ追加'))}</button>
            <button class="btn btn-sm btn-outline-warning" onclick="freezeMapping(${mappingId})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.freezeProvisional', '仮レビューへ凍結'))}</button>
        </div>`;
    } else if (canManage && gateCanPromote(m)) {
        html += `<button class="btn btn-sm btn-outline-success mt-2" onclick="promoteMapping(${mappingId})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.promoteActive', '有効版へ昇格'))}</button>`;
    }
    html += `</div>`;
    $('#policyContent').html(html);
    loadPolicyGroups(mappingId);
}

function createPolicyGroup(mappingId) {
    const code = $('#newGroupCode').val().trim();
    const name = $('#newGroupName').val().trim();
    if (!code || !name) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/requirement-groups`,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ groupCode: code, displayName: name, minimumDistinctReviewers: 1 }),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadPolicyGroups(mappingId);
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

function loadPolicyGroups(mappingId) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/requirement-groups`,
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                renderPolicyGroups(mappingId, res.data || []);
            }
        },
        error: gateAjaxError
    });
}

function renderPolicyGroups(mappingId, groups) {
    const $box = $('#policyGroups');
    if (!groups.length) {
        $box.html('<p class="text-muted small">' + SES.i18n.t('compliance.gate.noData') + '</p>');
        return;
    }
    let html = '<h6 class="text-info mt-2">' + SES.escapeHtml(SES.i18n.t('compliance.gate.policy.requirementGroups', '審査要件グループ')) + '</h6>';
    groups.forEach(function (g) {
        html += `<div class="border rounded p-2 mb-2 bg-dark">
            <strong>${SES.escapeHtml(g.requirementGroupCode)}</strong> - ${SES.escapeHtml(g.displayName)}
            <span class="badge bg-secondary ms-2">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.minimumReviewers', [g.minimumDistinctReviewers]))}</span>
            <div class="mt-1" id="groupTypes-${g.id}">${groupTypesHtml(g)}</div>
            ${gateCapabilities.canManagePolicy ? `
            <div class="mt-1 d-flex gap-2">
                <select id="typeSelect-${g.id}" class="form-select form-select-sm bg-dark text-light" style="max-width:220px"></select>
                <button class="btn btn-sm btn-outline-primary text-nowrap" onclick="addPolicyType(${mappingId}, ${g.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.addType', '種別追加'))}</button>
            </div>` : ''}
        </div>`;
    });
    $box.html(html);
    // type選択肢を読み込む
    $.ajax({
        url: '/api/compliance-gate/reviewer-types',
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                (res.data || []).forEach(function (t) {
                    groups.forEach(function (g) {
                        $(`#typeSelect-${g.id}`).append(`<option value="${t.id}">${SES.escapeHtml(t.typeCode)} / ${SES.escapeHtml(t.displayName)}</option>`);
                    });
                });
            }
        },
        error: gateAjaxError
    });
}

// 種別は requirement-groups の応答（requirementTypes）に含まれる
function groupTypesHtml(group) {
    const types = group.requirementTypes || [];
    if (!types.length) {
        return '<span class="text-muted">' + SES.escapeHtml(SES.i18n.t('compliance.gate.policy.noTypes', '種別未設定（最低1種別が必要です）')) + '</span>';
    }
    return types.map(function (t) {
        const name = (t.reviewerTypeCodeSnapshot || '') + ' / ' + (t.reviewerTypeNameSnapshot || '');
        const suffix = t.credentialRequiredSnapshot === 1 ? SES.i18n.t('compliance.gate.policy.requiredSuffix', '・必須') : '';
        return `<span class="badge bg-secondary me-1 text-wrap">${SES.escapeHtml(name + suffix)}</span>`;
    }).join('');
}

function addPolicyType(mappingId, groupId) {
    const reviewerTypeId = $(`#typeSelect-${groupId}`).val();
    if (!reviewerTypeId) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    $.ajax({
        url: `/api/compliance-gate/requirement-groups/${groupId}/requirement-types`,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ reviewerTypeId: Number(reviewerTypeId) }),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadPolicyGroups(mappingId);
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

function freezeMapping(mappingId) {
    transitionMapping(mappingId, 'PROVISIONAL_REVIEWED');
}

// ===== 選択欄の共通処理（#517: 内部IDの手入力をやめ、名前・コード・版から選ぶ） =====

function gateSelectHtml(id, labelKey, labelFallback, width) {
    const label = SES.escapeHtml(SES.i18n.t(labelKey, labelFallback));
    // 親選択待ちの間は通信していないため「読み込み中...」ではなくプレースホルダーを出す（#1743）。
    // 実際に読み込む間だけ gateMarkSelectLoading が一時的に「読み込み中...」へ替える。
    return `<select id="${id}" class="form-select form-select-sm bg-dark text-light" style="max-width:${width || 260}px"`
        + ` aria-label="${label}" title="${label}"><option value="">${label}</option></select>`;
}

// 読込中だけ先頭を「読み込み中...」にして操作を止める。選択中の値は控えておき、
// gateFillSelect（成功）・gateClearSelectLoading（失敗）で戻す。
function gateMarkSelectLoading($select) {
    if (!$select || !$select.length || $select.attr('aria-busy') === 'true') return;
    let $first = $select.find('option[value=""]').first();
    if (!$first.length) {
        $first = $('<option>').val('');
        $select.prepend($first);
    }
    $select.data('gatePrevValue', $select.val() || '');
    $select.data('gatePlaceholder', $first.text());
    $first.text(SES.i18n.t('js.common.loading', '読み込み中...'));
    $select.val('');
    $select.prop('disabled', true).attr('aria-busy', 'true');
}

// 読込失敗時にプレースホルダーと選択中の値を戻して操作できるようにする
function gateClearSelectLoading($select) {
    if (!$select || !$select.length) return;
    const placeholder = $select.data('gatePlaceholder');
    if (placeholder !== undefined) {
        $select.find('option[value=""]').first().text(placeholder);
    }
    const prev = $select.data('gatePrevValue');
    if (prev && $select.find('option').filter(function () { return this.value === String(prev); }).length) {
        $select.val(String(prev));
    }
    $select.removeData('gatePrevValue').removeData('gatePlaceholder');
    $select.prop('disabled', false).removeAttr('aria-busy');
}

function gateInputHtml(id, placeholderKey, placeholderFallback, width, maxLength) {
    const ph = SES.escapeHtml(SES.i18n.t(placeholderKey, placeholderFallback));
    const max = maxLength ? ` maxlength="${maxLength}"` : '';
    return `<input id="${id}" class="form-control form-control-sm bg-dark text-light" placeholder="${ph}" aria-label="${ph}" style="max-width:${width || 140}px"${max}>`;
}

// 先頭に「〜を選択」の空選択肢を置き、items を label で並べる。再読込時は選択中の値を保つ。
function gateFillSelect($select, items, toOption, placeholderKey, placeholderFallback) {
    const prev = $select.val() || $select.data('gatePrevValue') || '';
    $select.removeData('gatePrevValue').removeData('gatePlaceholder');
    $select.prop('disabled', false).removeAttr('aria-busy');
    $select.empty().append($('<option>').val('').text(SES.i18n.t(placeholderKey, placeholderFallback)));
    (items || []).forEach(function (item) {
        const o = toOption(item);
        $select.append($('<option>').val(String(o.value)).text(o.label));
    });
    if (prev && $select.find('option').filter(function () { return this.value === String(prev); }).length) {
        $select.val(prev);
    }
}

// $loadingSelect を渡すと、失敗時にその選択欄の「読み込み中...」を戻す。
// 成功時は onRows 側の gateFillSelect が戻す（連続読込の間は表示を保つ）。
function gateGet(url, onRows, $loadingSelect) {
    $.ajax({
        url: url,
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                onRows(res.data || []);
            } else {
                gateClearSelectLoading($loadingSelect);
                Toast.error(res.message || SES.i18n.t('js.common.error_fetch'));
            }
        },
        error: function (xhr) {
            gateClearSelectLoading($loadingSelect);
            gateAjaxError(xhr);
        }
    });
}

// 登録系の共通処理。onSaved は res.data を受け取る。
function gatePost(url, body, onSaved) {
    $.ajax({
        url: url,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(body),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                onSaved(res.data);
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

function gateMappingLabel(r) {
    return (r.mappingCode || '') + ' / ' + (r.mappingVersion || '') + ' (' + gateStatusLabel(r.status) + ')';
}

function gateLoadMappingOptions($select, onLoaded) {
    gateMarkSelectLoading($select);
    gateGet('/api/compliance-gate/mappings', function (rows) {
        gateRememberMappingLabels(rows);
        gateFillSelect($select, rows, function (r) { return { value: r.id, label: gateMappingLabel(r) }; },
            'compliance.gate.select.mapping', 'マッピングを選択');
        if (onLoaded) onLoaded(rows);
    }, $select);
}

function gateLoadWorkplaceOptions($select) {
    gateMarkSelectLoading($select);
    gateGet('/api/compliance-gate/workplaces', function (rows) {
        gateFillSelect($select, rows, function (w) {
            const extra = [w.customerName, w.organizationUnit].filter(function (v) { return v; }).join(' / ');
            return { value: w.id, label: (w.name || ('#' + w.id)) + (extra ? '（' + extra + '）' : '') };
        }, 'compliance.gate.select.workplace', '就業場所を選択');
    }, $select);
}

const GATE_RESPONSIBLE_ROLE_KEYS = { '管理者': 'user.role.admin' };

// この画面を開いて内部承認まで進めるのは管理者だけなので、担当者の候補も有効な管理者に絞る
function gateLoadResponsibleUserOptions($select) {
    gateMarkSelectLoading($select);
    $.ajax({
        url: '/api/users',
        method: 'GET',
        data: { current: 1, size: 1000, status: 1, role: '管理者' },
        success: function (res) {
            const rows = (res.code === 200 && res.data && res.data.records) ? res.data.records : [];
            const eligible = rows.filter(function (u) { return GATE_RESPONSIBLE_ROLE_KEYS[u.role]; });
            gateFillSelect($select, eligible, function (u) {
                const role = SES.i18n.t(GATE_RESPONSIBLE_ROLE_KEYS[u.role], u.role);
                return { value: u.id, label: (u.realName || u.username) + '（' + u.username + '・' + role + '）' };
            }, 'compliance.gate.select.user', '担当者を選択');
        },
        error: function (xhr) {
            gateClearSelectLoading($select);
            gateAjaxError(xhr);
        }
    });
}

function gateLoadReviewerTypeOptions($select) {
    gateMarkSelectLoading($select);
    gateGet('/api/compliance-gate/reviewer-types', function (rows) {
        gateFillSelect($select, rows.filter(function (t) { return t.enabled; }), function (t) {
            return { value: t.id, label: (t.typeCode || '') + ' / ' + (t.displayName || '') };
        }, 'compliance.gate.select.reviewerType', '確認者種別を選択');
    }, $select);
}

// 根拠文書は「検索語 → 文書・版の選択」で指定し、値は documentId:versionId で持つ
function gateEvidencePickerHtml(prefix) {
    return gateInputHtml(prefix + 'EvQuery', 'compliance.gate.select.evidenceSearch', '根拠文書を検索（ファイル名）', 200)
        + gateSelectHtml(prefix + 'Evidence', 'compliance.gate.select.evidence', '根拠文書・版を選択', 340);
}

function gateBindEvidencePicker(prefix) {
    $('#' + prefix + 'EvQuery').on('change', function () { gateLoadEvidenceOptions(prefix); });
    gateLoadEvidenceOptions(prefix);
}

function gateLoadEvidenceOptions(prefix) {
    const q = ($('#' + prefix + 'EvQuery').val() || '').trim();
    const $select = $('#' + prefix + 'Evidence');
    gateMarkSelectLoading($select);
    gateGet('/api/compliance-gate/evidence-picker' + (q ? '?query=' + encodeURIComponent(q) : ''), function (rows) {
        gateFillSelect($('#' + prefix + 'Evidence'), rows, function (d) {
            const name = d.documentTitle || d.originalName || ('#' + d.documentId);
            const meta = [d.originalName && d.originalName !== name ? d.originalName : null,
                d.createdAt ? String(d.createdAt).substring(0, 10) : null,
                d.sha256 ? 'SHA-256 ' + String(d.sha256).slice(0, 8) : null].filter(function (v) { return v; }).join('・');
            return { value: d.documentId + ':' + d.versionId, label: name + (meta ? '（' + meta + '）' : '') };
        }, 'compliance.gate.select.evidence', '根拠文書・版を選択');
    }, $select);
}

function gateEvidenceValue(prefix) {
    const parts = String($('#' + prefix + 'Evidence').val() || '').split(':');
    return { documentId: Number(parts[0]) || 0, versionId: Number(parts[1]) || 0 };
}

// 内部承認で記録した承認イベントID（マッピング別）。有効設定タブで初期値にする
const gateLastApprovalByMapping = {};
let gatePendingHistoryMappingId = null;

// ===== Assignment（P0-1） =====

function assignmentDateTime(val) {
    return val ? String(val).replace('T', ' ').substring(0, 16) : '—';
}

function loadAssignmentTab() {
    const canManage = !!gateCapabilities.canManageAssignment;
    let html = `<div class="small text-light">`;
    if (canManage) {
        html += `<div class="d-flex gap-2 mb-3 flex-wrap">
            ${gateSelectHtml('assignWorkplaceId', 'compliance.gate.select.workplace', '就業場所を選択', 300)}
            ${gateSelectHtml('assignUserId', 'compliance.gate.select.user', '担当者を選択', 280)}
            <button class="btn btn-sm btn-outline-primary" onclick="createAssignment()">${SES.escapeHtml(SES.i18n.t('compliance.gate.assignment.assign', '指名'))}</button>
        </div>`;
    }
    html += `<div class="table-responsive"><table class="table table-dark table-hover table-sm"><thead><tr>
        <th>${SES.i18n.t('compliance.gate.assignment.id')}</th>
        <th>${SES.i18n.t('compliance.gate.assignment.workplace')}</th>
        <th>${SES.i18n.t('compliance.gate.assignment.user')}</th>
        <th>${SES.i18n.t('compliance.gate.mapping.effectiveFrom')}</th>
        <th>${SES.i18n.t('compliance.gate.mapping.effectiveTo')}</th>
        <th>${SES.i18n.t('compliance.gate.assignment.status')}</th><th></th></tr></thead>
        <tbody id="assignmentTableBody"><tr><td colspan="7" class="text-center text-muted py-3">${SES.i18n.t('js.common.loading')}</td></tr></tbody></table></div>
        </div>`;
    $('#assignmentContent').html(html);
    if (canManage) {
        gateLoadWorkplaceOptions($('#assignWorkplaceId'));
        gateLoadResponsibleUserOptions($('#assignUserId'));
    }
    $.ajax({
        url: '/api/compliance-gate/assignments',
        method: 'GET',
        success: function (res) {
            const rows = (res.code === 200 && res.data) ? res.data : [];
            if (!rows.length) {
                $('#assignmentTableBody').html(`<tr><td colspan="7" class="text-center text-muted py-3">${SES.escapeHtml(SES.i18n.t('compliance.gate.assignment.empty'))}</td></tr>`);
                return;
            }
            $('#assignmentTableBody').html(rows.map(function (a) {
                const workplace = a.workplaceName || ('#' + a.workplaceId);
                const user = a.userName || ('#' + a.userId);
                const status = a.active
                    ? `<span class="badge bg-success">${SES.escapeHtml(SES.i18n.t('compliance.gate.assignment.active'))}</span>`
                    : `<span class="badge bg-secondary">${SES.escapeHtml(SES.i18n.t('compliance.gate.assignment.ended'))}</span>`;
                const action = (a.active && canManage)
                    ? `<button class="btn btn-sm btn-outline-warning" onclick="endAssignment(${a.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.assignment.end'))}</button>`
                    : '';
                return `<tr><td>${a.id}</td><td>${SES.escapeHtml(workplace)}</td><td>${SES.escapeHtml(user)}</td>`
                    + `<td>${SES.escapeHtml(assignmentDateTime(a.effectiveFrom))}</td>`
                    + `<td>${SES.escapeHtml(assignmentDateTime(a.effectiveTo))}</td>`
                    + `<td>${status}</td><td class="text-end">${action}</td></tr>`;
            }).join(''));
        },
        error: gateAjaxError
    });
}

function endAssignment(assignmentId) {
    Swal.fire({
        title: SES.i18n.t('compliance.gate.assignment.end'),
        input: 'text',
        inputPlaceholder: SES.i18n.t('compliance.gate.assignment.endReason'),
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.btn.confirm'),
        inputValidator: function (value) {
            return value && value.trim() ? null : SES.i18n.t('compliance.gate.assignment.endReason');
        }
    }).then(function (result) {
        if (!result.isConfirmed) {
            return;
        }
        $.ajax({
            url: '/api/compliance-gate/assignments/' + assignmentId + '/end?reason='
                + encodeURIComponent(result.value.trim()),
            method: 'PUT',
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('js.common.saveSuccess'));
                    loadAssignmentTab();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.common.error_save'));
                }
            },
            error: gateAjaxError
        });
    });
}

function createAssignment() {
    const workplaceId = $('#assignWorkplaceId').val();
    const userId = $('#assignUserId').val();
    if (!workplaceId || !userId) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    $.ajax({
        url: '/api/compliance-gate/assignments',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ workplaceId: Number(workplaceId), userId: Number(userId), effectiveFrom: localDateTimeString() }),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadAssignmentTab();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

// ===== Internal Approval（P0-1） =====

function loadApprovalTab() {
    const canApprove = !!gateCapabilities.canApprove;
    let html = `<div class="small text-light">
        <h6 class="text-info">${SES.escapeHtml(SES.i18n.t('compliance.gate.approval.heading', '内部承認（仮レビュー済マッピング・担当者本人のみ承認可）'))}</h6>`;
    if (canApprove) {
        html += `<div class="d-flex gap-2 mb-3 flex-wrap">
            ${gateSelectHtml('apprMappingId', 'compliance.gate.select.mapping', 'マッピングを選択', 300)}
            ${gateSelectHtml('apprWorkplaceId', 'compliance.gate.select.workplace', '就業場所を選択', 300)}
            ${gateEvidencePickerHtml('appr')}
            ${gateInputHtml('apprReason', 'compliance.gate.approval.reason', '承認理由', 220)}
            <button class="btn btn-sm btn-outline-success" onclick="submitApproval()">${SES.escapeHtml(SES.i18n.t('compliance.gate.approval.approve', '承認'))}</button>
        </div>
        <div id="approvalResult" class="text-muted"></div>`;
    }
    html += `</div>`;
    $('#approvalContent').html(html);
    if (canApprove) {
        gateLoadMappingOptions($('#apprMappingId'));
        gateLoadWorkplaceOptions($('#apprWorkplaceId'));
        gateBindEvidencePicker('appr');
    }
}

function submitApproval() {
    const evidence = gateEvidenceValue('appr');
    const body = {
        mappingId: Number($('#apprMappingId').val()),
        workplaceId: Number($('#apprWorkplaceId').val()),
        reason: $('#apprReason').val().trim(),
        evidenceDocumentId: evidence.documentId,
        evidenceDocumentVersionId: evidence.versionId
    };
    if (!body.mappingId || !body.workplaceId || !body.reason || !body.evidenceDocumentId || !body.evidenceDocumentVersionId) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    $.ajax({
        url: '/api/compliance-gate/approvals',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(body),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                if (res.data && res.data.id) {
                    gateLastApprovalByMapping[body.mappingId] = res.data.id;
                    $('#approvalResult').text(SES.i18n.t('compliance.gate.approval.recorded', [res.data.id]));
                }
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

// ===== External Review（P0-1） =====

function loadExternalReviewTab() {
    let html = `<div class="small text-light">
        <h6 class="text-info">${SES.escapeHtml(SES.i18n.t('compliance.gate.external.heading', '外部レビュー（提出登録・有資格者本人の審査結果）'))}</h6>
        <div class="d-flex gap-2 mb-3 flex-wrap">
            ${gateSelectHtml('extMappingId', 'compliance.gate.select.mapping', 'マッピングを選択', 280)}
            ${gateSelectHtml('extGroupId', 'compliance.gate.select.group', '審査要件グループを選択', 240)}
            ${gateSelectHtml('extTypeId', 'compliance.gate.select.reviewerType', '確認者種別を選択', 240)}
            ${gateInputHtml('extName', 'compliance.gate.external.name', '氏名', 140, 200)}
            ${gateInputHtml('extOrg', 'compliance.gate.external.organization', '組織', 140, 255)}
            ${gateInputHtml('extCredential', 'compliance.gate.external.credential', '資格登録情報', 160)}
            <button class="btn btn-sm btn-outline-primary" onclick="submitExternalReview()">${SES.escapeHtml(SES.i18n.t('compliance.gate.external.submit', '提出登録'))}</button>
        </div>
        <div id="extReviewList" class="mt-2"></div>
        </div>`;
    $('#externalReviewContent').html(html);
    $('#extMappingId').on('change', function () { gateLoadGroupOptions($('#extGroupId'), $(this).val()); });
    gateLoadMappingOptions($('#extMappingId'), function () { $('#extMappingId').trigger('change'); });
    gateLoadReviewerTypeOptions($('#extTypeId'));
}

function gateLoadGroupOptions($select, mappingId) {
    if (!mappingId) {
        gateFillSelect($select, [], null, 'compliance.gate.select.group', '審査要件グループを選択');
        return;
    }
    gateMarkSelectLoading($select);
    gateGet(`/api/compliance-gate/mappings/${encodeURIComponent(mappingId)}/requirement-groups`, function (rows) {
        gateFillSelect($select, rows, function (g) {
            return { value: g.id, label: (g.requirementGroupCode || '') + ' - ' + (g.displayName || '') };
        }, 'compliance.gate.select.group', '審査要件グループを選択');
    }, $select);
}

function submitExternalReview() {
    const body = {
        mappingId: Number($('#extMappingId').val()),
        requirementGroupId: Number($('#extGroupId').val()),
        reviewerTypeId: Number($('#extTypeId').val()),
        reviewerName: $('#extName').val().trim(),
        organization: $('#extOrg').val().trim(),
        credentialRaw: $('#extCredential').val().trim()
    };
    if (!body.mappingId || !body.requirementGroupId || !body.reviewerTypeId || !body.reviewerName) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    $.ajax({
        url: '/api/compliance-gate/external-reviews',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(body),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                const r = res.data;
                $('#extReviewList').html(`<p class="text-muted">${SES.escapeHtml(SES.i18n.t('compliance.gate.external.submittedNote', [r.reviewChainId || '', r.id]))}</p>`);
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

// ===== 本人・資格・作成者確認（P0-1） =====

function loadVerificationTab() {
    const canVerify = !!gateCapabilities.canVerify;
    let html = `<div class="small text-light">
        <h6 class="text-info">${SES.escapeHtml(SES.i18n.t('compliance.gate.verification.heading', '本人性・資格有効性・レビュー作成者確認（本人性・作成者確認は必須）'))}</h6>`;
    if (canVerify) {
        html += `<div class="d-flex gap-2 mb-3 flex-wrap">
            ${gateSelectHtml('verMappingId', 'compliance.gate.select.mapping', 'マッピングを選択', 280)}
            ${gateSelectHtml('verSubmittedId', 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択', 320)}
            ${gateSelectHtml('verSubjectId', 'compliance.gate.select.subject', '確認対象者を選択', 260)}
            <button class="btn btn-sm btn-outline-info" onclick="openSubjectModal()">${SES.escapeHtml(SES.i18n.t('compliance.gate.subject.new', '確認対象者を登録'))}</button>
            ${gateSelectHtml('verTypeId', 'compliance.gate.select.reviewerType', '確認者種別を選択', 240)}
            <select id="verKind" class="form-select form-select-sm bg-dark text-light" style="max-width:200px">
                <option value="IDENTITY">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationKindOption.identity', '本人性確認'))}</option>
                <option value="QUALIFICATION">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationKindOption.qualification', '資格有効性確認'))}</option>
                <option value="ACTIVE_STATUS">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationKindOption.activeStatus', '業務状態確認'))}</option>
                <option value="REVIEW_AUTHORSHIP">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationKindOption.reviewAuthorship', '作成者確認'))}</option>
            </select>
            <select id="verResult" class="form-select form-select-sm bg-dark text-light" style="max-width:150px">
                <option value="VERIFIED">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationResult.verified', '確認済'))}</option>
                <option value="FAILED">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationResult.failed', '不合格'))}</option>
                <option value="INCONCLUSIVE">${SES.escapeHtml(SES.i18n.t('compliance.gate.verificationResult.inconclusive', '判定保留'))}</option>
            </select>
            ${gateInputHtml('verMethod', 'compliance.gate.verification.method', '確認手法コード（候補から選択可）', 200, 50)}
            ${gateInputHtml('verSource', 'compliance.gate.verification.source', '照会元コード（候補から選択可）', 200, 50)}
            ${gateInputHtml('verSourceName', 'compliance.gate.verification.sourceName', '照会元名称', 160, 200)}
            ${gateInputHtml('verRegId', 'compliance.gate.verification.registrationId', '登録識別子（任意）', 160)}
            ${gateEvidencePickerHtml('ver')}
            <button class="btn btn-sm btn-outline-primary" id="btnRecordVerification" onclick="submitVerification()">${SES.escapeHtml(SES.i18n.t('compliance.gate.verification.record', '記録'))}</button>
        </div>
        <p class="text-muted small">${SES.escapeHtml(SES.i18n.t('compliance.gate.verification.hint', '確認手法コードは、どう確かめたか（例 DOCUMENT_CHECK=書面で確認、OFFICIAL_REGISTRY_LOOKUP=公的登録を照会、IN_PERSON=対面で確認）。照会元コードは、どこへ照会したか（例 OFFICIAL_REGISTRY=公的登録、PROFESSIONAL_ASSOCIATION=資格団体の名簿、SUBJECT_DOCUMENT=本人が提出した書面）。候補から選ぶか、同じ意味のコードを入力してください。照会元名称には照会先の名前を入れます。'))}</p>`;
    }
    html += `<div id="verificationList" class="mt-2"></div></div>`;
    $('#verificationContent').html(html);
    if (canVerify) {
        bindVerificationPickers();
    }
}

// selectId を渡すと、読み込み後にその対象者を選んだ状態にする（登録直後）
function gateLoadSubjectOptions(selectId) {
    const $select = $('#verSubjectId');
    gateMarkSelectLoading($select);
    gateGet('/api/compliance-gate/subjects', function (rows) {
        gateFillSelect($select, rows, function (sub) {
            const extra = [sub.subjectCode, sub.organizationName].filter(function (v) { return v; }).join('・');
            return { value: sub.id, label: (sub.displayName || ('#' + sub.id)) + (extra ? '（' + extra + '）' : '') };
        }, 'compliance.gate.select.subject', '確認対象者を選択');
        if (selectId) {
            $select.val(String(selectId));
        }
    }, $select);
}

function openSubjectModal() {
    document.getElementById('subjectForm').reset();
    new bootstrap.Modal(document.getElementById('subjectModal')).show();
}

function saveSubject() {
    const body = {
        subjectCode: $('#subjectCodeInput').val().trim(),
        displayName: $('#subjectNameInput').val().trim(),
        organizationName: $('#subjectOrganizationInput').val().trim()
    };
    if (!body.subjectCode || !body.displayName || !body.organizationName) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    gatePost('/api/compliance-gate/subjects', body, function (subject) {
        bootstrap.Modal.getInstance(document.getElementById('subjectModal')).hide();
        gateLoadSubjectOptions(subject && subject.id);
    });
}

function gateSubmittedReviewLabel(r) {
    const when = r.reviewedAt ? String(r.reviewedAt).replace('T', ' ').substring(0, 16) : '';
    return '#' + r.id + ' ' + (r.reviewerTypeNameSnapshot || r.reviewerTypeCodeSnapshot || '')
        + ' / ' + (r.reviewerNameSnapshot || '') + (when ? '（' + when + '）' : '');
}

// 作成者確認で送る対象（マッピング・外部確認）の値を、選択中の行から取るために保持する
let gateVerificationMappings = [];
let gateVerificationReviews = [];

function bindVerificationPickers() {
    gateVerificationMappings = [];
    gateVerificationReviews = [];
    $('#verMappingId').on('change', function () {
        const mappingId = $(this).val();
        if (!mappingId) {
            gateVerificationReviews = [];
            gateFillSelect($('#verSubmittedId'), [], null, 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択');
            return;
        }
        gateMarkSelectLoading($('#verSubmittedId'));
        gateGet(`/api/compliance-gate/mappings/${encodeURIComponent(mappingId)}/external-reviews`, function (rows) {
            gateVerificationReviews = rows;
            gateFillSelect($('#verSubmittedId'), rows, function (r) {
                return { value: r.id, label: gateSubmittedReviewLabel(r) };
            }, 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択');
        }, $('#verSubmittedId'));
    });
    // 提出レビューを選んだら、その確認者種別を初期値にする
    $('#verSubmittedId').on('change', function () {
        const id = Number($(this).val());
        const row = gateVerificationReviews.find(function (r) { return r.id === id; });
        if (row && row.reviewerTypeId) {
            $('#verTypeId').val(String(row.reviewerTypeId));
        }
    });
    gateLoadMappingOptions($('#verMappingId'), function (rows) {
        gateVerificationMappings = rows;
        $('#verMappingId').trigger('change');
    });
    gateLoadSubjectOptions();
    gateLoadReviewerTypeOptions($('#verTypeId'));
    // 手法・照会元はマスタの候補から選べるようにする（マスタ未登録でも従来どおり入力できる）
    gateGet('/api/compliance-gate/verification-methods', function (rows) {
        SES.autocomplete.attach(document.getElementById('verMethod'), {
            items: rows.filter(function (m) { return m.enabled !== 0; })
                .map(function (m) { return { value: m.methodCode, label: m.methodName || '' }; })
        });
    });
    let sources = [];
    gateGet('/api/compliance-gate/verification-sources', function (rows) {
        sources = rows.filter(function (src) { return src.enabled !== 0; });
        SES.autocomplete.attach(document.getElementById('verSource'), {
            items: sources.map(function (src) { return { value: src.sourceCode, label: src.sourceName || '' }; })
        });
    });
    // 照会元コードがマスタにあれば名称を補完する
    $('#verSource').on('change blur', function () {
        const code = ($(this).val() || '').trim();
        const hit = sources.find(function (src) { return src.sourceCode === code; });
        if (hit && !($('#verSourceName').val() || '').trim()) {
            $('#verSourceName').val(hit.sourceName || '');
        }
    });
    gateBindEvidencePicker('ver');
}

// 対象の紐付けは作成者確認だけで送る。他の種別で値を入れるとDBのトリガーが登録を拒否する。
function gateAuthorshipBinding(kind) {
    const mapping = kind === 'REVIEW_AUTHORSHIP'
        ? gateVerificationMappings.find(function (m) { return m.id === Number($('#verMappingId').val()); }) : null;
    const review = kind === 'REVIEW_AUTHORSHIP'
        ? gateVerificationReviews.find(function (r) { return r.id === Number($('#verSubmittedId').val()); }) : null;
    return {
        reviewPolicyVersion: mapping ? mapping.mappingVersion : null,
        reviewPolicyHash: mapping ? mapping.reviewPolicyHash : null,
        mappingId: mapping ? mapping.id : null,
        mappingVersion: mapping ? mapping.mappingVersion : null,
        mappingHash: mapping ? mapping.mappingHash : null,
        externalReviewEventId: review ? review.id : null,
        externalReviewChainId: review ? review.reviewChainId : null
    };
}

function submitVerification() {
    const kind = $('#verKind').val();
    const body = {
        submittedReviewEventId: Number($('#verSubmittedId').val()),
        reviewerSubjectId: Number($('#verSubjectId').val()),
        reviewerTypeId: Number($('#verTypeId').val()),
        verificationKind: kind,
        result: $('#verResult').val(),
        methodCode: $('#verMethod').val().trim(),
        authoritySourceCode: $('#verSource').val().trim(),
        authoritySourceName: $('#verSourceName').val().trim(),
        officialUrlReference: '',
        registrationIdentifier: $('#verRegId').val().trim() || null,
        checkedAt: localDateTimeString(),
        sourceDataAsOf: localDateTimeString(),
        maxAgeDays: 365,
        validUntil: null,
        evidenceDocumentId: gateEvidenceValue('ver').documentId,
        evidenceDocumentVersionId: gateEvidenceValue('ver').versionId,
        ...gateAuthorshipBinding(kind),
        idempotencyKey: 'UI-VERIFY-' + Date.now()
    };
    const missingFields = [
        [!$('#verMappingId').val(), 'mapping', 'マッピング'],
        [!body.submittedReviewEventId, 'submittedReview', '提出済みの外部確認'],
        [!body.reviewerSubjectId, 'subject', '確認対象者'],
        [!body.reviewerTypeId, 'reviewerType', '確認者種別'],
        [!body.methodCode, 'method', '確認手法コード'],
        [!body.authoritySourceCode, 'source', '照会元コード'],
        [!body.evidenceDocumentId || !body.evidenceDocumentVersionId, 'evidence', '根拠文書']
    ].filter(function (field) { return field[0]; }).map(function (field) {
        return SES.i18n.t('compliance.gate.verification.field.' + field[1], field[2]);
    });
    if (missingFields.length) {
        Toast.warning(SES.i18n.t('compliance.gate.verification.missingFields',
            [missingFields.join('、')], '必須項目が足りません: ' + missingFields.join('、')));
        return;
    }
    // 送信中の2度押しで同じ記録が2件できないようにする
    const $button = $('#btnRecordVerification').prop('disabled', true);
    $.ajax({
        url: '/api/compliance-gate/verifications',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(body),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError,
        complete: function () {
            $button.prop('disabled', false);
        }
    });
}

// ===== 外部確認の採用 =====

const GATE_ADOPTION_KINDS = [
    { kind: 'IDENTITY', field: 'identityVerificationEventId' },
    { kind: 'REVIEW_AUTHORSHIP', field: 'authorshipVerificationEventId' },
    { kind: 'QUALIFICATION', field: 'qualificationVerificationEventId' },
    { kind: 'ACTIVE_STATUS', field: 'activeStatusVerificationEventId' }
];
let gateAdoptionReviews = [];
let gateAdoptionGroups = [];

function loadAdoptionTab() {
    const canManage = !!gateCapabilities.canManageExternalReview;
    let html = `<div class="small text-light">
        <h6 class="text-info">${SES.escapeHtml(SES.i18n.t('compliance.gate.adoption.heading', '外部確認の採用（確認済みの記録と根拠文書を選んで採用します）'))}</h6>`;
    if (canManage) {
        html += `<div class="d-flex gap-2 mb-3 flex-wrap">
            ${gateSelectHtml('adoptMappingId', 'compliance.gate.select.mapping', 'マッピングを選択', 300)}
            ${gateSelectHtml('adoptReviewId', 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択', 340)}
        </div>
        <div id="adoptionDetail"></div>`;
    }
    $('#adoptionContent').html(html + '</div>');
    if (!canManage) {
        return;
    }
    $('#adoptMappingId').on('change', loadAdoptionReviews);
    $('#adoptReviewId').on('change', loadAdoptionDetail);
    gateLoadMappingOptions($('#adoptMappingId'), loadAdoptionReviews);
}

function loadAdoptionReviews() {
    const mappingId = $('#adoptMappingId').val();
    gateAdoptionReviews = [];
    gateAdoptionGroups = [];
    $('#adoptReviewId').val('');
    $('#adoptionDetail').empty();
    gateFillSelect($('#adoptReviewId'), [], null, 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択');
    if (!mappingId) {
        return;
    }
    const url = `/api/compliance-gate/mappings/${encodeURIComponent(mappingId)}`;
    gateMarkSelectLoading($('#adoptReviewId'));
    gateGet(url + '/requirement-groups', function (groups) {
        if ($('#adoptMappingId').val() !== mappingId) {
            return;
        }
        gateAdoptionGroups = groups;
        gateGet(url + '/external-reviews', function (rows) {
            if ($('#adoptMappingId').val() !== mappingId) {
                return;
            }
            gateAdoptionReviews = rows.filter(function (r) { return r.action === 'SUBMITTED'; });
            gateFillSelect($('#adoptReviewId'), gateAdoptionReviews, function (r) {
                return { value: r.id, label: gateSubmittedReviewLabel(r) };
            }, 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択');
        }, $('#adoptReviewId'));
    }, $('#adoptReviewId'));
}

function loadAdoptionDetail() {
    const reviewId = $('#adoptReviewId').val();
    $('#adoptionDetail').empty();
    if (!reviewId) {
        return;
    }
    const url = `/api/compliance-gate/submitted-reviews/${encodeURIComponent(reviewId)}`;
    gateGet(url + '/adoptions', function (adoptions) {
        gateGet(url + '/verifications', function (verifications) {
            if ($('#adoptReviewId').val() === reviewId) {
                renderAdoptionDetail(Number(reviewId), adoptions, verifications);
            }
        });
    });
}

// 採用に使えるのは「確認済」で、取り消されていない記録だけ
function gateUsableVerifications(rows) {
    const revoked = rows.map(function (v) { return v.revokedVerificationEventId; });
    return rows.filter(function (v) { return v.result === 'VERIFIED' && !revoked.includes(v.id); });
}

// 資格の確認が必要かは、凍結した審査ポリシーの種別で決まる
function gateReviewRequiresCredential(review) {
    return gateAdoptionGroups.some(function (g) {
        return g.id === review.requirementGroupId && (g.requirementTypes || []).some(function (t) {
            return t.reviewerTypeId === review.reviewerTypeId && t.credentialRequiredSnapshot === 1;
        });
    });
}

function renderAdoptionDetail(reviewId, adoptions, verifications) {
    const latest = adoptions.length ? adoptions[adoptions.length - 1] : null;
    const state = latest ? ({ APPROVED: 'approved', REJECTED: 'rejected', REVOKED: 'revoked' })[latest.action] : 'none';
    const when = latest && latest.adoptedAt ? ' ' + String(latest.adoptedAt).replace('T', ' ').substring(0, 16) : '';
    let html = `<p><span class="badge ${state === 'approved' ? 'bg-success' : 'bg-secondary'}" id="adoptionState">${SES.escapeHtml(SES.i18n.t('compliance.gate.adoption.state.' + state) + when)}</span></p>`;
    const button = `<button class="btn btn-sm btn-outline-success" id="btnAdopt"${latest ? ' disabled' : ''} onclick="submitAdoption(${reviewId})">${SES.escapeHtml(SES.i18n.t('compliance.gate.adoption.submit', '採用'))}</button>`;
    if (latest) {
        $('#adoptionDetail').html(html + button);
        return;
    }
    const review = gateAdoptionReviews.find(function (r) { return r.id === reviewId; });
    const usable = gateUsableVerifications(verifications);
    const credentialRequired = gateReviewRequiresCredential(review);
    const shown = GATE_ADOPTION_KINDS.map(function (k) {
        return {
            kind: k.kind,
            rows: usable.filter(function (v) { return v.verificationKind === k.kind; }),
            required: k.kind === 'IDENTITY' || k.kind === 'REVIEW_AUTHORSHIP' || credentialRequired
        };
    }).filter(function (k) {
        // 任意の種別でも、記録があれば一緒に採用できるようにする
        return k.required || k.rows.length;
    });
    html += '<div class="d-flex gap-2 mb-3 flex-wrap">';
    shown.forEach(function (k) {
        const label = SES.escapeHtml(SES.i18n.t('compliance.gate.adoption.selectVerification', [gateVerificationKindLabel(k.kind)]));
        html += `<select id="adopt-${k.kind}" data-required="${k.required}" class="form-select form-select-sm bg-dark text-light" style="max-width:340px" aria-label="${label}" title="${label}">
            <option value="">${label}</option>${k.rows.map(function (v) {
                const checked = v.checkedAt ? String(v.checkedAt).replace('T', ' ').substring(0, 16) : '';
                const text = [gateVerificationKindLabel(k.kind) + ' #' + v.id, checked, v.authoritySourceName].filter(function (x) { return x; }).join(' ');
                return `<option value="${v.id}">${SES.escapeHtml(text)}</option>`;
            }).join('')}</select>`;
    });
    html += gateEvidencePickerHtml('adopt') + button + '</div>';
    html += shown.filter(function (k) { return k.required && !k.rows.length; }).map(function (k) {
        return '<p class="text-warning mb-1">' + SES.escapeHtml(SES.i18n.t('compliance.gate.adoption.noVerification', [gateVerificationKindLabel(k.kind)])) + '</p>';
    }).join('');
    $('#adoptionDetail').html(html);
    // 候補が1件だけなら選んだ状態にする
    shown.forEach(function (k) {
        if (k.rows.length === 1) {
            $('#adopt-' + k.kind).val(String(k.rows[0].id));
        }
    });
    gateBindEvidencePicker('adopt');
}

function submitAdoption(reviewId) {
    const evidence = gateEvidenceValue('adopt');
    const body = {
        evidenceDocumentId: evidence.documentId,
        evidenceDocumentVersionId: evidence.versionId,
        idempotencyKey: 'UI-ADOPT-' + reviewId + '-' + Date.now()
    };
    let missing = !evidence.documentId || !evidence.versionId;
    GATE_ADOPTION_KINDS.forEach(function (k) {
        const $select = $('#adopt-' + k.kind);
        body[k.field] = Number($select.val()) || null;
        missing = missing || ($select.data('required') === true && !body[k.field]);
    });
    if (missing) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    gatePost(`/api/compliance-gate/submitted-reviews/${reviewId}/adoptions/approve`, body, loadAdoptionDetail);
}

// 承認イベントの候補（#517）。現在値・直前の承認は候補読込の成否によらず選択肢として残す。
function gateLoadApprovalEventOptions(mappingId, remembered) {
    const $select = $('#activeApprovalId');
    const current = remembered ? String(remembered) : $select.val();
    if (current && !$select.find('option').filter(function () { return this.value === String(current); }).length) {
        $select.append($('<option>').val(String(current)).text('#' + current));
    }
    if (current) {
        $select.val(String(current));
    }
    if (!mappingId) {
        // 親（マッピング）未選択の間は通信せず、プレースホルダーのままにする（#1743）
        gateFillSelect($select, [], null, 'compliance.gate.select.approvalEvent', '承認イベントを選択');
        return;
    }
    gateMarkSelectLoading($select);
    // 読込失敗時は gateGet がプレースホルダーと現在値を戻すため、現在値は消えない。
    gateGet(`/api/compliance-gate/mappings/${mappingId}/approval-events`, function (rows) {
        if (String($('#activeMappingId').val() || '') !== String(mappingId)) {
            return;
        }
        gateFillSelect($select, rows, function (e) {
            const when = e.occurredAt ? String(e.occurredAt).replace('T', ' ').substring(0, 16) : '';
            const who = e.actorDisplayName || '';
            return { value: e.id, label: '#' + e.id + (when ? ' ' + when : '') + (who ? ' ' + who : '') };
        }, 'compliance.gate.select.approvalEvent', '承認イベントを選択');
        if (current) {
            // 候補に無い現在値・直前の承認も選択肢として残す（#517）
            if (!$select.find('option').filter(function () { return this.value === String(current); }).length) {
                $select.append($('<option>').val(String(current)).text('#' + current));
            }
            $select.val(String(current));
        }
    }, $select);
}

// ===== ACTIVE（P0-1） =====

function loadActiveTab() {
    const canManage = !!gateCapabilities.canManageActive;
    let html = `<div class="small text-light">
        <h6 class="text-info">${SES.escapeHtml(SES.i18n.t('compliance.gate.active.heading', '有効化（承認・本人確認の全条件成立後・承認ID必須）'))}</h6>`;
    if (canManage) {
        html += `<div class="d-flex gap-2 mb-1 flex-wrap">
            ${gateSelectHtml('activeMappingId', 'compliance.gate.select.mapping', 'マッピングを選択', 300)}
            ${gateSelectHtml('activeApprovalId', 'compliance.gate.select.approvalEvent', '承認イベントを選択', 340)}
            <button class="btn btn-sm btn-outline-success" onclick="activateMapping()">${SES.escapeHtml(SES.i18n.t('compliance.gate.active.activate', '有効化'))}</button>
        </div>
        <p class="text-muted small mb-3">${SES.escapeHtml(SES.i18n.t('compliance.gate.active.approvalIdHint', '内部承認タブで承認した場合は、そのマッピングの承認イベントIDが自動で入ります。'))}</p>`;
    }
    html += `<p class="text-muted">${SES.escapeHtml(SES.i18n.t('compliance.gate.active.condition', '有効化条件: 承認済の採用記録があり、未取消かつ審査ポリシー内の検証項目がすべて確認済で根拠文書が一致していること。'))}</p></div>`;
    $('#activeContent').html(html);
    if (canManage) {
        $('#activeMappingId').on('change', function () {
            const remembered = gateLastApprovalByMapping[Number($(this).val())];
            gateLoadApprovalEventOptions($(this).val(), remembered);
        });
        gateLoadMappingOptions($('#activeMappingId'), function () {
            const mappingId = $('#activeMappingId').val();
            if (mappingId) {
                gateLoadApprovalEventOptions(mappingId, gateLastApprovalByMapping[Number(mappingId)]);
            }
        });
    }
}

function activateMapping() {
    const mappingId = $('#activeMappingId').val();
    const approvalId = ($('#activeApprovalId').val() || '').trim();
    if (!mappingId || !/^[0-9]+$/.test(approvalId)) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    gateConfirm(
        SES.i18n.t('compliance.gate.confirm.activate.title', '有効化しますか？'),
        SES.i18n.t('compliance.gate.confirm.activate.text', [gateMappingLabelFor(mappingId)],
            '「' + gateMappingLabelFor(mappingId) + '」を有効化しますか？有効な版が既にある場合は、次のバージョンとして予約されます。'),
        SES.i18n.t('compliance.gate.active.activate', '有効化'),
        function () { activateMappingConfirmed(mappingId, approvalId); });
}

function activateMappingConfirmed(mappingId, approvalId) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/transition?toStatus=ACTIVE&approvalEventId=${approvalId}`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                // 有効な版が既にある時は、次の版としての予約だけで終わる
                if (res.data && res.data.status !== 'ACTIVE') {
                    Toast.info(SES.i18n.t('compliance.gate.active.reserved'));
                } else {
                    Toast.success(SES.i18n.t('js.common.saveSuccess'));
                }
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: gateAjaxError
    });
}

// ===== Event History（P0-1） =====

function loadEventHistoryTab() {
    let html = `<div class="small text-light">
        <h6 class="text-info">${SES.escapeHtml(SES.i18n.t('compliance.gate.history.title', 'イベント履歴'))}</h6>
        <div class="d-flex gap-2 mb-3">
            ${gateSelectHtml('historyMappingId', 'compliance.gate.select.mapping', 'マッピングを選択', 320)}
        </div>
        <div id="historyList" class="mt-2"><p class="text-muted">${SES.escapeHtml(SES.i18n.t('compliance.gate.history.selectHint', 'マッピングを選択すると履歴を表示します'))}</p></div>
        </div>`;
    $('#eventHistoryContent').html(html);
    $('#historyMappingId').on('change', function () {
        if ($(this).val()) {
            loadHistory();
        }
    });
    gateLoadMappingOptions($('#historyMappingId'), function () {
        if (gatePendingHistoryMappingId != null) {
            $('#historyMappingId').val(String(gatePendingHistoryMappingId)).trigger('change');
            gatePendingHistoryMappingId = null;
        }
    });
}

// マッピング一覧の行から、その版のイベント履歴を開く
function openMappingHistory(mappingId) {
    gatePendingHistoryMappingId = mappingId;
    const tab = document.getElementById('tab-event-history');
    if (tab) {
        bootstrap.Tab.getOrCreateInstance(tab).show();
    }
}

// イベント履歴（#1085）。凍結・担当割当・外部確認・確認・採用・内部承認・
// 有効化を、サーバがまとめた時系列で1つの表に出す。人と対象者は表示名。
function gateHistoryCategoryLabel(category) {
    return gateCodeLabel({
        status: 'compliance.gate.history.category.status',
        assignment: 'compliance.gate.history.category.assignment',
        externalReview: 'compliance.gate.history.category.externalReview',
        verification: 'compliance.gate.history.category.verification',
        adoption: 'compliance.gate.history.category.adoption',
        approval: 'compliance.gate.history.category.approval'
    }, category);
}

function gateHistoryActionLabel(event) {
    if (event.category === 'status') {
        return gateStatusLabel(event.action);
    }
    if (event.category === 'verification') {
        return gateVerificationResultLabel(event.action);
    }
    if (event.category === 'assignment') {
        return gateCodeLabel({
            ASSIGNED: 'compliance.gate.history.actionAssigned',
            ENDED: 'compliance.gate.history.actionEnded'
        }, event.action);
    }
    if (event.category === 'approval') {
        return gateCodeLabel({
            APPROVE: 'compliance.gate.history.actionApproved',
            REJECT: 'compliance.gate.history.actionRejected',
            REVOKE: 'compliance.gate.history.actionRevoked'
        }, event.action);
    }
    return gateReviewActionLabel(event.action);
}

function gateHistoryDetailLabel(event) {
    // 確認の内容は「種別 / 対象者 / 照会元」。種別だけ表示名へ直す。
    if (event.category === 'verification' && event.detail) {
        const parts = event.detail.split(' / ');
        parts[0] = gateVerificationKindLabel(parts[0]);
        return parts.join(' / ');
    }
    if (event.category === 'status' && event.detail) {
        return event.detail.split(' / ').map(gateStatusLabel).join(' → ');
    }
    return event.detail || '';
}

function loadHistory() {
    const mappingId = $('#historyMappingId').val();
    if (!mappingId) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    const $box = $('#historyList');
    $box.html('<p class="text-muted">' + SES.i18n.t('js.common.loading') + '</p>');
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/history`,
        method: 'GET',
        success: function (res) {
            if (res.code !== 200) {
                $box.html('<p class="text-muted">' + SES.escapeHtml(res.message || '') + '</p>');
                return;
            }
            const rows = res.data || [];
            if (!rows.length) {
                $box.html('<p class="text-muted">'
                    + SES.escapeHtml(SES.i18n.t('compliance.gate.common.none', 'なし')) + '</p>');
                return;
            }
            const head = ['occurredAt', 'category', 'action', 'actor', 'detail'].map(function (key) {
                const fallbacks = {
                    occurredAt: '日時', category: '区分', action: '操作',
                    actor: '実行者', detail: '内容'
                };
                return '<th>' + SES.escapeHtml(
                    SES.i18n.t('compliance.gate.history.' + key, fallbacks[key])) + '</th>';
            }).join('');
            $box.html('<div class="table-responsive"><table class="table table-dark table-sm"><thead><tr>'
                + head + '</tr></thead><tbody>'
                + rows.map(function (event) {
                    const when = event.occurredAt
                        ? String(event.occurredAt).replace('T', ' ').substring(0, 16) : '';
                    return '<tr><td>' + SES.escapeHtml(when) + '</td>'
                        + '<td>' + SES.escapeHtml(gateHistoryCategoryLabel(event.category)) + '</td>'
                        + '<td>' + SES.escapeHtml(gateHistoryActionLabel(event)) + '</td>'
                        + '<td>' + SES.escapeHtml(event.actorDisplayName || '') + '</td>'
                        + '<td>' + SES.escapeHtml(gateHistoryDetailLabel(event)) + '</td></tr>';
                }).join('')
                + '</tbody></table></div>');
        },
        error: function (xhr) {
            $box.html('<p class="text-muted">' + SES.escapeHtml(gateErrorMessage(xhr)) + '</p>');
        }
    });
}

$('#btnCreateMapping').on('click', function () {
    // コードは固定。出典のURLと版は既定値へ戻し、確認日は空にする（どちらもHTMLの初期値）
    $('#mappingCodeInput, #mappingSources input').each(function () { this.value = this.defaultValue; });
    $('#mappingVersionInput').val('');
    $('#mappingEffectiveFromInput').val('');
    $('#mappingEffectiveToInput').val('');
    new bootstrap.Modal(document.getElementById('mappingModal')).show();
});
$('#btnSaveMapping').on('click', saveMapping);
$('#btnCreateReviewerType').on('click', function () {
    document.getElementById('reviewerTypeForm').reset();
    new bootstrap.Modal(document.getElementById('reviewerTypeModal')).show();
});
$('#btnSaveReviewerType').on('click', saveReviewerType);
$('#btnSaveSubject').on('click', saveSubject);
// Enterキーでのフォーム送信（画面遷移）を止め、保存ボタンと同じ動作にする
$('#reviewerTypeForm').on('submit', function (e) { e.preventDefault(); saveReviewerType(); });
$('#subjectForm').on('submit', function (e) { e.preventDefault(); saveSubject(); });
