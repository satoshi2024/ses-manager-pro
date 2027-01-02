// 経費管理（管理者=全件 / マネージャー=配下 / engineer-self-service-portal-v2 B1）
document.addEventListener('DOMContentLoaded', () => {
    const form = document.getElementById('searchForm');
    if (form) form.addEventListener('submit', (e) => { e.preventDefault(); loadExpenses(1); });
    // HRは代行申請だけ（一覧APIは従来どおり管理者・マネージャーだけ。#1757）
    if (form) loadExpenses(1);
    initExpenseProxy();
    // 承認詳細からの遷移（#746）: openId の経費申請の詳細を開く。
    const openId = new URLSearchParams(window.location.search).get('openId');
    if (openId && /^\d+$/.test(openId)) openExpenseDetail(openId);
});

let expensePage = { current: 1, size: 10, total: 0 };

const STATUS_BADGE = {
    '下書き': 'status-secondary',
    '申請中': 'status-info',
    '承認済': 'status-primary',
    '会計連携済': 'status-warning',
    '支払済': 'status-success'
};

function expenseStatusBadgeClass(row) {
    if (row.status === '申請中' && row.approvalStatus === 'returned') return 'status-warning';
    if (row.status === '申請中' && (row.approvalStatus === 'conflict' || row.approvalStatus === 'rejected')) return 'status-danger';
    if (row.status === '申請中' && row.approvalStatus === 'withdrawn') return 'status-secondary';
    return STATUS_BADGE[row.status] || 'status-secondary';
}

function loadExpenses(page) {
    expensePage.current = page || 1;
    const params = {
        engineerName: document.getElementById('searchEngineerName').value || '',
        status: document.getElementById('searchStatus').value || '',
        current: expensePage.current,
        size: expensePage.size
    };
    SES.api.get('/api/expense-requests', params)
        .then(data => {
            expensePage = { current: data.current, size: data.size, total: data.total };
            renderExpenses(data.records || []);
            renderPagination();
        })
        .catch(() => { /* SES.apiが共通トーストを表示 */ });
}

