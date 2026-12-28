$(document).ready(function() {
    let ganttChart = null;
    let currentViewMode = 'Month';
    let currentPeriodFrom = null;
    let currentPeriodTo = null;

    // 初期表示は現在の会計年度（開始月はシステム設定。既定は4月〜翌3月）
    const now = new Date();
    const fiscalPeriod = ganttFiscalPeriod(now, Number($('#filter-period-from').attr('data-fiscal-start-month')) || 4);
    $('#filter-period-from').val(fiscalPeriod.from);
    $('#filter-period-to').val(fiscalPeriod.to);

    function loadGantt() {
        $('#gantt-loading').show();
        $('#gantt-wrapper').addClass('d-none');
        $('#gantt-sidebar').empty();
        $('#gantt-target').empty();
        
        const startParam = $('#filter-period-from').val() || fiscalPeriod.from;
        const endParam = $('#filter-period-to').val() || fiscalPeriod.to;
        currentPeriodFrom = startParam;
        currentPeriodTo = endParam;
        if (startParam > endParam) {
            $('#gantt-loading').hide();
            $('#gantt-wrapper').removeClass('d-none');
            $('#gantt-target').html('<div class="text-center text-danger p-5">'
                + SES.i18n.t('error.contract.invalidPeriod') + '</div>');
            return;
        }

        // 契約一覧APIの上限は100件/ページ。大きなsizeを渡しても100件で打ち切られ
        // 101件目以降が無警告で欠落していたため、ページングで最大1000件まで取得する（#446）。
        // API上限を上げないことで一覧APIの性能・権限範囲（営業scopeはクエリ側で適用済み）を変えない。
        const PAGE_SIZE = 100;
        const MAX_TOTAL = 1000;
        fetchGanttPage(1, [], 0);

        function fetchGanttPage(current, accumulated, total) {
        $.ajax({
            url: `/api/contracts?current=${current}&size=${PAGE_SIZE}&periodFrom=${startParam}&periodTo=${endParam}`,
            method: 'GET',
            success: function(res) {
                let records = [];
                if (res.code === 200 && res.data) {
                    records = res.data.records || res.data;
                    total = res.data.total != null ? res.data.total : records.length;
                }
                const list = accumulated.concat(records);
                if (list.length < Math.min(total, MAX_TOTAL) && records.length > 0) {
                    fetchGanttPage(current + 1, list, total);
                    return;
                }
                $('#gantt-loading').hide();
                let tasks = [];
                let missingDateCount = 0;
                $('.gantt-info-msg').remove();
                if (total > MAX_TOTAL) {
                    if (window.SES && SES.toast) {
                        SES.toast.warning(SES.i18n.t('js.gantt.maxLimitReachedDetail', [MAX_TOTAL, total]));
                    }
                }
                list.forEach((c, index) => {
                if (!c.startDate) {
                    missingDateCount++;
                    return; // 開始日がない場合は除外
                }
                
                let pClass = 'bar-wrapper';
                if(c.status === '準備中') pClass += ' status-warning';
                if(c.status === '解約') pClass += ' status-danger';
                
                let resolvedEndDate = c.endDate;
                if (!resolvedEndDate) {
                    resolvedEndDate = endParam; // 終了日未定の場合は表示範囲末尾まで
                    pClass += ' open-ended'; // 凡例でオープンバーとして示す用
                }
                
                // Frappe Gantt はタスク名をポップアップのinnerHTMLへそのまま挿入するため、
                // ここで事前にHTMLエスケープしておく（要員名・顧客名は自由入力のため）。
                tasks.push({
                    id: 'Task_' + c.id,
                    name: SES.escapeHtml((c.engineerName || SES.i18n.t('js.gantt.engineer')) + ' @ ' + (c.customerName || SES.i18n.t('js.gantt.customer'))),
                    engineerLabel: c.engineerName || SES.i18n.t('js.gantt.engineer'),
                    customerLabel: c.customerName || SES.i18n.t('js.gantt.customer'),
                    start: c.startDate,
                    end: resolvedEndDate,
                    progress: calculateProgress(c.startDate, resolvedEndDate),
                    dependencies: '',
                    custom_class: pClass
                });
            });
            
                if (missingDateCount > 0) {
                    $('#gantt-target').before('<div class="alert alert-info py-2 small mb-3 gantt-info-msg">'
                        + SES.escapeHtml(SES.i18n.t('js.gantt.missingStartDate', [missingDateCount])) + '</div>');
                }
                
                if (tasks.length === 0) {
                    $('#gantt-wrapper').removeClass('d-none');
                    $('#gantt-sidebar').empty();
                    $('#gantt-target').html('<div class="text-center text-muted p-5">' + SES.i18n.t('js.gantt.empty_data') + '</div>');
                    return;
                }

            renderGanttSidebar(tasks);
            $('#gantt-wrapper').removeClass('d-none');

            ganttChart = new Gantt("#gantt-target", tasks, {
                header_height: 50,
                column_width: 38,
                step: 24,
                view_modes: ['Day', 'Week', 'Month'],
                bar_height: 25,
                bar_corner_radius: 3,
                arrow_curve: 5,
                padding: 18,
                view_mode: currentViewMode,
                date_format: 'YYYY-MM-DD',
                // Frappe Ganttはko未対応のため、その他はenにフォールバックする（#449）
                language: (function() {
                    const lang = (SES.i18n.lang || 'ja').toLowerCase();
                    if (lang.startsWith('ja')) return 'ja';
                    if (lang.startsWith('zh')) return 'zh';
                    return 'en';
                })(),
                custom_popup_html: function(task) {
                        return `
                            <div class="p-2">
                                <div class="fw-bold mb-1">${task.name}</div>
                                <div class="small">${SES.i18n.t('js.gantt.period')}: ${task.start} ~ ${task.end}</div>
                                <div class="small mt-1 text-accent-green">${SES.i18n.t('js.gantt.progress')}: ${task.progress}%</div>
                            </div>
                        `;
                    }
                });
                syncGanttRowDimensions();
                alignGanttMonthLabels();
                scrollGanttToInitialDate();
                // 横に動く表をキーボードでも送れるようにする（#1233）。
                $(ganttScroller()).attr({ tabindex: '0', role: 'region', 'aria-label': SES.i18n.t('contract.gantt.btn') });
            },
            error: function(err) {
                $('#gantt-loading').hide();
                // 非表示領域へ書かず、wrapperを表示してエラーを見せる（#447）
                $('#gantt-wrapper').removeClass('d-none');
                const message = (err.responseJSON && (err.responseJSON.message || err.responseJSON.error))
                    || SES.i18n.t('js.gantt.error_fetch');
                $('#gantt-target').html('<div class="text-center text-danger p-5">'
                    + SES.escapeHtml(message) + '</div>');
            }
        });
        }
    }

    loadGantt();

    $('#btn-reload-gantt').on('click', function() {
        loadGantt();
    });

    $('#filter-period-from, #filter-period-to').on('keydown', function(e) {
        if (e.key === 'Enter') {
            e.preventDefault();
            loadGantt();
        }
    });

    // View mode buttons
    $('#view-mode-buttons button').on('click', function() {
        $('#view-mode-buttons button').removeClass('active');
        $(this).addClass('active');
        
        const mode = $(this).data('mode');
        currentViewMode = mode;
        if (ganttChart) {
            ganttChart.change_view_mode(mode);
            syncGanttRowDimensions();
            alignGanttMonthLabels();
            scrollGanttToInitialDate();
        }
    });

    function renderGanttSidebar(tasks) {
        const $sidebar = $('#gantt-sidebar');
        $sidebar.empty();
        $sidebar.append($('<div class="gantt-sidebar-header"></div>').text(SES.i18n.t('js.gantt.sidebarHeader')));
        tasks.forEach(t => {
            const label = `${t.engineerLabel} / ${t.customerLabel}`;
            const $row = $('<div class="gantt-sidebar-row" role="button" tabindex="0"></div>');
            $row.attr('title', label);
            $row.append(`<div class="gantt-sidebar-name text-truncate">${SES.escapeHtml(t.engineerLabel)}</div>`);
            $row.append(`<div class="gantt-sidebar-sub text-truncate">${SES.escapeHtml(t.customerLabel)}</div>`);
            const focusBar = () => {
                const barEl = document.querySelector(`#gantt-target .bar-wrapper[data-id="${t.id}"] .bar`);
                const scroller = ganttScroller();
                if (barEl && scroller) {
                    const bBox = barEl.getBBox();
                    scroller.scrollTo({ left: Math.max(0, bBox.x - 80), behavior: 'smooth' });
                }
            };
            $row.on('click', focusBar);
            $row.on('keydown', e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); focusBar(); } });
            $sidebar.append($row);
        });
    }

    function syncGanttRowDimensions() {
        const wrapper = document.getElementById('gantt-wrapper');
        if (!wrapper) return;
        const headerRect = document.querySelector('#gantt-target .grid-header');
        const firstRow = document.querySelector('#gantt-target .grid-row');
        if (headerRect) {
            const h = parseFloat(headerRect.getAttribute('height'));
            if (h > 0) wrapper.style.setProperty('--gantt-header-h', h + 'px');
        }
        if (firstRow) {
            const rh = parseFloat(firstRow.getAttribute('height'));
            if (rh > 0) wrapper.style.setProperty('--gantt-row-h', rh + 'px');
        }
    }

    // #1168: Month表示の月・年の文字を、棒・縦線と同じ日付比例の位置へ置き直す。
    // ライブラリは列index×column_widthで置くため、暦月（28〜31日）と30日固定の
    // 棒の縮尺がずれ、右へ行くほど文字が列から左へ離れていく。
    function alignGanttMonthLabels() {
        if (!ganttChart || currentViewMode !== 'Month' || !ganttChart.dates) return;
        const columnWidth = ganttChart.options.column_width;
        const lowerTexts = document.querySelectorAll('#gantt-target .lower-text');
        ganttChart.dates.forEach(function(monthStart, i) {
            if (i < lowerTexts.length) {
                lowerTexts[i].setAttribute('x',
                    ganttMonthLabelCenterX(monthStart, ganttChart.gantt_start, columnWidth));
            }
        });
        const upperTexts = document.querySelectorAll('#gantt-target .upper-text');
        let upperIndex = 0;
        ganttChart.dates.forEach(function(monthStart, i) {
            // 年の文字は先頭と各年1月にだけ出る（ライブラリのget_date_infoと同じ条件）
            if ((i === 0 || monthStart.getMonth() === 0) && upperIndex < upperTexts.length) {
                upperTexts[upperIndex].setAttribute('x',
                    ganttYearLabelCenterX(monthStart.getFullYear(), ganttChart.gantt_start, columnWidth));
                upperIndex++;
            }
        });
    }

    // #1168: 開いた時は選んだ期間の先頭か今日が見える位置へ送る。ライブラリの
    // set_scroll_positionはスクロール要素でない親（#gantt-target）を送るため効かず、
    // 最古の契約の年の1月（空の月）が表示されていた。
    // 実際に横へ動くのはFrappe Ganttが作る .gantt-container（#1168）。
    function ganttScroller() {
        return document.querySelector('#gantt-target .gantt-container')
            || document.getElementById('gantt-scroll-area');
    }

    function scrollGanttToInitialDate() {
        if (!ganttChart || !ganttChart.gantt_start) return;
        const scroller = ganttScroller();
        if (!scroller) return;
        const target = ganttInitialScrollDate(currentPeriodFrom, currentPeriodTo, new Date());
        const x = ganttDateToX(target, ganttChart.gantt_start,
            ganttChart.options.step, ganttChart.options.column_width);
        scroller.scrollLeft = Math.max(0, x - 80);
    }
});

