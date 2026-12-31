let reportTemplates = [];
let reportVersions = [];
let reportTemplateModal = null;
let reportVersionModal = null;
let reportVersionTemplateId = null;
let editingReportVersionId = null;
let lastGeneratedRunId = null;

// 内部コードは表示名へ変換してから出す（#368）。未知のコードはそのまま表示する。
const REPORT_STATUS_KEYS = {
    DRAFT: 'managementReport.status.DRAFT', PUBLISHED: 'managementReport.status.PUBLISHED',
    ARCHIVED: 'managementReport.status.ARCHIVED', ACTIVE: 'managementReport.status.ACTIVE',
    PENDING: 'managementReport.status.PENDING', RUNNING: 'managementReport.status.RUNNING',
    SUCCEEDED: 'managementReport.status.SUCCEEDED', PARTIAL: 'managementReport.status.PARTIAL',
    FAILED: 'managementReport.status.FAILED', ENQUEUED: 'managementReport.status.ENQUEUED',
    PROCESSING: 'managementReport.status.PROCESSING', RETRY: 'managementReport.status.RETRY',
    CANCELLED: 'managementReport.status.CANCELLED', DELIVERED: 'managementReport.status.DELIVERED',
    DOWNLOADED: 'managementReport.status.DOWNLOADED'
};
const REPORT_CUTOFF_KEYS = {
    GENERATED_AT: 'managementReport.cutoff.GENERATED_AT',
    MONTHLY_CLOSING: 'managementReport.cutoff.MONTHLY_CLOSING',
    AS_OF: 'managementReport.cutoff.AS_OF'
};
const REPORT_FRESHNESS_KEYS = {
    FRESH: 'managementReport.freshness.FRESH', STALE: 'managementReport.freshness.STALE',
    UNKNOWN: 'managementReport.freshness.UNKNOWN'
};
const REPORT_SECTION_KEYS = {
    'sales': 'managementReport.section.sales', 'gross-profit': 'managementReport.section.gross-profit',
    'revenue-forecast': 'managementReport.section.revenue-forecast',
    'utilization': 'managementReport.section.utilization', 'bench': 'managementReport.section.bench',
    'management-accounting': 'managementReport.section.management-accounting',
    'cash-flow': 'managementReport.section.cash-flow', 'ar-aging': 'managementReport.section.ar-aging',
    'bp-payment-plan': 'managementReport.section.bp-payment-plan',
    'contract-renewal-outlook': 'managementReport.section.contract-renewal-outlook'
};
// 生成結果の値（JSON）の項目名。英語のキー名をそのまま出さない（#551）。未知の項目名はそのまま表示する。
const REPORT_VALUE_KEYS = {
    month: 'managementReport.valueKey.month',
    sales: 'managementReport.valueKey.sales',
    grossProfit: 'managementReport.valueKey.grossProfit',
    isActual: 'managementReport.valueKey.isActual',
    forecast: 'managementReport.valueKey.forecast',
    forecastPipelineCount: 'managementReport.valueKey.forecastPipelineCount',
    forecastPipelineAmount: 'managementReport.valueKey.forecastPipelineAmount',
    utilizationRate: 'managementReport.valueKey.utilizationRate',
    workingCount: 'managementReport.valueKey.workingCount',
    benchCount: 'managementReport.valueKey.benchCount',
    totalCount: 'managementReport.valueKey.totalCount',
    yearMonth: 'managementReport.valueKey.yearMonth',
    engineerId: 'managementReport.valueKey.engineerId',
    engineerName: 'managementReport.valueKey.engineerName',
    initialName: 'managementReport.valueKey.initialName',
    contractId: 'managementReport.valueKey.contractId',
    contractNo: 'managementReport.valueKey.contractNo',
    projectId: 'managementReport.valueKey.projectId',
    projectName: 'managementReport.valueKey.projectName',
    customerId: 'managementReport.valueKey.customerId',
    customerName: 'managementReport.valueKey.customerName',
    salesUserId: 'managementReport.valueKey.salesUserId',
    salesUserName: 'managementReport.valueKey.salesUserName',
    endDate: 'managementReport.valueKey.endDate',
    targetMonth: 'managementReport.valueKey.targetMonth',
    autoRenew: 'managementReport.valueKey.autoRenew',
    renewalDecision: 'managementReport.valueKey.renewalDecision',
    totalRevenue: 'managementReport.valueKey.totalRevenue',
    totalCost: 'managementReport.valueKey.totalCost',
    totalGrossProfit: 'managementReport.valueKey.totalGrossProfit',
    totalBudgetRevenue: 'managementReport.valueKey.totalBudgetRevenue',
    totalBudgetGrossProfit: 'managementReport.valueKey.totalBudgetGrossProfit',
    revenueVariance: 'managementReport.valueKey.revenueVariance',
    grossProfitVariance: 'managementReport.valueKey.grossProfitVariance',
    rows: 'managementReport.valueKey.rows',
    details: 'managementReport.valueKey.details',
    organizationId: 'managementReport.valueKey.organizationId',
    organizationName: 'managementReport.valueKey.organizationName',
    costCenterId: 'managementReport.valueKey.costCenterId',
    costCenterName: 'managementReport.valueKey.costCenterName',
    revenue: 'managementReport.valueKey.revenue',
    cost: 'managementReport.valueKey.cost',
    budgetRevenue: 'managementReport.valueKey.budgetRevenue',
    budgetGrossProfit: 'managementReport.valueKey.budgetGrossProfit',
    utilizationCount: 'managementReport.valueKey.utilizationCount',
    hireCount: 'managementReport.valueKey.hireCount',
    waitCost: 'managementReport.valueKey.waitCost',
    months: 'managementReport.valueKey.months',
    alertThreshold: 'managementReport.valueKey.alertThreshold',
    reconciliation: 'managementReport.valueKey.reconciliation',
    kpiSales: 'managementReport.valueKey.kpiSales',
    invoicedSubtotal: 'managementReport.valueKey.invoicedSubtotal',
    difference: 'managementReport.valueKey.difference',
    scoped: 'managementReport.valueKey.scoped',
    inflow: 'managementReport.valueKey.inflow',
    outflow: 'managementReport.valueKey.outflow',
    net: 'managementReport.valueKey.net',
    balance: 'managementReport.valueKey.balance',
    unpaidInvoiceTotal: 'managementReport.valueKey.unpaidInvoiceTotal',
    bpPaymentTotal: 'managementReport.valueKey.bpPaymentTotal',
    payrollTotal: 'managementReport.valueKey.payrollTotal',
    fixedCost: 'managementReport.valueKey.fixedCost',
    asOf: 'managementReport.valueKey.asOf',
    total: 'managementReport.valueKey.total',
    notDue: 'managementReport.valueKey.notDue',
    d1to30: 'managementReport.valueKey.d1to30',
    d31to60: 'managementReport.valueKey.d31to60',
    d61to90: 'managementReport.valueKey.d61to90',
    d91plus: 'managementReport.valueKey.d91plus',
    noDueDate: 'managementReport.valueKey.noDueDate',
    unsent: 'managementReport.valueKey.unsent'
};
// 分類（実績/予測・確定/速報）はDB値が日本語のため、表示言語に合わせて表示名へ変換する（#552）。
const REPORT_FACT_TYPE_KEYS = {
    '実績': 'managementReport.factType.ACTUAL', '予測': 'managementReport.factType.FORECAST',
    // 失敗項目の分類（#1214）。英韓画面でも日本語のまま出ていた。
    '未提供': 'managementReport.factType.UNAVAILABLE'
};
const REPORT_CONFIRMATION_KEYS = {
    '確定': 'managementReport.confirmation.CONFIRMED', '速報': 'managementReport.confirmation.PRELIMINARY'
};
function reportCodeLabel(keys, code) {
    if (!code) return '';
    const key = keys[code];
    return key ? SES.i18n.t(key, code) : code;
}
function reportStatusLabel(code) { return reportCodeLabel(REPORT_STATUS_KEYS, code); }
function reportCutoffLabel(code) { return reportCodeLabel(REPORT_CUTOFF_KEYS, code); }
function reportFreshnessLabel(code) { return reportCodeLabel(REPORT_FRESHNESS_KEYS, code || 'UNKNOWN'); }
function reportSectionLabel(code) { return reportCodeLabel(REPORT_SECTION_KEYS, code); }
function reportFactTypeLabel(code) { return reportCodeLabel(REPORT_FACT_TYPE_KEYS, code); }
// 定期実行の直近の失敗は文言keyで保存される（例外文・SQLを保存しないため。#1214）。
// keyがそのまま画面に出ないよう、保存値が既知のkeyなら表示言語で訳す。通常の文章はそのまま。
function reportScheduleFailureLabel(message) {
    if (!message) return '';
    const translated = (window.SES_MESSAGES && Object.prototype.hasOwnProperty.call(window.SES_MESSAGES, message))
        ? SES.i18n.t(message) : message;
    return translated === message && /^[a-z][A-Za-z0-9]*(\.[A-Za-z0-9_-]+)+$/.test(message)
        ? SES.i18n.t('error.managementReport.scheduleGenerationFailed', '定期管理レポートの生成に失敗しました。')
        : translated;
}
function reportConfirmationLabel(code) { return reportCodeLabel(REPORT_CONFIRMATION_KEYS, code); }
function reportValueKeyLabel(code) {
    return Object.prototype.hasOwnProperty.call(REPORT_VALUE_KEYS, code) ? reportCodeLabel(REPORT_VALUE_KEYS, code) : code;
}
// ISO形式の日時（2026-12-14T12:03:15.625013222）を「2026-12-14 12:03」で表示する（#551）。日時でない値はそのまま。
function reportDateTimeLabel(value) {
    if (value === null || value === undefined) return '';
    const text = String(value);
    const matched = text.match(/^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2})/);
    return matched ? `${matched[1]} ${matched[2]}` : text;
}