function renderExpenses(rows) {
    const body = document.getElementById('expense-table-body');
    body.innerHTML = '';
    if (rows.length === 0) {
        body.innerHTML = '<tr><td colspan="9" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('expense.empty', '該当する経費申請はありません')) + '</td></tr>';
        return;
    }
    rows.forEach(row => {
        const tr = document.createElement('tr');
        // 管理側の領収書DLは文書台帳 /api/documents 経由（FileScopeValidationServiceのRECEIPT規則で
        // 本人/管理者/マネージャー配下のみ可。営業・HRは不可視）。
        const canDownload = row.receiptDocumentId != null && row.receiptVersionNo != null;
        const canMarkPaid = row.status === '会計連携済';
        // #1506: 閲覧者が承認詳細を開けるときだけリンクを出す（押すと404になるリンクを作らない）。
        const canViewApproval = row.status === '申請中' && row.approvalRequestId != null
            && row.approvalViewable === true;
        const statusText = displayStatus(row);
        tr.innerHTML = `
            <td class="ps-4 text-nowrap">${SES.escapeHtml(row.expenseNo || ('EX-' + row.id))}</td>
            <td class="text-nowrap">${SES.escapeHtml(row.engineerName || '-')}${row.proxyUserId ? ' <span class="status-badge status-warning text-nowrap">' + SES.escapeHtml(SES.i18n.t('proxy.badge', '代行')) + '</span> <span class="text-muted small">' + SES.escapeHtml(row.proxyUserName || row.proxyUserId) + '</span>' : ''}</td>
            <td class="text-nowrap">${SES.escapeHtml(row.expenseDate || '-')}</td>
            <td class="text-nowrap">${SES.escapeHtml(expenseCategoryLabel(row.category))}</td>
            <td class="text-truncate" style="max-width: 320px;" title="${SES.escapeHtml(row.description || '')}">${SES.escapeHtml(row.description || '-')}</td>
            <td class="text-end text-nowrap">${SES.escapeHtml(SES.util.formatCurrency(row.amount))}</td>
            <td class="text-nowrap">${canDownload ? `<a href="#" class="btn btn-sm btn-outline-info text-nowrap" data-document="${SES.escapeHtml(String(row.receiptDocumentId))}" data-version="${SES.escapeHtml(String(row.receiptVersionNo))}"><i class="bi bi-download"></i> ${SES.escapeHtml(SES.i18n.t('expense.receipt.download', 'ダウンロード'))}</a>` : '-'}</td>
            <td><span class="status-badge ${expenseStatusBadgeClass(row)} text-nowrap">${SES.escapeHtml(statusText)}</span></td>
            <td class="text-end pe-4">
<div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-1"><button type="button" class="btn btn-sm btn-outline-primary text-nowrap" data-action="detail" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('common.detail', '詳細'))}</button>${canViewApproval ? `<a class="btn btn-sm btn-outline-primary text-nowrap" href="/approval/requests/${SES.escapeHtml(String(row.approvalRequestId))}">${SES.escapeHtml(SES.i18n.t('approval.detail.title', '承認申請詳細'))}</a>` : ''}${canMarkPaid ? `<button type="button" class="btn btn-sm btn-outline-success text-nowrap" data-action="mark-paid" data-id="${SES.escapeHtml(String(row.id))}">${SES.escapeHtml(SES.i18n.t('expense.markPaid', '支払済にする'))}</button>` : ''}</div>
</td>`;
        body.appendChild(tr);
    });
    body.querySelectorAll('[data-action="detail"]').forEach(btn => {
        btn.addEventListener('click', () => openExpenseDetail(btn.dataset.id));
    });
    body.querySelectorAll('[data-action="mark-paid"]').forEach(btn => {
        btn.addEventListener('click', () => markPaid(btn.dataset.id));
    });
    body.querySelectorAll('[data-document]').forEach(link => {
        link.addEventListener('click', (e) => {
            e.preventDefault();
            SES.api.download('/api/documents/' + encodeURIComponent(link.dataset.document)
                + '/versions/' + encodeURIComponent(link.dataset.version) + '/download', 'receipt.pdf');
        });
    });
}

// 科目の内部値（日本語）を表示言語へ変換する。未知の値はそのまま表示する（#606、マイ経費側 #476 と同じキー）。
function expenseCategoryLabel(category) {
    const keys = {
        '交通費': 'my.expense.category.transport',
        '立替経費': 'my.expense.category.reimbursement',
        '研修費': 'my.expense.category.training'
    };
    if (!category) return '-';
    return keys[category] ? SES.i18n.t(keys[category], category) : category;
}

// #645: 却下・取下げも経費の行は申請中のままなので、承認statusから導出する（本人画面と同じ）。
function displayStatus(row) {
    if (row.status === '申請中') {
        if (row.approvalStatus === 'returned') return SES.i18n.t('expense.status.returned', '差戻し');
        if (row.approvalStatus === 'conflict') return SES.i18n.t('expense.status.conflict', '競合');
        if (row.approvalStatus === 'rejected') return SES.i18n.t('expense.status.rejected', '却下');
        if (row.approvalStatus === 'withdrawn') return SES.i18n.t('expense.status.withdrawn', '取下げ');
    }
    return SES.i18n.t('expense.status.' + row.status, row.status);
}

