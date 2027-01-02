// 派遣管理（#1020）。最初のタブ「派遣元事業所」の一覧・追加・編集・無効化・削除。
// 後続の子issueがタブを足すときは、このファイルへタブごとの初期化を追加する。
let dispatchOfficeModal = null;
let currentDispatchOffices = [];
let dispatchLegalEntities = [];

$(document).ready(function () {
    dispatchOfficeModal = new bootstrap.Modal(document.getElementById('dispatchOfficeModal'));
    // 一覧が法人名を出せるよう、法人を先に読む。読めなくても一覧は出す。
    loadDispatchLegalEntities().always(loadDispatchOffices);
});

function loadDispatchLegalEntities() {
    return $.ajax({ url: '/api/dispatch-management/legal-entities', method: 'GET' })
        .done(function (res) {
            if (res.code === 200) {
                dispatchLegalEntities = res.data || [];
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.networkError'));
            }
        })
        .fail(function (err) {
            console.error(err);
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.networkError'));
        });
}

function dispatchLegalEntityName(id) {
    const entity = dispatchLegalEntities.find(function (e) { return e.id === id; });
    return entity ? entity.name : 'ID ' + id;
}

// 法人の選択肢を作る。今の値が登録済みの発行法人に無くても残し、保存で黙って消さない。
function fillDispatchLegalEntityOptions(currentId) {
    const select = $('#dispatch-office-legal-entity-id');
    select.empty().append($('<option>').val('').text(SES.i18n.t('dispatchMgmt.field.notSet')));
    const ids = dispatchLegalEntities.map(function (e) { return e.id; });
    if (currentId != null && ids.indexOf(currentId) === -1) ids.push(currentId);
    ids.forEach(function (id) {
        select.append($('<option>').val(String(id)).text(dispatchLegalEntityName(id)));
    });
    select.val(currentId != null ? String(currentId) : '');
}

function loadDispatchOffices() {
    $('#dispatch-office-table-body').html('<tr><td colspan="8" class="text-center text-muted py-4"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('common.msg.loading') + '</td></tr>');
    $.ajax({
        url: '/api/dispatch-management/offices',
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                renderDispatchOffices(res.data);
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.networkError'));
            }
        },
        error: function (err) {
            console.error(err);
            Toast.error(dispatchMgmtErrorMessage(err));
        }
    });
}