$(function () {
    reportTemplateModal = new bootstrap.Modal(document.getElementById('report-template-modal'));
    reportVersionModal = new bootstrap.Modal(document.getElementById('report-version-modal'));
    $('#new-template-button').on('click', () => {
        // 前回入力したtemplate key・名称を残さない（#370）。
        $('#report-template-form')[0].reset();
        reportTemplateModal.show();
    });
    $('#save-report-template').on('click', createReportTemplate);
    $('#save-report-version').on('click', saveReportVersion);
    $('#report-run-form').on('submit', generateReport);
    $('#reportDeliverBtn').on('click', deliverReport);
    $('.report-export-button').on('click', function () { exportReportDocument(this.dataset.format); });
    $('#report-run-refresh').on('click', loadRunHistory);
    $('#report-schedule-refresh').on('click', loadReportSchedules);
    $('#report-schedule-form').on('submit', createReportSchedule);
    $('#report-schedule-preset').on('change', function () {
        if (this.value) $('#report-schedule-cron').val(this.value);
    });
    loadReportTemplates();
    loadRunHistory();
    loadReportSchedules();
    // #1220: お知らせ（/management-reports?delivery={id}）から来たら再認証の窓を出す。
    $('#report-reauth-submit').on('click', submitReportReauth);
    $('#report-reauth-password').on('keydown', function (event) {
        if (event.key === 'Enter') submitReportReauth();
    });
    const deliveryId = new URLSearchParams(window.location.search).get('delivery');
    if (deliveryId && /^\d+$/.test(deliveryId)) {
        openReportReauth(Number(deliveryId));
    }
});

