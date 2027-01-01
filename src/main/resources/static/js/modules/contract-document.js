let allTemplates = [];
let allContracts = [];
let sendTarget = null;

const roleFlags = $('#roleFlags');
const CAN_SEND = roleFlags.data('canSend') === true;
const CAN_SYNC = roleFlags.data('canSync') === true;
const CLOUDSIGN_ENABLED = roleFlags.data('cloudsignEnabled') === true;
const CAN_MANAGE_TEMPLATES = roleFlags.data('canManageTemplates') === true;

$(document).ready(function() {
    loadContracts();
    loadTemplates();

    // 結果不明runbookの表示制御
    $('#sendConfirmCheck').on('change', function() {
        $('#sendConfirmButton').prop('disabled', !$(this).prop('checked'));
    });
});

function loadContracts() {
    $.get('/api/contracts/options', function(res) {
        if (res.code === 200) {
            allContracts = res.data || [];
            let options = '<option value="">' + SES.escapeHtml(SES.i18n.t('contractDocument.selectContractPlaceholder')) + '</option>';
            allContracts.forEach(c => {
                options += `<option value="${c.id}">${SES.escapeHtml(contractOptionLabel(c))}</option>`;
            });
            $('#contractIdSelect').html(options);
            $('#newDocContractId').html(options);

            const urlParams = new URLSearchParams(window.location.search);
            const contractId = urlParams.get('contractId');
            if (contractId) {
                $('#contractIdSelect').val(contractId);
                loadDocuments();
            } else if (allContracts.length > 0) {
                $('#contractIdSelect').val(String(allContracts[0].id));
                loadDocuments();
            }
        }
    });
}

// 契約ステータスはDB値が日本語のため表示言語へ写す（#738。構造化フィールドが無い応答は従来のname）。
function contractOptionLabel(c) {
    if (!c.contractNo && !c.customerName && !c.engineerName) return c.name || '';
    const status = c.status ? SES.i18n.e('contractStatus', c.status) : '';
    return (c.contractNo || 'No Number') + (status ? ' - ' + status : '')
        + ' / ' + (c.customerName || '') + ' / ' + (c.engineerName || '');
}

function loadTemplates() {
    // 管理者は無効分も取得して有効化/無効化できる。選択肢には有効なものだけ出す。
    $.get('/api/contract-documents/templates', { includeInactive: CAN_MANAGE_TEMPLATES }, function(res) {
        if (res.code === 200) {
            allTemplates = res.data;
            let options = '<option value="">' + SES.escapeHtml(SES.i18n.t('common.select')) + '</option>';
            let trs = '';
            allTemplates.forEach(t => {
                const active = t.activeFlag === 1;
                if (active) {
                    options += `<option value="${t.id}">${SES.escapeHtml(t.name)} (Ver ${SES.escapeHtml(String(t.version))})</option>`;
                }
                const status = active
                    ? `<span class="badge bg-success">${SES.escapeHtml(SES.i18n.t('contractTemplate.statusActive'))}</span>`
                    : `<span class="badge bg-secondary">${SES.escapeHtml(SES.i18n.t('contractTemplate.statusInactive'))}</span>`;
                const action = CAN_MANAGE_TEMPLATES
                    ? `<button type="button" class="btn btn-sm ${active ? 'btn-outline-warning' : 'btn-outline-success'}" onclick="toggleTemplateActive(${t.id}, ${active ? 'false' : 'true'})">${SES.escapeHtml(SES.i18n.t(active ? 'contractTemplate.deactivate' : 'contractTemplate.activate'))}</button>`
                    : '';
                trs += `<tr>
                    <td>${t.id}</td>
                    <td>${SES.escapeHtml(t.name)}</td>
                    <td>${SES.escapeHtml(SES.i18n.e('contractType', t.contractType))}</td>
                    <td>${SES.escapeHtml(templateAudienceLabel(t.audience))}</td>
                    <td>${SES.escapeHtml(String(t.version))}</td>
                    <td>${status}</td>
                    <td class="text-end">${action}</td>
                </tr>`;
            });
            $('#newDocTemplateId').html(options);
            $('#template-table-body').html(trs);
        }
    });
}

