// 発行法人プロフィール画面（#823。管理者のみ）
// 法人ごとに1カードを表示し、プロフィール＋振込先口座＋既定備考をまとめて保存する。

const ISSUER_FORM_TYPES = ['INVOICE', 'QUOTATION', 'SALES_ORDER', 'TIMESHEET'];

$(document).ready(function() {
    loadIssuerProfiles();
});

function loadIssuerProfiles() {
    $.get('/api/system-configs/issuer-profiles', function(res) {
        if (res.code === 200 && res.data) {
            renderIssuerProfiles(res.data);
        } else {
            Toast.error(res.message || SES.i18n.t('common.msg.fetchFail'));
        }
    }).fail(function(err) {
        if (!err || !err.status) {
            Toast.error(SES.i18n.t('common.msg.networkError'));
        }
    });
}

function renderIssuerProfiles(profiles) {
    const $list = $('#issuerProfileList');
    if (!profiles.length) {
        $list.html('<div class="card bg-card border-dark shadow-sm"><div class="card-body text-muted">'
            + escapeHtml(SES.i18n.t('issuerProfile.msg.noLegalEntity')) + '</div></div>');
        return;
    }
    $list.html(profiles.map(profileCardHtml).join(''));
}

function profileCardHtml(p) {
    const remarks = p.defaultRemarks || {};
    const accounts = (p.bankAccounts && p.bankAccounts.length) ? p.bankAccounts : [{}];
    const registered = p.id != null;
    const title = escapeHtml(p.legalName || SES.i18n.t('issuerProfile.notRegistered'));
    const meta = SES.i18n.t('issuerProfile.legalEntity') + ' ID: ' + escapeHtml(p.legalEntityId)
        + (registered ? ' / ' + SES.i18n.t('issuerProfile.profileVersion') + ': ' + escapeHtml(p.profileVersion)
                      : ' / ' + SES.i18n.t('issuerProfile.notRegistered'));
    return `
    <div class="card bg-card border-dark shadow-sm mb-4 issuer-profile-card"
         data-id="${p.id != null ? p.id : ''}" data-legal-entity-id="${escapeHtml(p.legalEntityId)}"
         data-version="${p.version != null ? p.version : ''}"
         data-logo-document-id="${p.logoDocumentId != null ? p.logoDocumentId : ''}"
         data-seal-document-id="${p.sealDocumentId != null ? p.sealDocumentId : ''}">
        <div class="card-header d-flex justify-content-between align-items-center">
            <span class="text-light fw-semibold">${title}</span>
            <span class="text-muted small">${escapeHtml(meta)}</span>
        </div>
        <div class="card-body">
            <div class="row g-3">
                ${fieldHtml('legalName', 'issuerProfile.legalName', p.legalName, 'col-md-6', 'text', true)}
                ${fieldHtml('registrationNumber', 'issuerProfile.registrationNumber', p.registrationNumber, 'col-md-3', 'text', false, 'issuerProfile.registrationNumberHint')}
                ${fieldHtml('staffName', 'issuerProfile.staffName', p.staffName, 'col-md-3')}
                ${fieldHtml('postalCode', 'issuerProfile.postalCode', p.postalCode, 'col-md-2')}
                ${fieldHtml('addressLine1', 'issuerProfile.addressLine1', p.addressLine1, 'col-md-5')}
                ${fieldHtml('addressLine2', 'issuerProfile.addressLine2', p.addressLine2, 'col-md-5')}
                ${fieldHtml('phone', 'issuerProfile.phone', p.phone, 'col-md-3', 'tel')}
                ${fieldHtml('fax', 'issuerProfile.fax', p.fax, 'col-md-3', 'tel')}
                ${fieldHtml('representativeTitle', 'issuerProfile.representativeTitle', p.representativeTitle, 'col-md-3')}
                ${fieldHtml('representativeName', 'issuerProfile.representativeName', p.representativeName, 'col-md-3')}
                ${imageHtml(p, 'logo', 'issuerProfile.logo', p.logoDocumentId)}
                ${imageHtml(p, 'seal', 'issuerProfile.seal', p.sealDocumentId)}
                ${fieldHtml('effectiveFrom', 'issuerProfile.effectiveFrom', p.effectiveFrom, 'col-md-3', 'date')}
                ${fieldHtml('effectiveTo', 'issuerProfile.effectiveTo', p.effectiveTo, 'col-md-3', 'date')}
            </div>

            <h6 class="text-light mt-4 mb-2">${escapeHtml(SES.i18n.t('issuerProfile.bankAccounts'))}</h6>
            <div class="table-responsive">
                <table class="table table-dark table-sm align-middle mb-2">
                    <thead><tr class="text-muted small">
                        <th>${escapeHtml(SES.i18n.t('issuerProfile.defaultAccount'))}</th>
                        <th>${escapeHtml(SES.i18n.t('issuerProfile.bankName'))}</th>
                        <th>${escapeHtml(SES.i18n.t('issuerProfile.branchName'))}</th>
                        <th>${escapeHtml(SES.i18n.t('issuerProfile.accountType'))}</th>
                        <th>${escapeHtml(SES.i18n.t('issuerProfile.accountNumber'))}</th>
                        <th>${escapeHtml(SES.i18n.t('issuerProfile.accountHolderKana'))}</th>
                        <th></th>
                    </tr></thead>
                    <tbody class="bank-account-body">
                        ${accounts.map(function(a) { return bankAccountRowHtml(p.legalEntityId, a); }).join('')}
                    </tbody>
                </table>
            </div>
            <button type="button" class="btn btn-outline-secondary btn-sm" onclick="addBankAccountRow(this)">
                <i class="bi bi-plus-lg me-1"></i>${escapeHtml(SES.i18n.t('issuerProfile.addAccount'))}
            </button>

            <h6 class="text-light mt-4 mb-2">${escapeHtml(SES.i18n.t('issuerProfile.defaultRemarks'))}</h6>
            <div class="row g-3">
                ${ISSUER_FORM_TYPES.map(function(formType) {
                    return `<div class="col-md-6">
                        <label class="form-label text-muted small">${escapeHtml(SES.i18n.t('issuerProfile.remarks.' + formType))}</label>
                        <textarea class="form-control form-control-sm bg-dark border-secondary text-light"
                                  data-remarks="${formType}" rows="2">${escapeHtml(remarks[formType] || '')}</textarea>
                    </div>`;
                }).join('')}
            </div>

            <div class="text-end mt-4">
                <button type="button" class="btn btn-primary shadow-sm" onclick="saveIssuerProfile(this)">
                    <i class="bi bi-save me-1"></i>${escapeHtml(SES.i18n.t('common.btn.save'))}
                </button>
            </div>
        </div>
    </div>`;
}

