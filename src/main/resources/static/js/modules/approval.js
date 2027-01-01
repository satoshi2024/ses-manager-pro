/** 承認inbox・申請一覧・詳細(A1)。更新系はSES.apiを通しCSRF headerを付与する。 */
// 表示名は日本語を直書きせず、表示言語の文言keyで引く（#667）。表に無い値は値そのものを出す。
const APPROVAL_TARGET_LABEL_KEYS = {
    MONTHLY_CLOSING: 'approval.targetType.MONTHLY_CLOSING',
    LEAVE_REQUEST: 'approval.targetType.LEAVE_REQUEST',
    EXPENSE_REQUEST: 'approval.targetType.EXPENSE_REQUEST',
    INVOICE: 'approval.targetType.INVOICE',
    INVOICE_EXPORT: 'approval.targetType.INVOICE_EXPORT',
    CONTRACT: 'approval.targetType.CONTRACT',
    QUOTATION: 'approval.targetType.QUOTATION',
    LIFECYCLE_TASK: 'approval.targetType.LIFECYCLE_TASK',
    BP_PAYMENT: 'approval.targetType.BP_PAYMENT',
    BP_BANK_ACCOUNT: 'approval.targetType.BP_BANK_ACCOUNT',
    ENGINEER_CHANGE_REQUEST: 'approval.targetType.ENGINEER_CHANGE_REQUEST',
    PURCHASE_ORDER: 'approval.targetType.PURCHASE_ORDER',
    SALES_ORDER: 'approval.targetType.SALES_ORDER',
    ACCEPTANCE: 'approval.targetType.ACCEPTANCE',
    ATTENDANCE_MONTH: 'approval.targetType.ATTENDANCE_MONTH',
    ALLOCATION_PLAN: 'approval.targetType.ALLOCATION_PLAN',
    CHANGE_REQUEST: 'approval.targetType.CHANGE_REQUEST'
};

const APPROVAL_DIFF_VALUE_KEYS = {
    OPEN: 'approval.diffValue.OPEN',
    CLOSED: 'approval.diffValue.CLOSED',
    DRAFT: 'approval.diffValue.DRAFT',
    SUBMITTED: 'approval.diffValue.SUBMITTED',
    APPROVED: 'approval.diffValue.APPROVED',
    REJECTED: 'approval.diffValue.REJECTED',
    CANCELLED: 'approval.diffValue.CANCELLED',
    PENDING: 'approval.diffValue.PENDING',
    WAIVED: 'approval.diffValue.WAIVED',
    // #1524/#1526: 契約状態の4値は契約管理画面と同じ文言keyで表示言語へ揃える。
    '準備中': 'contract.status.preparing',
    '稼動中': 'contract.status.active',
    '終了': 'contract.status.ended',
    '解約': 'contract.status.cancelled',
    'approval.diffValue.bpPortal': 'approval.diffValue.bpPortal'
};

const APPROVAL_ACTION_KEYS = {
    submit: 'approval.historyAction.submit',
    approve: 'approval.historyAction.approve',
    reject: 'approval.historyAction.reject',
    return: 'approval.historyAction.return',
    withdraw: 'approval.historyAction.withdraw',
    resubmit: 'approval.historyAction.resubmit',
    comment: 'approval.historyAction.comment',
    delegate: 'approval.historyAction.delegate'
};

function approvalCodeLabel(keys, code) {
    const key = keys[code];
    return key ? SES.i18n.t(key, code) : code;
}

/** 履歴の操作（APPROVE等の大文字でも引く）。未知の操作は値そのものを出す。 */
function approvalActionLabel(action) {
    if (!action) return '-';
    const key = APPROVAL_ACTION_KEYS[String(action).toLowerCase()];
    return key ? SES.i18n.t(key, action) : action;
}

let approvalUserNameMap = null;
let approvalUserMapPromise = null;

