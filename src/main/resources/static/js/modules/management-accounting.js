(function (window, $) {
    'use strict';

    function t(key, fallback) { return window.SES && SES.i18n && SES.i18n.t ? SES.i18n.t(key) : fallback; }

    /** DB・API・Javaとも金額は円。表示だけ桁区切りする（万円へ変換しない）。 */
    function yen(value) { return '¥' + Number(value || 0).toLocaleString('ja-JP'); }

    /** 予算と比較できない絞り込み（顧客・案件・営業）ではAPIがnullを返す。¥0と誤読させない。 */
    function yenOrDash(value) { return value == null ? '—' : yen(value); }

    /**
     * 予算差は符号を通貨記号の前に置く（+¥1,000 / -¥1,000）。
     * Number#toLocaleString は負数を「-1,000」にするため、'¥' + n だと ¥-1,000 になり符号位置が崩れる。
     */
    function signedYen(value) {
        var amount = Number(value || 0);
        var abs = Math.abs(amount).toLocaleString('ja-JP');
        if (amount > 0) { return '+¥' + abs; }
        if (amount < 0) { return '-¥' + abs; }
        return '¥0';
    }

    /** 予算の無い行を¥0と出すと、保存した予算が反映されていないように見える（#1797）。 */
    function budgetCell(row) {
        return row.budgetRegistered === false
            ? '<span class="text-muted">' + escapeHtml(t('managementAccounting.budget.notRegistered', '未登録')) + '</span>'
            : yenOrDash(row.budgetRevenue);
    }

    function varianceClass(amount) {
        if (amount < 0) { return 'text-danger'; }
        if (amount > 0) { return 'text-success'; }
        return '';
    }

    // APIが受け付ける全次元を送る。UIで送らない次元があると、その軸では絞り込めない。
    function params() {
        return {
            month: $('#accountingMonth').val(),
            legalEntityId: $('#accountingLegalEntityId').val() || null,
            organizationId: $('#accountingOrganizationId').val() || null,
            costCenterId: $('#accountingCostCenterId').val() || null,
            customerId: $('#accountingCustomerId').val() || null,
            projectId: $('#accountingProjectId').val() || null,
            salesUserId: $('#accountingSalesUserId').val() || null
        };
    }

    /** 選択肢を description 付きで描画する共通処理。 */
    function fillOptions(selector, items, label, emptyLabel) {
        $(selector).html('<option value="">' + escapeHtml(emptyLabel || '—') + '</option>' + (items || []).map(function (item) {
            return '<option value="' + item.id + '">' + escapeHtml(label(item)) + '</option>';
        }).join(''));
    }

    /** IDしか無い行でも「—」で潰さず、名称が無いときだけIDを補助表示する。 */
    function nameOrId(name, id) {
        if (name) { return escapeHtml(name); }
        return id == null || id === '' ? '—' : '#' + escapeHtml(id);
    }

    function loadOptions() {
        $.get('/api/autocomplete/organizations').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingOrganizationId', res.data, function (i) { return i.code + ' ' + i.name; }, t('common.all', 'すべて'));
            fillOptions('#budgetOrganizationId', res.data, function (i) { return i.code + ' ' + i.name; });
        });
        $.get('/api/autocomplete/cost-centers').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingCostCenterId', res.data, function (i) { return i.code + ' ' + i.name; }, t('common.all', 'すべて'));
            costCenters = res.data || [];
        });
        // customers/projectsは他画面の自由入力<datalist>と契約を共有しているため文字列配列を返す。
        // <select>にはID付きの専用option系エンドポイントを使う（第十四次Review P1-6）。
        $.get('/api/autocomplete/customer-options').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingCustomerId', res.data, function (i) { return i.name; }, t('common.all', 'すべて'));
        });
        $.get('/api/autocomplete/project-options').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingProjectId', res.data, function (i) { return i.name; }, t('common.all', 'すべて'));
        });
        $.get('/api/autocomplete/sales-users').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingSalesUserId', res.data, function (i) { return i.name || i.realName; }, t('common.all', 'すべて'));
        });
        $.get('/api/autocomplete/legal-entities').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingLegalEntityId', res.data, function (i) { return i.name; }, t('common.all', 'すべて'));
        });
    }

    function loadManagementAccounting() {
        $.get('/api/management-accounting/summary', params()).done(function (res) {
            if (res.code !== 200) { showError(res.message); return; }
            var data = res.data || {};
            $('#accountingRevenue').text(yen(data.totalRevenue));
            $('#accountingGrossProfit').text(yen(data.totalGrossProfit));
            applyVarianceKpi('#accountingRevenueVariance', data.revenueVariance);
            applyVarianceKpi('#accountingGrossProfitVariance', data.grossProfitVariance);

            // 予実行は「組織 × 原価部門」粒度。予算はこの粒度でしか存在しないため、
            // ここより細かい行に予算差を出してはいけない（内訳表には予算列を置かない）。
            $('#accountingRows').html((data.rows || []).map(function (row) {
                return '<tr><td class="name-cell">' + escapeHtml(row.organizationName) + '</td><td>' + nameOrId(row.costCenterName, row.costCenterId)
                    + '</td><td class="text-end">' + yen(row.revenue) + '</td><td class="text-end">' + yen(row.cost)
                    + '</td><td class="text-end">' + yen(row.grossProfit) + '</td><td class="text-end">' + yenOrDash(row.waitCost)
                    + '</td><td class="text-end">' + budgetCell(row) + '</td><td class="text-end">' + (row.budgetRegistered === false ? '—' : variance(row.revenueVariance))
                    + '</td></tr>';
            }).join('') || '<tr><td colspan="8" class="text-center text-muted py-3">' + escapeHtml(t('common.noData', 'データがありません')) + '</td></tr>');

            $('#accountingDetailRows').html((data.details || []).map(function (row) {
                return '<tr><td class="name-cell">' + escapeHtml(row.organizationName) + '</td><td>' + nameOrId(row.costCenterName, row.costCenterId)
                    + '</td><td class="name-cell">' + nameOrId(row.customerName, row.customerId)
                    + '</td><td class="name-cell">' + nameOrId(row.projectName, row.projectId)
                    + '</td><td>' + nameOrId(row.salesUserName, row.salesUserId)
                    + '</td><td class="text-end">' + yen(row.revenue) + '</td><td class="text-end">' + yen(row.cost)
                    + '</td><td class="text-end">' + yen(row.grossProfit) + '</td></tr>';
            }).join('') || '<tr><td colspan="8" class="text-center text-muted py-3">' + escapeHtml(t('common.noData', 'データがありません')) + '</td></tr>');
        }).fail(function (xhr) {
            showError((xhr.responseJSON && xhr.responseJSON.message)
                || t('managementAccounting.loadFailed', '管理会計データの取得に失敗しました'));
        });
    }

    /** KPI カードの予算差。text-light が浅色で !important されるため外してから色クラスを付ける。 */
    function applyVarianceKpi(selector, value) {
        if (value == null) {
            $(selector).removeClass('text-light text-warning text-success text-danger').text('—');
            return;
        }
        var amount = Number(value || 0);
        $(selector).removeClass('text-light text-warning text-success text-danger')
            .addClass(varianceClass(amount))
            .text(signedYen(amount));
    }

    /** 予算差は色だけで良し悪しを示さない。符号を必ず文字で添える（+¥ / -¥）。 */
    function variance(value) {
        if (value == null) { return '—'; }
        var amount = Number(value || 0);
        var cls = varianceClass(amount);
        var attr = cls ? ' class="' + cls + '"' : '';
        return '<span' + attr + '>' + signedYen(amount) + '</span>';
    }

    function exportManagementAccounting() {
        var month = $('#accountingMonth').val();
        if (!month || !/^\d{4}-(0[1-9]|1[0-2])$/.test(month)) {
            showError(t('managementAccounting.monthRequired', '対象月を入力してください'));
            return;
        }
        // 画面遷移するとエラー時に生JSONが表示されるため、共通ダウンロード経路でトースト通知する（#600）
        SES.api.download('/api/management-accounting/export?' + $.param(params()),
            'management-accounting-' + month + '.csv');
    }

    /* ---- 予算の登録・CSV（#985） ---- */
    var MONTH_PATTERN = /^\d{4}-(0[1-9]|1[0-2])$/;
    var costCenters = [];
    /** 表示中の予算の版。未登録ならnull（新規として送る）。 */
    var budgetVersion = null;
    /** 月・組織を続けて変えたとき、古い応答で欄を上書きしないための番号。 */
    var budgetLoadSeq = 0;
    var BUDGET_VALUES = { '#budgetRevenue': 'revenue', '#budgetGrossProfit': 'grossProfit',
        '#budgetUtilizationCount': 'utilizationCount', '#budgetHireCount': 'hireCount' };

    /** 原価部門は選んだ組織のものだけを出す（他の組織のものはサーバーが拒否する）。 */
    function fillBudgetCostCenters(selected) {
        var organizationId = $('#budgetOrganizationId').val();
        var items = costCenters.filter(function (i) { return String(i.parentId) === String(organizationId); });
        fillOptions('#budgetCostCenterId', items, function (i) { return i.code + ' ' + i.name; });
        $('#budgetCostCenterId option').first().text(t('managementAccounting.budget.wholeOrganization', '組織全体（原価部門なし）'));
        $('#budgetCostCenterId').val(items.some(function (i) { return String(i.id) === String(selected); }) ? selected : '');
    }

    function openBudgetModal() {
        $('#budgetMonth').val($('#accountingMonth').val());
        $('#budgetOrganizationId').val($('#accountingOrganizationId').val() || '');
        fillBudgetCostCenters($('#accountingCostCenterId').val());
        loadBudget();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('budgetModal')).show();
    }

    /** 選んだ月・組織・原価部門の登録済み予算を欄へ出す。読めるまで保存は押せない（版が分からないため）。 */
    function loadBudget() {
        var seq = ++budgetLoadSeq;
        var month = $('#budgetMonth').val();
        var organizationId = $('#budgetOrganizationId').val();
        var costCenterId = $('#budgetCostCenterId').val();
        budgetVersion = null;
        Object.keys(BUDGET_VALUES).forEach(function (selector) { $(selector).val(''); });
        $('#budgetState').text('');
        $('#btnBudgetSave').prop('disabled', true);
        if (!MONTH_PATTERN.test(month || '') || !organizationId) { return; }
        $.get('/api/management-accounting/budgets', { month: month + '-01' }).done(function (res) {
            if (seq !== budgetLoadSeq) { return; }
            if (res.code !== 200) { showError(res.message); return; }
            var budget = (res.data || []).filter(function (b) {
                return String(b.organizationId) === String(organizationId)
                    && String(b.costCenterId == null ? '' : b.costCenterId) === String(costCenterId || '');
            })[0];
            if (budget) {
                budgetVersion = budget.version;
                Object.keys(BUDGET_VALUES).forEach(function (selector) { $(selector).val(budget[BUDGET_VALUES[selector]]); });
            }
            $('#budgetState').text(budget
                ? t('managementAccounting.budget.existing', '登録済みの予算を表示しています。保存すると上書きします。')
                : t('managementAccounting.budget.new', 'この月の予算はまだ登録されていません。'));
            $('#btnBudgetSave').prop('disabled', false);
        }).fail(function (xhr) {
            if (seq !== budgetLoadSeq) { return; }
            showError((xhr.responseJSON && xhr.responseJSON.message)
                || t('managementAccounting.budget.loadFailed', '登録済みの予算を読み込めませんでした'));
        });
    }

    function saveBudget(event) {
        event.preventDefault();
        var month = $('#budgetMonth').val();
        var body = {
            organizationId: $('#budgetOrganizationId').val(),
            costCenterId: $('#budgetCostCenterId').val() || null,
            budgetMonth: month + '-01',
            version: budgetVersion
        };
        var valid = MONTH_PATTERN.test(month || '') && !!body.organizationId;
        Object.keys(BUDGET_VALUES).forEach(function (selector) {
            var value = String($(selector).val() || '');
            valid = valid && /^\d{1,15}$/.test(value);
            body[BUDGET_VALUES[selector]] = value;
        });
        if (!valid) {
            showError(t('managementAccounting.budget.required', '組織・予算月と、0以上の整数の値をすべて入力してください'));
            return;
        }
        $('#btnBudgetSave').prop('disabled', true);
        $.ajax({
            url: '/api/management-accounting/budgets', method: 'POST',
            contentType: 'application/json', data: JSON.stringify(body)
        }).done(function (res) {
            if (res.code !== 200) { showError(res.message); return; }
            Toast.success(t('managementAccounting.budget.saved', '予算を保存しました'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('budgetModal')).hide();
            // 登録した月をそのまま一覧へ出し、画面を開き直さなくても予算と予算差が見えるようにする。
            $('#accountingMonth').val(month);
            showSavedBudget(body);
            loadManagementAccounting();
        }).fail(function (xhr) {
            showError(xhr.responseJSON && xhr.responseJSON.message);
        }).always(function () { $('#btnBudgetSave').prop('disabled', false); });
    }

    /**
     * 一覧の絞り込みで保存した予算が隠れないようにする（#1797）。別の組織・原価部門の絞り込みは保存した方へ合わせ、
     * 予算を出せない絞り込み（顧客・案件・営業）と、別法人かもしれない法人の絞り込みは外す。
     */
    function showSavedBudget(saved) {
        if ($('#accountingOrganizationId').val()) { $('#accountingOrganizationId').val(String(saved.organizationId)); }
        if ($('#accountingCostCenterId').val()) { $('#accountingCostCenterId').val(saved.costCenterId ? String(saved.costCenterId) : ''); }
        $('#accountingCustomerId, #accountingProjectId, #accountingSalesUserId, #accountingLegalEntityId').val('');
    }

    function downloadBudgetTemplate() {
        var month = $('#accountingMonth').val();
        if (!MONTH_PATTERN.test(month || '')) {
            showError(t('managementAccounting.monthRequired', '対象月を入力してください'));
            return;
        }
        SES.api.download('/api/management-accounting/budgets/csv-template?month=' + month + '-01', 'budget-' + month + '.csv');
    }

    function importBudgetCsv() {
        var input = document.getElementById('budgetCsvFile');
        if (!input.files || !input.files.length) { return; }
        // 上限（10MB）超過は送る前に理由と分け方を示す（#1664）
        if (input.files[0].size > 10 * 1024 * 1024) {
            showError(t('error.import.csvTooLarge',
                'CSVファイルが大きすぎます（10MBまで）。期間や対象を分けて、10MB以内のCSVで取り込んでください。'));
            input.value = '';
            return;
        }
        var form = new FormData();
        form.append('file', input.files[0]);
        $('#btnBudgetCsvImport').prop('disabled', true);
        $('#budgetCsvResult').empty();
        $.ajax({
            url: '/api/management-accounting/budgets/csv', method: 'POST',
            data: form, processData: false, contentType: false
        }).done(function (res) {
            if (res.code !== 200) { showError(res.message); return; }
            renderBudgetCsvResult(res.data || {});
            loadManagementAccounting();
        }).fail(function (xhr) {
            showError(xhr.responseJSON && xhr.responseJSON.message);
        }).always(function () {
            input.value = '';
            $('#btnBudgetCsvImport').prop('disabled', false);
        });
    }

    function renderBudgetCsvResult(result) {
        var errors = result.errors || [];
        var $area = $('#budgetCsvResult').empty();
        $('<p class="text-light mb-2">').text(SES.i18n.t('managementAccounting.budget.importedCount', result.successCount || 0)).appendTo($area);
        if (!errors.length) { return; }
        $('<p class="text-danger small mb-1">').text(SES.i18n.t('managementAccounting.budget.importErrors', errors.length)).appendTo($area);
        var $list = $('<ul class="small text-light mb-0">').appendTo($area);
        errors.forEach(function (e) {
            $('<li>').text(SES.i18n.t('managementAccounting.budget.importLine', e.line, e.message)).appendTo($list);
        });
    }

    function escapeHtml(value) { return $('<div>').text(value == null ? '' : value).html(); }
    function showError(text) { if (window.Toast && Toast.error) { Toast.error(text || t('error.networkError', '通信に失敗しました')); } }

    window.loadManagementAccounting = loadManagementAccounting;
    window.exportManagementAccounting = exportManagementAccounting;

    $(function () {
        // 既定は前月。当月は月次締め前でsnapshotが無く、部門損益が見込みだけになるため。
        // 空の場合のみ入れる（f.accountingMonthの復元値を上書きしない。#1238）
        if (!$('#accountingMonth').val()) {
            var now = new Date();
            now.setDate(1);
            now.setMonth(now.getMonth() - 1);
            $('#accountingMonth').val(now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0'));
        }
        $('#btnBudgetEdit').on('click', openBudgetModal);
        $('#budgetMonth, #budgetCostCenterId').on('change', loadBudget);
        $('#budgetOrganizationId').on('change', function () { fillBudgetCostCenters(''); loadBudget(); });
        $('#budgetForm').on('submit', saveBudget);
        $('#budgetCsvModal').on('show.bs.modal', function () { $('#budgetCsvResult').empty(); });
        $('#btnBudgetCsvTemplate').on('click', downloadBudgetTemplate);
        $('#btnBudgetCsvImport').on('click', function () { $('#budgetCsvFile').trigger('click'); });
        $('#budgetCsvFile').on('change', importBudgetCsv);
        loadOptions();
        loadManagementAccounting();
    });
}(window, jQuery));
