/**
 * 契約更新カレンダー（月/週）
 * GET  /api/contracts/renewal-calendar?from=&to=
 * PUT  /api/contracts/{id}/renewal-decision  { decision: 'CONTINUE'|'END'|null }
 */
$(document).ready(function() {

    // renewalState -> 表示メタ（凡例・グリッド双方で同じ配色を使う。common.css の status-badge 系を流用）
    const STATE_META = {
        UNHANDLED:     { badgeClass: 'status-danger',    labelKey: 'contract.renewalCalendar.legend.unhandled',    label: '未対応' },
        DRAFT:         { badgeClass: 'status-warning',   labelKey: 'contract.renewalCalendar.legend.draft',        label: 'ドラフト有' },
        CONFIRMED:     { badgeClass: 'status-success',   labelKey: 'contract.renewalCalendar.legend.confirmed',    label: '確定' },
        CONTINUE:      { badgeClass: 'status-primary',   labelKey: 'contract.renewalCalendar.legend.continue',     label: '継続確定' },
        END_SCHEDULED: { badgeClass: 'status-secondary', labelKey: 'contract.renewalCalendar.legend.endScheduled', label: '終了予定' }
    };

    function stateMeta(state) {
        return STATE_META[state] || { badgeClass: 'status-secondary', labelKey: null, label: state || '-' };
    }

    function stateLabel(state) {
        const meta = stateMeta(state);
        return meta.labelKey ? SES.i18n.t(meta.labelKey) : meta.label;
    }

    // 1日に出す帯の上限（#932）。超えた分は「+N件」ボタンからその日の
    // 全件モーダルで開く。月表示は週行の高さをそろえるため3件、
    // 週表示はマスが縦に大きい分4件まで出す。
    const DAY_PILL_LIMIT = { Month: 3, Week: 4 };

    // ---- モジュール状態 ----
    let viewMode = 'Month';   // 'Month' | 'Week'
    let anchorDate = new Date();
    let currentItemsByDate = {};   // 'YYYY-MM-DD' -> [item, ...]
    let currentDetailItem = null;
    let loadRequestId = 0;   // 連打時に古い応答でグリッドが上書きされるのを防ぐ

    // ---- 日付ユーティリティ（ローカル日付、UTC変換によるズレを避ける） ----
    function fmtDate(d) {
        return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    }
    function addDays(d, n) {
        return new Date(d.getFullYear(), d.getMonth(), d.getDate() + n);
    }
    function addMonths(d, n) {
        return new Date(d.getFullYear(), d.getMonth() + n, 1);
    }
    function startOfMonth(d) {
        return new Date(d.getFullYear(), d.getMonth(), 1);
    }
    function startOfWeek(d) {
        return addDays(new Date(d.getFullYear(), d.getMonth(), d.getDate()), -d.getDay());
    }
    function isSameDate(a, b) {
        return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
    }
    function weekdayLabel(d) {
        const locale = (window.SES_LANG || document.documentElement.lang || 'ja-JP');
        return new Intl.DateTimeFormat(locale, { weekday: 'short' }).format(d);
    }

    // 現在の表示モードに応じた [from, to]（グリッドの表示範囲。月表示は6週間分のパディングを含む）
    function currentRange() {
        if (viewMode === 'Week') {
            const start = startOfWeek(anchorDate);
            const end = addDays(start, 6);
            return { start: start, end: end };
        }
        const firstOfMonth = startOfMonth(anchorDate);
        const gridStart = startOfWeek(firstOfMonth);
        const gridEnd = addDays(gridStart, 41); // 6週間 x 7日 - 1
        return { start: gridStart, end: gridEnd };
    }

    function updateCurrentLabel() {
        const locale = (window.SES_LANG || document.documentElement.lang || 'ja-JP');
        let label;
        if (viewMode === 'Week') {
            const range = currentRange();
            label = new Intl.DateTimeFormat(locale, { year: 'numeric', month: 'short', day: '2-digit' }).format(range.start)
                + ' - '
                + new Intl.DateTimeFormat(locale, { month: 'short', day: '2-digit' }).format(range.end);
        } else {
            label = new Intl.DateTimeFormat(locale, { year: 'numeric', month: 'long' }).format(anchorDate);
        }
        $('#renewal-current-label').text(label);
    }

    function loadCalendar() {
        $('#renewal-calendar-loading').show();
        $('#renewal-calendar-target').empty();
        $('#renewal-truncated-banner').addClass('d-none');
        updateCurrentLabel();

        const range = currentRange();
        const from = fmtDate(range.start);
        const to = fmtDate(range.end);
        const requestId = ++loadRequestId;

        $.ajax({
            url: '/api/contracts/renewal-calendar',
            method: 'GET',
            data: { from: from, to: to },
            success: function(res) {
                if (requestId !== loadRequestId) return; // 連打で後から発行されたリクエストがある場合は破棄
                $('#renewal-calendar-loading').hide();
                if (res.code !== 200 || !res.data) {
                    Toast.error(res.message || SES.i18n.t('js.renewalCalendar.error_fetch'));
                    $('#renewal-calendar-target').html('<div class="text-center text-danger p-5">' + SES.i18n.t('js.renewalCalendar.error_fetch') + '</div>');
                    return;
                }

                const data = res.data;
                const items = data.items || [];
                currentItemsByDate = {};
                items.forEach(function(item) {
                    const key = item.renewalDueDate;
                    if (!key) return;
                    if (!currentItemsByDate[key]) currentItemsByDate[key] = [];
                    currentItemsByDate[key].push(item);
                });

                if (data.truncated) {
                    $('#renewal-truncated-banner').removeClass('d-none');
                    Toast.warning(SES.i18n.t('js.renewalCalendar.truncated'));
                }

                if (viewMode === 'Week') {
                    renderWeek(range.start);
                } else {
                    renderMonth(range.start, range.end);
                }
                showFocusedContract();
            },
            error: function(err) {
                if (requestId !== loadRequestId) return;
                console.error(err);
                $('#renewal-calendar-loading').hide();
                $('#renewal-calendar-target').html('<div class="text-center text-danger p-5">' + SES.i18n.t('js.renewalCalendar.error_network') + '</div>');
            }
        });
    }

    function buildPillHtml(item) {
        const meta = stateMeta(item.renewalState);
        let healthBadge = '';
        if (item.healthStatus === 'CRITICAL') {
            healthBadge = ' <span class="badge bg-danger p-1" title="' + SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.healthDanger', [item.healthScore || 0])) + '">⚠</span>';
        } else if (item.healthStatus === 'WARNING') {
            healthBadge = ' <span class="badge bg-warning text-dark p-1" title="' + SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.healthWarning', [item.healthScore || 0])) + '">●</span>';
        } else if (item.healthStatus === 'HEALTHY') {
            healthBadge = ' <span class="badge bg-success p-1" title="' + SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.healthGood', [item.healthScore || 0])) + '">✓</span>';
        }

        const label = SES.escapeHtml((item.engineerName || '-') + ' / ' + (item.customerName || '-'));
        return `<button type="button" class="renewal-pill status-badge ${meta.badgeClass}" data-contract-id="${item.contractId}" title="${label}">${label}${healthBadge}</button>`;
    }

    function renderDayCellInner(dateStr, dayNum, extraClasses) {
        const items = currentItemsByDate[dateStr] || [];
        let html = `<div class="renewal-day-num text-muted">${dayNum}</div>`;
        if (items.length === 0) {
            html += `<div class="renewal-day-empty text-muted">&nbsp;</div>`;
            return html;
        }
        // #932: 上限を超えたら畳む。ただし「上限+1件」なら「+1件」ボタンと
        // 同じ高さで全件出せるため、そのまま全件表示する。
        const limit = DAY_PILL_LIMIT[viewMode] || DAY_PILL_LIMIT.Month;
        if (items.length <= limit + 1) {
            items.forEach(function(item) {
                html += buildPillHtml(item);
            });
            return html;
        }
        items.slice(0, limit).forEach(function(item) {
            html += buildPillHtml(item);
        });
        const remaining = items.length - limit;
        const moreLabel = SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.more', remaining));
        const moreAria = SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.more.aria', dateStr, remaining));
        html += `<button type="button" class="renewal-more-btn" data-date="${dateStr}" aria-label="${moreAria}">${moreLabel}</button>`;
        return html;
    }

    // 「+N件」からその日の全件をモーダルで開く（#932）。帯を押すと
    // 一覧モーダルを閉じて従来の詳細モーダルへ進む。
    function openDayList(dateStr) {
        const items = currentItemsByDate[dateStr] || [];
        const parts = dateStr.split('-').map(Number);
        const locale = (window.SES_LANG || document.documentElement.lang || 'ja-JP');
        const dateLabel = new Intl.DateTimeFormat(locale,
            { year: 'numeric', month: 'long', day: 'numeric', weekday: 'short' })
            .format(new Date(parts[0], parts[1] - 1, parts[2]));
        $('#renewalDayListTitle').text(
            SES.i18n.t('contract.renewalCalendar.dayList.title', dateLabel, items.length));
        $('#renewalDayListBody').html(items.map(buildPillHtml).join(''));
        $('#renewalDayListBody .renewal-pill').on('click', function() {
            const contractId = $(this).data('contract-id');
            const dayModalEl = document.getElementById('renewalDayModal');
            // 閉じ終わってから詳細を開く（フェード中に重ねると背景幕が残る）
            $(dayModalEl).one('hidden.bs.modal', function() { openDetail(contractId); });
            bootstrap.Modal.getOrCreateInstance(dayModalEl).hide();
        });
        bootstrap.Modal.getOrCreateInstance(document.getElementById('renewalDayModal')).show();
    }

    function renderMonth(gridStart, gridEnd) {
        const today = new Date();
        const currentMonth = anchorDate.getMonth();

        let headHtml = '<div class="renewal-calendar-headrow">';
        for (let i = 0; i < 7; i++) {
            const d = addDays(gridStart, i);
            headHtml += `<div class="text-muted small">${SES.escapeHtml(weekdayLabel(d))}</div>`;
        }
        headHtml += '</div>';

        let gridHtml = '<div class="renewal-calendar-grid">';
        let cursor = new Date(gridStart);
        while (cursor.getTime() <= gridEnd.getTime()) {
            const dateStr = fmtDate(cursor);
            const classes = ['renewal-day-cell'];
            if (cursor.getMonth() !== currentMonth) classes.push('other-month');
            if (isSameDate(cursor, today)) classes.push('is-today');
            gridHtml += `<div class="${classes.join(' ')}" data-date="${dateStr}">${renderDayCellInner(dateStr, cursor.getDate())}</div>`;
            cursor = addDays(cursor, 1);
        }
        gridHtml += '</div>';

        $('#renewal-calendar-target').html(headHtml + gridHtml);
        bindPillClicks();
    }

    function renderWeek(weekStart) {
        const today = new Date();

        let headHtml = '<div class="renewal-calendar-headrow">';
        for (let i = 0; i < 7; i++) {
            const d = addDays(weekStart, i);
            headHtml += `<div class="text-muted small">${SES.escapeHtml(weekdayLabel(d))} ${d.getMonth() + 1}/${d.getDate()}</div>`;
        }
        headHtml += '</div>';

        let gridHtml = '<div class="renewal-calendar-grid week-mode">';
        for (let i = 0; i < 7; i++) {
            const d = addDays(weekStart, i);
            const dateStr = fmtDate(d);
            const classes = ['renewal-day-cell'];
            if (isSameDate(d, today)) classes.push('is-today');
            gridHtml += `<div class="${classes.join(' ')}" data-date="${dateStr}">${renderDayCellInner(dateStr, d.getDate())}</div>`;
        }
        gridHtml += '</div>';

        $('#renewal-calendar-target').html(headHtml + gridHtml);
        bindPillClicks();
    }

    function bindPillClicks() {
        $('#renewal-calendar-target .renewal-pill').on('click', function() {
            const contractId = $(this).data('contract-id');
            openDetail(contractId);
        });
        $('#renewal-calendar-target .renewal-more-btn').on('click', function() {
            openDayList($(this).data('date'));
        });
    }

    function findItemByContractId(contractId) {
        for (const key in currentItemsByDate) {
            const found = (currentItemsByDate[key] || []).find(it => String(it.contractId) === String(contractId));
            if (found) return found;
        }
        return null;
    }

    function openDetail(contractId) {
        const item = findItemByContractId(contractId);
        if (!item) return;
        currentDetailItem = item;

        $('#renewalDetailContractNo').text(item.contractNo || ('C-' + item.contractId));
        $('#renewalDetailEngineer').text(item.engineerName || '-');
        $('#renewalDetailCustomer').text(item.customerName || '-');
        $('#renewalDetailSalesUser').text(item.salesUserName || '-');
        $('#renewalDetailEndDate').text(item.endDate || '-');
        $('#renewalDetailDueDate').text(item.renewalDueDate || '-');
        // #286: DB値「稼動中」をそのまま出さず、契約一覧と同じ表示名（稼働中）にする
        $('#renewalDetailStatus').text(SES.i18n.e('contractStatus', item.status) || '-');

        let healthHtml = '<span class="text-muted">-</span>';
        if (item.healthStatus === 'HEALTHY') {
            healthHtml = `<span class="badge bg-success">${SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.health.healthy', [item.healthScore || 0]))}</span>`;
        } else if (item.healthStatus === 'WARNING') {
            healthHtml = `<span class="badge bg-warning text-dark">${SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.health.warning', [item.healthScore || 0]))}</span>`;
        } else if (item.healthStatus === 'CRITICAL') {
            healthHtml = `<span class="badge bg-danger">${SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.health.critical', [item.healthScore || 0]))}</span>`;
        }
        if (item.openCriticalIssuesCount !== undefined && item.openCriticalIssuesCount > 0) {
            healthHtml += ` <span class="badge bg-danger">${SES.escapeHtml(SES.i18n.t('contract.renewalCalendar.health.openIssues', [item.openCriticalIssuesCount]))}</span>`;
        }
        if (item.avgCsatScore) {
            healthHtml += ` <span class="badge bg-info text-dark">CSAT: ${item.avgCsatScore}</span>`;
        }
        $('#renewalDetailHealth').html(healthHtml);

        const meta = stateMeta(item.renewalState);
        $('#renewalDetailState').html(`<span class="status-badge ${meta.badgeClass}">${SES.escapeHtml(stateLabel(item.renewalState))}</span>`);

        bootstrap.Modal.getOrCreateInstance(document.getElementById('renewalDetailModal')).show();
    }

    function submitDecision(decision) {
        if (!currentDetailItem) return;
        const contractId = currentDetailItem.contractId;
        $.ajax({
            url: '/api/contracts/' + contractId + '/renewal-decision',
            method: 'PUT',
            contentType: 'application/json',
            data: JSON.stringify({ decision: decision }),
            success: function(res) {
                if (res.code === 200) {
                    Toast.success(SES.i18n.t('js.renewalCalendar.success.decisionUpdated'));
                    bootstrap.Modal.getOrCreateInstance(document.getElementById('renewalDetailModal')).hide();
                    loadCalendar();
                } else {
                    Toast.error(res.message || SES.i18n.t('js.renewalCalendar.error.decisionUpdate'));
                }
            },
            error: function(err) {
                console.error(err);
                const msg = err.responseJSON && err.responseJSON.message ? err.responseJSON.message : SES.i18n.t('js.common.error_network');
                Toast.error(msg);
            }
        });
    }

    // ---- イベントバインド ----
    $('#renewal-nav-prev').on('click', function() {
        anchorDate = viewMode === 'Week' ? addDays(anchorDate, -7) : addMonths(anchorDate, -1);
        loadCalendar();
    });
    $('#renewal-nav-next').on('click', function() {
        anchorDate = viewMode === 'Week' ? addDays(anchorDate, 7) : addMonths(anchorDate, 1);
        loadCalendar();
    });
    $('#renewal-nav-today').on('click', function() {
        anchorDate = new Date();
        loadCalendar();
    });
    $('#renewal-view-mode-buttons button').on('click', function() {
        $('#renewal-view-mode-buttons button').removeClass('active');
        $(this).addClass('active');
        viewMode = $(this).data('mode');
        loadCalendar();
    });

    $('#renewalDetailBtnContinue').on('click', function() { submitDecision('CONTINUE'); });
    $('#renewalDetailBtnEnd').on('click', function() { submitDecision('END'); });
    $('#renewalDetailBtnReset').on('click', function() { submitDecision(null); });

    // 通知から開いた時（?contractId=）は、対象の契約の更新期限の月を出して詳細を開く（#991）。
    let focusContractId = new URLSearchParams(window.location.search).has('contractId')
        ? SES.focusTarget.id('contractId') : null;

    function showFocusedContract() {
        if (!focusContractId) return;
        const id = focusContractId;
        focusContractId = null;
        if (!findItemByContractId(id)) {
            // 契約はあるが更新の対象に無い（終了・解約など）。
            SES.focusTarget.notice('processed');
            return;
        }
        const pill = document.querySelector(`#renewal-calendar-target .renewal-pill[data-contract-id="${id}"]`);
        if (pill) SES.focusTarget.row(pill);
        openDetail(id);
    }

    if (focusContractId) {
        SES.focusTarget.load('/api/contracts/' + focusContractId).then(function(contract) {
            if (!contract || !contract.endDate) {
                if (contract) SES.focusTarget.notice('processed');
                focusContractId = null;
                loadCalendar();
                return;
            }
            // 更新期限は終了日から設定の日数だけ前。日数はカレンダーのAPIが返す値を使う。
            const end = contract.endDate;
            $.get('/api/contracts/renewal-calendar', { from: end, to: end }).done(function(res) {
                const lead = Number((res.data && res.data.leadDays) || 0);
                const parts = end.split('-').map(Number);
                anchorDate = new Date(parts[0], parts[1] - 1, parts[2] - lead);
            }).always(loadCalendar);
        });
    } else {
        loadCalendar();
    }
});