// ロゴ・角印（#858項目3）。文書IDの数値入力は廃止し、アップロード・差し替え・削除と
// プレビューで扱う。実体は文書台帳に置かれ、発行済み帳票は当時の画像で再発行される。
function imageHtml(p, kind, labelKey, documentId) {
    const registered = p.id != null;
    const hasImage = documentId != null;
    const preview = hasImage
        ? `<img src="/api/system-configs/issuer-profiles/${escapeHtml(p.legalEntityId)}/images/${kind}?v=${escapeHtml(documentId)}"
                alt="" class="img-thumbnail bg-white" style="max-height:64px;max-width:160px;object-fit:contain">`
        : `<span class="text-muted small">${escapeHtml(SES.i18n.t('issuerProfile.imageNotRegistered'))}</span>`;
    const controls = registered
        ? `<div class="d-flex flex-wrap gap-2 mt-2">
               <input type="file" class="form-control form-control-sm bg-dark border-secondary text-light"
                      style="max-width:260px" accept="image/png,image/jpeg" data-image-file="${kind}">
               <button type="button" class="btn btn-outline-info btn-sm"
                       onclick="uploadIssuerImage(this, '${kind}')">
                   <i class="bi bi-upload me-1"></i>${escapeHtml(SES.i18n.t(hasImage ? 'issuerProfile.replaceImage' : 'issuerProfile.uploadImage'))}
               </button>
               ${hasImage ? `<button type="button" class="btn btn-outline-danger btn-sm"
                       onclick="deleteIssuerImage(this, '${kind}')">
                   <i class="bi bi-trash me-1"></i>${escapeHtml(SES.i18n.t('issuerProfile.deleteImage'))}
               </button>` : ''}
           </div>`
        : `<div class="text-muted small mt-2">${escapeHtml(SES.i18n.t('issuerProfile.msg.saveFirstForImage'))}</div>`;
    return `<div class="col-md-6">
        <label class="form-label text-muted small">${escapeHtml(SES.i18n.t(labelKey))}</label>
        <div>${preview}</div>
        ${controls}
        <div class="form-text text-muted">${escapeHtml(SES.i18n.t('issuerProfile.imageHint'))}</div>
    </div>`;
}