function loadDocuments() {
    const contractId = $('#contractIdSelect').val();
    if (!contractId) {
        $('#document-table-body').html('<tr><td colspan="6" class="text-center text-muted py-4">' + SES.escapeHtml(SES.i18n.t('contractDocument.selectContractFirst')) + '</td></tr>');
        return;
    }
    $.get(`/api/contract-documents/contract/${contractId}`, function(res) {
        if (res.code === 200) {
            if (res.data.length === 0) {
                $('#document-table-body').html('<tr><td colspan="6" class="text-center text-muted py-4">' + SES.escapeHtml(SES.i18n.t('contractDocument.noDocuments')) + '</td></tr>');
                return;
            }
            let html = '';
            res.data.forEach(d => {
                html += renderRow(d);
            });
            $('#document-table-body').html(html);

            // 結果不明行があればrunbookを表示
            const hasUnknown = res.data.some(d => d.dispatchState === 'RECONCILIATION_REQUIRED');
            $('#reconciliationRunbook').toggle(hasUnknown);
        }
    });
}

function renderRow(d) {
    const sentAt = d.sentAt ? d.sentAt.replace('T', ' ').substring(0, 16) : '-';
    const lastSync = d.lastSyncedAt ? d.lastSyncedAt.replace('T', ' ').substring(0, 16) : '-';

    // 業務状態バッジ（色だけに依存せずtext/iconも併用。HFP-02-AC-10-04）
    const statusLabel = statusLabelOf(d.status);
    let statusBadge = `<span class="badge bg-secondary">${SES.escapeHtml(statusLabel)}</span>`;
    if (d.status === '締結済') {
        statusBadge = `<span class="badge bg-success"><i class="bi bi-check-circle me-1"></i>${SES.escapeHtml(statusLabel)}</span>`;
    } else if (d.status === '取消・却下') {
        // 却下理由がある場合は「却下」と理由を出し、無い場合は理由登録なしと分かる表示にする（#1182）
        const cancelLabel = d.cancelKind === 'DECLINED'
            ? SES.i18n.t('contractDocument.statusDeclined')
            : (d.cancelKind ? SES.i18n.t('contractDocument.statusCanceledNoReason') : statusLabel);
        statusBadge = `<span class="badge bg-danger">${SES.escapeHtml(cancelLabel)}</span>`;
        if (d.declineComment) {
            statusBadge += `<div class="text-danger small mt-1">${SES.escapeHtml(SES.i18n.t('contractDocument.declineReason'))}: ${SES.escapeHtml(d.declineComment)}</div>`;
        }
    } else if (d.status === '要確認' || d.dispatchState === 'RECONCILIATION_REQUIRED') {
        statusBadge = `<span class="badge bg-danger"><i class="bi bi-exclamation-triangle me-1"></i>${SES.escapeHtml(SES.i18n.t('contractDocument.unknownResult'))}</span>`;
    } else if (d.status === '先方確認中') {
        statusBadge = `<span class="badge bg-info text-dark"><i class="bi bi-hourglass-split me-1"></i>${SES.escapeHtml(statusLabel)}</span>`;
    }

    // 配送工程
    const dispatchLabel = dispatchLabelOf(d.dispatchState);
    let dispatchHtml = `<span class="text-muted small">${dispatchLabel}</span>`;
    if (d.dispatchState === 'RECONCILIATION_REQUIRED' && d.operationId) {
        dispatchHtml += `<div class="text-danger small mt-1">OP: ${SES.escapeHtml(d.operationId)}</div>`;
    }

    // 操作ボタン（API認可が正。UIは表示制御のみ。送信は下書き+NONEのみ。HFP-02-BUG-07）
    let actions = '';
    if (CLOUDSIGN_ENABLED && CAN_SEND && d.dispatchState === 'NONE' && d.status === '下書き') {
        actions += `<button class="btn btn-sm btn-outline-success" onclick="openSendConfirm(${d.id})"><i class="bi bi-send" aria-hidden="true"></i> ${SES.escapeHtml(SES.i18n.t('contractDocument.send'))}</button>`;
    }
    // 同期は外部書類IDがある行だけ（ID不明の結果不明行で押しても必ず失敗するため出さない。#1181）
    if (CLOUDSIGN_ENABLED && CAN_SYNC && d.cloudsignDocumentId
            && (d.dispatchState === 'SENT' || d.dispatchState === 'RECONCILIATION_REQUIRED')) {
        actions += `<button class="btn btn-sm btn-outline-info" onclick="syncDoc(${d.id})"><i class="bi bi-arrow-repeat" aria-hidden="true"></i> ${SES.escapeHtml(SES.i18n.t('contractDocument.sync'))}</button>`;
    }
    // 結果不明で外部ID不明: 引き継ぎ／外部に無いことの確認による送り直し（#1181）
    if (CAN_SYNC && d.dispatchState === 'RECONCILIATION_REQUIRED' && !d.cloudsignDocumentId) {
        if (CLOUDSIGN_ENABLED) {
            actions += `<button class="btn btn-sm btn-outline-warning" onclick="reconcileAttach(${d.id})">${SES.escapeHtml(SES.i18n.t('contractDocument.reconcileAttach'))}</button>`;
        }
        actions += `<button class="btn btn-sm btn-outline-danger" onclick="reconcileAbandon(${d.id})">${SES.escapeHtml(SES.i18n.t('contractDocument.reconcileAbandon'))}</button>`;
    }
    // 送信後の取消はCloudSign画面で行う案内（取消APIは未採用。#1182）
    if (d.dispatchState === 'SENT') {
        actions += `<div class="text-muted small w-100 text-end">${SES.escapeHtml(SES.i18n.t('contractDocument.cancelGuidance'))}</div>`;
    }
    // 三artifact（availabilityごと）。原本未生成行では「原本」を出さない（#420）
    if (d.sourcePdfSha256) {
        actions += `<button class="btn btn-sm btn-outline-primary" onclick="downloadArtifact(${d.id},'source')"><i class="bi bi-file-earmark-pdf" aria-hidden="true"></i> ${SES.escapeHtml(SES.i18n.t('contractDocument.source'))}</button>`;
    }
    if (d.signedPdfAvailable) {
        actions += `<button class="btn btn-sm btn-outline-primary" onclick="downloadArtifact(${d.id},'signed')"><i class="bi bi-file-earmark-check" aria-hidden="true"></i> ${SES.escapeHtml(SES.i18n.t('contractDocument.signed'))}</button>`;
    }
    if (d.certificateAvailable) {
        actions += `<button class="btn btn-sm btn-outline-primary" onclick="downloadArtifact(${d.id},'certificate')"><i class="bi bi-award"></i> ${SES.escapeHtml(SES.i18n.t('contractDocument.certificate'))}</button>`;
    }

    return `<tr>
        <td class="px-4">${d.id}</td>
        <td>${SES.escapeHtml(d.recipientName)}<div class="text-muted small">${SES.escapeHtml(d.recipientEmail || '')}</div></td>
        <td>${statusBadge}</td>
        <td>${dispatchHtml}</td>
        <td>${lastSync}</td>
        <td class="px-4 text-end"><div class="d-flex flex-wrap justify-content-end align-items-center gap-1">${actions}</div></td>
    </tr>`;
}

