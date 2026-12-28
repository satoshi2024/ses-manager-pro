$(document).ready(function() {
    const now = new Date();
    const month = now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0');
    $('#profit-month').val(month);
    $('#profit-month').on('change', loadProfitData);
    loadProfitData();
});

function loadProfitData() {
    $.ajax({
        url: '/api/dashboard/profit-analysis?month=' + encodeURIComponent($('#profit-month').val() || ''),
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                renderProfitTable(res.data);
            } else {
                Toast.error(res.message || SES.i18n.t('dashboard.profit.error.fetch_failed'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('dashboard.profit.error.network'));
            }
        }
    });
}

function renderProfitTable(data) {
    const tbody = $('#profit-table-body');
    tbody.empty();

    if (!data || data.length === 0) {
        tbody.append(`<tr><td colspan="8" class="text-center text-muted py-4">${SES.i18n.t('dashboard.profit.no_data')}</td></tr>`);
        return;
    }

    let html = '';
    data.forEach(function(item) {
        html += '<tr>';
        html += '<td class="px-4 py-3">' + escapeHtml(item.contractNo) + '</td>';
        html += '<td class="py-3">' + escapeHtml(item.engineerName) + '</td>';
        html += '<td class="py-3">' + escapeHtml(item.projectName) + '</td>';
        html += '<td class="py-3 text-end">¥' + item.sellingPrice.toLocaleString() + '</td>';
        // 原価を見られない利用者には原価・粗利が返らない（#626）。¥0ではなく伏せ字で出す。
        html += '<td class="py-3 text-end">' + (item.costPrice != null ? '¥' + item.costPrice.toLocaleString() : '---') + '</td>';
        html += '<td class="py-3 text-end">' + (item.grossProfitAmount != null ? '¥' + item.grossProfitAmount.toLocaleString() : '---') + '</td>';
        html += '<td class="py-3 text-end">' + (item.grossProfitRate != null ? escapeHtml(item.grossProfitRate) : '---') + '</td>';
        html += '<td class="px-4 py-3 text-end">' + (item.actual == null ? '---' : SES.i18n.t(item.actual ? 'dashboard.profit.actual' : 'dashboard.profit.forecast')) + '</td>';
        html += '</tr>';
    });

    tbody.append(html);
}

function escapeHtml(str) {
    if (!str) return '';
    return String(str).replace(/[&<>"']/g, function(match) {
        const escapeMap = {
            '&': '&amp;',
            '<': '&lt;',
            '>': '&gt;',
            '"': '&quot;',
            "'": '&#39;'
        };
        return escapeMap[match];
    });
}