// 配布レポートの受取（#1220）。給与明細と同じく、パスワード再認証の窓を出してから落とす。
// download APIへ直接遷移すると、再認証前は403のJSONだけの画面になる。
let reportReauthDeliveryId = null;
let reportReauthModal = null;

function openReportReauth(deliveryId) {
    reportReauthDeliveryId = deliveryId;
    $('#report-reauth-password').val('');
    $('#report-reauth-error').addClass('d-none').text('');
    if (!reportReauthModal) {
        reportReauthModal = new bootstrap.Modal(document.getElementById('report-reauth-modal'));
    }
    reportReauthModal.show();
    $('#report-reauth-password').trigger('focus');
}

function submitReportReauth() {
    if (!reportReauthDeliveryId) return;
    const button = $('#report-reauth-submit');
    if (button.prop('disabled')) return;
    button.prop('disabled', true);
    fetch(`/api/management-reports/deliveries/${reportReauthDeliveryId}/reauthenticate`, {
        method: 'POST',
        credentials: 'same-origin',
        headers: Object.assign({ 'Content-Type': 'application/json' }, SES.csrf.header()),
        body: JSON.stringify({ password: $('#report-reauth-password').val() })
    }).then(response => response.json()).then(data => {
        if (data.code === 200) {
            reportReauthModal.hide();
            $('#report-reauth-password').val('');
            const deliveryId = reportReauthDeliveryId;
            reportReauthDeliveryId = null;
            SES.download(`/api/management-reports/deliveries/${deliveryId}/download`, 'management-report.pdf');
            return;
        }
        $('#report-reauth-error')
            .text(data.message || SES.i18n.t('managementReport.reauthFailed', 'パスワードが正しくありません。'))
            .removeClass('d-none');
    }).catch(() => {
        $('#report-reauth-error')
            .text(SES.i18n.t('managementReport.reauthFailed', 'パスワードが正しくありません。'))
            .removeClass('d-none');
    }).finally(() => button.prop('disabled', false));
}

function loadReportTemplates() {
    $.get('/api/management-reports/templates', function (res) {
        if (res.code !== 200) { Toast.error(res.message); return; }
        reportTemplates = res.data || [];
        const html = reportTemplates.length === 0
            ? '<div class="text-muted small">' + SES.i18n.t('managementReport.noTemplates', 'テンプレートがありません。作成してください。') + '</div>'
            // #908: 区切りのない長いテンプレート名が1文字ずつ折り返して縦長にならないよう、
            // 名前は1行で省略（…）し、全文は title で見せる。状態表示は省略対象から外して
            // 常に見えるようにし、ボタンの高さは隣の「版を作成」と同じ1行分に揃える。
            : reportTemplates.map(t => {
                const fullLabel = `${t.templateName} (${reportStatusLabel(t.status)})`;
                return `<div class="d-flex align-items-start gap-2 mb-2"><button class="btn btn-outline-light btn-sm flex-grow-1 text-start d-flex align-items-center gap-1" style="min-width: 0;" title="${SES.escapeHtml(fullLabel)}" onclick="loadReportVersions(${t.id})"><span class="text-truncate" style="min-width: 0;">${SES.escapeHtml(t.templateName)}</span><span class="text-muted flex-shrink-0 text-nowrap">(${SES.escapeHtml(reportStatusLabel(t.status))})</span></button><button class="btn btn-outline-info btn-sm flex-shrink-0 text-nowrap" onclick="openReportVersionModal(${t.id})">${SES.i18n.t('managementReport.createVersion', '版を作成')}</button></div>`;
            }).join('');
        $('#report-template-list').html(html);
        if (reportTemplates.length > 0) loadReportVersions(reportTemplates[0].id);
    });
}

