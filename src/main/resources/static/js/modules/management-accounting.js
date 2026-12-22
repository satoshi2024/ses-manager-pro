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
    function fillOptions(selector, items, label) {
        $(selector).html('<option value="">—</option>' + (items || []).map(function (item) {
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
            fillOptions('#accountingOrganizationId', res.data, function (i) { return i.code + ' ' + i.name; });
        });
        $.get('/api/autocomplete/cost-centers').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingCostCenterId', res.data, function (i) { return i.code + ' ' + i.name; });
        });
        // customers/projectsは他画面の自由入力<datalist>と契約を共有しているため文字列配列を返す。
        // <select>にはID付きの専用option系エンドポイントを使う（第十四次Review P1-6）。
        $.get('/api/autocomplete/customer-options').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingCustomerId', res.data, function (i) { return i.name; });
        });
        $.get('/api/autocomplete/project-options').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingProjectId', res.data, function (i) { return i.name; });
        });
        $.get('/api/autocomplete/sales-users').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingSalesUserId', res.data, function (i) { return i.name || i.realName; });
        });
        $.get('/api/autocomplete/legal-entities').done(function (res) {
            if (res.code !== 200) { return; }
            fillOptions('#accountingLegalEntityId', res.data, function (i) { return i.name; });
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
                    + '</td><td class="text-end">' + yenOrDash(row.budgetRevenue) + '</td><td class="text-end">' + variance(row.revenueVariance)
                    + '</td></tr>';
            }).join('') || '<tr><td colspan="8" class="text-center text-muted">—</td></tr>');

            $('#accountingDetailRows').html((data.details || []).map(function (row) {
                return '<tr><td class="name-cell">' + escapeHtml(row.organizationName) + '</td><td>' + nameOrId(row.costCenterName, row.costCenterId)
                    + '</td><td class="name-cell">' + nameOrId(row.customerName, row.customerId)
                    + '</td><td class="name-cell">' + nameOrId(row.projectName, row.projectId)
                    + '</td><td>' + nameOrId(row.salesUserName, row.salesUserId)
                    + '</td><td class="text-end">' + yen(row.revenue) + '</td><td class="text-end">' + yen(row.cost)
                    + '</td><td class="text-end">' + yen(row.grossProfit) + '</td></tr>';
            }).join('') || '<tr><td colspan="8" class="text-center text-muted">—</td></tr>');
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

    function escapeHtml(value) { return $('<div>').text(value == null ? '' : value).html(); }
    function showError(text) { if (window.Toast && Toast.error) { Toast.error(text || t('error.networkError', '通信に失敗しました')); } }

    window.loadManagementAccounting = loadManagementAccounting;
    window.exportManagementAccounting = exportManagementAccounting;

    $(function () {
        var now = new Date();
        // 既定は前月。当月は月次締め前でsnapshotが無く、部門損益が見込みだけになるため。
        now.setDate(1);
        now.setMonth(now.getMonth() - 1);
        $('#accountingMonth').val(now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0'));
        loadOptions();
        loadManagementAccounting();
    });
}(window, jQuery));