function renderDispatchOffices(list) {
    currentDispatchOffices = list || [];
    const tbody = $('#dispatch-office-table-body');
    tbody.empty();
    if (!list || list.length === 0) {
        tbody.append('<tr><td colspan="8" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.noData') + '</td></tr>');
        return;
    }
    list.forEach(function (office) {
        const inactive = office.status === 'INACTIVE';
        const defaultBadge = office.defaultFlag === 1
            ? ' <span class="status-badge status-primary">' + SES.i18n.t('dispatchMgmt.badge.default') + '</span>' : '';
        const legalEntity = office.legalEntityId != null
            ? '<div class="text-muted small">' + SES.i18n.t('dispatchMgmt.field.legalEntityId') + ': ' + SES.escapeHtml(dispatchLegalEntityName(office.legalEntityId)) + '</div>' : '';
        const expired = !inactive && office.licenseValidTo
            && office.licenseValidTo < new Date().toLocaleDateString('sv-SE');
        const expiredBadge = expired
            ? ' <span class="status-badge status-danger">' + SES.escapeHtml(SES.i18n.t('dispatchMgmt.license.expiredBadge')) + '</span>' : '';
        const statusBadge = inactive
            ? '<span class="status-badge status-secondary">' + SES.i18n.t('dispatchMgmt.status.inactive') + '</span>'
            : '<span class="status-badge status-success">' + SES.i18n.t('dispatchMgmt.status.active') + '</span>';
        const toggleButton = inactive
            ? '<button class="btn btn-sm btn-outline-success" title="' + SES.i18n.t('dispatchMgmt.btn.activate') + '" aria-label="' + SES.i18n.t('dispatchMgmt.btn.activate') + '" onclick="toggleDispatchOfficeStatus(' + office.id + ')"><i class="bi bi-check-circle" aria-hidden="true"></i></button>'
            : '<button class="btn btn-sm btn-outline-warning" title="' + SES.i18n.t('dispatchMgmt.btn.deactivate') + '" aria-label="' + SES.i18n.t('dispatchMgmt.btn.deactivate') + '" onclick="toggleDispatchOfficeStatus(' + office.id + ')"><i class="bi bi-slash-circle" aria-hidden="true"></i></button>';
        const tr = `
            <tr>
                <td class="px-4 py-3 fw-bold">${SES.escapeHtml(office.name || '')}${defaultBadge}${legalEntity}</td>
                <td class="py-3 text-muted">${SES.escapeHtml(office.address || '-')}</td>
                <td class="py-3 text-muted text-nowrap">${SES.escapeHtml(office.phone || '-')}</td>
                <td class="py-3 text-muted text-nowrap">${SES.escapeHtml(office.licenseNumber || '-')}</td>
                <td class="py-3 text-muted text-nowrap">${SES.escapeHtml(office.licenseValidTo || '-')}${expiredBadge}</td>
                <td class="py-3 text-muted text-nowrap">${office.fiscalYearEndMonth != null ? SES.escapeHtml(String(office.fiscalYearEndMonth)) : '-'}</td>
                <td class="py-3 text-nowrap">${statusBadge}</td>
                <td class="px-4 py-3 text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                    <button class="btn btn-sm btn-outline-secondary" title="${SES.i18n.t('common.edit')}" aria-label="${SES.i18n.t('common.edit')}" onclick="editDispatchOffice(${office.id})">
                        <i class="bi bi-pencil" aria-hidden="true"></i>
                    </button>
                    ${toggleButton}
                    <button class="btn btn-sm btn-outline-danger" title="${SES.i18n.t('common.delete')}" aria-label="${SES.i18n.t('common.delete')}" onclick="deleteDispatchOffice(${office.id})">
                        <i class="bi bi-trash" aria-hidden="true"></i>
                    </button>
                </div></td>
            </tr>`;
        tbody.append(tr);
    });
}

function showDispatchOfficeModal() {
    $('#dispatch-office-form')[0].reset();
    fillDispatchLegalEntityOptions(null);
    $('#dispatch-office-id').val('');
    $('#dispatch-office-version').val('');
    $('#dispatch-office-status').val('ACTIVE');
    $('#dispatch-office-modal-title').text(SES.i18n.t('dispatchMgmt.modal.title.new'));
    dispatchOfficeModal.show();
}

function editDispatchOffice(id) {
    // JSONをonclick属性へ直接埋め込むと値に含まれるクォートで属性を脱出できてしまうため、
    // idのみを渡してキャッシュ済み一覧から検索する。
    const office = currentDispatchOffices.find(function (o) { return o.id === id; });
    if (!office) return;
    $('#dispatch-office-id').val(office.id);
    $('#dispatch-office-version').val(office.version);
    $('#dispatch-office-name').val(office.name || '');
    fillDispatchLegalEntityOptions(office.legalEntityId);
    $('#dispatch-office-address').val(office.address || '');
    $('#dispatch-office-phone').val(office.phone || '');
    $('#dispatch-office-license-number').val(office.licenseNumber || '');
    $('#dispatch-office-license-valid-to').val(office.licenseValidTo || '');
    $('#dispatch-office-fiscal-year-end-month').val(office.fiscalYearEndMonth != null ? String(office.fiscalYearEndMonth) : '');
    $('#dispatch-office-default').prop('checked', office.defaultFlag === 1);
    $('#dispatch-office-default-complaint').val(office.defaultComplaintHandlingDetail || '');
    $('#dispatch-office-default-termination').val(office.defaultContractTerminationStabilityDetail || '');
    $('#dispatch-office-default-dispute').val(office.defaultDisputePreventionDetail || '');
    $('#dispatch-office-status').val(office.status || 'ACTIVE');
    $('#dispatch-office-modal-title').text(SES.i18n.t('dispatchMgmt.modal.title.edit'));
    dispatchOfficeModal.show();
}

