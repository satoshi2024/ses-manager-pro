$(function () {
    if (!$('#approvalRoutesPage').length) return;
    loadApprovalRouteSelectOptions();
    loadApprovalRequestTypes();
    loadApprovalRoutes();
    loadApprovalResponsibilities();
    loadApprovalDelegations();
    $('#approvalRouteForm').on('submit', function (e) { e.preventDefault(); saveApprovalRoute(); });
    $('#approvalPreviewForm').on('submit', function (e) { e.preventDefault(); previewApprovalRoute(); });
    $('#approvalResponsibilityForm').on('submit', function (e) { e.preventDefault(); saveApprovalResponsibility(); });
    $('#approvalDelegationForm').on('submit', function (e) { e.preventDefault(); saveApprovalDelegation(); });
    initApprovalStepBuilder();
});

/** 申請種別コードの業務表示名（#531）。未定義のコードは設定作業に必要なためコードのまま出す。 */
function approvalRequestTypeLabel(code) {
    if (!code) return '';
    return SES.i18n.t('approval.requestType.' + code, code);
}

/** ロールはDB値が日本語のため表示言語へ写す（#667。未知のロールは値そのもの）。 */
function approvalRoleLabel(role) {
    const keys = {
        '管理者': 'user.role.admin', '営業': 'user.role.sales', 'HR': 'user.role.hr',
        'マネージャー': 'user.role.manager', '要員': 'user.role.member'
    };
    return keys[role] ? SES.i18n.t(keys[role], role) : role;
}

function approvalUserLabel(u) {
    return (u.realName || u.username || '') + (u.role ? ' (' + approvalRoleLabel(u.role) + ')' : '');
}

function loadApprovalRouteSelectOptions() {
    $.get('/api/autocomplete/organizations', function (res) {
        if (res.code !== 200) return;
        const options = (res.data || []).map(function (o) {
            return '<option value="' + o.id + '">' + SES.escapeHtml((o.code ? o.code + ' ' : '') + (o.name || '')) + '</option>';
        }).join('');
        $('.approval-org-select').each(function () {
            const placeholder = $(this).find('option[value=""]').first().prop('outerHTML')
                || '<option value="">' + SES.escapeHtml(SES.i18n.t('approval.routes.selectOrganization', '組織を選択...')) + '</option>';
            $(this).html(placeholder + options);
        });
    });
    $.get('/api/autocomplete/assignable-users', function (res) {
        if (res.code !== 200) return;
        approvalRouteUsers = res.data || [];
        refreshApprovalStepBuilderOptions();
        if (approvalRoutesCache) renderApprovalRoutes(approvalRoutesCache);
        const options = (res.data || []).map(function (u) {
            return '<option value="' + u.id + '">' + SES.escapeHtml(approvalUserLabel(u)) + '</option>';
        }).join('');
        $('.approval-user-select').each(function () {
            const placeholder = $(this).find('option[value=""]').first().prop('outerHTML')
                || '<option value="">' + SES.escapeHtml(SES.i18n.t('approval.routes.selectUser', 'ユーザーを選択...')) + '</option>';
            $(this).html(placeholder + options);
        });
    });
}

function attachRequestTypeSuggest(items) {
    const input = document.querySelector('#approvalDelegationForm [name="requestTypes"]');
    if (!input || !SES.autocomplete) return;
    let before = '';
    const all = items.slice();
    const suggest = SES.autocomplete.attach(input, {
        items: all, minChars: 0
    });
    // 入力済みの種別を残したまま、末尾に書いている語で候補を絞る
    input.addEventListener('input', function (event) {
        if (!event.isTrusted) return;
        const cut = input.value.lastIndexOf(',') + 1;
        before = input.value.slice(0, cut);
        suggest.setItems(all.map(function (i) { return { value: before + i.value, label: i.label }; }));
        suggest.refresh();
    });
}