function renderPagination() {
    const info = document.getElementById('expense-page-info');
    const nav = document.getElementById('expense-pagination');
    if (!info || !nav) return;
    const totalPages = Math.ceil(expensePage.total / expensePage.size);
    const from = expensePage.total === 0 ? 0 : (expensePage.current - 1) * expensePage.size + 1;
    const to = Math.min(expensePage.current * expensePage.size, expensePage.total);
    info.textContent = SES.pagination.infoText(expensePage.total, from, to);
    if (totalPages <= 1) {
        nav.innerHTML = '';
        return;
    }
    const pageItems = (SES.pagination && typeof SES.pagination.pageRange === 'function')
        ? SES.pagination.pageRange(expensePage.current, totalPages)
        : Array.from({length: totalPages}, (_, idx) => idx + 1);
    let html = '';
    pageItems.forEach(p => {
        if (p === '...') {
            html += '<li class="page-item disabled"><span class="page-link bg-dark border-secondary text-muted">...</span></li>';
            return;
        }
        const active = p === expensePage.current ? 'active' : '';
        html += `<li class="page-item ${active}"><a class="page-link bg-dark border-secondary text-light" href="#" data-page="${p}">${p}</a></li>`;
    });
    nav.innerHTML = html;
    nav.querySelectorAll('[data-page]').forEach(a => {
        a.addEventListener('click', (e) => { e.preventDefault(); loadExpenses(Number(a.dataset.page)); });
    });
}

function formatExpenseDateTime(value) {
    if (!value) return '-';
    return String(value).replace('T', ' ').substring(0, 16);
}

function isExpGlEnabled() {
    const el = document.getElementById('expensePageFlags');
    return Boolean(el && el.dataset && el.dataset.glEnabled === 'true');
}

function isExpGlVisible() {
    return isExpGlEnabled() && Boolean(window.SES && SES.menu && typeof SES.menu.can === 'function' && SES.menu.can('general-ledger'));
}

/** 詳細APIから申請内容・関連顧客/案件・支払日時・関連承認を表示する。 */
function openExpenseDetail(id) {
    SES.api.get('/api/expense-requests/' + encodeURIComponent(id))
        .then(row => {
            const setText = (elementId, value) => {
                const el = document.getElementById(elementId);
                if (el) el.textContent = value == null || value === '' ? '-' : String(value);
            };
            setText('expense-detail-no', row.expenseNo || ('EX-' + row.id));
            setText('expense-detail-engineer', row.engineerName);
            setText('expense-detail-date', row.expenseDate);
            setText('expense-detail-category', expenseCategoryLabel(row.category));
            setText('expense-detail-amount', SES.util.formatCurrency(row.amount));
            setText('expense-detail-description', row.description);
            setText('expense-detail-customer', row.customerName);
            setText('expense-detail-project', row.projectName);
            setText('expense-detail-status', displayStatus(row));
            setText('expense-detail-paid-at', row.paidDate ? (row.paidDate + ' (' + formatExpenseDateTime(row.paidAt) + ')') : formatExpenseDateTime(row.paidAt));
            setText('expense-detail-created-at', formatExpenseDateTime(row.createdAt));
            const approvalEl = document.getElementById('expense-detail-approval');
            if (approvalEl) {
                approvalEl.innerHTML = row.approvalRequestId != null && row.approvalViewable === true
                    ? `<a href="/approval/requests/${SES.escapeHtml(String(row.approvalRequestId))}">${SES.escapeHtml(SES.i18n.t('expense.approval', '関連承認'))}</a>`
                    : '-';
            }
            const acctSec = document.getElementById('expenseAccountingSection');
            if (acctSec && acctSec.classList) {
                const show = isExpGlVisible();
                acctSec.classList.toggle('d-none', !show);
                if (show) {
                    document.getElementById('expAcctId').value = String(row.id);
                    document.getElementById('expAcctCounterparty').value = row.counterpartyName || '';
                    document.getElementById('expAcctRegNo').value = row.invoiceRegNo || '';
                    document.getElementById('expAcctCode').value = row.expenseAccountCode || '';
                    document.getElementById('expAcctTaxCode').value = row.taxCode || '';
                    document.getElementById('expAcctReason').value = row.ledgerOnlyReason || 'NONE';
                    document.getElementById('expAcctTaxAmount').value = row.taxAmount != null ? row.taxAmount : '';
                }
            }
            bootstrap.Modal.getOrCreateInstance(document.getElementById('expenseDetailModal')).show();
        })
        .catch(() => { /* SES.apiが共通トーストを表示 */ });
}