function loadReportVersions(templateId) {
    $.get(`/api/management-reports/templates/${templateId}/versions`, function (res) {
        if (res.code !== 200) { Toast.error(res.message); return; }
        reportVersions = res.data || [];
        const publishedVersions = reportVersions.filter(v => v.status === 'PUBLISHED');
        $('#report-version-list').html(reportVersions.length === 0
            ? '<div class="text-muted small">' + SES.i18n.t('managementReport.noVersions', '版がありません。版を作成して下書きを用意してください。') + '</div>'
            : reportVersions.map(v => `<div class="d-flex align-items-center justify-content-between gap-2 small mb-2"><span class="text-white">v${v.versionNo} <span class="text-muted">(${SES.escapeHtml(reportStatusLabel(v.status))})</span></span><span class="d-flex gap-1">${v.status === 'DRAFT' ? `<button class="btn btn-outline-light btn-sm" onclick="editReportVersion(${v.id})">${SES.i18n.t('managementReport.edit', '編集')}</button><button class="btn btn-outline-success btn-sm" onclick="publishReportVersion(${v.id})">${SES.i18n.t('managementReport.publish', '公開')}</button>` : ''}</span></div>`).join(''));
        const publishedOptions = publishedVersions.length === 0
            ? '<option value="">' + SES.i18n.t('managementReport.noPublishedVersion', '公開済みの版なし') + '</option>'
            : publishedVersions.map(v => `<option value="${v.id}">v${v.versionNo} (${reportStatusLabel(v.status)})</option>`).join('');
        $('#report-version').html(publishedOptions);
        $('#report-schedule-version').html(publishedOptions);
    });
}

function loadRunHistory() {
    $.get('/api/management-reports/runs?limit=20', function (res) {
        if (res.code !== 200) {
            $('#report-run-history').html(`<tr><td colspan="5" class="text-danger">${SES.escapeHtml(res.message || SES.i18n.t('managementReport.loadFailed', '読み込みに失敗しました'))}</td></tr>`);
            return;
        }
        const runs = res.data || [];
        $('#report-run-history').html(runs.length === 0
            ? '<tr><td colspan="5" class="text-muted">' + SES.i18n.t('managementReport.noRuns', '生成結果がありません。') + '</td></tr>'
            : runs.map(run => `<tr>
                <td>${run.id}</td>
                <td>${SES.escapeHtml(run.periodFrom || '')}～${SES.escapeHtml(run.periodTo || '')}</td>
                <td>${SES.escapeHtml(reportCutoffLabel(run.cutoffKind))}</td>
                <td><span class="badge ${run.status === 'SUCCEEDED' ? 'bg-success' : 'bg-warning text-dark'}">${SES.escapeHtml(reportStatusLabel(run.status))}</span></td>
                <td><div class="d-flex flex-wrap gap-1"><button class="btn btn-outline-light btn-sm" onclick="viewRun(${run.id})">${SES.i18n.t('managementReport.view', '表示')}</button>
                    ${run.status === 'SUCCEEDED' ? `<button class="btn btn-outline-success btn-sm" onclick="deliverRun(${run.id})">${SES.i18n.t('managementReport.deliver', '配布')}</button>` : ''}
                </div></td>
            </tr>`).join(''));
    });
}

function viewRun(runId) {
    $.get(`/api/management-reports/runs/${runId}`, function (res) {
        if (res.code !== 200) { Toast.error(res.message); return; }
        lastGeneratedRunId = runId;
        $('#reportDeliverBtn').prop('disabled', res.data.run.status !== 'SUCCEEDED');
        $('.report-export-button').prop('disabled', res.data.run.status !== 'SUCCEEDED');
        $('#runResult').html(`<span class="badge ${res.data.run.status === 'SUCCEEDED' ? 'bg-success' : 'bg-warning text-dark'}">${SES.escapeHtml(reportStatusLabel(res.data.run.status))}</span> ${SES.i18n.t('managementReport.runLabel', runId, '生成結果 {0}')}`);
        renderReportSections(res.data.sections || []);
        loadDeliveries(runId);
    });
}

function isReportAdmin() {
    const raw = $('#managementReportApp').attr('data-admin');
    return raw === 'true' || raw === true;
}

function loadDeliveries(runId) {
    $.get(`/api/management-reports/runs/${runId}/deliveries`, function (res) {
        if (res.code !== 200) return;
        const deliveries = res.data || [];
        if (deliveries.length === 0) return;
        const admin = isReportAdmin();
        const rows = deliveries.map(d => `<div class="small text-muted">${SES.i18n.t('managementReport.deliveryLabel', d.id, '配布 {0}')}: ${SES.escapeHtml(reportStatusLabel(d.deliveryStatus))} / ${SES.escapeHtml(SES.i18n.t('managementReport.recipientLabel', d.recipientName || d.recipientUserId, '受信者: {0}'))}
            ${admin && d.deliveryStatus !== 'CANCELLED' ? `<button class="btn btn-outline-danger btn-sm ms-2" onclick="cancelDelivery(${d.id}, ${runId})">${SES.i18n.t('managementReport.cancelDelivery', '取消')}</button>` : ''}</div>`).join('');
        $('#runResult').append(`<div class="mt-2">${rows}</div>`);
    });
}