async function loadApprovalRequestTypes() {
    try {
        const types = await SES.api.get('/api/approval/routes/request-types');
        const options = (types || []).map(function (type) {
            return '<option value="' + SES.escapeHtml(type) + '">' + SES.escapeHtml(approvalRequestTypeLabel(type)) + '</option>';
        }).join('');
        $('.approval-request-type-select').each(function () {
            const placeholder = $(this).find('option[value=""]').first().prop('outerHTML') || '';
            $(this).html(placeholder + options);
        });
        // 複数を「,」で並べる欄のため、選ぶたびに末尾の1件だけを置き換える（#1827）
        attachRequestTypeSuggest((types || []).map(function (type) {
            return { value: type, label: approvalRequestTypeLabel(type) };
        }));
    } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.fetchFail', '申請種別の取得に失敗しました')); }
}

function routeApproverTypeLabel(type) {
    const keys = {
        USER: 'approval.approverType.USER',
        ROLE: 'approval.approverType.ROLE',
        PERMISSION_GROUP: 'approval.approverType.PERMISSION_GROUP',
        APPLICANT_MANAGER: 'approval.approverType.APPLICANT_MANAGER',
        ORGANIZATION_MANAGER: 'approval.approverType.ORGANIZATION_MANAGER',
        FINANCE_MANAGER: 'approval.approverType.FINANCE_MANAGER'
    };
    if (!type) return '-';
    return keys[type] ? SES.i18n.t(keys[type], type) : type;
}

/** ステップの承認者値。ROLEは日本語のロール名で保存されるため表示言語へ写す（#667）。 */
function routeApproverValueLabel(step) {
    if (!step || !step.approverValue) return '';
    if (step.approverType === 'ROLE') return approvalRoleLabel(step.approverValue);
    // #1138: USERは利用者番号ではなく氏名で出す（番号は画面のどこにも出ないため）。
    if (step.approverType === 'USER') {
        const user = (approvalRouteUsers || []).find(function (u) { return String(u.id) === String(step.approverValue); });
        return user ? approvalUserLabel(user) : '#' + step.approverValue;
    }
    if (step.approverType === 'PERMISSION_GROUP') {
        const group = (approvalPermissionGroups || []).find(function (g) { return g.groupKey === step.approverValue; });
        return group ? (group.groupName || group.groupKey) : step.approverValue;
    }
    return step.approverValue;
}

function routeNumber(value) { return value === '' ? null : Number(value); }
function routeDate(value) { return value === '' ? null : value; }
function routeJson(value) { try { return JSON.parse(value); } catch (e) { SES.toast.error(SES.i18n.t('approval.routes.invalidJson', 'steps JSONを確認してください')); return null; } }
function showApprovalRoutesApiError(error, fallback) { console.error(error); console.error(error && error.message ? error.message : fallback); }

