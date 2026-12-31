// 月次検収（order-acceptance-workflow / B1）
// サーバの状態機械 AcceptanceServiceImpl のミラー。変更時は両方追随する。
const ACCEPTANCE_TRANSITIONS = {
    '未提出': ['提出済'],
    '提出済': ['検収済', '差戻し'],
    '検収済': [],
    '差戻し': ['提出済']
};

document.addEventListener('DOMContentLoaded', () => {
    const urlParams = new URLSearchParams(window.location.search);
    const paramMonth = urlParams.get('workMonth');
    const targetAcceptanceId = urlParams.get('acceptanceId') || urlParams.get('id');
    const workMonthEl = document.getElementById('acceptanceWorkMonth');
    // f.workMonth（#1238の復元）がある場合は素workMonthで上書きしない。
    // 当月デフォルトは空の場合のみ入れる（復元値を上書きしない）。
    if (paramMonth && !urlParams.has('f.workMonth')
            && /^\d{4}-(?:0[1-9]|1[0-2])$/.test(paramMonth)) {
        workMonthEl.value = paramMonth;
    } else if (!workMonthEl.value) {
        workMonthEl.value = SES.util.getLocalDateString().slice(0, 7);
    }
    loadAcceptances(1, targetAcceptanceId);
    // Enterキーでも検索できるようform送信で受ける（#415）
    document.getElementById('searchForm').addEventListener('submit', (e) => {
        e.preventDefault();
        loadAcceptances(1);
    });
    loadSelectOptions('/api/customers/options', document.getElementById('acceptanceCustomerFilter'), 'id', r => r.name);
    loadSelectOptions('/api/engineers/options', document.getElementById('acceptanceEngineerFilter'), 'id', r => r.name);
});

function loadSelectOptions(url, sel, valueField, labelFn) {
    SES.api.get(url).then(records => {
        const list = records.records || records || [];
        sel.innerHTML = '<option value="">' + SES.i18n.t('common.all', 'すべて') + '</option>';
        list.forEach(r => {
            const opt = document.createElement('option');
            opt.value = r[valueField];
            opt.textContent = labelFn(r);
            sel.appendChild(opt);
        });
    }).catch(error => {
        console.error(error);
        console.error(error.message || '選択肢の取得に失敗しました');
    });
}

function loadAcceptances(page, targetAcceptanceId) {
    const workMonth = document.getElementById('acceptanceWorkMonth').value;
    if (!workMonth) {
        SES.toast.error(SES.i18n.t('acceptance.workMonthRequired', '対象月を指定してください'));
        return;
    }
    const status = document.getElementById('acceptanceStatusFilter').value;
    const customerId = document.getElementById('acceptanceCustomerFilter').value;
    const engineerId = document.getElementById('acceptanceEngineerFilter').value;
    const pageSize = targetAcceptanceId ? 1000 : 50;
    const params = { current: page, size: pageSize, workMonth };
    if (status) params.status = status;
    if (customerId) params.customerId = customerId;
    if (engineerId) params.engineerId = engineerId;
    if (targetAcceptanceId) params.acceptanceId = targetAcceptanceId;
    SES.api.get('/api/acceptances', params).then(data => {
        const tbody = document.querySelector('#acceptanceTable tbody');
        tbody.innerHTML = '';
        (data.records || []).forEach(r => {
            const tr = document.createElement('tr');
            // 通知遷移先のDOM検証（tr[data-acceptance-id='...']）とE2E/ブラウザDemoのための識別子（R7-P2-04）
            tr.dataset.acceptanceId = String(r.id);
            if (targetAcceptanceId && String(r.id) === String(targetAcceptanceId)) {
                tr.classList.add('table-warning');
            }
            tr.innerHTML = `
                <td>${SES.escapeHtml(r.contractNo || '')}</td>
                <td>${SES.escapeHtml(r.engineerName || '')}</td>
                <td>${SES.escapeHtml(r.customerName || '')}</td>
                <td>${SES.escapeHtml(r.projectName || '')}</td>
                <td>${SES.escapeHtml(r.workMonth || '')}</td>
                <td>${acceptanceBadge(r.status)}</td>
                <td class="text-end tabular-nums">${r.hoursSnapshot != null ? Number(r.hoursSnapshot) : '-'}</td>
                <td class="text-end tabular-nums">${r.amountSnapshot != null ? Number(r.amountSnapshot).toLocaleString(SES.i18n.lang) : '-'}</td>
                <td>${r.submittedAt ? new Date(r.submittedAt).toLocaleString(SES.i18n.lang) : '-'}</td>
                <td><div class="d-flex flex-wrap gap-1">${actionButtons(r)}</div></td>
            `;
            tbody.appendChild(tr);
        });
        if (!(data.records || []).length) tbody.innerHTML = SES.emptyRowHtml(10);
        renderPagination(data, 'loadAcceptances');
        if (targetAcceptanceId) {
            const highlighted = tbody.querySelector('.table-warning');
            if (highlighted) {
                highlighted.scrollIntoView({ behavior: 'smooth', block: 'center' });
            }
        }
    }).catch(error => {
        console.error(error);
        console.error(error.message || '検収一覧の取得に失敗しました');
    });
}