function ensureApprovalUserMap() {
    if (approvalUserMapPromise) return approvalUserMapPromise;
    approvalUserMapPromise = $.get('/api/autocomplete/assignable-users')
        .then(function (res) {
            approvalUserNameMap = {};
            if (res && res.code === 200 && Array.isArray(res.data)) {
                res.data.forEach(function (u) {
                    approvalUserNameMap[String(u.id)] = u.realName || u.username || ('#' + u.id);
                });
            }
            return approvalUserNameMap;
        })
        .catch(function () {
            approvalUserNameMap = {};
            return approvalUserNameMap;
        });
    return approvalUserMapPromise;
}

/**
 * 利用者の表示名（#769）。サーバーが申請DTOに付けた氏名を優先する。
 * 割り当て可能な利用者の一覧は組織scope・有効な利用者だけのため、それで引くと
 * 他組織・無効・退社した申請者が #ID になる。一覧はサーバー氏名が無い時のfallback。
 */
function approvalUserDisplay(userId, serverName) {
    if (serverName != null && String(serverName).trim() !== '') return serverName;
    if (userId == null || userId === '') return '-';
    if (approvalUserNameMap && approvalUserNameMap[String(userId)]) {
        return approvalUserNameMap[String(userId)];
    }
    return '#' + userId;
}

function approvalTargetLabel(targetType) {
    if (!targetType) return '-';
    return approvalCodeLabel(APPROVAL_TARGET_LABEL_KEYS, targetType);
}

/**
 * 申請種別の表示名（#617）。サーバーが requestType と申請内容から解決する
 * （締め／締め解除、稼動開始／解約／単価改定、送付／取消を区別する）。
 * 対象種別で代用すると同じ対象への違う申請が区別できないため、無い時だけコードを出す。
 */
function approvalRequestTypeLabel(r) {
    return (r && (r.requestTypeLabel || r.requestType)) || '-';
}

/** 対象の表示（#617）。契約番号・要員名などを優先し、解決できない時だけ内部IDを出す。 */
function approvalTargetDisplay(r) {
    const kind = approvalTargetLabel(r && r.targetType);
    if (r && r.targetLabel) return kind + ' ' + r.targetLabel;
    return kind + ' #' + ((r && r.targetId) || '-');
}

function approvalFormatDateTime(val) {
    if (SES.util && typeof SES.util.formatDateTime === 'function') {
        return SES.util.formatDateTime(val);
    }
    return val ? String(val).replace('T', ' ').substring(0, 16) : '-';
}

$(function () {
    if ($('#approvalTable').length) {
        ensureApprovalUserMap().always(function () {
            loadApprovalList(1);
        });
        $('#approvalSearchForm').on('submit', function (e) { e.preventDefault(); loadApprovalList(1); });
        $('#approvalInboxScope').on('change', function () { loadApprovalList(1); });
    }
    if ($('#approvalDetailPage').length) {
        // 遷移元（自分の申請／承認受信箱）へ戻す（#1746）。値は許可した2つだけ受ける。
        const from = new URLSearchParams(window.location.search).get('from');
        if (from === 'mine') {
            $('#approvalBackLink').attr('href', '/approval/requests')
                .text(SES.i18n.t('approval.backRequests', '自分の申請へ戻る'));
        }
        ensureApprovalUserMap().always(function () {
            loadApprovalDetail($('#approvalDetailPage').data('request-id'));
        });
    }
});

function showApprovalApiError(error, fallback) {
    console.error(error);
    console.error(error && error.message ? error.message : fallback);
}

function approvalView() {
    const page = $('.approval-page').data('approval-view');
    if (page) return page;
    // #1139: 受信箱は既定で自分の番のみ。全体表示へ切り替えると他人の番も見られる。
    return $('#approvalInboxScope').val() || 'inbox';
}

async function loadApprovalList(page) {
    try {
        const data = await SES.api.get('/api/approval/requests', {
            view: approvalView(), status: $('#approvalStatus').val() || '', page: page, pageSize: 20
        });
        renderApprovalList(data);
    } catch (e) { showApprovalApiError(e, SES.i18n.t('common.msg.fetchFail', '申請一覧の取得に失敗しました')); }
}