function dispatchOfficePayload(office) {
    // 一覧の行から無効化・有効化だけを送るときも、全項目とversionをそのまま送る。
    return {
        legalEntityId: office.legalEntityId != null ? office.legalEntityId : null,
        name: office.name,
        address: office.address || null,
        phone: office.phone || null,
        licenseNumber: office.licenseNumber || null,
        licenseValidTo: office.licenseValidTo || null,
        fiscalYearEndMonth: office.fiscalYearEndMonth != null ? office.fiscalYearEndMonth : null,
        defaultFlag: office.defaultFlag === 1,
        defaultComplaintHandlingDetail: office.defaultComplaintHandlingDetail || null,
        defaultContractTerminationStabilityDetail: office.defaultContractTerminationStabilityDetail || null,
        defaultDisputePreventionDetail: office.defaultDisputePreventionDetail || null,
        status: office.status || 'ACTIVE',
        version: office.version
    };
}

// 事業所の登録・編集・有効無効・削除の後は、一覧だけでなく「情報提供」「事業報告」「管理台帳」タブの
// 事業所の選択肢も取り直す（#1742）。画面を読み直すまで選べないままにしない。
function refreshDispatchOffices() {
    loadDispatchOffices();
    if (typeof DispatchMargin !== 'undefined') DispatchMargin.refreshOffices();
    if (typeof DispatchReport !== 'undefined') DispatchReport.refreshOffices();
    if (typeof DispatchLedger !== 'undefined') DispatchLedger.refreshOffices();
}

function saveDispatchOffice() {
    if (!$('#dispatch-office-form')[0].checkValidity()) {
        $('#dispatch-office-form')[0].reportValidity();
        return;
    }
    const id = $('#dispatch-office-id').val();
    const isNew = !id;
    const legalEntityId = $('#dispatch-office-legal-entity-id').val();
    const fiscalYearEndMonth = $('#dispatch-office-fiscal-year-end-month').val();
    const data = {
        legalEntityId: legalEntityId === '' ? null : Number(legalEntityId),
        name: $('#dispatch-office-name').val(),
        address: $('#dispatch-office-address').val() || null,
        phone: $('#dispatch-office-phone').val() || null,
        licenseNumber: $('#dispatch-office-license-number').val() || null,
        licenseValidTo: $('#dispatch-office-license-valid-to').val() || null,
        fiscalYearEndMonth: fiscalYearEndMonth === '' ? null : Number(fiscalYearEndMonth),
        defaultFlag: $('#dispatch-office-default').prop('checked'),
        defaultComplaintHandlingDetail: $('#dispatch-office-default-complaint').val() || null,
        defaultContractTerminationStabilityDetail: $('#dispatch-office-default-termination').val() || null,
        defaultDisputePreventionDetail: $('#dispatch-office-default-dispute').val() || null,
        status: $('#dispatch-office-status').val()
    };
    if (!isNew) {
        data.version = Number($('#dispatch-office-version').val());
    }
    // 期限が過ぎた許可は記録としては残せるが、更新漏れと区別するため保存の前に確かめる（#1810）
    const today = new Date().toLocaleDateString('sv-SE');
    if (data.licenseValidTo && data.licenseValidTo < today && data.status !== 'INACTIVE') {
        Swal.fire({
            icon: 'warning',
            title: SES.i18n.t('dispatchMgmt.license.expiredTitle'),
            text: SES.i18n.t('dispatchMgmt.license.expiredText', [data.licenseValidTo]),
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('dispatchMgmt.license.expiredContinue'),
            cancelButtonText: SES.i18n.t('common.cancel')
        }).then(result => { if (result.isConfirmed) sendDispatchOffice(id, data); });
        return;
    }
    sendDispatchOffice(id, data);
}

