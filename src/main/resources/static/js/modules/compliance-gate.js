// 派遣コンプライアンス管理 gate（R23-P1-01 §5）
// capabilityはserver計算（/api/compliance-gate/capabilities）し、JS role判定をauthorizationに使わない。
$(document).ready(function () {
    loadCapabilities();
});

let gateCapabilities = {};

function localDateTimeString(d) {
    const dt = d || new Date();
    return SES.util.getLocalDateString(dt) + 'T'
        + String(dt.getHours()).padStart(2, '0') + ':'
        + String(dt.getMinutes()).padStart(2, '0') + ':'
        + String(dt.getSeconds()).padStart(2, '0');
}

function loadCapabilities() {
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
            }
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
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
    $('#tab-policy').on('shown.bs.tab', loadPolicyTab);
    $('#tab-assignment').on('shown.bs.tab', loadAssignmentTab);
    $('#tab-approval').on('shown.bs.tab', loadApprovalTab);
    $('#tab-external-review').on('shown.bs.tab', loadExternalReviewTab);
    $('#tab-verification').on('shown.bs.tab', loadVerificationTab);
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function renderMappings(rows) {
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
                <button class="btn btn-sm btn-outline-warning" onclick="transitionMapping(${r.id}, 'PROVISIONAL_REVIEWED')">${SES.escapeHtml(SES.i18n.t('compliance.gate.mapping.freeze', '凍結'))}</button>
                <button class="btn btn-sm btn-outline-success" onclick="promoteMapping(${r.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.mapping.promote', '昇格'))}</button>
                <button class="btn btn-sm btn-outline-info" onclick="openMappingHistory(${r.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.history.open', '履歴'))}</button>
            </div></td>
        </tr>`;
    });
    $body.html(html);
}

function statusBadge(status) {
    if (status === 'ACTIVE') return 'bg-success';
    if (status === 'PROVISIONAL_REVIEWED') return 'bg-warning text-dark';
    if (status === 'DRAFT') return 'bg-secondary';
    return 'bg-dark';
}

function saveMapping() {
    const body = {
        mappingCode: $('#mappingCodeInput').val().trim(),
        mappingVersion: $('#mappingVersionInput').val().trim(),
        effectiveFrom: $('#mappingEffectiveFromInput').val() || null,
        effectiveTo: $('#mappingEffectiveToInput').val() || null,
        sources: []
    };
    if (!body.mappingCode || !body.mappingVersion) {
        Toast.warning(SES.i18n.t('compliance.gate.requiredFields'));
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function transitionMapping(id, toStatus) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${id}/transition?toStatus=${toStatus}`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadMappings();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function promoteMapping(id) {
    $.ajax({
        url: `/api/compliance-gate/mappings/${id}/promote`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
                loadMappings();
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function renderReviewerTypes(rows) {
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

function toggleReviewerType(id, enabled) {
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
                const $select = $('#policyMappingSelect');
                $select.empty();
                rows.forEach(function (r) {
                    $select.append(`<option value="${r.id}">${SES.escapeHtml(r.mappingCode)} / ${SES.escapeHtml(r.mappingVersion)} (${SES.escapeHtml(gateStatusLabel(r.status))})</option>`);
                });
                if (rows.length) {
                    $select.trigger('change');
                } else {
                    $('#policyContent').html(`<p class="text-muted small">${SES.i18n.t('compliance.gate.noData')}</p>`);
                }
            }
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
            <input id="newGroupCode" class="form-control form-control-sm bg-dark text-light" placeholder="${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.groupCode', 'グループコード'))}" style="max-width:180px">
            <input id="newGroupName" class="form-control form-control-sm bg-dark text-light" placeholder="${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.displayName', '表示名'))}" style="max-width:180px">
            <button class="btn btn-sm btn-outline-primary" onclick="createPolicyGroup(${mappingId})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.addGroup', 'グループ追加'))}</button>
            <button class="btn btn-sm btn-outline-warning" onclick="freezeMapping(${mappingId})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.freezeProvisional', '仮レビューへ凍結'))}</button>
        </div>`;
    } else if (m.status === 'PROVISIONAL_REVIEWED' || m.status === 'ACTIVE') {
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
        Toast.warning(SES.i18n.t('compliance.gate.requiredFields'));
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
            <div class="mt-1" id="groupTypes-${g.id}"><span class="text-muted">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.loadingTypes', '種別を読み込み中...'))}</span></div>
            ${gateCapabilities.canManagePolicy ? `
            <div class="mt-1 d-flex gap-2">
                <select id="typeSelect-${g.id}" class="form-select form-select-sm bg-dark text-light" style="max-width:220px"></select>
                <button class="btn btn-sm btn-outline-primary" onclick="addPolicyType(${mappingId}, ${g.id})">${SES.escapeHtml(SES.i18n.t('compliance.gate.policy.addType', '種別追加'))}</button>
            </div>` : ''}
        </div>`;
    });
    $box.html(html);
    groups.forEach(function (g) {
        loadGroupTypes(g.id, g);
    });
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
        error: function () { /* type選択肢の失敗は無視 */ }
    });
}