function openReportVersionModal(templateId) {
    reportVersionTemplateId = templateId;
    editingReportVersionId = null;
    $('#report-version-modal-title').text(SES.i18n.t('managementReport.createVersionTitle', 'テンプレートの版を作成'));
    $('#save-report-version').text(SES.i18n.t('managementReport.createVersion', '版を作成'));
    $('#report-version-sections').val('');
    $('#report-version-recipients').val('');
    reportVersionModal.show();
}

function editReportVersion(versionId) {
    const version = reportVersions.find(v => Number(v.id) === Number(versionId));
    if (!version || version.status !== 'DRAFT') { Toast.error(SES.i18n.t('managementReport.publishedNotEditable', '公開済みの版は編集できません。')); return; }
    reportVersionTemplateId = version.templateId;
    editingReportVersionId = version.id;
    $('#report-version-modal-title').text(SES.i18n.t('managementReport.editVersionTitle', version.versionNo, 'v{0}を編集'));
    $('#save-report-version').text(SES.i18n.t('managementReport.saveVersion', '版を保存'));
    $('#report-version-sections').val(version.sectionConfigJson || '');
    $('#report-version-recipients').val(version.recipientConfigJson || '');
    reportVersionModal.show();
}

function saveReportVersion() {
    if (!reportVersionTemplateId) { Toast.error(SES.i18n.t('managementReport.selectTemplate', 'テンプレートを選択してください。')); return; }
    const body = {
        sectionConfigJson: $('#report-version-sections').val(),
        recipientConfigJson: $('#report-version-recipients').val()
    };
    const isEdit = Boolean(editingReportVersionId);
    $.ajax({
        url: isEdit ? `/api/management-reports/versions/${editingReportVersionId}` : `/api/management-reports/templates/${reportVersionTemplateId}/versions`,
        method: isEdit ? 'PUT' : 'POST', contentType: 'application/json', data: JSON.stringify(body),
        success: function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            reportVersionModal.hide();
            Toast.success(isEdit ? SES.i18n.t('managementReport.versionSaved', '版を保存しました。') : SES.i18n.t('managementReport.draftCreated', '下書きの版を作成しました。公開して利用してください。'));
            loadReportVersions(reportVersionTemplateId);
        }
    });
}

function publishReportVersion(versionId) {
    Swal.fire({title: SES.i18n.t('managementReport.publishConfirmTitle', '版を公開しますか？'), text: SES.i18n.t('managementReport.publishConfirmText', '公開後は変更できません。'), icon: 'warning', showCancelButton: true, confirmButtonText: SES.i18n.t('managementReport.publish', '公開')}).then(result => {
        if (!result.isConfirmed) return;
        $.ajax({url: `/api/management-reports/versions/${versionId}/publish`, method: 'POST', success: function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            Toast.success(SES.i18n.t('managementReport.versionPublished', '版を公開しました。'));
            loadReportVersions(res.data.templateId);
        }});
    });
}

function createReportTemplate() {
    const form = $('#report-template-form')[0];
    if (!form.checkValidity()) { form.reportValidity(); return; }
    $.ajax({
        url: '/api/management-reports/templates', method: 'POST', contentType: 'application/json',
        data: JSON.stringify({templateKey: $('#report-template-key').val(), templateName: $('#report-template-name').val()}),
        success: function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            reportTemplateModal.hide();
            $('#report-template-form')[0].reset();
            Toast.success(SES.i18n.t('managementReport.templateCreated', 'テンプレートを作成しました。版を作成して公開してください。'));
            loadReportTemplates();
        },
        // 入力エラー（400）は項目が分かるサーバの文言を表示する（#553）
        error: function (xhr) { Toast.error(reportFailureMessage(xhr, SES.i18n.t('managementReport.templateCreateFailed', 'テンプレートの作成に失敗しました。'))); }
    });
}

