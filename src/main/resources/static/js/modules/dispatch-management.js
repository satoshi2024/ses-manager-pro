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
                <td class="py-3 text-muted text-nowrap">${SES.escapeHtml(office.licenseValidTo || '-')}</td>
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
        status: office.status || 'ACTIVE',
        version: office.version
    };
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
        status: $('#dispatch-office-status').val()
    };
    if (!isNew) {
        data.version = Number($('#dispatch-office-version').val());
    }
    $.ajax({
        url: isNew ? '/api/dispatch-management/offices' : '/api/dispatch-management/offices/' + id,
        method: isNew ? 'POST' : 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function (res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('dispatchMgmt.msg.saved'));
                dispatchOfficeModal.hide();
                loadDispatchOffices();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function (err) {
            console.error(err);
            // 入力エラー・競合（400・409）はサーバーの理由を表示し、通信エラーに丸めない。
            Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
            if (err && err.status === 409) {
                loadDispatchOffices();
            }
        }
    });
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
                    loadDispatchOffices();
                } else {
                    Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
                }
            },
            error: function (err) {
                console.error(err);
                Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.saveFail'));
                loadDispatchOffices();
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
                    loadDispatchOffices();
                } else {
                    Toast.error(res.message || SES.i18n.t('common.msg.deleteFail'));
                }
            },
            error: function (err) {
                console.error(err);
                // 使用中で消せない場合（409）はサーバーの理由を表示する。
                Toast.error(dispatchMgmtErrorMessage(err) || SES.i18n.t('common.msg.deleteFail'));
                loadDispatchOffices();
            }
        });
    });
}

function dispatchMgmtErrorMessage(err) {
    return err && err.responseJSON && err.responseJSON.message ? err.responseJSON.message : null;
}