function renderApprovalList(data) {
    const body = $('#approvalTableBody').empty();
    const footer = $('#approvalPaginationInfo').closest('.card-footer');
    const colCount = approvalView() === 'mine' ? 7 : 9;
    if (!data || !data.records || data.records.length === 0) {
        body.append('<tr><td colspan="' + colCount + '" class="text-center py-4 text-muted">' + SES.escapeHtml(SES.i18n.t('approval.empty', '該当する申請はありません')) + '</td></tr>');
        $('#approvalPaginationInfo').text(''); $('#approvalPagination').empty(); footer.addClass('d-none'); return;
    }
    footer.removeClass('d-none');
    data.records.forEach(function (r) {
        const amount = r.amountSnapshot == null ? '-' : SES.util.formatCurrency(r.amountSnapshot);
        const typeLabel = approvalRequestTypeLabel(r);
        const rawType = r.requestType || '';
        const applicantDisplay = approvalUserDisplay(r.applicantId, r.applicantName)
            + (r.proxyApplicantId ? ' (' + SES.i18n.t('approval.proxyApplicant', '代行者') + ': '
                + approvalUserDisplay(r.proxyApplicantId, r.proxyApplicantName) + ')' : '');
        body.append('<tr><td class="text-nowrap"><a href="/approval/requests/' + encodeURIComponent(r.id) + '?from=' + (approvalView() === 'mine' ? 'mine' : 'inbox') + '">' + SES.escapeHtml(r.requestNo || ('#' + r.id)) + '</a></td>'
            + '<td class="text-nowrap"><span class="badge bg-body-secondary text-body border fw-normal text-nowrap" title="' + SES.escapeHtml(rawType) + '">' + SES.escapeHtml(typeLabel) + '</span></td>'
            + '<td>' + SES.escapeHtml(approvalTargetDisplay(r)) + '</td>'
            + (approvalView() === 'mine' ? '' : '<td class="text-nowrap">' + SES.escapeHtml(applicantDisplay) + '</td>'
                + '<td class="text-nowrap">' + SES.escapeHtml((r.currentApproverNames || []).join(', ') || '-')
                + (r.myTurn ? ' <span class="status-badge status-info text-nowrap">' + SES.escapeHtml(r.myTurnAsDelegate
                        ? SES.i18n.t('approval.inbox.myTurnDelegate', '自分の番（代理）') : SES.i18n.t('approval.inbox.myTurn', '自分の番')) + '</span>'
                    : (r.currentApproverNames && r.currentApproverNames.length
                        ? ' <span class="status-badge status-secondary text-nowrap">' + SES.escapeHtml(SES.i18n.t('approval.inbox.notMyTurn', '自分の番ではありません')) + '</span>' : ''))
                + '</td>')
            + '<td class="text-end tabular-nums text-nowrap">' + SES.escapeHtml(amount) + '</td><td class="text-nowrap">' + approvalStatusBadge(r.status) + '</td>'
            + '<td class="text-nowrap">' + SES.escapeHtml(approvalFormatDateTime(r.requestedAt)) + '</td><td class="text-end text-nowrap"><a class="btn btn-outline-primary btn-sm text-nowrap" href="/approval/requests/' + encodeURIComponent(r.id) + '?from=' + (approvalView() === 'mine' ? 'mine' : 'inbox') + '">' + SES.escapeHtml(SES.i18n.t('common.detail', '詳細')) + '</a></td></tr>');
    });
    // 狭い幅では1件を1枚にして縦に並べる（#1731）。見出しは表の列見出しと同じ文言を使う。
    const headings = $('#approvalTable thead th').map(function () { return $(this).text().trim(); }).get();
    body.find('tr').each(function () {
        $(this).children('td').each(function (index) { if (headings[index]) $(this).attr('data-label', headings[index]); });
    });
    $('#approvalPaginationInfo').text(SES.i18n.t('approval.pagination', { total: data.total, current: data.current, pages: data.pages }, '全 {total} 件 ({current}/{pages}ページ)'));
    SES.pagination.render('approvalPagination', data.current, data.pages, loadApprovalList);
}