function uploadIssuerImage(button, kind) {
    const $card = $(button).closest('.issuer-profile-card');
    const legalEntityId = $card.data('legal-entity-id');
    const fileInput = $card.find('[data-image-file="' + kind + '"]')[0];
    if (!fileInput || !fileInput.files.length) {
        Toast.error(SES.i18n.t('error.issuerProfile.imageRequired'));
        return;
    }
    const formData = new FormData();
    formData.append('file', fileInput.files[0]);
    $.ajax({
        url: '/api/system-configs/issuer-profiles/' + legalEntityId + '/images/' + kind,
        method: 'POST',
        data: formData,
        processData: false,
        contentType: false,
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('issuerProfile.msg.imageUploadSuccess'));
                loadIssuerProfiles();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(xhr) {
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('common.msg.saveFail'));
        }
    });
}

function deleteIssuerImage(button, kind) {
    const $card = $(button).closest('.issuer-profile-card');
    const legalEntityId = $card.data('legal-entity-id');
    const legalName = $card.find('.card-header span').first().text().trim();
    const kindLabel = SES.i18n.t(kind === 'seal' ? 'issuerProfile.seal' : 'issuerProfile.logo',
        kind === 'seal' ? '角印画像' : 'ロゴ画像');
    SES.util.confirm(
        SES.i18n.t('issuerProfile.deleteImageConfirm', [legalName, kindLabel],
            '「' + legalName + '」の' + kindLabel
                + 'を外しますか？今後発行する帳票にはこの画像が入らなくなります（発行済み帳票は当時の画像で再発行されます）。'),
        function () { deleteIssuerImageConfirmed(legalEntityId, kind); },
        { confirmButtonText: SES.i18n.t('issuerProfile.deleteImage', '画像を外す'),
          confirmButtonColor: '#dc3545' });
}

function deleteIssuerImageConfirmed(legalEntityId, kind) {
    $.ajax({
        url: '/api/system-configs/issuer-profiles/' + legalEntityId + '/images/' + kind,
        method: 'DELETE',
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('issuerProfile.msg.imageDeleteSuccess'));
                loadIssuerProfiles();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(xhr) {
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('common.msg.saveFail'));
        }
    });
}

function fieldHtml(name, labelKey, value, colClass, type, required, hintKey) {
    const hint = hintKey ? `<div class="form-text text-muted">${escapeHtml(SES.i18n.t(hintKey))}</div>` : '';
    return `<div class="${colClass}">
        <label class="form-label text-muted small">${escapeHtml(SES.i18n.t(labelKey))}${required ? ' *' : ''}</label>
        <input type="${type || 'text'}" class="form-control form-control-sm bg-dark border-secondary text-light"
               data-field="${name}" value="${value != null ? escapeHtml(value) : ''}">
        ${hint}
    </div>`;
}