function loadGroupTypes(groupId, group) {
    // group配下のtypeはmapping一覧APIに含まれないため、requirement-typeを取得する
    $.ajax({
        url: `/api/compliance-gate/mappings/${group.mappingId}/requirement-groups`,
        method: 'GET',
        success: function (res) {
            if (res.code !== 200) return;
            const groups = res.data || [];
            const g = groups.find(x => x.id === groupId);
            if (!g) return;
            const types = g.requirementTypes || [];
            const $box = $(`#groupTypes-${groupId}`);
            if (!types.length) {
                $box.html('<span class="text-muted">' + SES.escapeHtml(SES.i18n.t('compliance.gate.policy.noTypes', '種別未設定（最低1種別が必要です）')) + '</span>');
            } else {
                $box.html(types.map(t =>
                    `<span class="badge bg-secondary me-1">${SES.escapeHtml(t.reviewerTypeCodeSnapshot)}${t.credentialRequiredSnapshot === 1 ? SES.escapeHtml(SES.i18n.t('compliance.gate.policy.requiredSuffix', '・必須')) : ''}</span>`
                ).join(''));
            }
        },
        error: function () { /* 無視 */ }
    });
}

function addPolicyType(mappingId, groupId) {
    const reviewerTypeId = $(`#typeSelect-${groupId}`).val();
    if (!reviewerTypeId) {
        Toast.warning(SES.i18n.t('compliance.gate.requiredFields'));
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function freezeMapping(mappingId) {
    transitionMapping(mappingId, 'PROVISIONAL_REVIEWED');
}

// ===== 選択欄の共通処理（#517: 内部IDの手入力をやめ、名前・コード・版から選ぶ） =====

function gateSelectHtml(id, labelKey, labelFallback, width) {
    const label = SES.escapeHtml(SES.i18n.t(labelKey, labelFallback));
    return `<select id="${id}" class="form-select form-select-sm bg-dark text-light" style="max-width:${width || 260}px"`
        + ` aria-label="${label}" title="${label}"><option value="">${SES.escapeHtml(SES.i18n.t('js.common.loading', '読み込み中...'))}</option></select>`;
}

function gateInputHtml(id, placeholderKey, placeholderFallback, width) {
    const ph = SES.escapeHtml(SES.i18n.t(placeholderKey, placeholderFallback));
    return `<input id="${id}" class="form-control form-control-sm bg-dark text-light" placeholder="${ph}" aria-label="${ph}" style="max-width:${width || 140}px">`;
}

// 先頭に「〜を選択」の空選択肢を置き、items を label で並べる。再読込時は選択中の値を保つ。
function gateFillSelect($select, items, toOption, placeholderKey, placeholderFallback) {
    const prev = $select.val();
    $select.empty().append($('<option>').val('').text(SES.i18n.t(placeholderKey, placeholderFallback)));
    (items || []).forEach(function (item) {
        const o = toOption(item);
        $select.append($('<option>').val(String(o.value)).text(o.label));
    });
    if (prev && $select.find('option').filter(function () { return this.value === String(prev); }).length) {
        $select.val(prev);
    }
}

function gateGet(url, onRows) {
    $.ajax({
        url: url,
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                onRows(res.data || []);
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_fetch'));
            }
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function gateMappingLabel(r) {
    return (r.mappingCode || '') + ' / ' + (r.mappingVersion || '') + ' (' + gateStatusLabel(r.status) + ')';
}

function gateLoadMappingOptions($select, onLoaded) {
    gateGet('/api/compliance-gate/mappings', function (rows) {
        gateFillSelect($select, rows, function (r) { return { value: r.id, label: gateMappingLabel(r) }; },
            'compliance.gate.select.mapping', 'マッピングを選択');
        if (onLoaded) onLoaded(rows);
    });
}

function gateLoadWorkplaceOptions($select) {
    gateGet('/api/compliance-gate/workplaces', function (rows) {
        gateFillSelect($select, rows, function (w) {
            const extra = [w.customerName, w.organizationUnit].filter(function (v) { return v; }).join(' / ');
            return { value: w.id, label: (w.name || ('#' + w.id)) + (extra ? '（' + extra + '）' : '') };
        }, 'compliance.gate.select.workplace', '就業場所を選択');
    });
}

const GATE_RESPONSIBLE_ROLE_KEYS = { '管理者': 'user.role.admin', 'HR': 'user.role.hr', 'マネージャー': 'user.role.manager' };

// 内部承認できるのは管理者・HR・マネージャーだけなので、担当者の候補もそのロールの有効ユーザーに絞る
function gateLoadResponsibleUserOptions($select) {
    $.ajax({
        url: '/api/users',
        method: 'GET',
        data: { current: 1, size: 1000, status: 1 },
        success: function (res) {
            const rows = (res.code === 200 && res.data && res.data.records) ? res.data.records : [];
            const eligible = rows.filter(function (u) { return GATE_RESPONSIBLE_ROLE_KEYS[u.role]; });
            gateFillSelect($select, eligible, function (u) {
                const role = SES.i18n.t(GATE_RESPONSIBLE_ROLE_KEYS[u.role], u.role);
                return { value: u.id, label: (u.realName || u.username) + '（' + u.username + '・' + role + '）' };
            }, 'compliance.gate.select.user', '担当者を選択');
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function gateLoadReviewerTypeOptions($select) {
    gateGet('/api/compliance-gate/reviewer-types', function (rows) {
        gateFillSelect($select, rows.filter(function (t) { return t.enabled; }), function (t) {
            return { value: t.id, label: (t.typeCode || '') + ' / ' + (t.displayName || '') };
        }, 'compliance.gate.select.reviewerType', '確認者種別を選択');
    });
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
    gateGet('/api/compliance-gate/evidence-picker' + (q ? '?query=' + encodeURIComponent(q) : ''), function (rows) {
        gateFillSelect($('#' + prefix + 'Evidence'), rows, function (d) {
            const name = d.documentTitle || d.originalName || ('#' + d.documentId);
            const meta = [d.originalName && d.originalName !== name ? d.originalName : null,
                d.createdAt ? String(d.createdAt).substring(0, 10) : null,
                d.sha256 ? 'SHA-256 ' + String(d.sha256).slice(0, 8) : null].filter(function (v) { return v; }).join('・');
            return { value: d.documentId + ':' + d.versionId, label: name + (meta ? '（' + meta + '）' : '') };
        }, 'compliance.gate.select.evidence', '根拠文書・版を選択');
    });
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
            error: function () {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
            ${gateInputHtml('extName', 'compliance.gate.external.name', '氏名', 140)}
            ${gateInputHtml('extOrg', 'compliance.gate.external.organization', '組織', 140)}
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
    gateGet(`/api/compliance-gate/mappings/${encodeURIComponent(mappingId)}/requirement-groups`, function (rows) {
        gateFillSelect($select, rows, function (g) {
            return { value: g.id, label: (g.requirementGroupCode || '') + ' - ' + (g.displayName || '') };
        }, 'compliance.gate.select.group', '審査要件グループを選択');
    });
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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
            ${gateInputHtml('verMethod', 'compliance.gate.verification.method', '確認手法コード（候補から選択可）', 200)}
            ${gateInputHtml('verSource', 'compliance.gate.verification.source', '照会元コード（候補から選択可）', 200)}
            ${gateInputHtml('verSourceName', 'compliance.gate.verification.sourceName', '照会元名称', 160)}
            ${gateInputHtml('verRegId', 'compliance.gate.verification.registrationId', '登録識別子（任意）', 160)}
            ${gateEvidencePickerHtml('ver')}
            <button class="btn btn-sm btn-outline-primary" onclick="submitVerification()">${SES.escapeHtml(SES.i18n.t('compliance.gate.verification.record', '記録'))}</button>
        </div>`;
    }
    html += `<div id="verificationList" class="mt-2"></div></div>`;
    $('#verificationContent').html(html);
    if (canVerify) {
        bindVerificationPickers();
    }
}

function bindVerificationPickers() {
    let submittedRows = [];
    $('#verMappingId').on('change', function () {
        const mappingId = $(this).val();
        if (!mappingId) {
            submittedRows = [];
            gateFillSelect($('#verSubmittedId'), [], null, 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択');
            return;
        }
        gateGet(`/api/compliance-gate/mappings/${encodeURIComponent(mappingId)}/external-reviews`, function (rows) {
            submittedRows = rows;
            gateFillSelect($('#verSubmittedId'), rows, function (r) {
                const when = r.reviewedAt ? String(r.reviewedAt).replace('T', ' ').substring(0, 16) : '';
                return { value: r.id, label: '#' + r.id + ' ' + (r.reviewerTypeNameSnapshot || r.reviewerTypeCodeSnapshot || '')
                    + ' / ' + (r.reviewerNameSnapshot || '') + (when ? '（' + when + '）' : '') };
            }, 'compliance.gate.select.submittedReview', '提出済みの外部確認を選択');
        });
    });
    // 提出レビューを選んだら、その確認者種別を初期値にする
    $('#verSubmittedId').on('change', function () {
        const id = Number($(this).val());
        const row = submittedRows.find(function (r) { return r.id === id; });
        if (row && row.reviewerTypeId) {
            $('#verTypeId').val(String(row.reviewerTypeId));
        }
    });
    gateLoadMappingOptions($('#verMappingId'), function () { $('#verMappingId').trigger('change'); });
    gateGet('/api/compliance-gate/subjects', function (rows) {
        gateFillSelect($('#verSubjectId'), rows, function (sub) {
            const extra = [sub.subjectCode, sub.organizationName].filter(function (v) { return v; }).join('・');
            return { value: sub.id, label: (sub.displayName || ('#' + sub.id)) + (extra ? '（' + extra + '）' : '') };
        }, 'compliance.gate.select.subject', '確認対象者を選択');
    });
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
        reviewPolicyVersion: null,
        reviewPolicyHash: null,
        mappingId: null,
        mappingVersion: null,
        mappingHash: null,
        externalReviewEventId: null,
        externalReviewChainId: null,
        idempotencyKey: 'UI-VERIFY-' + Date.now()
    };
    if (!body.submittedReviewEventId || !body.reviewerSubjectId || !body.reviewerTypeId
        || !body.methodCode || !body.authoritySourceCode || !body.evidenceDocumentId || !body.evidenceDocumentVersionId) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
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
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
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
        return;
    }
    // 読込失敗時は gateGet が toast のみで選択欄を触らないため、現在値は消えない。
    gateGet(`/api/compliance-gate/mappings/${mappingId}/approval-events`, function (rows) {
        if (String($('#activeMappingId').val() || '') !== String(mappingId)) {
            return;
        }
        gateFillSelect($select, rows, function (e) {
            const when = e.occurredAt ? String(e.occurredAt).replace('T', ' ').substring(0, 16) : '';
            const who = e.actorDisplayName || '';
            return { value: e.id, label: '#' + e.id + (when ? ' ' + when : '') + (who ? ' ' + who : '') };
        }, 'compliance.gate.select.approvalEvent', '承認イベントを選択');
        if (current && $select.find('option').filter(function () { return this.value === String(current); }).length) {
            $select.val(String(current));
        }
    });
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
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/transition?toStatus=ACTIVE&approvalEventId=${approvalId}`,
        method: 'PUT',
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.common.saveSuccess'));
            } else {
                Toast.error(res.message || SES.i18n.t('js.common.error_save'));
            }
        },
        error: function () {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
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

function loadHistory() {
    const mappingId = $('#historyMappingId').val();
    if (!mappingId) {
        Toast.warning(SES.i18n.t('compliance.gate.select.required', '必須項目を選択・入力してください'));
        return;
    }
    const $box = $('#historyList');
    $box.html('<p class="text-muted">' + SES.i18n.t('js.common.loading') + '</p>');
    let html = '';
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/external-reviews`,
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                const rows = res.data || [];
                html += '<h6 class="text-info mt-2">' + SES.escapeHtml(SES.i18n.t('compliance.gate.history.externalReviews', '外部レビュー履歴')) + '</h6>';
                if (!rows.length) {
                    html += '<p class="text-muted">' + SES.escapeHtml(SES.i18n.t('compliance.gate.common.none', 'なし')) + '</p>';
                } else {
                    html += `<div class="table-responsive"><table class="table table-dark table-sm"><thead><tr><th>ID</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.chain', '審査系統'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.type', '種別'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.name', '氏名'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.action', '操作'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.reviewedAt', '審査日時'))}</th></tr></thead><tbody>` +
                        rows.map(r => `<tr><td>${r.id}</td><td><code>${SES.escapeHtml((r.reviewChainId || '').slice(0, 8))}…</code></td><td>${SES.escapeHtml(r.reviewerTypeCodeSnapshot || '')}</td><td>${SES.escapeHtml(r.reviewerNameSnapshot || '')}</td><td>${SES.escapeHtml(gateReviewActionLabel(r.action))}</td><td>${SES.escapeHtml(r.reviewedAt || '')}</td></tr>`).join('') +
                        '</tbody></table></div>';
                }
                $box.html(html);
            }
        },
        error: function () {
            $box.html(html + '<p class="text-muted">' + SES.i18n.t('js.common.error_network') + '</p>');
        }
    });
    $.ajax({
        url: `/api/compliance-gate/mappings/${mappingId}/verifications`,
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                const rows = res.data || [];
                html += '<h6 class="text-info mt-2">' + SES.escapeHtml(SES.i18n.t('compliance.gate.history.verifications', '確認イベント履歴')) + '</h6>';
                if (!rows.length) {
                    html += '<p class="text-muted">' + SES.escapeHtml(SES.i18n.t('compliance.gate.common.none', 'なし')) + '</p>';
                } else {
                    html += `<div class="table-responsive"><table class="table table-dark table-sm"><thead><tr><th>ID</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.verificationKind', '確認種別'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.result', '結果'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.subjectId', '対象者ID'))}</th><th>${SES.escapeHtml(SES.i18n.t('compliance.gate.history.checkedBy', '確認者'))}</th></tr></thead><tbody>` +
                        rows.map(r => `<tr><td>${r.id}</td><td>${SES.escapeHtml(gateVerificationKindLabel(r.verificationKind))}</td><td>${SES.escapeHtml(gateVerificationResultLabel(r.result))}</td><td>${r.reviewerSubjectId || ''}</td><td>${r.checkedBy || ''}</td></tr>`).join('') +
                        '</tbody></table></div>';
                }
                $box.html(html);
            }
        },
        error: function () { /* 無視 */ }
    });
}

$('#btnCreateMapping').on('click', function () {
    $('#mappingCodeInput').val('');
    $('#mappingVersionInput').val('');
    $('#mappingEffectiveFromInput').val('');
    $('#mappingEffectiveToInput').val('');
    new bootstrap.Modal(document.getElementById('mappingModal')).show();
});
$('#btnSaveMapping').on('click', saveMapping);