function approvalStatusBadge(status) {
    const labels = { in_review: 'approval.status.inReview', returned: 'approval.status.returned', approved: 'approval.status.approved', rejected: 'approval.status.rejected', withdrawn: 'approval.status.withdrawn', conflict: 'approval.status.conflict', requested: 'approval.status.requested' };
    const key = labels[status];
    const cls = status === 'approved' ? 'status-success'
        : (status === 'rejected' || status === 'conflict') ? 'status-danger'
        : status === 'returned' ? 'status-warning'
        : status === 'withdrawn' ? 'status-secondary'
        : 'status-info';
    return '<span class="status-badge ' + cls + ' text-nowrap">' + SES.escapeHtml(key ? SES.i18n.t(key, status) : status) + '</span>';
}

async function loadApprovalDetail(id) {
    try {
        const data = await SES.api.get('/api/approval/requests/' + encodeURIComponent(id));
        renderApprovalDetail(data);
    } catch (e) {
        $('#approvalDetailLoading').text(SES.i18n.t('error.approval.notFound', '申請を表示できません'));
        if (new URLSearchParams(window.location.search).get('from') === 'notification') SES.focusTarget.notice('notFound');
    }
}

function renderApprovalDetail(data) {
    $('#approvalDetailLoading').addClass('d-none'); $('#approvalDetail').removeClass('d-none');
    // 申請種別・対象名・申請者・申請日時まで出さないと、何の申請か分からないまま承認することになる（#617）。
    const summaryItem = function (label, value, bold) {
        return '<div class="col-6 col-lg-3"><div class="small text-muted">' + SES.escapeHtml(label) + '</div><div'
            + (bold ? ' class="fw-bold"' : '') + '>' + value + '</div></div>';
    };
    $('#approvalSummary').html(
        summaryItem(SES.i18n.t('approval.table.requestNo', '申請番号'), SES.escapeHtml(data.requestNo || '-'), true)
        + summaryItem(SES.i18n.t('approval.create.requestType', '申請種別'), SES.escapeHtml(approvalRequestTypeLabel(data)), true)
        + summaryItem(SES.i18n.t('approval.table.type', '対象'), SES.escapeHtml(approvalTargetDisplay(data)))
        + summaryItem(SES.i18n.t('approval.table.status', '状態'), approvalStatusBadge(data.status))
        + summaryItem(SES.i18n.t('approval.table.amount', '金額'), SES.escapeHtml(data.amountSnapshot == null ? '-' : SES.util.formatCurrency(data.amountSnapshot)))
        + summaryItem(SES.i18n.t('approval.table.applicant', '申請者'), SES.escapeHtml(approvalUserDisplay(data.applicantId, data.applicantName)))
        + (data.proxyApplicantId ? summaryItem(SES.i18n.t('approval.proxyApplicant', '代行者'),
            SES.escapeHtml(approvalUserDisplay(data.proxyApplicantId, data.proxyApplicantName))) : '')
        + summaryItem(SES.i18n.t('approval.table.requestedAt', '申請日時'), SES.escapeHtml(approvalFormatDateTime(data.requestedAt)))
        + summaryItem(SES.i18n.t('approval.table.currentApprover', '承認者'),
            SES.escapeHtml((data.currentApproverNames || []).join(', ') || '-')));
    if (data.targetUrl) $('#approvalTargetLink').attr('href', data.targetUrl).removeClass('d-none'); else $('#approvalTargetLink').addClass('d-none');
    $('#approvalExportLink').attr('href', '/api/approval/requests/' + encodeURIComponent(data.id) + '/export');
    const diff = $('#approvalDiffBody').empty();
    (data.diff || []).forEach(function (d) { diff.append('<tr><td>' + SES.escapeHtml(d.label || d.field) + '</td><td>' + approvalValue(d.before, d.masked, d.field) + '</td><td>' + approvalValue(d.after, d.masked, d.field) + '</td><td>' + (d.masked ? '<span class="status-badge status-secondary text-nowrap">' + SES.escapeHtml(SES.i18n.t('approval.masked', '変更あり（値非表示）')) + '</span>' : d.changed ? '<span class="status-badge status-warning text-nowrap">' + SES.escapeHtml(SES.i18n.t('approval.diff.changed', '変更')) + '</span>' : '-') + '</td></tr>'); });
    if (!data.diff || data.diff.length === 0) diff.append('<tr><td colspan="4" class="text-center text-muted py-3">' + SES.escapeHtml(SES.i18n.t('approval.diff.empty', '差分はありません')) + '</td></tr>');
    const history = $('#approvalHistory').empty();
    (data.actions || []).forEach(function (a) {
        const actLabel = approvalActionLabel(a.action);
        const actorName = approvalUserDisplay(a.approverUserId, a.approverName);
        const delegateName = a.delegated ? approvalUserDisplay(a.delegatedFrom, a.delegatedFromName) : '';
        history.append('<div class="border-bottom border-dark py-2"><div class="d-flex justify-content-between flex-wrap gap-2"><strong>' + SES.escapeHtml(actLabel) + '</strong><span class="small text-muted text-nowrap">' + SES.escapeHtml(SES.i18n.t('approval.history.step', [a.stepNo], 'ステップ {0}')) + ' / ' + SES.escapeHtml(approvalFormatDateTime(a.actedAt)) + '</span></div><div class="small">' + SES.escapeHtml(SES.i18n.t('approval.history.actor', [actorName], '担当者: {0}')) + (a.delegated ? ' <span class="status-badge status-warning">' + SES.escapeHtml(SES.i18n.t('approval.history.delegate', '代理')) + '</span> (' + SES.escapeHtml(SES.i18n.t('approval.history.delegatedFrom', [delegateName], '委任元: {0}')) + ')' : '') + '</div><div class="mt-1 text-muted">' + SES.escapeHtml(a.comment || '') + '</div></div>');
    });
    if (!data.actions || data.actions.length === 0) history.append('<div class="text-muted">' + SES.escapeHtml(SES.i18n.t('approval.history.empty', '履歴はありません')) + '</div>');
    renderApprovalActions(data);
    // 承認を頼む通知から開いたのに自分が処理できる段階でなければ、処理済みと分かるようにする（#991）。
    if (new URLSearchParams(window.location.search).get('from') === 'notification' && !data.canApprove && !data.canReject) {
        SES.focusTarget.notice('approvalProcessed');
    }
}