document.addEventListener('DOMContentLoaded', () => {
    document.getElementById('btnSaveExpAcct')?.addEventListener('click', () => {
        const id = document.getElementById('expAcctId').value;
        const regNo = document.getElementById('expAcctRegNo').value.trim();
        const body = {
            counterpartyName: document.getElementById('expAcctCounterparty').value.trim() || null,
            invoiceRegNo: regNo || null,
            hasInvoiceReg: regNo ? 1 : null,
            expenseAccountCode: document.getElementById('expAcctCode').value.trim() || null,
            taxCode: document.getElementById('expAcctTaxCode').value || null,
            ledgerOnlyReason: document.getElementById('expAcctReason').value || 'NONE',
            taxAmount: document.getElementById('expAcctTaxAmount').value === '' ? null : Number(document.getElementById('expAcctTaxAmount').value)
        };
        SES.api.put('/api/general-ledger/expenses/' + encodeURIComponent(id) + '/accounting', body)
            .then(() => {
                SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
                loadExpenses(expensePage.current);
            }).catch(() => {});
    });
});

function markPaid(id) {
    if (!isExpGlEnabled()) {
        Swal.fire({
            title: SES.i18n.t('expense.markPaid', '支払済にする'),
            text: SES.i18n.t('expense.markPaid.confirm', 'この経費の支払いを確認し、支払済にしますか？'),
            icon: 'question',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
        }).then(result => {
            if (!result.isConfirmed) return;
            SES.api.post('/api/expense-requests/' + encodeURIComponent(id) + '/mark-paid', {})
                .then(() => {
                    SES.toast.success(SES.i18n.t('expense.markedPaid', '支払済にしました'));
                    loadExpenses(expensePage.current);
                }).catch(() => { /* SES.apiが共通トーストを表示 */ });
        });
        return;
    }
    const today = SES.util.getLocalDateString(new Date());
    Swal.fire({
        title: SES.i18n.t('expense.markPaid', '支払済にする'),
        html: '<div class="text-start">'
            + '<label class="form-label small" for="expPaidDate">' + SES.escapeHtml(SES.i18n.t('expense.field.paidDate', '支払日')) + '</label>'
            + '<input id="expPaidDate" type="date" class="form-control mb-2" value="' + today + '" max="' + today + '">'
            + '<label class="form-label small" for="expPaidBank">' + SES.escapeHtml(SES.i18n.t('expense.field.paidBank', '支払元口座（任意）')) + '</label>'
            + '<select id="expPaidBank" class="form-select"><option value="">' + SES.escapeHtml(SES.i18n.t('invoice.payment.bankAccountDefault', '法人の既定口座')) + '</option></select>'
            + '</div>',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('common.ok', 'OK'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
        didOpen: () => {
            if (!isExpGlVisible()) return;
            SES.api.get('/api/general-ledger/bank-accounts').then(list => {
                const sel = document.getElementById('expPaidBank');
                if (!sel || !Array.isArray(list)) return;
                list.forEach(a => {
                    const opt = document.createElement('option');
                    opt.value = String(a.id);
                    opt.textContent = (a.bankName || '') + (a.branchName ? ' ' + a.branchName : '');
                    sel.appendChild(opt);
                });
            }).catch(() => {});
        },
        preConfirm: () => {
            const paidDate = document.getElementById('expPaidDate').value;
            if (!paidDate) {
                Swal.showValidationMessage(SES.i18n.t('invoice.bpPayment.paymentDateInvalid', '支払日を正しい日付で入力してください'));
                return false;
            }
            const bankVal = document.getElementById('expPaidBank').value;
            return { paidDate, bankAccountId: bankVal ? Number(bankVal) : null };
        }
    }).then(result => {
        if (!result.isConfirmed || !result.value) return;
        SES.api.post('/api/expense-requests/' + encodeURIComponent(id) + '/mark-paid', result.value)
            .then(() => {
                SES.toast.success(SES.i18n.t('expense.markedPaid', '支払済にしました'));
                loadExpenses(expensePage.current);
            }).catch(() => { /* SES.apiが共通トーストを表示 */ });
    });
}

// 代行申請（#1757）: 下書き作成→領収書添付→提出をこのカード内で完結させる。
// 中1: 添付・提出の失敗は理由をtoastで出し、下書きがある間は新規作成せず同じ下書きを
// 再利用する（重複作成防止）。再読み込み後は自分の代行申請一覧から再開できる。
// 再レビュー高3: 開いている申請の要員は固定し、選び直した別の要員の内容を
// 最初の要員の名義で提出させない。要員を変えるには「新しく作る」で離れる。
// 再レビュー中2: 一覧には差戻し・却下・取下げも出し、直して再申請できる。
let expenseProxyDraftId = null;
let expenseProxyEngineerId = null;
let expenseProxyApprovalStatus = null;
function initExpenseProxy() {
    const createBtn = document.getElementById('expenseProxyCreate');
    if (!createBtn) return;
    const select = document.getElementById('expenseProxyEngineer');
    const submitDraftBtn = document.getElementById('expenseProxySubmitDraft');
    const newDraftBtn = document.getElementById('expenseProxyNewDraft');
    // 再レビュー3回目低1: 修正保存（PUT）の待機中に別の申請を開くと、保存後に
    // 読み直したidでそちらが再申請されてしまう。処理中は再開・再申請・
    // 「新しく作る」等の関連ボタンを無効にし、完了・失敗で戻す。
    let expenseProxyBusy = false;
    let expenseProxyResumeButtons = [];
    function setProxyBusy(busy) {
        expenseProxyBusy = busy;
        [createBtn, submitDraftBtn, newDraftBtn].concat(expenseProxyResumeButtons)
            .forEach(btn => { if (btn) btn.disabled = busy; });
    }
    // 中2: 休職中の要員も代行対象に選べるよう含める。
    SES.api.get('/api/engineers/options?includeOnLeave=true&includeInternal=true').then(rows => {
        (rows || []).forEach(e => {
            const opt = document.createElement('option');
            opt.value = e.id;
            opt.textContent = e.name || '';
            select.appendChild(opt);
        });
        // 候補の読み込み前に再開していた場合は、固定した要員を選び直して固定し直す。
        if (expenseProxyDraftId && expenseProxyEngineerId != null) {
            select.value = String(expenseProxyEngineerId);
            select.disabled = true;
        }
    }).catch(() => { /* SES.apiが共通トーストを表示 */ });

    function showDraftActions() {
        if (submitDraftBtn) {
            submitDraftBtn.classList.toggle('d-none', !expenseProxyDraftId);
            submitDraftBtn.textContent = expenseProxyApprovalStatus === 'returned'
                ? SES.i18n.t('my.expense.resubmit', '再申請')
                : SES.i18n.t('expense.proxy.submitDraft', '代行提出');
        }
        if (newDraftBtn) newDraftBtn.classList.toggle('d-none', !expenseProxyDraftId);
        // 開いている間は要員選択を固定する（高3）。
        select.disabled = Boolean(expenseProxyDraftId);
    }
    function setProxyEditing(id, engineerId, approvalStatus) {
        expenseProxyDraftId = id;
        expenseProxyEngineerId = engineerId != null ? Number(engineerId) : null;
        expenseProxyApprovalStatus = approvalStatus || null;
        showDraftActions();
    }
    // 中1: 「自動（科目の既定）」はnullを送り、交通費の公共交通機関特例など
    // サーバーの科目既定を効かせる。明示選択（NONE含む）はそのまま送る。
    function ledgerOnlyReasonValue() {
        const reasonEl = document.getElementById('expenseProxyLedgerOnlyReason');
        return reasonEl && reasonEl.value ? reasonEl.value : null;
    }
    function clearProxyInputs() {
        ['expenseProxyEngineer', 'expenseProxyDate', 'expenseProxyAmount',
            'expenseProxyDescription', 'expenseProxyCounterparty', 'expenseProxyInvoiceRegNo',
            'expenseProxyReceipt'].forEach(id => {
            const el = document.getElementById(id);
            if (el) el.value = '';
        });
        const reason = document.getElementById('expenseProxyLedgerOnlyReason');
        if (reason) reason.value = '';
    }
    function startNewProxyDraft() {
        if (expenseProxyBusy) return;
        setProxyEditing(null, null, null);
        clearProxyInputs();
        loadMyProxyDrafts();
    }
    function attachReceipt(draftId) {
        const fileInput = document.getElementById('expenseProxyReceipt');
        const file = fileInput.files && fileInput.files[0];
        if (!file) return Promise.resolve(false);
        const formData = new FormData();
        formData.append('file', file);
        return fetch('/api/expense-requests/' + encodeURIComponent(draftId) + '/proxy-receipt', {
            method: 'POST',
            headers: SES.csrf.header(),
            body: formData
        }).then(r => r.json().catch(() => { throw new Error(SES.i18n.t('expense.proxy.receiptFailed', '領収書の添付に失敗しました')); }))
            .then(data => {
                if (data.code !== 200) {
                    throw new Error(data.message || SES.i18n.t('expense.proxy.receiptFailed', '領収書の添付に失敗しました'));
                }
                return true;
            }).catch(error => {
                // 生fetchの失敗は共通トーストが無いため、画面側で理由を出す印を付ける。
                error.proxyReceipt = true;
                throw error;
            });
    }
    // 再開した下書きは、提出前に現在の入力で更新する（編集した金額等が旧値のまま
    // 提出されないようにする。代行修正APIは代行者本人だけが使える）。
    function updateDraftFromInputs(draftId, engineerId) {
        // 高3: 固定した要員と選択が食い違う状態（disabledを外す等の操作含む）では
        // 更新も提出もしない。別の要員で始めるには「新しく作る」を使う。
        // 低1: id・要員は呼び出し側で最初に変数へ取った値を使う（後で読み直さない）。
        if (engineerId != null && String(select.value) !== String(engineerId)) {
            SES.toast.error(SES.i18n.t('error.proxy.engineerMismatch',
                '対象要員が申請の要員と一致しません。要員を変える場合は「新しく作る」から始めてください'));
            return null;
        }
        const expenseDate = document.getElementById('expenseProxyDate').value;
        const amount = document.getElementById('expenseProxyAmount').value;
        if (!expenseDate) {
            SES.toast.error(SES.i18n.t('error.expense.dateRequired', '経費日を入力してください'));
            return null;
        }
        if (!amount) {
            SES.toast.error(SES.i18n.t('error.expense.amountRequired', '金額を入力してください'));
            return null;
        }
        const regNoEl = document.getElementById('expenseProxyInvoiceRegNo');
        const regNo = regNoEl ? regNoEl.value.trim() : '';
        const counterpartyEl = document.getElementById('expenseProxyCounterparty');
        return SES.api.put('/api/expense-requests/' + encodeURIComponent(draftId) + '/proxy', {
            engineerId: engineerId,
            expenseDate: expenseDate,
            category: document.getElementById('expenseProxyCategory').value,
            amount: Number(amount),
            description: document.getElementById('expenseProxyDescription').value || null,
            counterpartyName: counterpartyEl && counterpartyEl.value.trim() ? counterpartyEl.value.trim() : null,
            invoiceRegNo: regNo || null,
            hasInvoiceReg: regNo ? 1 : null,
            ledgerOnlyReason: ledgerOnlyReasonValue()
        });
    }
    function submitDraft(draftId, approvalStatus) {
        // 差戻しは修正済み内容で再申請（proxy-resubmit）。下書き・却下・取下げは
        // 修正で下書きへ戻っているため通常の代行提出（proxy-submit）。
        // 低1: 状態は最初に変数へ取った値で判定し、保存後に読み直さない。
        const endpoint = approvalStatus === 'returned' ? '/proxy-resubmit' : '/proxy-submit';
        return attachReceipt(draftId)
            .then(() => SES.api.post('/api/expense-requests/' + encodeURIComponent(draftId) + endpoint, {}))
            .then(() => {
                SES.toast.success(SES.i18n.t('proxy.success', '代行申請を受け付けました'));
                // 別の申請が開かれていたら、その入力・編集状態は消さない。
                if (expenseProxyDraftId === draftId) {
                    setProxyEditing(null, null, null);
                    clearProxyInputs();
                }
                loadMyProxyDrafts();
                if (document.getElementById('searchForm')) loadExpenses(1);
            });
    }
    function reportProxyError(error) {
        // SES.api経由の失敗は共通トースト済みのことがあるため、領収書fetch等の
        // 生の失敗だけ理由を出す（二重表示を避ける）。
        if (error && error.proxyReceipt) {
            SES.toast.error(SES.errorText(error, SES.i18n.t('expense.proxy.receiptFailed', '領収書の添付に失敗しました')));
        }
        showDraftActions();
    }
    function loadMyProxyDrafts() {
        const box = document.getElementById('expenseProxyDrafts');
        if (!box) return;
        SES.api.get('/api/expense-requests/proxy/applications').then(rows => {
            box.innerHTML = '';
            expenseProxyResumeButtons = [];
            (rows || []).forEach(row => {
                const item = document.createElement('div');
                item.className = 'd-flex flex-wrap align-items-center gap-2 small mt-2';
                const label = document.createElement('span');
                label.textContent = (row.engineerName || row.engineerId || '-')
                    + ' / ' + displayStatus(row)
                    + ' / ' + (row.expenseDate || '-')
                    + ' / ' + SES.util.formatCurrency(row.amount)
                    + (row.description ? ' / ' + row.description : '')
                    + (row.approvalComment ? ' / ' + row.approvalComment : '');
                const resume = document.createElement('button');
                resume.type = 'button';
                resume.className = 'btn btn-sm btn-outline-success text-nowrap';
                resume.textContent = row.status === '下書き'
                    ? SES.i18n.t('expense.proxy.resumeDraft', 'この下書きを再開')
                    : SES.i18n.t('expense.proxy.editAndResubmit', '直して再申請');
                // 低1: 処理中に作り直された一覧のボタンも無効のまま出す。
                resume.disabled = expenseProxyBusy;
                expenseProxyResumeButtons.push(resume);
                resume.addEventListener('click', () => {
                    if (expenseProxyBusy) return;
                    // 3回目中1: 前の申請で選んだ領収書を残さない。添付に失敗して
                    // 入力欄に残った別要員のファイルが、再開した申請へ添付される。
                    const receipt = document.getElementById('expenseProxyReceipt');
                    if (receipt) receipt.value = '';
                    setProxyEditing(row.id, row.engineerId, row.approvalStatus);
                    if (row.engineerId != null) select.value = String(row.engineerId);
                    document.getElementById('expenseProxyDate').value = row.expenseDate || '';
                    document.getElementById('expenseProxyCategory').value = row.category || '交通費';
                    document.getElementById('expenseProxyAmount').value = row.amount != null ? row.amount : '';
                    document.getElementById('expenseProxyDescription').value = row.description || '';
                    const counterparty = document.getElementById('expenseProxyCounterparty');
                    if (counterparty) counterparty.value = row.counterpartyName || '';
                    const regNo = document.getElementById('expenseProxyInvoiceRegNo');
                    if (regNo) regNo.value = row.invoiceRegNo || '';
                    const reason = document.getElementById('expenseProxyLedgerOnlyReason');
                    if (reason) reason.value = row.ledgerOnlyReason || '';
                    showDraftActions();
                    SES.toast.success(row.status === '下書き'
                        ? SES.i18n.t('expense.proxy.draftResumed', '代行下書きを再開しました。領収書を添付して提出してください。')
                        : SES.i18n.t('expense.proxy.applicationResumed', '代行申請を再開しました。内容を直して再申請してください。'));
                });
                item.appendChild(label);
                item.appendChild(resume);
                box.appendChild(item);
            });
        }).catch(() => { /* SES.apiが共通トーストを表示 */ });
    }
    loadMyProxyDrafts();

    createBtn.addEventListener('click', () => {
        if (expenseProxyBusy) return;
        // 下書きがある間は新しく作らず、同じ下書きへ添付・提出する（重複作成防止）。
        if (expenseProxyDraftId) {
            // 低1: id・要員・状態を最初に変数へ取り、保存後に読み直さない。
            const draftId = expenseProxyDraftId;
            const engineerId = expenseProxyEngineerId;
            const approvalStatus = expenseProxyApprovalStatus;
            const update = updateDraftFromInputs(draftId, engineerId);
            if (!update) return;
            setProxyBusy(true);
            update.then(() => submitDraft(draftId, approvalStatus))
                .catch(reportProxyError)
                .finally(() => { setProxyBusy(false); });
            return;
        }
        const engineerId = select.value;
        const expenseDate = document.getElementById('expenseProxyDate').value;
        const amount = document.getElementById('expenseProxyAmount').value;
        // 低1: 足りない項目ごとに文言を分ける。
        if (!engineerId) {
            SES.toast.error(SES.i18n.t('error.proxy.engineerRequired', '代行申請の対象要員を指定してください'));
            return;
        }
        if (!expenseDate) {
            SES.toast.error(SES.i18n.t('error.expense.dateRequired', '経費日を入力してください'));
            return;
        }
        if (!amount) {
            SES.toast.error(SES.i18n.t('error.expense.amountRequired', '金額を入力してください'));
            return;
        }
        const regNoEl = document.getElementById('expenseProxyInvoiceRegNo');
        const regNo = regNoEl ? regNoEl.value.trim() : '';
        const counterpartyEl = document.getElementById('expenseProxyCounterparty');
        setProxyBusy(true);
        SES.api.post('/api/expense-requests/proxy', {
            engineerId: Number(engineerId),
            expenseDate: expenseDate,
            category: document.getElementById('expenseProxyCategory').value,
            amount: Number(amount),
            description: document.getElementById('expenseProxyDescription').value || null,
            // 低5: 会計用の取引先名・登録番号・帳簿のみ理由も画面から送る。
            counterpartyName: counterpartyEl && counterpartyEl.value.trim() ? counterpartyEl.value.trim() : null,
            invoiceRegNo: regNo || null,
            hasInvoiceReg: regNo ? 1 : null,
            ledgerOnlyReason: ledgerOnlyReasonValue()
        }).then(draft => {
            setProxyEditing(draft.id, engineerId, draft.approvalStatus);
            const fileInput = document.getElementById('expenseProxyReceipt');
            const file = fileInput.files && fileInput.files[0];
            if (!file) {
                SES.toast.success(SES.i18n.t('expense.proxy.draftSuccess', '代行下書きを作成しました。領収書を添付して提出してください。'));
                loadMyProxyDrafts();
                return null;
            }
            return submitDraft(draft.id, draft.approvalStatus);
        }).catch(error => {
            // 下書きだけ残った場合は同じ下書きで続けられるようボタンを出し、理由も伝える。
            reportProxyError(error);
            loadMyProxyDrafts();
        }).finally(() => { setProxyBusy(false); });
    });
    if (newDraftBtn) newDraftBtn.addEventListener('click', startNewProxyDraft);
    if (submitDraftBtn) submitDraftBtn.addEventListener('click', () => {
        if (expenseProxyBusy || !expenseProxyDraftId) return;
        // 低1: id・要員・状態を最初に変数へ取り、保存後に読み直さない。
        const draftId = expenseProxyDraftId;
        const engineerId = expenseProxyEngineerId;
        const approvalStatus = expenseProxyApprovalStatus;
        const update = updateDraftFromInputs(draftId, engineerId);
        if (!update) return;
        setProxyBusy(true);
        update.then(() => submitDraft(draftId, approvalStatus))
            .catch(reportProxyError)
            .finally(() => { setProxyBusy(false); });
    });
}