async function loadApprovalRoutes() {
    try { renderApprovalRoutes(await SES.api.get('/api/approval/routes')); } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.fetchFail', '承認ルートの取得に失敗しました')); }
}
function renderApprovalRoutes(routes) {
    approvalRoutesCache = routes;
    const body = $('#approvalRoutesBody').empty();
    // 対象ルートを選んでいない時は新規登録なので、送信ボタンの表示を切り替える（#959）
    const submitLabel = function () { $('#approvalRouteSubmit').text($('#approvalRouteIdSelect').val() ? SES.i18n.t('approval.routes.save', '新バージョンを登録') : SES.i18n.t('approval.routes.create', 'ルートを登録')); };
    $('#approvalRouteIdSelect').off('change.submitLabel').on('change.submitLabel', submitLabel);
    $('#approvalRouteIdSelect').off('change.stepBuilder').on('change.stepBuilder', function () {
        const route = (approvalRoutesCache || []).find(function (r) { return String(r.id) === String($(this).val()); });
        if (route && route.steps && route.steps.length) setApprovalStepBuilderRows(route.steps);
    });
    $('#approvalRouteForm').off('reset.submitLabel').on('reset.submitLabel', function () { setTimeout(submitLabel, 0); });
    const routeSelect = $('#approvalRouteIdSelect');
    const current = routeSelect.val();
    if (routeSelect.length) {
        routeSelect.html('<option value="">—</option>' + (routes || []).map(function (r) {
            return '<option value="' + SES.escapeHtml(r.id) + '">#' + SES.escapeHtml(r.id) + ' v' + SES.escapeHtml(r.versionNo) + ' ' + SES.escapeHtml(approvalRequestTypeLabel(r.requestType)) + '</option>';
        }).join(''));
        if (current) routeSelect.val(current);
    }
    (routes || []).forEach(function (r) {
        const period = (r.validFrom || '-') + '〜' + (r.validTo || SES.i18n.t('approval.routes.openEnded', '無期限'));
        const steps = (r.steps || []).map(function (s) { return SES.escapeHtml(SES.i18n.t('approval.routes.stepLabel', [s.stepNo], 'ステップ{0}')) + ': ' + SES.escapeHtml(routeApproverTypeLabel(s.approverType)) + (s.approverValue ? ' ' + SES.escapeHtml(routeApproverValueLabel(s)) : ''); }).join('<br>');
        const action = r.activeFlag === 1
            ? '<button type="button" class="btn btn-outline-danger btn-sm" data-deactivate-route-id="' + SES.escapeHtml(r.id) + '">' + SES.escapeHtml(SES.i18n.t('approval.routes.deactivate', '無効化')) + '</button>'
            : '<span class="badge bg-secondary">' + SES.escapeHtml(SES.i18n.t('approval.routes.inactive', '無効')) + '</span>';
        body.append('<tr><td class="text-nowrap">' + SES.escapeHtml(r.id) + '</td><td class="text-nowrap"><span class="badge bg-body-secondary text-body border fw-normal">v' + SES.escapeHtml(r.versionNo) + '</span></td><td class="text-nowrap"><span title="' + SES.escapeHtml(r.requestType || '') + '">' + SES.escapeHtml(approvalRequestTypeLabel(r.requestType)) + '</span><div class="small text-muted">' + SES.escapeHtml(SES.i18n.t('approval.routes.applicantRoleCondition', '申請者ロール条件')) + ': ' + SES.escapeHtml(r.applicantRoleCondition ? approvalRoleLabel(r.applicantRoleCondition) : SES.i18n.t('approval.routes.allRoles', '全ロール')) + '</div></td><td class="text-nowrap">' + SES.escapeHtml(period) + '</td><td>' + steps + '</td><td class="text-nowrap">' + action + '</td></tr>');
    });
    if (!routes || !routes.length) body.append('<tr><td colspan="6" class="text-center text-muted py-3">' + SES.escapeHtml(SES.i18n.t('approval.routes.empty', '承認ルートがありません')) + '</td></tr>');
    const byId = {};
    (routes || []).forEach(function (r) { byId[r.id] = r; });
    body.find('button[data-deactivate-route-id]').on('click', function () {
        const id = $(this).data('deactivate-route-id');
        deactivateApprovalRoute(id, byId[id]);
    });
}
/** ルートを止める（#1070）。無効化すると今後の申請には使われず、履歴は一覧に残る。 */
async function deactivateApprovalRoute(id, route) {
    const r = route || {};
    const text = SES.i18n.t('approval.routes.deactivateConfirm',
        [approvalRequestTypeLabel(r.requestType), r.versionNo],
        '承認ルート（' + approvalRequestTypeLabel(r.requestType) + ' v' + r.versionNo + '）を無効化しますか？今後の申請には使われなくなります。');
    const confirmed = await Swal.fire({
        title: SES.i18n.t('approval.routes.deactivate', '無効化'),
        text: text,
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('approval.routes.deactivate', '無効化'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
    }).then(function (result) { return result.isConfirmed; });
    if (!confirmed) return;
    try {
        await SES.api.post('/api/approval/routes/' + encodeURIComponent(id) + '/deactivate', {});
        SES.toast.success(SES.i18n.t('approval.routes.deactivated', '承認ルートを無効化しました'));
        loadApprovalRoutes();
    } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.saveFail', '承認ルートの無効化に失敗しました')); }
}
async function saveApprovalRoute() {
    const f = $('#approvalRouteForm');
    if (!approvalStepsJsonManual) syncApprovalStepsJson();
    const steps = routeJson(f.find('[name=steps]').val()); if (!steps) return;
    const incomplete = steps.some(function (s) {
        return ['USER', 'ROLE', 'PERMISSION_GROUP'].indexOf(s.approverType) >= 0
            && !(s.approverValue && String(s.approverValue).trim());
    });
    if (incomplete) { SES.toast.error(SES.i18n.t('approval.routes.stepApproverRequired', '承認ステップの相手を選んでください')); return; }
    const body = { routeId: routeNumber(f.find('[name=routeId]').val()), requestType: f.find('[name=requestType]').val(), applicantRoleCondition: f.find('[name=applicantRoleCondition]').val().trim() || null, organizationId: routeNumber(f.find('[name=organizationId]').val()), minAmount: routeNumber(f.find('[name=minAmount]').val()), maxAmount: routeNumber(f.find('[name=maxAmount]').val()), validFrom: f.find('[name=validFrom]').val(), validTo: routeDate(f.find('[name=validTo]').val()), steps: steps };
    try { await SES.api.post('/api/approval/routes', body); SES.toast.success(SES.i18n.t('approval.routes.saved', '承認ルートの新バージョンを登録しました')); f[0].reset(); loadApprovalRoutes(); } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.saveFail', '承認ルートの保存に失敗しました')); }
}
async function previewApprovalRoute() {
    const f = $('#approvalPreviewForm'); const body = { requestType: f.find('[name=requestType]').val(), organizationId: routeNumber(f.find('[name=organizationId]').val()), amountSnapshot: routeNumber(f.find('[name=amountSnapshot]').val()), applicantId: routeNumber(f.find('[name=applicantId]').val()), asOf: routeDate(f.find('[name=asOf]').val()) };
    try {
        const result = await SES.api.post('/api/approval/routes/preview', body);
        // #1064: 利用者番号のJSONでは誰が承認者か読めない。申請者の選択肢（全利用者）から氏名へ写す。
        const userLabels = {};
        f.find('[name=applicantId] option').each(function () { if (this.value) userLabels[this.value] = this.textContent; });
        const lines = (result && result.steps ? result.steps : []).map(function (step) {
            const names = (step.resolvedApproverUserIds || []).map(function (id) { return userLabels[id] || ('#' + id); });
            return SES.i18n.t('approval.routes.stepLabel', [step.stepNo], 'ステップ{0}') + ': '
                + (names.length ? names.join(', ') : SES.i18n.t('approval.routes.previewNoApprover', '承認者がいません'));
        });
        $('#approvalRoutePreview').text(lines.join('\n') || SES.i18n.t('approval.routes.previewNoApprover', '承認者がいません'));
    } catch (e) { $('#approvalRoutePreview').text(SES.i18n.t('approval.routes.previewFailed', '承認者を解決できません')); }
}
async function saveApprovalDelegation() {
    const f = $('#approvalDelegationForm'); const raw = f.find('[name=requestTypes]').val().split(',').map(function (v) { return v.trim(); }).filter(Boolean);
    const body = { fromUserId: routeNumber(f.find('[name=fromUserId]').val()), toUserId: routeNumber(f.find('[name=toUserId]').val()), validFrom: f.find('[name=validFrom]').val(), validTo: routeDate(f.find('[name=validTo]').val()), requestTypes: raw, reason: f.find('[name=reason]').val() };
    try { await SES.api.post('/api/approval/delegations', body); SES.toast.success(SES.i18n.t('approval.routes.delegationSaved', '代理を登録しました')); f[0].reset(); loadApprovalDelegations(); } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.saveFail', '代理の保存に失敗しました')); }
}

async function loadApprovalResponsibilities() {
    try { renderApprovalResponsibilities(await SES.api.get('/api/approval/responsibilities')); } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.fetchFail', '責任者一覧の取得に失敗しました')); }
}
function renderApprovalResponsibilities(rows) {
    const body = $('#approvalResponsibilitiesBody').empty();
    (rows || []).forEach(function (r) {
        const period = (r.validFrom || '-') + '〜' + (r.validTo || SES.i18n.t('approval.routes.openEnded', '無期限'));
        // #531: 内部IDではなく氏名・組織名で表示する（解決できない場合だけIDで補う）。
        const user = r.userName || (r.userId != null ? '#' + r.userId : '-');
        const organization = r.organizationId == null
            ? SES.i18n.t('approval.routes.companyWide', '全社')
            : (r.organizationName || '#' + r.organizationId);
        body.append('<tr><td>' + SES.escapeHtml(r.id) + '</td><td>' + SES.escapeHtml(routeApproverTypeLabel(r.responsibilityType)) + '</td><td>' + SES.escapeHtml(organization) + '</td><td>' + SES.escapeHtml(user) + '</td><td>' + SES.escapeHtml(period) + '</td><td><button class="btn btn-outline-danger btn-sm" data-responsibility-id="' + SES.escapeHtml(r.id) + '">' + SES.escapeHtml(SES.i18n.t('common.delete', '削除')) + '</button></td></tr>');
    });
    if (!rows || !rows.length) body.append('<tr><td colspan="6" class="text-center text-muted py-3">' + SES.escapeHtml(SES.i18n.t('approval.routes.responsibilitiesEmpty', '責任者割当てがありません')) + '</td></tr>');
    const byId = {};
    (rows || []).forEach(function (r) { byId[r.id] = r; });
    body.find('button[data-responsibility-id]').on('click', function () {
        const id = $(this).data('responsibility-id');
        deleteApprovalResponsibility(id, byId[id]);
    });
}
async function saveApprovalResponsibility() {
    const f = $('#approvalResponsibilityForm');
    const body = { responsibilityType: f.find('[name=responsibilityType]').val(), organizationId: routeNumber(f.find('[name=organizationId]').val()), userId: routeNumber(f.find('[name=userId]').val()), validFrom: f.find('[name=validFrom]').val(), validTo: routeDate(f.find('[name=validTo]').val()) };
    try { await SES.api.post('/api/approval/responsibilities', body); SES.toast.success(SES.i18n.t('approval.routes.responsibilitySaved', '責任者割当てを登録しました')); f[0].reset(); loadApprovalResponsibilities(); } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.saveFail', '責任者の保存に失敗しました')); }
}
/** 削除前の確認（#532）。承認の振り分けに直結し取消できないため、対象を示して確認してから実行する。 */
function confirmApprovalDelete(text) {
    return Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle', '削除確認'),
        text: text,
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('common.delete', '削除'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
        ...(SES.swal && typeof SES.swal.themeConfig === 'function' ? SES.swal.themeConfig() : {})
    }).then(function (result) { return result.isConfirmed; });
}
function approvalPeriodText(from, to) {
    return (from || '-') + '〜' + (to || SES.i18n.t('approval.routes.openEnded', '無期限'));
}
async function deleteApprovalResponsibility(id, row) {
    const r = row || {};
    const organization = r.organizationId == null
        ? SES.i18n.t('approval.routes.companyWide', '全社')
        : (r.organizationName || '#' + r.organizationId);
    const user = r.userName || (r.userId != null ? '#' + r.userId : '-');
    const text = SES.i18n.t('approval.routes.responsibilityDeleteConfirm',
        [routeApproverTypeLabel(r.responsibilityType), organization, user, approvalPeriodText(r.validFrom, r.validTo)],
        '責任者割当て（' + routeApproverTypeLabel(r.responsibilityType) + '・' + organization + '・' + user + '・' + approvalPeriodText(r.validFrom, r.validTo) + '）を削除しますか？');
    if (!(await confirmApprovalDelete(text))) return;
    try {
        await SES.api.delete('/api/approval/responsibilities/' + encodeURIComponent(id));
        SES.toast.success(SES.i18n.t('approval.routes.responsibilityDeleted', '責任者割当てを削除しました'));
        loadApprovalResponsibilities();
    } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.deleteFail', '責任者の削除に失敗しました')); }
}