function sendDispatchOffice(id, data) {
    const isNew = !id;
    SES.once('dispatch-management.saveDispatchOffice', () => $.ajax({
        url: isNew ? '/api/dispatch-management/offices' : '/api/dispatch-management/offices/' + id,
        method: isNew ? 'POST' : 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('dispatchMgmt.msg.saved'));
                dispatchOfficeModal.hide();
                refreshDispatchOffices();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function (err) {
            console.error(err);
            // 入力エラー・競合（400・409）はサーバーの理由を表示し、通信エラーに丸めない。
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
            if (err && err.status === 409) {
                refreshDispatchOffices();
            }
        }
    }));
}

function toggleDispatchOfficeStatus(id) {
    const office = currentDispatchOffices.find(function (o) { return o.id === id; });
    if (!office) return;
    const deactivate = office.status !== 'INACTIVE';
    Swal.fire({
        title: SES.i18n.t(deactivate ? 'dispatchMgmt.confirm.deactivateTitle' : 'dispatchMgmt.confirm.activateTitle'),
        text: SES.i18n.t(deactivate ? 'dispatchMgmt.confirm.deactivateMsg' : 'dispatchMgmt.confirm.activateMsg'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t(deactivate ? 'dispatchMgmt.btn.deactivate' : 'dispatchMgmt.btn.activate'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(function (result) {
        if (!result.isConfirmed) return;
        const data = dispatchOfficePayload(office);
        data.status = deactivate ? 'INACTIVE' : 'ACTIVE';
        $.ajax({
            url: '/api/dispatch-management/offices/' + id,
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify(data),
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('dispatchMgmt.msg.saved'));
                    refreshDispatchOffices();
                } else {
                    Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
                }
            },
            error: function (err) {
                console.error(err);
                Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
                refreshDispatchOffices();
            }
        });
    });
}

function deleteDispatchOffice(id) {
    const office = currentDispatchOffices.find(function (o) { return o.id === id; });
    if (!office) return;
    Swal.fire({
        title: SES.i18n.t('dispatchMgmt.confirm.deleteTitle'),
        text: SES.i18n.t('dispatchMgmt.confirm.deleteMsg'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.btn.delete'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(function (result) {
        if (!result.isConfirmed) return;
        $.ajax({
            url: '/api/dispatch-management/offices/' + id + '?version=' + encodeURIComponent(office.version),
            method: 'DELETE',
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('dispatchMgmt.msg.deleted'));
                    refreshDispatchOffices();
                } else {
                    Toast.error(res.message || SES.i18n.t('common.msg.deleteFail'));
                }
            },
            error: function (err) {
                console.error(err);
                // 使用中で消せない場合（409）はサーバーの理由を表示する。
                Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.deleteFail'));
                refreshDispatchOffices();
            }
        });
    });
}

function dispatchMgmtErrorMessage(err) {
    return err && err.responseJSON && err.responseJSON.message ? err.responseJSON.message : null;
}

// 労使協定台帳（#1026）。編集は管理者・HRのみ（画面自体とAPIの両方で確認する）。
let laborAgreementModal = null;
let currentLaborAgreements = [];

$(document).ready(function () {
    if (document.getElementById('laborAgreementModal')) {
        laborAgreementModal = new bootstrap.Modal(document.getElementById('laborAgreementModal'));
        loadLaborAgreements();
    }
});

