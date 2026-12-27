document.addEventListener('DOMContentLoaded', function() {
    const monthFilter = document.getElementById('monthFilter');
    const tableBody = document.getElementById('performanceTableBody');
    const ruleNoteText = document.getElementById('ruleNoteText');

    let allRows = [];
    let firstLoad = true;
    let unattributedRow = null;
    const pageState = { current: 1, size: 10 };

    // Default to current month（URLから復元された月は上書きしない。#1238）
    if (!monthFilter.value) {
        const now = new Date();
        monthFilter.value = now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0');
    }

    loadCommissionRule();
    loadPerformance();

    monthFilter.addEventListener('change', loadPerformance);

    function loadCommissionRule() {
        $.ajax({
            url: '/api/sales-performance/commission-rule',
            type: 'GET',
            success: function(res) {
                if (res && res.code === 200) {
                    const rule = res.data;
                    // 基準種別の内部値（粗利/売上）は表示言語へ翻訳して差し込む（#425）
                    const baseTypeKeys = { '粗利': 'contract.commissionBase.profit', '売上': 'contract.commissionBase.sales' };
                    const baseTypeLabel = baseTypeKeys[rule.baseType]
                        ? SES.i18n.t(baseTypeKeys[rule.baseType]) : rule.baseType;
                    const note = msgRuleNote.replace('{0}', baseTypeLabel).replace('{1}', rule.rate);
                    ruleNoteText.textContent = note;
                }
            },
            error: function(err) {
                console.error('Error loading rule', err);
            }
        });
    }

    function loadPerformance() {
        const month = monthFilter.value;
        if (!month) return;

        $.ajax({
            url: '/api/sales-performance',
            type: 'GET',
            data: { month: month },
            success: function(res) {
                if (res && res.code === 200) {
                    const data = res.data || [];
                    unattributedRow = data.find(row => row.unattributed) || null;
                    allRows = data.filter(row => !row.unattributed);
                    showPage(firstLoad ? SES.listState.page() : 1);
                    firstLoad = false;
                } else {
                    showLoadError();
                    Swal.fire('Error', res.message || SES.i18n.t('error.getDataFailed'), 'error');
                }
            },
            error: function(xhr) {
                // HTTPエラーは common.js の共通ハンドラが表示する（重ねて通知しない。#177）。
                // 通信断・タイムアウト（status 0）は共通ハンドラの対象外のためここで通知する（#247）。
                if (xhr && xhr.status === 0) {
                    Toast.error(SES.i18n.t('common.msg.networkError'));
                }
                console.error('Error loading performance', xhr);
                showLoadError();
            }
        });
    }

    // 失敗を「データがありません」（0件）と区別できる表示にする（#1232）
    function showLoadError() {
        firstLoad = false;
        SES.listLoadError.show(tableBody, 8, loadPerformance);
        const info = document.getElementById('sales-perf-page-info');
        if (info) info.textContent = '';
        const pagination = document.getElementById('sales-perf-pagination');
        if (pagination) pagination.innerHTML = '';
    }

    function showPage(page) {
        const total = allRows.length;
        const pages = Math.max(1, Math.ceil(total / pageState.size) || 1);
        pageState.current = Math.min(Math.max(1, page || 1), pages);

        const startIdx = (pageState.current - 1) * pageState.size;
        const pageRows = allRows.slice(startIdx, startIdx + pageState.size);
        // 未帰属行は全社突合用のため、ページ切替後も常に末尾へ出す
        renderTable(pageRows, unattributedRow);
        renderPagination(total, pages);
    }

    function renderPagination(total, pages) {
        const info = document.getElementById('sales-perf-page-info');
        if (info) {
            if (total === 0) {
                info.textContent = (typeof SES !== 'undefined' && SES.i18n)
                    ? SES.i18n.t('common.page.totalZero')
                    : '全 0 件';
            } else {
                const start = (pageState.current - 1) * pageState.size + 1;
                const end = Math.min(pageState.current * pageState.size, total);
                info.textContent = (typeof SES !== 'undefined' && SES.i18n)
                    ? SES.i18n.t('common.page.info', [total, start, end])
                    : (total + '件中 ' + start + '～' + end + '件目を表示');
            }
        }
        if (typeof SES !== 'undefined' && SES.pagination) {
            SES.pagination.render('sales-perf-pagination', pageState.current, pages, showPage);
        }
    }

    function renderTable(pageRows, unattributed) {
        tableBody.innerHTML = '';
        if ((!pageRows || pageRows.length === 0) && !unattributed) {
            tableBody.innerHTML = `<tr><td colspan="8" class="text-center text-muted py-4">${msgNoData}</td></tr>`;
            return;
        }

        (pageRows || []).forEach(row => {
            tableBody.appendChild(buildSalesRow(row));
        });

        if (unattributed) {
            tableBody.appendChild(buildUnattributedRow(unattributed));
        }
    }

    function buildSalesRow(row) {
        const tr = document.createElement('tr');
        let rateStr = '—';
        if (row.closedRate !== null && row.closedRate !== undefined) {
            rateStr = row.closedRate + '%';
        }
        tr.innerHTML = `
            <td class="px-3 fw-bold">${escapeHtml(row.salesUserName)}</td>
            <td class="text-end">${formatNumber(row.activePrimaryCount)}</td>
            <td class="text-end">${formatNumber(row.closedContractCount)}</td>
            <td class="text-end">${rateStr}</td>
            <td class="text-end">${formatNumber(row.activeContractCount)}</td>
            <td class="text-end">${formatCurrency(row.totalSalesAmount)}</td>
            <td class="text-end">${formatCurrency(row.totalProfitAmount)}</td>
            <td class="px-3 text-end text-warning fw-bold">${formatCurrency(row.totalCommissionAmount)}</td>
        `;
        return tr;
    }

    function buildUnattributedRow(row) {
        // 未帰属(担当営業なし)行: 担当要員数・成約数・成約率・インセンティブは対象外(—)。
        // 契約一覧を開ける利用者にだけ、担当営業未設定で絞り込んだリンクを出す（#1516）。
        const tr = document.createElement('tr');
        tr.className = 'table-active fst-italic';
        const linkHtml = SES.menu.can('contract')
            ? ` <a href="/contract/list?salesUserId=none" class="ms-2 small">${escapeHtml(msgUnattributedLink)}</a>`
            : '';
        tr.innerHTML = `
            <td class="px-3 fw-bold">${escapeHtml(msgUnattributed)}${linkHtml}</td>
            <td class="text-end">—</td>
            <td class="text-end">—</td>
            <td class="text-end">—</td>
            <td class="text-end">${formatNumber(row.activeContractCount)}</td>
            <td class="text-end">${formatCurrency(row.totalSalesAmount)}</td>
            <td class="text-end">${formatCurrency(row.totalProfitAmount)}</td>
            <td class="px-3 text-end">${formatCurrency(row.totalCommissionAmount)}</td>
        `;
        return tr;
    }

    function escapeHtml(str) {
        if (!str) return '';
        return str.replace(/[&<>'"]/g,
            tag => ({
                '&': '&amp;',
                '<': '&lt;',
                '>': '&gt;',
                "'": '&#39;',
                '"': '&quot;'
            }[tag] || tag)
        );
    }

    function formatNumber(num) {
        if (num === null || num === undefined) return '0';
        return num.toLocaleString();
    }

    function formatCurrency(num) {
        if (num === null || num === undefined) return '¥0';
        return '¥' + num.toLocaleString();
    }
});