// ---- ガントの日付→x座標（#1168。Nodeテストからも使う純関数） ----
// Frappe Ganttの棒・縦線は step時間=column_width px の日付比例で置かれる
// （Month: step=720時間=30日、column_width=120 → 1日=4px）。
function ganttDaysBetween(from, to) {
    const a = new Date(from.getFullYear(), from.getMonth(), from.getDate());
    const b = new Date(to.getFullYear(), to.getMonth(), to.getDate());
    return Math.round((b - a) / 86400000);
}

function ganttDateToX(date, ganttStart, stepHours, columnWidth) {
    return ganttDaysBetween(ganttStart, date) * columnWidth / (stepHours / 24);
}

/** Month表示で、その月の列（暦月の実日数ぶん）の中央に来るラベルx。 */
function ganttMonthLabelCenterX(monthStart, ganttStart, columnWidth) {
    const daysInMonth = new Date(monthStart.getFullYear(), monthStart.getMonth() + 1, 0).getDate();
    return (ganttDaysBetween(ganttStart, monthStart) + daysInMonth / 2) * columnWidth / 30;
}

/** Month表示で、その年の中央に来る年ラベルx。 */
function ganttYearLabelCenterX(year, ganttStart, columnWidth) {
    const jan1 = new Date(year, 0, 1);
    const daysInYear = ganttDaysBetween(jan1, new Date(year + 1, 0, 1));
    return (ganttDaysBetween(ganttStart, jan1) + daysInYear / 2) * columnWidth / 30;
}