function loadLaborAgreements() {
    $('#labor-agreement-table-body').html('<tr><td colspan="9" class="text-center text-muted py-4"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('common.msg.loading') + '</td></tr>');
    $.ajax({
        url: '/api/dispatch-management/labor-agreements',
        method: 'GET',
        success: function (res) {
            if (res.code === 200) {
                renderLaborAgreements(res.data);
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.networkError'));
            }
        },
        error: function (err) {
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.networkError'));
        }
    });
}

function laborAgreementOfficeOptions(selectedId) {
    const select = $('#labor-agreement-office');
    const current = selectedId != null ? String(selectedId) : '';
    select.find('option:not(:first)').remove();
    currentDispatchOffices.forEach(function (office) {
        select.append($('<option></option>').val(office.id).text(office.name || String(office.id)));
    });
    select.val(current);
}

function renderLaborAgreements(list) {
    currentLaborAgreements = list || [];
    const tbody = $('#labor-agreement-table-body');
    tbody.empty();
    if (!list || list.length === 0) {
        tbody.append('<tr><td colspan="9" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.noData') + '</td></tr>');
        return;
    }
    list.forEach(function (agreement) {
        const period = (agreement.validFrom || '-') + ' 〜 ' + (agreement.validTo || '-');
        let periodNote = '';
        if (agreement.daysToExpiry != null && agreement.daysToExpiry < 0) {
            periodNote = '<div class="text-danger small">' + SES.i18n.t('laborAgreement.badge.expired') + '</div>';
        } else if (agreement.daysToExpiry != null && agreement.daysToExpiry <= 90) {
            periodNote = '<div class="text-warning small">' + SES.i18n.t('laborAgreement.badge.expiringSoon') + '</div>';
        }
        const counterparty = agreement.counterpartyType === 'MAJORITY_UNION'
            ? SES.i18n.t('laborAgreement.counterparty.majorityUnion')
            : SES.i18n.t('laborAgreement.counterparty.majorityRepresentative');
        const wageYear = laborAgreementWageYearCell(agreement);
        // #1094: 保存名が空の既存行でも文書が登録されていれば開けるようにする。
        const fileCell = agreement.documentId
            ? '<button class="btn btn-sm btn-outline-secondary" onclick="downloadLaborAgreementFile(' + agreement.id + ')">'
                + '<i class="bi bi-file-earmark-pdf" aria-hidden="true"></i> '
                + SES.escapeHtml(agreement.agreementFileName || SES.i18n.t('laborAgreement.col.file', '協定書PDF')) + '</button>'
            : '<span class="text-muted">-</span>';
        const statusBadge = (agreement.status === 'INACTIVE'
            ? '<span class="status-badge status-secondary">' + SES.i18n.t('laborAgreement.status.inactive') + '</span>'
            : '<span class="status-badge status-success">' + SES.i18n.t('laborAgreement.status.active') + '</span>')
            + (agreement.complete === false
                ? '<div class="text-warning small">' + SES.i18n.t('laborAgreement.badge.incomplete', '未完成（必須項目が不足）') + '</div>' : '');
        const deleteButton = agreement.deletable
            ? '<button class="btn btn-sm btn-outline-danger" title="' + SES.i18n.t('common.delete') + '" aria-label="' + SES.i18n.t('common.delete') + '" onclick="deleteLaborAgreement(' + agreement.id + ')"><i class="bi bi-trash" aria-hidden="true"></i></button>'
            : '';
        const tr = '<tr>'
            + '<td class="px-4 py-3 fw-bold">' + SES.escapeHtml(agreement.dispatchOfficeName || '-') + '</td>'
            + '<td class="py-3 text-muted">' + SES.escapeHtml(agreement.targetScope || '-') + '</td>'
            + '<td class="py-3 text-muted text-nowrap">' + SES.escapeHtml(period) + periodNote + '</td>'
            + '<td class="py-3 text-muted">' + SES.escapeHtml(counterparty)
            + (agreement.counterpartyName ? '<div class="small">' + SES.escapeHtml(agreement.counterpartyName) + '</div>' : '')
            + (agreement.concludedDate ? '<div class="small">' + SES.escapeHtml(agreement.concludedDate) + '</div>' : '') + '</td>'
            + '<td class="py-3 text-muted">' + SES.escapeHtml(agreement.notifiedDate || '-')
            + (agreement.notificationMethod ? '<div class="small">' + SES.escapeHtml(agreement.notificationMethod) + '</div>' : '') + '</td>'
            + '<td class="py-3 text-muted text-nowrap">' + wageYear + '</td>'
            + '<td class="py-3">' + fileCell + '</td>'
            + '<td class="py-3 text-nowrap">' + statusBadge + '</td>'
            + '<td class="px-4 py-3 text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">'
            + '<button class="btn btn-sm btn-outline-secondary" title="' + SES.i18n.t('common.edit') + '" aria-label="' + SES.i18n.t('common.edit') + '" onclick="editLaborAgreement(' + agreement.id + ')"><i class="bi bi-pencil" aria-hidden="true"></i></button>'
            + '<button class="btn btn-sm btn-outline-secondary" title="' + SES.i18n.t('laborAgreement.wageCheck.btn.record') + '" aria-label="' + SES.i18n.t('laborAgreement.wageCheck.btn.record') + '" onclick="showLaborAgreementWageCheckModal(' + agreement.id + ')"><i class="bi bi-clipboard-check" aria-hidden="true"></i></button>'
            + '<label class="btn btn-sm btn-outline-secondary mb-0" title="' + SES.i18n.t('laborAgreement.btn.uploadFile') + '">'
            + '<i class="bi bi-upload" aria-hidden="true"></i>'
            + '<input type="file" accept="application/pdf" class="d-none" onchange="uploadLaborAgreementFile(' + agreement.id + ', this)"></label>'
            + deleteButton
            + '</div></td></tr>';
        tbody.append(tr);
    });
}