function approvalValue(value, masked, field) {
    if (masked) return '<span class="text-muted">—</span>';
    if (value == null || value === '') return '-';
    // 単価・金額は桁区切りで出す（750000 のままでは桁を読み違える）。IDや月数は対象外。
    if (typeof value === 'number' && /price|amount|cost/i.test(field || '')) {
        return SES.escapeHtml(value.toLocaleString('ja-JP'));
    }
    if (typeof value === 'string') {
        const mapped = approvalCodeLabel(APPROVAL_DIFF_VALUE_KEYS, value);
        return SES.escapeHtml(mapped);
    }
    return SES.escapeHtml(JSON.stringify(value));
}

function renderApprovalActions(data) {
    const actions = $('#approvalActions').empty();
    // #933: 並び規約 O1（補助が左・主操作が一番右）に合わせ、却下・差戻し・取下げを左、
    // 主操作の承認（塗りつぶし）／再申請を右に置く。スマホでは common.css が縦並びにし、
    // 承認を先頭・却下を末尾へ回して離す。処理・必須コメント検証は従来どおり。
    if (data.canReject) actions.append(approvalActionButton('reject', 'btn-outline-danger', 'approval.action.reject'));
    if (data.canReturn) actions.append(approvalActionButton('return', 'btn-outline-warning', 'approval.action.return'));
    if (data.canWithdraw) actions.append(approvalActionButton('withdraw', 'btn-outline-secondary', 'approval.action.withdraw'));
    if (data.canResubmit) actions.append(approvalActionButton('resubmit', 'btn-primary', 'approval.action.resubmit'));
    if (data.canApprove) actions.append(approvalActionButton('approve', 'btn-success', 'approval.action.approve'));
    if (actions.children().length) actions.find('button').on('click', function () { submitApprovalAction($(this).data('action'), data); });
    // #1139: ボタンが無い理由（自分の番ではない等）を出す。全体表示から開いた管理者向け。
    if (!data.canApprove && !data.canReject && !data.canReturn && !data.canWithdraw && !data.canResubmit
            && data.status === 'in_review') {
        const approvers = (data.currentApproverNames || []).join(', ');
        actions.append('<div class="text-muted small">' + SES.escapeHtml(approvers
            ? SES.i18n.t('approval.detail.notMyTurn', [approvers], 'この申請は {0} の承認待ちのため、あなたは処理できません。')
            : SES.i18n.t('approval.detail.noAction', 'あなたが処理できる操作はありません。')) + '</div>');
    }
}