async function loadApprovalDelegations() {
    try { renderApprovalDelegations(await SES.api.get('/api/approval/delegations')); } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.fetchFail', '代理一覧の取得に失敗しました')); }
}
function renderApprovalDelegations(rows) {
    const body = $('#approvalDelegationsBody').empty();
    if (!rows || rows.length === 0) body.html(SES.emptyRowHtml(7));
    (rows || []).forEach(function (d) {
        const period = (d.validFrom || '-') + '〜' + (d.validTo || SES.i18n.t('approval.routes.openEnded', '無期限'));
        const target = d.requestTypes && d.requestTypes.length ? d.requestTypes.map(approvalRequestTypeLabel).join(', ') : SES.i18n.t('common.all', '全種別');
        const approver = d.approvedByName || (d.approvedBy != null ? '#' + d.approvedBy : '-');
        body.append('<tr><td>' + SES.escapeHtml(d.id) + '</td><td>' + SES.escapeHtml(d.fromUserName || d.fromUserId) + '</td><td>' + SES.escapeHtml(d.toUserName || d.toUserId) + '</td><td>' + SES.escapeHtml(period) + '</td><td>' + SES.escapeHtml(d.reason || '-') + '<div class="small text-muted">' + SES.escapeHtml(target) + '</div></td><td>' + SES.escapeHtml(approver) + '</td><td><button class="btn btn-outline-danger btn-sm" data-delegation-id="' + SES.escapeHtml(d.id) + '">' + SES.escapeHtml(SES.i18n.t('common.delete', '削除')) + '</button></td></tr>');
    });
    const byId = {};
    (rows || []).forEach(function (d) { byId[d.id] = d; });
    body.find('button[data-delegation-id]').on('click', function () {
        const id = $(this).data('delegation-id');
        deleteApprovalDelegation(id, byId[id]);
    });
}
async function deleteApprovalDelegation(id, row) {
    const d = row || {};
    const from = d.fromUserName || (d.fromUserId != null ? '#' + d.fromUserId : '-');
    const to = d.toUserName || (d.toUserId != null ? '#' + d.toUserId : '-');
    const text = SES.i18n.t('approval.routes.delegationDeleteConfirm',
        [from, to, approvalPeriodText(d.validFrom, d.validTo)],
        '代理設定（委任者 ' + from + ' → 代理者 ' + to + '・' + approvalPeriodText(d.validFrom, d.validTo) + '）を削除しますか？');
    if (!(await confirmApprovalDelete(text))) return;
    try {
        await SES.api.delete('/api/approval/delegations/' + encodeURIComponent(id));
        SES.toast.success(SES.i18n.t('approval.routes.delegationDeleted', '代理設定を削除しました'));
        loadApprovalDelegations();
    } catch (e) { showApprovalRoutesApiError(e, SES.i18n.t('common.msg.deleteFail', '代理の削除に失敗しました')); }
}