/** 一般賃金の年度の欄。締結したときの年度、年度ごとの確認の記録、足りない確認を出す（#1519）。 */
function laborAgreementWageYearCell(agreement) {
    let html = agreement.generalWageFiscalYear != null
        ? SES.escapeHtml(String(agreement.generalWageFiscalYear)) : '-';
    const shownYears = {};
    (agreement.wageChecks || []).forEach(function (check) {
        // 新しい順に並ぶ。同じ年度は一番新しい記録だけを使う。
        if (shownYears[check.fiscalYear]) return;
        shownYears[check.fiscalYear] = true;
        const below = check.result === 'BELOW';
        html += '<div class="small">' + SES.escapeHtml(SES.i18n.t('laborAgreement.wageCheck.year', [check.fiscalYear], '{0}年度'))
            + ' <span class="' + (below ? 'text-danger' : 'text-success') + '">'
            + SES.i18n.t(below ? 'laborAgreement.wageCheck.result.below' : 'laborAgreement.wageCheck.result.equalOrAbove') + '</span> '
            + SES.escapeHtml(check.confirmedDate || '')
            + (check.confirmedByName ? ' ' + SES.escapeHtml(check.confirmedByName) : '')
            + (check.documentId
                ? ' <button class="btn btn-sm btn-link p-0" title="' + SES.i18n.t('laborAgreement.wageCheck.field.file') + '" aria-label="' + SES.i18n.t('laborAgreement.wageCheck.field.file') + '" onclick="downloadLaborAgreementWageCheckFile(' + Number(check.documentId) + ')"><i class="bi bi-file-earmark-pdf" aria-hidden="true"></i></button>'
                : (below ? '' : '<div class="text-warning">' + SES.i18n.t('laborAgreement.wageCheck.fileMissing') + '</div>'))
            + '</div>';
    });
    if (agreement.currentWageStatus === 'BELOW' || agreement.nextWageStatus === 'BELOW') {
        html += '<div class="text-danger small text-wrap">' + SES.i18n.t('laborAgreement.wageCheck.renewRequired') + '</div>';
    } else if (agreement.generalWageYearStale) {
        html += '<div class="text-warning small text-wrap">' + SES.i18n.t('laborAgreement.hint.wageYearStale') + '</div>';
    } else if (agreement.nextWageFiscalYear != null && agreement.nextWageStatus !== 'CONFIRMED') {
        html += '<div class="text-muted small text-wrap">'
            + SES.escapeHtml(SES.i18n.t('laborAgreement.wageCheck.nextUnconfirmed', [agreement.nextWageFiscalYear], '{0}年度の一般賃金の確認が済んでいません（4月1日から適用）')) + '</div>';
    }
    return html;
}