function statusLabelOf(status) {
    const keys = {
        '下書き': 'contractDocument.statusDraft',
        '締結済': 'contractDocument.statusCompleted',
        '取消・却下': 'contractDocument.statusCanceled',
        '先方確認中': 'contractDocument.statusConfirming',
        '要確認': 'contractDocument.statusNeedsReview'
    };
    return keys[status] ? SES.i18n.t(keys[status]) : String(status || '');
}

function dispatchLabelOf(state) {
    const keys = {
        NONE: 'contractDocument.dispatchNone', QUEUED: 'contractDocument.dispatchQueued',
        CREATING: 'contractDocument.dispatchPreparing', DOCUMENT_CREATED: 'contractDocument.dispatchPreparing',
        UPLOADING: 'contractDocument.dispatchPreparing', FILE_UPLOADED: 'contractDocument.dispatchPreparing',
        ADDING_PARTICIPANT: 'contractDocument.dispatchPreparing', READY_TO_SEND: 'contractDocument.dispatchPreparing',
        SENDING: 'contractDocument.dispatchSending', SENT: 'contractDocument.dispatchSent',
        COMPLETED: 'contractDocument.statusCompleted', CANCELED: 'contractDocument.statusCanceled',
        RETRY_WAIT: 'contractDocument.dispatchRetry', FAILED_FINAL: 'contractDocument.dispatchFailed',
        RECONCILIATION_REQUIRED: 'contractDocument.unknownResult'
    };
    return keys[state] ? SES.escapeHtml(SES.i18n.t(keys[state])) : SES.escapeHtml(String(state || ''));
}

