// 権限の無い操作のボタンは出さない（#1770）。サーバー側の403は別に効く。
function canWriteEmailTemplate(operation) {
    return SES.action?.can('email.' + operation) ?? true;
}

let templateModal = null;
let currentTemplates = [];
let editingTemplateVersion = null; // 編集画面を開いた時の版（#1696）

$(document).ready(function() {
    templateModal = new bootstrap.Modal(document.getElementById('templateModal'));
    $('#template-type').on('change', updateVariableHint);
    loadTemplates();
});

// 面談のひな形では面談で使える変数だけを案内する（#1371）。
function updateVariableHint() {
    const interviewTypes = ['面談案内', '面談変更', '面談取消', '採用面接案内'];
    const key = interviewTypes.includes($('#template-type').val())
        ? 'emailTemplate.hint.variablesInterview' : 'emailTemplate.hint.variables1';
    $('.email-template-variable-hint').text(SES.i18n.t(key));
}

function loadTemplates() {
    $('#template-table-body').html('<tr><td colspan="4" class="text-center text-muted py-4"><div class="spinner-border spinner-border-sm me-2"></div>' + SES.i18n.t('common.msg.loading') + '</td></tr>');
    
    $.ajax({
        url: '/api/email-templates',
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                renderTemplates(res.data);
            } else {
                Toast.error(res.message);
            }
        },
        error: function(err) {
            console.error(err);
        }
    });
}

function renderTemplates(list) {
    currentTemplates = list || [];
    const tbody = $('#template-table-body');
    tbody.empty();

    if (!list || list.length === 0) {
        tbody.append('<tr><td colspan="4" class="text-center text-muted py-4">' + SES.i18n.t('common.msg.noData') + '</td></tr>');
        return;
    }

    list.forEach(t => {
        let typeBadge = 'status-secondary';
        if (t.templateType === '提案') typeBadge = 'status-primary';
        if (t.templateType === '面接依頼') typeBadge = 'status-warning';
        if (t.templateType === 'お礼') typeBadge = 'status-success';
        if (t.templateType === '請求督促') typeBadge = 'status-danger';

        const tr = `
            <tr>
                <td class="px-4 py-3 text-white fw-bold">${SES.escapeHtml(t.templateName)}</td>
                <td class="py-3 text-nowrap"><span class="status-badge ${typeBadge}">${SES.i18n.e('emailTemplateType', t.templateType)}</span></td>
                <td class="py-3 text-muted text-truncate" style="max-width:300px;">${SES.escapeHtml(t.subjectTemplate)}</td>
                <td class="px-4 py-3 text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">
                    ${canWriteEmailTemplate('update') ? `<button class="btn btn-sm btn-outline-secondary" title="${SES.i18n.t('common.edit', '編集')}" aria-label="${SES.i18n.t('common.edit', '編集')}" onclick="editTemplate(${t.id})">
                        <i class="bi bi-pencil" aria-hidden="true"></i>
                    </button>` : ''}
                    ${canWriteEmailTemplate('delete') ? `<button class="btn btn-sm btn-outline-danger" title="${SES.i18n.t('common.delete', '削除')}" aria-label="${SES.i18n.t('common.delete', '削除')}" onclick="deleteTemplate(${t.id})">
                        <i class="bi bi-trash" aria-hidden="true"></i>
                    </button>` : ''}
                </div></td>
            </tr>
        `;
        tbody.append(tr);
    });
}

function showTemplateModal() {
    $('#template-form')[0].reset();
    $('#template-id').val('');
    editingTemplateVersion = null;
    $('#modal-title').text(SES.i18n.t('emailTemplate.modal.title.new', '新規テンプレート作成'));
    updateVariableHint();
    templateModal.show();
}

function editTemplate(id) {
    // JSONをonclick属性へ直接埋め込むと値に含まれるクォートで属性を脱出できてしまうため、
    // idのみを渡してキャッシュ済み一覧から検索する
    const data = currentTemplates.find(t => t.id === id);
    if (!data) return;
    $('#template-id').val(data.id);
    editingTemplateVersion = data.version;
    $('#template-name').val(data.templateName);
    $('#template-type').val(data.templateType);
    $('#subject-template').val(data.subjectTemplate);
    $('#body-template').val(data.bodyTemplate);
    $('#modal-title').text(SES.i18n.t('emailTemplate.modal.title.edit', 'テンプレート編集'));
    updateVariableHint();
    templateModal.show();
}

let templateSaving = false;

function saveTemplate() {
    // 応答を待つ間の二度押しで、同じテンプレートが2件できないようにする（#1831）
    if (templateSaving) return;
    if (!$('#template-form')[0].checkValidity()) {
        $('#template-form')[0].reportValidity();
        return;
    }
    
    const id = $('#template-id').val();
    const isNew = !id;
    
    const data = {
        templateName: $('#template-name').val(),
        templateType: $('#template-type').val(),
        subjectTemplate: $('#subject-template').val(),
        bodyTemplate: $('#body-template').val()
    };
    
    if (!isNew) {
        data.id = id;
        data.version = editingTemplateVersion;
    }

    templateSaving = true;
    const $save = $('#btn-save-template').prop('disabled', true);
    $.ajax({
        url: isNew ? '/api/email-templates' : `/api/email-templates/${id}`,
        method: isNew ? 'POST' : 'PUT',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('emailTemplate.msg.saveSuccess'));
                templateModal.hide();
                loadTemplates();
            } else {
                Toast.error(res.message || SES.i18n.t('common.msg.saveFail'));
            }
        },
        error: function(err) {
            console.error(err);
            // 入力エラー（400）等はサーバーの項目別メッセージを表示し、通信エラーに丸めない（#323）
            const message = err && err.responseJSON && err.responseJSON.message;
            Toast.error(message || SES.i18n.t('common.msg.networkError'));
        },
        complete: function() {
            templateSaving = false;
            $save.prop('disabled', false);
        }
    });
}

function deleteTemplate(id) {
    Swal.fire({
        title: SES.i18n.t('emailTemplate.confirm.deleteTitle'),
        text: SES.i18n.t('emailTemplate.confirm.deleteMsg'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.btn.delete'),
        cancelButtonText: SES.i18n.t('common.btn.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: `/api/email-templates/${id}`,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('emailTemplate.msg.deleteSuccess'));
                        loadTemplates();
                    } else {
                        Toast.error(res.message || SES.i18n.t('common.msg.deleteFail'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    if (!err || !err.status) {
                        Toast.error(SES.i18n.t('common.msg.networkError'));
                    }
                }
            });
        }
    });
}