/* ---- #1138 承認ステップ・ビルダー ----
 * 段（stepNo）の小さい順に進む。同じ段の複数行は全員承認（各行が1slot）、
 * ROLE/PERMISSION_GROUPの1行は候補の誰か1人で進む。生成JSONは従来形式のまま
 * （parallelGroupは段番号と同値）で、JSON欄は詳細設定・互換用に残す。 */
let approvalRouteUsers = [];
let approvalPermissionGroups = [];
let approvalRoutesCache = null;
let approvalStepsJsonManual = false;
const APPROVAL_STEP_TYPES = ['USER', 'ROLE', 'PERMISSION_GROUP', 'APPLICANT_MANAGER', 'ORGANIZATION_MANAGER', 'FINANCE_MANAGER'];
const APPROVAL_STEP_ROLES = ['管理者', '営業', 'HR', 'マネージャー', '要員'];

function approvalStepValueOptions(type, selected) {
    const placeholder = '<option value="">' + SES.escapeHtml(SES.i18n.t('approval.routes.selectApprover', '承認者を選択...')) + '</option>';
    if (type === 'USER') {
        return placeholder + approvalRouteUsers.map(function (u) {
            return '<option value="' + SES.escapeHtml(u.id) + '"' + (String(u.id) === String(selected) ? ' selected' : '') + '>'
                + SES.escapeHtml(approvalUserLabel(u)) + '</option>';
        }).join('');
    }
    if (type === 'ROLE') {
        return placeholder + APPROVAL_STEP_ROLES.map(function (role) {
            return '<option value="' + SES.escapeHtml(role) + '"' + (role === selected ? ' selected' : '') + '>'
                + SES.escapeHtml(approvalRoleLabel(role)) + '</option>';
        }).join('');
    }
    if (type === 'PERMISSION_GROUP') {
        return placeholder + approvalPermissionGroups.map(function (g) {
            return '<option value="' + SES.escapeHtml(g.groupKey) + '"' + (g.groupKey === selected ? ' selected' : '') + '>'
                + SES.escapeHtml(g.groupName || g.groupKey) + '</option>';
        }).join('');
    }
    return '<option value="">' + SES.escapeHtml(SES.i18n.t('approval.routes.approverAutoResolved', '責任者割当てから自動で決まります')) + '</option>';
}