const ACCEPTANCE_STATUS_KEYS = {
    '未提出': 'acceptance.status.未提出',
    '提出済': 'acceptance.status.提出済',
    '検収済': 'acceptance.status.検収済',
    '差戻し': 'acceptance.status.差戻し'
};
function acceptanceStatusLabel(status) {
    // 未知の値はそのまま出す（黙って消さない）。
    return ACCEPTANCE_STATUS_KEYS[status] ? SES.i18n.t(ACCEPTANCE_STATUS_KEYS[status], status) : (status || '');
}
function acceptanceBadge(status) {
    const cls = status === '検収済' ? 'bg-success' : (status === '差戻し' ? 'bg-danger' : (status === '提出済' ? 'bg-warning text-dark' : 'bg-secondary'));
    return `<span class="badge ${cls}">${SES.escapeHtml(acceptanceStatusLabel(status))}</span>`;
}

function actionButtons(r) {
    const target = ` data-target="${SES.escapeHtml([r.contractNo, r.engineerName, r.workMonth].filter(Boolean).join(' / '))}"`;
    let html = '';
    if (r.status === '未提出') {
        html += `<button type="button" class="btn btn-sm text-nowrap btn-primary btn-submit"${target} data-contract="${r.contractId}" data-month="${r.workMonth}">${SES.i18n.t('acceptance.btn.submit', '提出')}</button>`;
    }
    if (r.status === '提出済') {
        html += `<button type="button" class="btn btn-sm text-nowrap btn-success btn-accept"${target} data-id="${r.id}">${SES.i18n.t('acceptance.btn.accept', '検収')}</button>`;
        html += `<button type="button" class="btn btn-sm text-nowrap btn-danger btn-reject" data-id="${r.id}">${SES.i18n.t('acceptance.btn.reject', '差戻し')}</button>`;
    }
    if (r.status === '差戻し') {
        html += `<button type="button" class="btn btn-sm text-nowrap btn-primary btn-resubmit"${target} data-id="${r.id}">${SES.i18n.t('acceptance.btn.resubmit', '再提出')}</button>`;
        if (r.rejectComment) {
            html += `<span class="text-danger small ms-1" title="${SES.escapeHtml(r.rejectComment)}">${SES.i18n.t('acceptance.table.rejectReason', '差戻し理由')}</span>`;
        }
    }
    if (r.status === '検収済') {
        if (!r.documentId) {
            html += `<button type="button" class="btn btn-sm text-nowrap btn-outline-primary btn-doc-upload" data-id="${r.id}">${SES.i18n.t('acceptance.btn.docUpload', '検収書登録')}</button>`;
        }
        if (r.documentId) {
            html += `<a class="btn btn-sm text-nowrap btn-outline-secondary" href="/api/acceptances/${r.id}/document/download">${SES.i18n.t('acceptance.btn.docDownload', '検収書DL')}</a>`;
        }
        html += `<button type="button" class="btn btn-sm text-nowrap btn-outline-danger btn-cancel-approval"${target} data-id="${r.id}">${SES.i18n.t('acceptance.btn.cancelApproval', '取消を承認申請')}</button>`;
    }
    return html;
}

// 検収書登録はmultipart送信のため、JSONレスポンスを直接検証するfetchを使用する。
async function uploadAcceptanceDocument(acceptanceId, file) {
    const formData = new FormData();
    formData.append('file', file);
    const response = await fetch(`/api/acceptances/${encodeURIComponent(acceptanceId)}/document`, {
        method: 'POST',
        headers: { 'X-XSRF-TOKEN': SES.csrf.token() },
        body: formData
    });
    const result = await response.json();
    if (!response.ok || result.code !== 200) {
        throw new Error(result.message || SES.i18n.t('error.processFailed'));
    }
}

// 状態遷移の誤クリック防止（#414）。対象（契約番号/要員/対象月）を出して確認する。
async function confirmAcceptanceAction(btn, actionKey, actionFallback) {
    const action = SES.i18n.t(actionKey, actionFallback);
    const result = await Swal.fire({
        title: SES.i18n.t('common.title.confirm', '確認'),
        text: SES.i18n.t('acceptance.confirm.action', '{target} を{action}しますか？')
            .replace('{target}', btn.dataset.target || '')
            .replace('{action}', action),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: action,
        cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
    });
    return result.isConfirmed;
}