function openCreateModal() {
    const cid = $('#contractIdSelect').val();
    if (cid) {
        $('#newDocContractId').val(cid);
    }
    $('#newDocTemplateId').val('');
    $('#newDocRecipientName').val('');
    $('#newDocRecipientEmail').val('');
    new bootstrap.Modal(document.getElementById('createDocModal')).show();
}

function createDocument() {
    const cid = $('#newDocContractId').val();
    const tid = $('#newDocTemplateId').val();
    const rname = $('#newDocRecipientName').val();
    const remail = $('#newDocRecipientEmail').val();

    if(!cid || !tid || !rname || !remail) {
        SES.toast.warning(SES.i18n.t('contractDocument.fillAll'));
        return;
    }

    $.ajax({
        url: '/api/contract-documents',
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({
            contractId: Number(cid),
            templateId: Number(tid),
            recipientName: rname,
            recipientEmail: remail
        }),
        success: function(res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('createDocModal')).hide();
                SES.toast.success(SES.i18n.t('contractDocument.created'));
                $('#contractIdSelect').val(cid);
                loadDocuments();
            }
        }
    });
}

/** 送信確認modal: 契約番号/原本SHA-256 prefix/宛先名・会社/言語を表示し、確認後durable queueへ。 */
function openSendConfirm(id) {
    $.get(`/api/contract-documents/${id}`, function(res) {
        if (res.code === 200) {
            const d = res.data;
            sendTarget = {
                id: d.id,
                contractNo: d.contractNo || String(d.contractId),
                templateVersion: d.templateVersion,
                recipientName: d.recipientName,
                recipientEmail: d.recipientEmail,
                title: d.sendTitle || ('契約書 ' + (d.contractNo || '')),
                languageCode: 'ja'
            };
            const hashPrefix = d.sourcePdfSha256 ? d.sourcePdfSha256.substring(0, 8) : '-';
            const company = d.recipientCompany || '-';
            $('#sendConfirmBody').html(`
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.contractNo'))}</th><td class="px-3 py-2">${SES.escapeHtml(sendTarget.contractNo)}</td></tr>
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.sendTitle'))}</th><td class="px-3 py-2">${SES.escapeHtml(sendTarget.title)}</td></tr>
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.sourceHash'))}</th><td class="px-3 py-2"><code>${SES.escapeHtml(hashPrefix)}...</code></td></tr>
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.recipientName'))}</th><td class="px-3 py-2">${SES.escapeHtml(d.recipientName)}</td></tr>
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.recipientCompany'))}</th><td class="px-3 py-2">${SES.escapeHtml(company)}</td></tr>
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.recipientEmail'))}</th><td class="px-3 py-2">${SES.escapeHtml(d.recipientEmail)}</td></tr>
                <tr><th class="px-3 py-2 text-muted small">${SES.escapeHtml(SES.i18n.t('contractDocument.sendLanguage'))}</th><td class="px-3 py-2">${SES.escapeHtml(SES.i18n.t('contractDocument.languageJa'))}</td></tr>
            `);
            $('#sendConfirmCheck').prop('checked', false);
            $('#sendConfirmButton').prop('disabled', true);
            new bootstrap.Modal(document.getElementById('sendConfirmModal')).show();
        }
    });
}