function approvalStepRowHtml(step) {
    const typeOptions = APPROVAL_STEP_TYPES.map(function (type) {
        return '<option value="' + type + '"' + (type === step.approverType ? ' selected' : '') + '>'
            + SES.escapeHtml(routeApproverTypeLabel(type)) + '</option>';
    }).join('');
    const valueDisabled = ['USER', 'ROLE', 'PERMISSION_GROUP'].indexOf(step.approverType) < 0 ? ' disabled' : '';
    return '<div class="row g-2 align-items-end approval-step-row border rounded p-2 mx-0">'
        + '<div class="col-4 col-md-2"><label class="form-label small">' + SES.escapeHtml(SES.i18n.t('approval.routes.stepNo', '段')) + '</label>'
        + '<input type="number" min="1" class="form-control form-control-sm approval-step-no" value="' + SES.escapeHtml(step.stepNo || 1) + '"></div>'
        + '<div class="col-8 col-md-3"><label class="form-label small">' + SES.escapeHtml(SES.i18n.t('approval.routes.approverType', '承認者の種類')) + '</label>'
        + '<select class="form-select form-select-sm approval-step-type">' + typeOptions + '</select></div>'
        + '<div class="col-8 col-md-4"><label class="form-label small">' + SES.escapeHtml(SES.i18n.t('approval.routes.approver', '承認者')) + '</label>'
        + '<select class="form-select form-select-sm approval-step-value"' + valueDisabled + '>'
        + approvalStepValueOptions(step.approverType, step.approverValue) + '</select></div>'
        + '<div class="col-4 col-md-2"><label class="form-label small">' + SES.escapeHtml(SES.i18n.t('approval.routes.slaHours', '期限（時間）')) + '</label>'
        + '<input type="number" min="1" class="form-control form-control-sm approval-step-sla" value="' + SES.escapeHtml(step.slaHours == null ? '' : step.slaHours) + '"></div>'
        + '<div class="col-auto"><button type="button" class="btn btn-sm btn-outline-danger approval-step-remove">'
        + SES.escapeHtml(SES.i18n.t('common.delete', '削除')) + '</button></div></div>';
}