/** 初期スクロール先: 今日が選択期間内なら今日、そうでなければ期間の先頭。 */
function ganttInitialScrollDate(periodFrom, periodTo, today) {
    const parse = function(v) {
        if (!v) return null;
        const parts = String(v).split('-').map(Number);
        return parts.length === 3 && parts.every(Number.isFinite)
            ? new Date(parts[0], parts[1] - 1, parts[2]) : null;
    };
    const from = parse(periodFrom);
    const to = parse(periodTo);
    const day = new Date(today.getFullYear(), today.getMonth(), today.getDate());
    if (from && to && day >= from && day <= to) return day;
    return from || day;
}

function calculateProgress(startStr, endStr) {
    if (!startStr || !endStr) return 0;
    const start = new Date(startStr);
    const end = new Date(endStr);
    const now = new Date();
    
    if (now < start) return 0;
    if (now > end) return 100;
    
    const total = end.getTime() - start.getTime();
    const passed = now.getTime() - start.getTime();
    return Math.round((passed / total) * 100);
}

// 指定日が属する会計年度の初日と末日（yyyy-MM-dd）
function ganttFiscalPeriod(date, startMonth) {
    const year = date.getMonth() + 1 < startMonth ? date.getFullYear() - 1 : date.getFullYear();
    const iso = d => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
    return { from: iso(new Date(year, startMonth - 1, 1)), to: iso(new Date(year + 1, startMonth - 1, 0)) };
}