function generateReport(event) {
    event.preventDefault();
    const versionId = $('#report-version').val();
    const period = $('#report-period').val();
    if (!versionId || !period) { Toast.error(SES.i18n.t('managementReport.selectVersionAndMonth', '公開済みの版と対象月を指定してください。')); return; }
    $('#runResult').html('<div class="spinner-border spinner-border-sm text-info me-2"></div>' + SES.i18n.t('managementReport.checkingRecipients', '受信者を確認中...'));
    $.ajax({
        url: `/api/management-reports/templates/${versionId}/recipient-preview`, method: 'POST', contentType: 'application/json',
        data: JSON.stringify({period: period}),
        success: function (preview) {
            if (preview.code !== 200) { $('#runResult').text(preview.message || SES.i18n.t('managementReport.recipientPreviewFailed', '受信者の確認に失敗しました。')); return; }
            const allowed = (preview.data.recipients || []).filter(r => r.scopeDecision === 'ALLOW').length;
            $('#runResult').html('<div class="small text-muted mb-2">' + SES.i18n.t('managementReport.recipientsAllowedGenerating', allowed, '受信者を確認しました（{0}件を許可）。レポートを生成中...') + '</div>');
            $.ajax({
        url: '/api/management-reports/runs', method: 'POST', contentType: 'application/json',
        data: JSON.stringify({templateVersionId: Number(versionId), period: period, cutoffKind: $('#report-cutoff').val(), recipientPreviewHash: preview.data.previewHash}),
        success: function (res) {
            if (res.code !== 200) { $('#runResult').text(res.message || SES.i18n.t('managementReport.generationFailed', 'レポートの生成に失敗しました。')); return; }
            const run = res.data.run;
            lastGeneratedRunId = run.id;
            $('#reportDeliverBtn').prop('disabled', run.status !== 'SUCCEEDED');
            $('.report-export-button').prop('disabled', run.status !== 'SUCCEEDED');
            // 状態は表示名、日時は読める形で出し、run=・dataAsOf= 等の内部ラベルは出さない（#551）
            const summary = SES.i18n.t('managementReport.resultSummary',
                [run.periodFrom || '', run.periodTo || '', reportCutoffLabel(run.cutoffKind), run.timezoneId || '',
                    reportDateTimeLabel(run.dataAsOfAt)],
                '対象期間: {0}～{1} ／ 集計基準: {2} ／ タイムゾーン: {3} ／ データ基準日時: {4}');
            $('#runResult').html(`<span class="badge ${run.status === 'SUCCEEDED' ? 'bg-success' : 'bg-warning text-dark'}">${SES.escapeHtml(reportStatusLabel(run.status))}</span> ${SES.escapeHtml(SES.i18n.t('managementReport.runLabel', run.id, '生成結果 {0}'))}<div class="small text-muted mt-1">${SES.escapeHtml(summary)}</div>`);
            renderReportSections(res.data.sections || []);
            loadRunHistory();
        },
        error: function (xhr) { $('#runResult').text(reportFailureMessage(xhr, SES.i18n.t('managementReport.generationFailed', 'レポートの生成に失敗しました。'))); }
            });
        },
        error: function (xhr) { $('#runResult').text(reportFailureMessage(xhr, SES.i18n.t('managementReport.recipientPreviewFailed', '受信者の確認に失敗しました。'))); }
    });
}

// サーバーが理由を返した失敗（400等）はその理由を表示し、通信自体の失敗と区別する（#364）。
function reportFailureMessage(xhr, fallback) {
    if (xhr && xhr.responseJSON && xhr.responseJSON.message) return xhr.responseJSON.message;
    if (!xhr || xhr.status === 0) return SES.i18n.t('managementReport.networkFailed', '通信に失敗しました。接続を確認して再試行してください。');
    return fallback;
}

function deliverReport() {
    if (!lastGeneratedRunId) { Toast.error(SES.i18n.t('managementReport.selectGeneratedRun', '先に生成済みのレポートを選択してください。')); return; }
    deliverRun(lastGeneratedRunId);
}

// 配布は常に対象runの受信者をその場で確認してから行う（#362）。
// 生成時のhashを使い回すと、別のrunや過去runでは一致せず配布できない。
function deliverRun(runId) {
    $.ajax({
        url: `/api/management-reports/runs/${runId}/recipient-preview`,
        method: 'POST',
        success: function (preview) {
            if (preview.code !== 200) { Toast.error(preview.message); return; }
            const allowed = (preview.data.recipients || []).filter(r => r.scopeDecision === 'ALLOW');
            const denied = (preview.data.recipients || []).filter(r => r.scopeDecision !== 'ALLOW');
            const lines = allowed.map(r => SES.escapeHtml(SES.i18n.t('managementReport.recipientLine', r.recipientName || r.recipientUserId, r.recipientRole || '', '・{0}（{1}）'))).join('<br>');
            const deniedText = denied.length > 0 ? `<div class="text-muted small mt-2">${SES.escapeHtml(SES.i18n.t('managementReport.deniedRecipients', denied.length, '権限範囲外のため配布されない受信者: {0}件'))}</div>` : '';
            Swal.fire({
                title: SES.i18n.t('managementReport.deliverConfirmTitle', '受信者を確認して配布しますか？'),
                html: `<div class="text-start small">${SES.escapeHtml(SES.i18n.t('managementReport.deliverRecipients', allowed.length, '配布先（{0}件）'))}<br>${lines}</div>${deniedText}`,
                icon: 'question', showCancelButton: true,
                confirmButtonText: SES.i18n.t('managementReport.deliverButton', '配布する')
            }).then(result => {
                if (!result.isConfirmed) return;
                $.ajax({
                    url: `/api/management-reports/runs/${runId}/deliver?previewHash=${encodeURIComponent(preview.data.previewHash)}`,
                    method: 'POST',
                    success: function (res) {
                        if (res.code !== 200) { Toast.error(res.message); return; }
                        Toast.success(SES.i18n.t('managementReport.deliveryStarted', (res.data.deliveries || []).length, '配布を開始しました（{0}件）。'));
                        viewRun(runId);
                    }
                });
            });
        }
    });
}