function bankAccountRowHtml(legalEntityId, a) {
    a = a || {};
    const cell = function(name, value) {
        return `<td><input type="text" class="form-control form-control-sm bg-dark border-secondary text-light"
                    data-bank-field="${name}" value="${value != null ? escapeHtml(value) : ''}"></td>`;
    };
    return `<tr class="bank-account-row" data-bank-id="${a.id != null ? escapeHtml(a.id) : ''}">
        <td class="text-center"><input type="radio" class="form-check-input" name="defaultAccount-${escapeHtml(legalEntityId)}"
                data-bank-field="defaultFlag" ${a.defaultFlag === 1 ? 'checked' : ''}></td>
        ${cell('bankName', a.bankName)}
        ${cell('branchName', a.branchName)}
        ${cell('accountType', a.accountType)}
        ${cell('accountNumber', a.accountNumber)}
        ${cell('accountHolderKana', a.accountHolderKana)}
        <td><button type="button" class="btn btn-outline-danger btn-sm" onclick="removeBankAccountRow(this)"
                title="${escapeHtml(SES.i18n.t('issuerProfile.removeAccount'))}"><i class="bi bi-trash"></i></button></td>
    </tr>`;
}

function addBankAccountRow(button) {
    const $card = $(button).closest('.issuer-profile-card');
    $card.find('.bank-account-body').append(bankAccountRowHtml($card.data('legal-entity-id'), {}));
}

function removeBankAccountRow(button) {
    const $body = $(button).closest('.bank-account-body');
    $(button).closest('.bank-account-row').remove();
    if (!$body.find('.bank-account-row').length) {
        const legalEntityId = $body.closest('.issuer-profile-card').data('legal-entity-id');
        $body.append(bankAccountRowHtml(legalEntityId, {}));
    }
}

function saveIssuerProfile(button) {
    const $card = $(button).closest('.issuer-profile-card');
    const text = function(name) {
        const value = $card.find('[data-field="' + name + '"]').val();
        return value != null && String(value).trim() !== '' ? String(value).trim() : null;
    };
    const defaultRemarks = {};
    $card.find('[data-remarks]').each(function() {
        const value = $(this).val();
        if (value != null && String(value).trim() !== '') {
            defaultRemarks[$(this).data('remarks')] = String(value).trim();
        }
    });
    const bankAccounts = [];
    $card.find('.bank-account-row').each(function(index) {
        const $row = $(this);
        const bankText = function(name) {
            const value = $row.find('[data-bank-field="' + name + '"]').val();
            return value != null && String(value).trim() !== '' ? String(value).trim() : null;
        };
        const rawId = $row.attr('data-bank-id');
        bankAccounts.push({
            id: rawId ? Number(rawId) : null,
            bankName: bankText('bankName'),
            branchName: bankText('branchName'),
            accountType: bankText('accountType'),
            accountNumber: bankText('accountNumber'),
            accountHolderKana: bankText('accountHolderKana'),
            defaultFlag: $row.find('[data-bank-field="defaultFlag"]').prop('checked') ? 1 : 0,
            sortOrder: index
        });
    });
    const payload = {
        id: $card.data('id') === '' ? null : Number($card.data('id')),
        legalEntityId: Number($card.data('legal-entity-id')),
        legalName: text('legalName'),
        postalCode: text('postalCode'),
        addressLine1: text('addressLine1'),
        addressLine2: text('addressLine2'),
        phone: text('phone'),
        fax: text('fax'),
        representativeTitle: text('representativeTitle'),
        representativeName: text('representativeName'),
        registrationNumber: text('registrationNumber'),
        logoDocumentId: $card.data('logo-document-id') === '' ? null : Number($card.data('logo-document-id')),
        sealDocumentId: $card.data('seal-document-id') === '' ? null : Number($card.data('seal-document-id')),
        staffName: text('staffName'),
        effectiveFrom: text('effectiveFrom'),
        effectiveTo: text('effectiveTo'),
        version: $card.data('version') === '' ? null : Number($card.data('version')),
        defaultRemarks: defaultRemarks,
        bankAccounts: bankAccounts
    };
    $.ajax({
        url: '/api/system-configs/issuer-profiles',
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(payload),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('issuerProfile.msg.saveSuccess'));
                loadIssuerProfiles();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(xhr) {
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('common.msg.saveFail'));
        }
    });
}

function escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, function(c) {
        return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
}