/** queue受付のみ。provider送信完了を偽装しない（HFP-02-AC-10-02）。 */
function confirmSend() {
    if (!sendTarget) {
        return;
    }
    $.ajax({
        url: `/api/contract-documents/${sendTarget.id}/send`,
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({
            contractNo: sendTarget.contractNo,
            templateVersion: sendTarget.templateVersion,
            recipientName: sendTarget.recipientName,
            recipientEmail: sendTarget.recipientEmail,
            title: sendTarget.title,
            languageCode: sendTarget.languageCode
        }),
        success: function(res) {
            if (res.code === 200) {
                bootstrap.Modal.getInstance(document.getElementById('sendConfirmModal')).hide();
                SES.toast.success(res.message || SES.i18n.t('contractDocument.sendAccepted'));
                loadDocuments();
            }
        }
    });
}

function syncDoc(id) {
    $.post(`/api/contract-documents/${id}/sync`, function(r) {
        if (r.code === 200) {
            SES.toast.success(SES.i18n.t('contractDocument.synced'));
            loadDocuments();
        }
    });
}

/** 結果不明の手動引き継ぎ（#1181）: CloudSign側で確認した書類IDを入力して紐付ける。 */
function reconcileAttach(id) {
    SES.util.prompt(SES.i18n.t('contractDocument.reconcileAttachPrompt'), function (externalId) {
        reconcileAttachConfirmed(id, externalId);
    });
}

function reconcileAttachConfirmed(id, externalId) {
    $.ajax({
        url: `/api/contract-documents/${id}/reconcile/attach`,
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ cloudsignDocumentId: externalId.trim() }),
        success: function(res) {
            if (res.code === 200) {
                SES.toast.success(SES.i18n.t('contractDocument.reconcileAttached'));
                loadDocuments();
            }
        }
    });
}

/** 結果不明の「外部に無い」確認による送り直し（#1181）。 */
function reconcileAbandon(id) {
    SES.util.confirm(SES.i18n.t('contractDocument.reconcileAbandonConfirm'), function () {
        reconcileAbandonConfirmed(id);
    }, { confirmButtonColor: '#dc3545' });
}

function reconcileAbandonConfirmed(id) {
    $.ajax({
        url: `/api/contract-documents/${id}/reconcile/abandon`,
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ confirmedAbsent: true }),
        success: function(res) {
            if (res.code === 200) {
                SES.toast.success(SES.i18n.t('contractDocument.reconcileAbandoned'));
                loadDocuments();
            }
        }
    });
}