function showLaborAgreementWageCheckModal(id) {
    const agreement = currentLaborAgreements.find(function (a) { return a.id === id; });
    if (!agreement) return;
    $('#labor-agreement-wage-check-form')[0].reset();
    $('#labor-agreement-wage-check-id').val(agreement.id);
    // 今の年度が未確認ならその年度、済んでいれば次の年度を初めに入れる。
    const now = new Date();
    const today = now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0')
        + '-' + String(now.getDate()).padStart(2, '0');
    const currentYear = Number(today.substring(0, 4)) - (Number(today.substring(5, 7)) >= 4 ? 0 : 1);
    $('#labor-agreement-wage-check-year').val(
        !agreement.generalWageYearStale && agreement.nextWageFiscalYear != null
            ? agreement.nextWageFiscalYear : currentYear);
    $('#labor-agreement-wage-check-date').val(today);
    bootstrap.Modal.getOrCreateInstance(document.getElementById('laborAgreementWageCheckModal')).show();
}

function saveLaborAgreementWageCheck() {
    const form = $('#labor-agreement-wage-check-form')[0];
    if (!form.checkValidity()) {
        form.reportValidity();
        return;
    }
    const id = $('#labor-agreement-wage-check-id').val();
    const formData = new FormData();
    formData.append('fiscalYear', $('#labor-agreement-wage-check-year').val());
    formData.append('confirmedDate', $('#labor-agreement-wage-check-date').val());
    formData.append('result', $('#labor-agreement-wage-check-result').val());
    const file = $('#labor-agreement-wage-check-file')[0].files[0];
    if (file) {
        formData.append('file', file);
    }
    SES.once('dispatch-management.saveLaborAgreementWageCheck', () => $.ajax({
        url: '/api/dispatch-management/labor-agreements/' + id + '/wage-checks',
        method: 'POST',
        data: formData,
        processData: false,
        contentType: false,
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('laborAgreement.wageCheck.msg.saved'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('laborAgreementWageCheckModal')).hide();
                loadLaborAgreements();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function (err) {
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
        }
    }));
}

function downloadLaborAgreementWageCheckFile(documentId) {
    window.open('/api/documents/' + documentId + '/versions/1/download', '_blank');
}

function showLaborAgreementModal() {
    $('#labor-agreement-form')[0].reset();
    $('#labor-agreement-id').val('');
    $('#labor-agreement-version').val('');
    $('#labor-agreement-status').val('ACTIVE');
    laborAgreementOfficeOptions(null);
    $('#labor-agreement-modal-title').text(SES.i18n.t('laborAgreement.modal.title.new'));
    laborAgreementModal.show();
}

function editLaborAgreement(id) {
    const agreement = currentLaborAgreements.find(function (a) { return a.id === id; });
    if (!agreement) return;
    $('#labor-agreement-id').val(agreement.id);
    $('#labor-agreement-version').val(agreement.version != null ? agreement.version : '');
    laborAgreementOfficeOptions(agreement.dispatchOfficeId);
    $('#labor-agreement-target-scope').val(agreement.targetScope || '');
    $('#labor-agreement-valid-from').val(agreement.validFrom || '');
    $('#labor-agreement-valid-to').val(agreement.validTo || '');
    $('#labor-agreement-counterparty-type').val(agreement.counterpartyType || 'MAJORITY_UNION');
    $('#labor-agreement-counterparty-name').val(agreement.counterpartyName || '');
    $('#labor-agreement-concluded-date').val(agreement.concludedDate || '');
    $('#labor-agreement-notified-date').val(agreement.notifiedDate || '');
    $('#labor-agreement-notification-method').val(agreement.notificationMethod || '');
    $('#labor-agreement-wage-year').val(agreement.generalWageFiscalYear != null ? agreement.generalWageFiscalYear : '');
    $('#labor-agreement-status').val(agreement.status || 'ACTIVE');
    $('#labor-agreement-modal-title').text(SES.i18n.t('laborAgreement.modal.title.edit'));
    laborAgreementModal.show();
}