function readApprovalStepBuilderRows() {
    const rows = [];
    $('#approvalStepBuilderRows .approval-step-row').each(function () {
        const row = $(this);
        const stepNo = Number(row.find('.approval-step-no').val()) || 1;
        const sla = row.find('.approval-step-sla').val();
        rows.push({
            stepNo: stepNo,
            parallelGroup: stepNo,
            approverType: row.find('.approval-step-type').val(),
            approverValue: row.find('.approval-step-value').val() || '',
            slaHours: sla === '' ? null : Number(sla)
        });
    });
    return rows;
}

function syncApprovalStepsJson() {
    approvalStepsJsonManual = false;
    $('#approvalRouteForm [name=steps]').val(JSON.stringify(readApprovalStepBuilderRows()));
}

function setApprovalStepBuilderRows(steps) {
    const rows = (steps && steps.length ? steps : [{ stepNo: 1, approverType: 'ORGANIZATION_MANAGER', approverValue: '', slaHours: null }])
        .slice().sort(function (a, b) { return (a.stepNo || 1) - (b.stepNo || 1); });
    $('#approvalStepBuilderRows').html(rows.map(approvalStepRowHtml).join(''));
    syncApprovalStepsJson();
}

function refreshApprovalStepBuilderOptions() {
    // 利用者・権限グループの選択肢が届いたら、選択中の値を保って作り直す。
    if ($('#approvalStepBuilderRows .approval-step-row').length) {
        setApprovalStepBuilderRows(readApprovalStepBuilderRows());
    }
}