function cancelDelivery(deliveryId, runId) {
    Swal.fire({title: SES.i18n.t('managementReport.cancelDeliveryTitle', '配布を取消しますか？'), text: SES.i18n.t('managementReport.cancelDeliveryText', 'ダウンロードリンクは直ちに失効します。'), icon: 'warning', showCancelButton: true, confirmButtonText: SES.i18n.t('managementReport.cancelButton', '取消する'), cancelButtonText: SES.i18n.t('managementReport.backButton', '戻る')}).then(result => {
        if (!result.isConfirmed) return;
        $.ajax({
            url: `/api/management-reports/deliveries/${deliveryId}/cancel`,
            method: 'POST',
            success: function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                Toast.success(SES.i18n.t('managementReport.deliveryCancelled', '配布を取消しました。'));
                viewRun(runId);
            }
        });
    });
}

// 生成結果はJSON文字列のまま出さず、項目と値の組として読める形で表示する（#367）。
function reportSectionValueHtml(valueJson) {
    if (!valueJson) return '';
    let parsed;
    try { parsed = JSON.parse(valueJson); } catch (e) { return SES.escapeHtml(valueJson); }
    const rows = [];
    const walk = (value, prefix) => {
        if (value !== null && typeof value === 'object') {
            const entries = Array.isArray(value) ? value.map((v, i) => [String(i + 1), v]) : Object.entries(value);
            if (entries.length === 0) { rows.push([prefix, '']); return; }
            entries.forEach(([key, child]) => {
                const label = Array.isArray(value) ? key : reportValueKeyLabel(key);
                walk(child, prefix ? `${prefix} / ${label}` : label);
            });
            return;
        }
        const display = typeof value === 'number' ? value.toLocaleString('ja-JP')
            : typeof value === 'boolean' ? (value ? SES.i18n.t('managementReport.yes', 'はい') : SES.i18n.t('managementReport.no', 'いいえ')) : reportDateTimeLabel(value);
        rows.push([prefix, display]);
    };
    walk(parsed, '');
    return rows.map(([key, value]) =>
        `<div class="d-flex justify-content-between gap-3"><span class="text-muted">${SES.escapeHtml(key)}</span><span class="text-end">${SES.escapeHtml(value)}</span></div>`).join('');
}

function exportReportDocument(format) {
    if (!lastGeneratedRunId) { Toast.error(SES.i18n.t('managementReport.selectGeneratedRun', '先に生成済みのレポートを選択してください。')); return; }
    fetch(`/api/management-reports/runs/${lastGeneratedRunId}/documents/${format}/download`, {credentials: 'same-origin'})
        .then(async response => {
            if (!response.ok) {
                const body = await response.json().catch(() => null);
                throw new Error((body && body.message) || SES.i18n.t('managementReport.exportFailed', '出力に失敗しました。'));
            }
            const blob = await response.blob();
            const disposition = response.headers.get('Content-Disposition') || '';
            const matched = disposition.match(/filename="([^"]+)"/);
            const link = document.createElement('a');
            link.href = URL.createObjectURL(blob);
            link.download = matched ? matched[1] : `management-report.${format.toLowerCase()}`;
            link.click();
            URL.revokeObjectURL(link.href);
        })
        .catch(error => Toast.error(SES.errorText(error)));
}

function renderReportSections(sections) {
    $('#report-section-table').html(sections.map(s => `<tr><td>${SES.escapeHtml(reportSectionLabel(s.sectionKey))}</td><td>${SES.escapeHtml(reportStatusLabel(s.sectionStatus))}</td><td>${SES.escapeHtml(reportFactTypeLabel(s.factType))} / ${SES.escapeHtml(reportConfirmationLabel(s.confirmation))}</td><td>${SES.escapeHtml(reportDateTimeLabel(s.dataAsOfAt))}</td><td>${SES.escapeHtml(reportFreshnessLabel(s.freshnessStatus))}</td><td class="font-monospace small" title="${SES.escapeHtml(s.snapshotHash || '')}">${SES.escapeHtml((s.snapshotHash || '').slice(0, 12))}…</td><td class="small">${reportSectionValueHtml(s.valueJson)}</td></tr>`).join('') || '<tr><td colspan="7" class="text-muted">' + SES.i18n.t('managementReport.noSections', '項目なし') + '</td></tr>');
}

function scheduleCronLabel(cron) {
    const known = {
        '0 0 9 1 * ?': SES.i18n.t('managementReport.scheduleMonthly', '毎月1日 9:00'),
        '0 0 9 * * MON': SES.i18n.t('managementReport.scheduleWeekly', '毎週月曜 9:00'),
        '0 0 9 * * ?': SES.i18n.t('managementReport.scheduleDaily', '毎日 9:00')
    };
    return known[cron] ? `${known[cron]}（${cron}）` : (cron || '');
}