document.addEventListener('click', async (e) => {
    if (e.target.closest('.btn-submit')) {
        const btn = e.target.closest('.btn-submit');
        if (!await confirmAcceptanceAction(btn, 'acceptance.btn.submit', '提出')) return;
        SES.api.post('/api/acceptances/submit', { contractId: btn.dataset.contract, workMonth: btn.dataset.month }).then(() => {
            SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
            loadAcceptances(1);
        }).catch(error => {
            console.error(error);
            SES.toast.error(SES.errorText(error, SES.i18n.t('acceptance.msg.submitFailed')));
        });
    } else if (e.target.closest('.btn-accept')) {
        const btn = e.target.closest('.btn-accept');
        if (!await confirmAcceptanceAction(btn, 'acceptance.btn.accept', '検収')) return;
        SES.api.post(`/api/acceptances/${btn.dataset.id}/accept`, { customerContactId: null }).then(() => {
            SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
            loadAcceptances(1);
        }).catch(error => {
            console.error(error);
            SES.toast.error(SES.errorText(error, SES.i18n.t('acceptance.msg.acceptFailed')));
        });
    } else if (e.target.closest('.btn-reject')) {
        const btn = e.target.closest('.btn-reject');
        Swal.fire({
            title: SES.i18n.t('acceptance.rejectPrompt', '差戻し理由を入力してください'),
            input: 'textarea',
            inputAttributes: { maxlength: 500 },
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('acceptance.btn.reject', '差戻し'),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
            inputValidator: (value) => {
                if (!value || !value.trim()) {
                    return SES.i18n.t('error.acceptance.rejectCommentRequired', '差戻し理由は必須です');
                }
                if (value.trim().length > 500) {
                    return SES.i18n.t('error.acceptance.rejectCommentTooLong', '差戻し理由は500文字以内で入力してください');
                }
                return undefined;
            },
            ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
        }).then(result => {
            if (!result.isConfirmed) return;
            SES.api.post(`/api/acceptances/${btn.dataset.id}/reject`, { comment: result.value }).then(() => {
                SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
                loadAcceptances(1);
            }).catch(error => {
                console.error(error);
                SES.toast.error(SES.errorText(error, SES.i18n.t('acceptance.msg.returnFailed')));
            });
        });
    } else if (e.target.closest('.btn-resubmit')) {
        const btn = e.target.closest('.btn-resubmit');
        if (!await confirmAcceptanceAction(btn, 'acceptance.btn.resubmit', '再提出')) return;
        SES.api.post(`/api/acceptances/${btn.dataset.id}/resubmit`, {}).then(() => {
            SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
            loadAcceptances(1);
        }).catch(error => {
            console.error(error);
            SES.toast.error(SES.errorText(error, SES.i18n.t('acceptance.msg.resubmitFailed')));
        });
    } else if (e.target.closest('.btn-cancel-approval')) {
        const btn = e.target.closest('.btn-cancel-approval');
        const result = await Swal.fire({
            title: SES.i18n.t('acceptance.cancelReasonPrompt', '取消理由を入力してください'),
            text: btn.dataset.target || '',
            input: 'textarea',
            inputAttributes: { maxlength: 500 },
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('acceptance.btn.cancelApproval', '取消を承認申請'),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
            inputValidator: (value) => {
                if (!value || !value.trim()) {
                    return SES.i18n.t('error.acceptance.cancelReasonRequired', '取消理由は必須です');
                }
                if (value.trim().length > 500) {
                    return SES.i18n.t('error.acceptance.cancelReasonTooLong', '取消理由は500文字以内で入力してください');
                }
                return undefined;
            },
            ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
        });
        if (!result.isConfirmed) return;
        SES.api.post(`/api/acceptances/${btn.dataset.id}/cancel-approval`, { reason: result.value.trim() }).then(() => {
            SES.toast.success(SES.i18n.t('salesOrder.approvalRequested', '承認申請しました'));
            loadAcceptances(1);
        }).catch(error => {
            console.error(error);
            SES.toast.error(SES.errorText(error, SES.i18n.t('acceptance.msg.approvalRequestFailed')));
        });
    } else if (e.target.closest('.btn-doc-upload')) {
        const btn = e.target.closest('.btn-doc-upload');
        const input = document.createElement('input');
        input.type = 'file';
        input.accept = '.pdf,.png,.jpg,.jpeg';
        input.onchange = () => {
            if (!input.files.length) return;
            uploadAcceptanceDocument(btn.dataset.id, input.files[0]).then(() => {
                SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
                loadAcceptances(1);
            }).catch(error => {
                console.error(error);
                SES.toast.error(SES.errorText(error, SES.i18n.t('error.networkError', '通信エラー')));
            });
        };
        input.click();
    }
});

function renderPagination(pageData, loadFuncName) {
    const paginationContainer = $('.card-footer');
    if (!pageData.total) {
        paginationContainer.html('<div class="text-muted small ps-2">' + SES.i18n.t('common.page.totalZero', 'データがありません') + '</div>');
        return;
    }
    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    let html = `<div class="text-muted small ps-2">${SES.i18n.t('common.page.info', [pageData.total, start, end])}</div>
        <nav aria-label="Page navigation"><ul class="pagination pagination-sm mb-0 pe-2">`;
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" aria-label="${SES.i18n.t('common.page.prev', '前へ')}" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1" aria-disabled="true" aria-label="${SES.i18n.t('common.page.prev', '前へ')}"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-info border-info text-dark fw-bold" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        } else if (i === 4 && pageData.current > 5) {
            html += `<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">…</span></li>`;
        }
    }
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" aria-label="${SES.i18n.t('common.page.next', '次へ')}" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    html += '</ul></nav>';
    paginationContainer.html(html);
}