async function downloadArtifact(id, kind) {
    // 別タブに生JSONエラーを露出しない。取得失敗は画面上のトーストで知らせる（#420）。
    try {
        const response = await fetch(`/api/contract-documents/${id}/artifacts/${kind}`, {
            credentials: 'same-origin',
            cache: 'no-store'
        });
        if (!response.ok) {
            let message = SES.i18n.t('contractDocument.fileNotFound');
            try {
                const body = await response.json();
                if (body && body.message) message = body.message;
            } catch (e) { /* JSONでないエラーは既定文言 */ }
            SES.toast.error(message);
            return;
        }
        const blob = await response.blob();
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `document-${id}-${kind}.pdf`;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (e) {
        SES.toast.error(SES.i18n.t('contractDocument.downloadFailed'));
    }
}

function templateAudienceLabel(audience) {
    // 既存行の audience 未設定は顧客向け扱い（サーバ側の正規化と同じ）。
    return audience === 'BP'
        ? SES.i18n.t('contractTemplate.audienceBp')
        : SES.i18n.t('contractTemplate.audienceCustomer');
}

/** 種別で使える差し込み項目一覧をサーバから取得して表示する（#829）。 */
function loadTemplateFields() {
    const audience = $('#newTplAudience').val() || 'CUSTOMER';
    $.get('/api/contract-documents/templates/fields', { audience: audience }, function(res) {
        if (res.code !== 200) {
            return;
        }
        let html = '';
        let currentCategory = '';
        (res.data || []).forEach(f => {
            if (f.category !== currentCategory) {
                currentCategory = f.category;
                html += `<span class="badge bg-secondary align-self-center">${SES.escapeHtml(f.categoryLabel)}</span>`;
            }
            html += `<button type="button" class="btn btn-sm btn-outline-secondary" data-placeholder="${SES.escapeHtml(f.placeholder)}" title="${SES.escapeHtml(f.placeholder)}">${SES.escapeHtml(f.label)}</button>`;
        });
        $('#templateFieldList').html(html);
        $('#templateFieldList button').on('click', function() {
            insertTemplatePlaceholder($(this).data('placeholder'));
        });
    });
}

/** 差し込み項目を本文のカーソル位置へ挿入する。 */
function insertTemplatePlaceholder(placeholder) {
    const textarea = document.getElementById('newTplHtml');
    if (!textarea || !placeholder) {
        return;
    }
    const start = textarea.selectionStart || 0;
    const end = textarea.selectionEnd || 0;
    textarea.value = textarea.value.substring(0, start) + placeholder + textarea.value.substring(end);
    textarea.focus();
    textarea.selectionStart = textarea.selectionEnd = start + placeholder.length;
}

function resetCreateTemplateForm() {
    $('#newTplName').val('');
    $('#newTplType').val('');
    $('#newTplHtml').val('');
    $('#newTplAudience').val('CUSTOMER');
    $('#newTplPaperSize').val('A4');
    $('#createTemplateFormArea').hide();
}

function openTemplateModal() {
    // ×・背景・Escで閉じた場合も未保存入力を残さない（#599）
    resetCreateTemplateForm();
    new bootstrap.Modal(document.getElementById('templatesModal')).show();
}

function showCreateTemplateForm() {
    // 前回の入力を残さない（#418）
    resetCreateTemplateForm();
    $('#createTemplateFormArea').show();
    loadTemplateFields();
}
function hideCreateTemplateForm() {
    // キャンセル・登録成功時も入力値を残さない
    resetCreateTemplateForm();
}

function createTemplate() {
    const data = {
        name: $('#newTplName').val(),
        contractType: $('#newTplType').val(),
        htmlContent: $('#newTplHtml').val(),
        audience: $('#newTplAudience').val(),
        paperSize: $('#newTplPaperSize').val()
    };

    if (!data.name.trim() || !data.contractType.trim() || !data.htmlContent.trim()) {
        SES.toast.warning(SES.i18n.t('contractDocument.fillAll'));
        return;
    }

    $.ajax({
        url: '/api/contract-documents/templates',
        type: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                SES.toast.success(SES.i18n.t('contractDocument.templateCreated'));
                hideCreateTemplateForm();
                loadTemplates();
            }
        }
    });
}

/** テンプレートの有効化/無効化（管理者のみ。法務確認後のひな形有効化等）。 */
function toggleTemplateActive(id, activate) {
    const message = SES.i18n.t(activate
        ? 'contractTemplate.activateConfirm' : 'contractTemplate.deactivateConfirm');
    SES.util.confirm(message, function () {
        toggleTemplateActiveConfirmed(id, activate);
    }, { confirmButtonText: SES.i18n.t(activate
            ? 'contractTemplate.activate' : 'contractTemplate.deactivate'),
        confirmButtonColor: activate ? undefined : '#dc3545' });
}

function toggleTemplateActiveConfirmed(id, activate) {
    $.ajax({
        url: `/api/contract-documents/templates/${id}/${activate ? 'activate' : 'deactivate'}`,
        type: 'POST',
        success: function(res) {
            if (res.code === 200) {
                SES.toast.success(SES.i18n.t('contractTemplate.activeUpdated'));
                loadTemplates();
            }
        }
    });
}