function loadReportSchedules() {
    $.get('/api/management-reports/schedules', function (res) {
        if (res.code !== 200) {
            $('#report-schedule-list').html(`<tr><td colspan="8" class="text-danger">${SES.escapeHtml(res.message || SES.i18n.t('managementReport.loadFailed', '読み込みに失敗しました'))}</td></tr>`);
            return;
        }
        const schedules = res.data || [];
        const admin = isReportAdmin();
        $('#report-schedule-list').html(schedules.length === 0
            ? '<tr><td colspan="8" class="text-muted">' + SES.i18n.t('managementReport.scheduleNone', '定期実行がありません。上のフォームから作成してください。') + '</td></tr>'
            : schedules.map(schedule => {
                const enabled = Number(schedule.enabled) === 1;
                const failureMessage = reportScheduleFailureLabel(schedule.lastErrorMessage);
                const failure = failureMessage
                    ? SES.escapeHtml(schedule.failureCount ? SES.i18n.t('managementReport.scheduleFailureWithCount', failureMessage, schedule.failureCount, '{0}（連続{1}回）') : failureMessage)
                    : (schedule.failureCount ? SES.i18n.t('managementReport.scheduleFailureCount', schedule.failureCount, '連続{0}回失敗') : SES.i18n.t('managementReport.scheduleNoFailure', 'なし'));
                return `<tr>
                    <td>${schedule.id}</td>
                    <td>${SES.escapeHtml(SES.i18n.t('managementReport.scheduleVersionId', schedule.templateVersionId, '版ID {0}'))}</td>
                    <td>${SES.escapeHtml(scheduleCronLabel(schedule.cronExpression))}</td>
                    <td><span class="badge ${enabled ? 'bg-success' : 'bg-secondary'}">${enabled ? SES.i18n.t('managementReport.scheduleEnabled', '有効') : SES.i18n.t('managementReport.scheduleDisabled', '停止中')}</span></td>
                    <td>${enabled ? SES.escapeHtml(reportDateTimeLabel(schedule.nextRunAt)) : '—'}</td>
                    <td>${SES.escapeHtml(schedule.lastRunAt ? reportDateTimeLabel(schedule.lastRunAt) : SES.i18n.t('managementReport.scheduleNotRun', '未実行'))}</td>
                    <td class="small">${failure}</td>
                    <td>${admin
                        ? (enabled
                            ? `<button class="btn btn-outline-warning btn-sm" onclick="setReportScheduleEnabled(${schedule.id}, false)">${SES.i18n.t('managementReport.scheduleDisable', '停止')}</button>`
                            : `<button class="btn btn-outline-success btn-sm" onclick="setReportScheduleEnabled(${schedule.id}, true)">${SES.i18n.t('managementReport.scheduleEnable', '有効化')}</button>`)
                        : '<span class="text-muted small">' + SES.i18n.t('managementReport.scheduleAdminOnly', '管理者のみ変更可') + '</span>'}</td>
                </tr>`;
            }).join(''));
    });
}

function createReportSchedule(event) {
    event.preventDefault();
    const versionId = $('#report-schedule-version').val();
    const cron = $('#report-schedule-cron').val().trim();
    if (!versionId || !cron) { Toast.error(SES.i18n.t('managementReport.scheduleSelectRequired', '対象の公開済み版と実行周期を指定してください。')); return; }
    $.ajax({
        url: '/api/management-reports/schedules', method: 'POST', contentType: 'application/json',
        data: JSON.stringify({templateVersionId: Number(versionId), cronExpression: cron}),
        success: function (res) {
            if (res.code !== 200) { Toast.error(res.message); return; }
            Toast.success(SES.i18n.t('managementReport.scheduleCreated', '定期実行を作成しました（停止状態）。管理者が有効化してください。'));
            loadReportSchedules();
        },
        error: function (xhr) { Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('managementReport.scheduleCreateFailed', '定期実行の作成に失敗しました。')); }
    });
}

function setReportScheduleEnabled(scheduleId, enabled) {
    Swal.fire({
        title: enabled ? SES.i18n.t('managementReport.scheduleEnableTitle', '定期実行を有効化しますか？') : SES.i18n.t('managementReport.scheduleDisableTitle', '定期実行を停止しますか？'),
        icon: 'question', showCancelButton: true,
        confirmButtonText: enabled ? SES.i18n.t('managementReport.scheduleEnable', '有効化') : SES.i18n.t('managementReport.scheduleDisable', '停止')
    }).then(result => {
        if (!result.isConfirmed) return;
        $.ajax({
            url: `/api/management-reports/schedules/${scheduleId}/${enabled ? 'enable' : 'disable'}`,
            method: 'POST',
            success: function (res) {
                if (res.code !== 200) { Toast.error(res.message); return; }
                Toast.success(enabled ? SES.i18n.t('managementReport.scheduleEnabledToast', '定期実行を有効化しました。') : SES.i18n.t('managementReport.scheduleDisabledToast', '定期実行を停止しました。'));
                loadReportSchedules();
            },
            error: function (xhr) { Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('managementReport.scheduleUpdateFailed', '定期実行の変更に失敗しました。')); }
        });
    });
}