function approvalActionButton(action, style, key) { return '<button type="button" class="btn ' + style + ' text-nowrap" data-action="' + action + '">' + SES.escapeHtml(SES.i18n.t(key, approvalCodeLabel(APPROVAL_ACTION_KEYS, action))) + '</button>'; }

async function submitApprovalAction(action, data) {
    // #792: 差戻し理由は必須。確認ダイアログの前に止め、コメント欄へ誘導する
    // （サーバー側でも400で拒否する）。
    if (action === 'return' && !($('#approvalComment').val() || '').trim()) {
        SES.toast.error(SES.i18n.t('error.approval.returnCommentRequired', '差戻し理由を入力してください。'));
        $('#approvalComment').focus();
        return;
    }
    // 承認・却下・取下げは終端操作で取り消せないため、実行前に必ず確認する（#327）。
    // 差戻し・再申請も同じ入口で確認し、誤クリックで状態を進めない。
    const confirms = {
        approve: ['approval.confirm.approve', 'approval.action.approve', 'この申請を承認しますか？'],
        reject: ['approval.confirm.reject', 'approval.action.reject', 'この申請を却下しますか？'],
        return: ['approval.confirm.return', 'approval.action.return', 'この申請を差し戻しますか？'],
        withdraw: ['approval.confirm.withdraw', 'approval.action.withdraw', 'この申請を取り下げますか？'],
        resubmit: ['approval.confirm.resubmit', 'approval.action.resubmit', 'この申請を再申請しますか？']
    };
    if (confirms[action]) {
        const result = await Swal.fire({
            title: SES.i18n.t(confirms[action][0], confirms[action][2]),
            icon: (action === 'reject' || action === 'withdraw') ? 'warning' : 'question',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t(confirms[action][1], approvalCodeLabel(APPROVAL_ACTION_KEYS, action)),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル')
        });
        if (!result.isConfirmed) return;
    }
    const comment = $('#approvalComment').val() || '';
    const body = { comment: comment };
    // 再申請のpayload/金額はサーバーが対象の現在値から再生成する。表示用（mask済み）の
    // 旧snapshotを回送すると古い金額でrouteが解決されるため、ここでは送らない。
    try {
        const result = await SES.api.post('/api/approval/requests/' + encodeURIComponent(data.id) + '/' + action, body);
        // 対象が変更されていて適用されなかった承認（conflict）を成功として出さない（#628）。
        // 承認者が取消や締めが実行されたと思わないよう、閉じるまで残るダイアログで伝える。
        if (result && result.status === 'conflict') {
            await Swal.fire({
                title: SES.i18n.t('approval.action.conflictTitle', '適用されませんでした'),
                text: SES.i18n.t('approval.action.conflict', '承認対象が変更されたため適用されませんでした。申請者に再申請を依頼してください。'),
                icon: 'warning',
                confirmButtonText: SES.i18n.t('common.close', '閉じる')
            });
            window.location.reload();
            return;
        }
        SES.toast.success(SES.i18n.t('approval.action.done', '処理しました'));
        window.location.reload();
    } catch (e) { showApprovalApiError(e, SES.i18n.t('approval.action.failed', '申請処理に失敗しました')); }
}