function saveLaborAgreement() {
    if (!$('#labor-agreement-form')[0].checkValidity()) {
        $('#labor-agreement-form')[0].reportValidity();
        return;
    }
    const id = $('#labor-agreement-id').val();
    const officeId = $('#labor-agreement-office').val();
    const wageYear = $('#labor-agreement-wage-year').val();
    const data = {
        dispatchOfficeId: officeId === '' ? null : Number(officeId),
        targetScope: $('#labor-agreement-target-scope').val() || null,
        validFrom: $('#labor-agreement-valid-from').val() || null,
        validTo: $('#labor-agreement-valid-to').val() || null,
        counterpartyType: $('#labor-agreement-counterparty-type').val(),
        counterpartyName: $('#labor-agreement-counterparty-name').val() || null,
        concludedDate: $('#labor-agreement-concluded-date').val() || null,
        notifiedDate: $('#labor-agreement-notified-date').val() || null,
        notificationMethod: $('#labor-agreement-notification-method').val() || null,
        generalWageFiscalYear: wageYear === '' ? null : Number(wageYear),
        status: $('#labor-agreement-status').val()
    };
    if (id) {
        data.version = Number($('#labor-agreement-version').val());
    }
    SES.once('dispatch-management.saveLaborAgreement', () => $.ajax({
        url: id ? '/api/dispatch-management/labor-agreements/' + id : '/api/dispatch-management/labor-agreements',
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('laborAgreement.msg.saved'));
                laborAgreementModal.hide();
                loadLaborAgreements();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function (err) {
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
            if (err && err.status === 409) {
                loadLaborAgreements();
            }
        }
    }));
}

function deleteLaborAgreement(id) {
    Swal.fire({
        title: SES.i18n.t('laborAgreement.confirm.deleteTitle'),
        text: SES.i18n.t('laborAgreement.confirm.deleteMsg'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.btn.delete'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then(function (result) {
        if (!result.isConfirmed) return;
        $.ajax({
            url: '/api/dispatch-management/labor-agreements/' + id,
            method: 'DELETE',
            success: function (res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('laborAgreement.msg.deleted'));
                    loadLaborAgreements();
                } else {
                    Toast.error(res.message || SES.i18n.t('common.msg.deleteFail'));
                }
            },
            error: function (err) {
                Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.deleteFail'));
            }
        });
    });
}

function uploadLaborAgreementFile(id, input) {
    if (!input.files || input.files.length === 0) return;
    const formData = new FormData();
    formData.append('file', input.files[0]);
    $.ajax({
        url: '/api/dispatch-management/labor-agreements/' + id + '/file',
        method: 'POST',
        data: formData,
        processData: false,
        contentType: false,
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('laborAgreement.msg.fileSaved'));
                loadLaborAgreements();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function (err) {
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
        },
        complete: function () {
            input.value = '';
        }
    });
}

function downloadLaborAgreementFile(id) {
    const agreement = currentLaborAgreements.find(function (a) { return a.id === id; });
    if (!agreement || !agreement.documentId) return;
    // 文書台帳の版download経由。取得可否はサーバ側の権限確認で決まる（#1026）。
    window.open('/api/documents/' + agreement.documentId + '/versions/1/download', '_blank');
}