function initApprovalStepBuilder() {
    if (!$('#approvalStepBuilderRows').length) return;
    let initial = null;
    try { initial = JSON.parse($('#approvalRouteForm [name=steps]').val()); } catch (e) { initial = null; }
    setApprovalStepBuilderRows(initial && initial.length && initial[0].approverValue
        ? initial : [{ stepNo: 1, approverType: 'ORGANIZATION_MANAGER', approverValue: '', slaHours: null }]);
    $.get('/api/permission-groups', function (res) {
        if (res.code !== 200) return;
        approvalPermissionGroups = (res.data || []).filter(function (g) { return g.enabled == null || g.enabled === 1; });
        refreshApprovalStepBuilderOptions();
        if (approvalRoutesCache) renderApprovalRoutes(approvalRoutesCache);
    });
    $('#approvalStepAdd').on('click', function () {
        const rows = readApprovalStepBuilderRows();
        const next = rows.reduce(function (max, r) { return Math.max(max, r.stepNo || 1); }, 0) + 1;
        rows.push({ stepNo: next, approverType: 'ROLE', approverValue: '管理者', slaHours: null });
        setApprovalStepBuilderRows(rows);
    });
    $('#approvalStepAddParallel').on('click', function () {
        const rows = readApprovalStepBuilderRows();
        const last = rows.length ? rows[rows.length - 1].stepNo : 1;
        rows.push({ stepNo: last, approverType: 'USER', approverValue: '', slaHours: null });
        setApprovalStepBuilderRows(rows);
    });
    $('#approvalStepBuilderRows').on('change input', '.approval-step-no, .approval-step-sla', syncApprovalStepsJson);
    $('#approvalStepBuilderRows').on('change', '.approval-step-type', function () {
        const row = $(this).closest('.approval-step-row');
        const type = $(this).val();
        const value = row.find('.approval-step-value');
        value.html(approvalStepValueOptions(type, ''));
        value.prop('disabled', ['USER', 'ROLE', 'PERMISSION_GROUP'].indexOf(type) < 0);
        syncApprovalStepsJson();
    });
    $('#approvalStepBuilderRows').on('change', '.approval-step-value', syncApprovalStepsJson);
    $('#approvalStepBuilderRows').on('click', '.approval-step-remove', function () {
        const rows = readApprovalStepBuilderRows();
        const index = $('#approvalStepBuilderRows .approval-step-row').index($(this).closest('.approval-step-row'));
        rows.splice(index, 1);
        setApprovalStepBuilderRows(rows);
    });
    $('#approvalRouteForm [name=steps]').on('input', function () { approvalStepsJsonManual = true; });
    $('#approvalStepLoadJson').on('click', function () {
        const raw = String($('#approvalRouteForm [name=steps]').val() || '').trim();
        if (!raw) { SES.toast.error(SES.i18n.t('approval.routes.stepsEmpty', '承認ステップのJSONを入力してから押してください')); return; }
        const steps = routeJson(raw);
        if (steps == null && raw !== 'null') return; // 構文の誤りは routeJson が知らせる
        // 構文は正しくても、ステップの一覧でなければ読み込めない（#1733）
        if (!Array.isArray(steps) || !steps.length) { SES.toast.error(SES.i18n.t('approval.routes.invalidJson', 'steps JSONを確認してください')); return; }
        setApprovalStepBuilderRows(steps);
    });
    $('#approvalRouteForm').on('reset.stepBuilder', function () {
        setTimeout(function () {
            setApprovalStepBuilderRows([{ stepNo: 1, approverType: 'ORGANIZATION_MANAGER', approverValue: '', slaHours: null }]);
        }, 0);
    });
}
