/**
 * 派遣の記録（苦情・教育訓練・キャリアコンサルティング・雇用安定措置）（#1022）。
 * 契約詳細の「派遣の記録」カードと、「派遣管理」の「記録」タブで共有する。
 * 権限はAPI側でも確かめる。マネージャーは区分と日付だけが返り、追加・訂正・取消しは出さない。
 * 苦情は受付と処理の追加を分け、未処理の案件を先に出す（並びはAPI側）。
 */
const DispatchRecords = (function () {
    let mode = null; // contract / management
    let contractId = null;
    let currentKind = 'complaints';
    let rowsByEventId = {};
    let options = null;
    let modal = null;
    let historyModal = null;
    let editMode = 'add'; // add / processing / correct / cancel / bulk
    let targetRow = null;
    let currentEventId = null; // 入力画面を開くたびに1回だけ作る冪等キー
    let saving = false;
    let currentPage = 1;

    function t(key, fallback) {
        return SES.i18n.t(key, fallback);
    }

    function esc(value) {
        return SES.escapeHtml(value == null ? '' : String(value));
    }

    function newEventId() {
        if (window.crypto && typeof window.crypto.randomUUID === 'function') {
            return window.crypto.randomUUID();
        }
        return 'ui-' + Date.now() + '-' + Math.floor(Math.random() * 1000000000);
    }

    /** 今日の日付（利用者の時刻帯）。toISOString はUTCなので、日本時間の9時まで前日になる。 */
    function localToday() {
        const now = new Date();
        return now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0')
            + '-' + String(now.getDate()).padStart(2, '0');
    }

    function onRowAction() {
        const kind = this.getAttribute('data-kind');
        const eventId = this.getAttribute('data-event-id');
        switch (this.getAttribute('data-dr-action')) {
            case 'history': showHistory(kind, eventId); break;
            case 'processing': openProcessing(eventId); break;
            case 'correct': openCorrect(kind, eventId); break;
            case 'cancel': openCancel(kind, eventId); break;
        }
    }

    function canWrite() {
        return !!document.getElementById('dispatchRecordModal');
    }

    function init() {
        if (document.getElementById('dispatch-records-card')) {
            mode = 'contract';
            const match = location.pathname.match(/^\/contract\/detail\/(\d+)/);
            if (!match) return;
            contractId = match[1];
        } else if (document.getElementById('dispatch-records-pane')) {
            mode = 'management';
        } else {
            return;
        }
        $('#dr-table-body').on('click', '[data-dr-action]', onRowAction);
        if (canWrite()) {
            modal = new bootstrap.Modal(document.getElementById('dispatchRecordModal'));
            $('#dr-kind').on('change', function () {
                currentKind = this.value;
                applyFieldVisibility();
            });
            $('#dr-recordKind').on('change', applyFieldVisibility);
            $('#dr-measureType').on('change', applyFieldVisibility);
            $('#dr-contract').on('change', syncWorkerFromContract);
        }
        if (document.getElementById('dispatchRecordHistoryModal')) {
            historyModal = new bootstrap.Modal(document.getElementById('dispatchRecordHistoryModal'));
        }
        if (mode === 'management') {
            loadOptions(function () {
                fillFilterOptions();
                loadList();
            });
        }
        // 契約詳細では、契約形態が分かってから showForContract が読む（#1730）。
    }

    /** 契約詳細の契約形態が分かった時に呼ぶ。派遣でない契約では API を呼ばず、カードも出さない（#1730）。 */
    function showForContract(contractType) {
        if (mode !== 'contract') return;
        if (contractType !== '派遣') {
            $('#dispatch-records-card').addClass('d-none');
            return;
        }
        loadList();
    }

    // ---------------------------------------------------------------
    // 一覧
    // ---------------------------------------------------------------

    function listUrl() {
        if (mode === 'contract') {
            return '/api/contracts/' + contractId + '/dispatch-records/' + currentKind;
        }
        const params = new URLSearchParams();
        const kind = $('#dr-filter-kind').val();
        const workerId = $('#dr-filter-worker').val();
        const customerId = $('#dr-filter-customer').val();
        const from = $('#dr-filter-from').val();
        const to = $('#dr-filter-to').val();
        if (kind) params.set('kind', kind);
        if (workerId) params.set('workerId', workerId);
        if (customerId) params.set('customerId', customerId);
        if (from) params.set('from', from);
        if (to) params.set('to', to);
        params.set('current', currentPage);
        params.set('size', 20);
        return '/api/dispatch-management/records?' + params.toString();
    }

    /** 一覧を読む。page を渡さなければ1ページ目（絞り込みの変更時）。 */
    function loadList(page) {
        currentPage = page || 1;
        $('#dr-table-body').html('<tr><td colspan="7" class="text-center text-muted py-4">'
            + '<div class="spinner-border spinner-border-sm me-2"></div>'
            + esc(t('common.msg.loading', '読み込み中...')) + '</td></tr>');
        $.ajax({
            url: listUrl(),
            method: 'GET',
            // #1060: 契約詳細では権限の403（と、画面を開いた後に契約形態が変わった時の400）は「カードを出さない」
            // 判定に使うだけなので、共通のエラートーストを出さない。本当の失敗は
            // error側でカードを出して理由を表示する。
            sesErrorHandledByScreen: mode === 'contract',
            success: function (res) {
                if (res.code === 200) {
                    if (mode === 'contract') {
                        // 派遣契約で管理者・HR・マネージャーのときだけカードを出す。
                        $('#dispatch-records-card').removeClass('d-none');
                    }
                    if (mode === 'management') {
                        const data = res.data || {};
                        if (!(data.records || []).length && data.pages > 0 && currentPage > data.pages) {
                            // 取消しなどで最後のページが空になったら、残っている最後のページへ戻す。
                            loadList(data.pages);
                            return;
                        }
                        renderRows(data.records || []);
                        SES.pagination.render('dr-pagination', data.current || 1, data.pages || 0, loadList);
                        return;
                    }
                    renderRows(res.data || []);
                } else {
                    renderError(res.message);
                }
            },
            error: function (err) {
                if (mode === 'contract' && (err.status === 400 || err.status === 403)) {
                    // 派遣以外の契約と営業にはカード自体を出さない。
                    $('#dispatch-records-card').addClass('d-none');
                    return;
                }
                if (mode === 'contract') {
                    // 共通トーストを抑止している分、本当の失敗はカードを出して理由を示す（#1060）。
                    $('#dispatch-records-card').removeClass('d-none');
                }
                renderError(errorMessage(err));
            }
        });
    }

    function renderError(message) {
        $('#dr-table-body').html('<tr><td colspan="7" class="text-center text-muted py-4">'
            + esc(message || t('dispatchRecord.loadFailed', '派遣の記録の取得に失敗しました')) + '</td></tr>');
    }

    function kindLabel(kind) {
        return t('dispatchRecord.kind.' + kind, kind);
    }

    function summary(row) {
        const parts = [];
        if (row.kind === 'complaints') {
            if (row.stage) parts.push(t('dispatchRecord.stage.' + row.stage.toLowerCase(), row.stage));
            if (row.complaintType) parts.push(t('dispatchRecord.complaintType.' + row.complaintType, row.complaintType));
            if (row.content) parts.push(row.content);
            if (row.action) parts.push(row.action);
            if (row.resolution) parts.push(row.resolution);
        } else if (row.kind === 'trainings') {
            if (row.category) parts.push(t('dispatchRecord.category.' + row.category, row.category));
            if (row.method) parts.push(row.method === 'OFF_JT' ? 'OFF-JT' : row.method);
            // 開始・終了の時刻と時間数、有給・無償・入職時の印も出す（#1105。
            // 訂正で時間が変わっても履歴で違いが分かるようにする）。
            const timeRange = trainingTimeRange(row);
            if (timeRange) parts.push(timeRange);
            if (row.paidFlag) parts.push(t('dispatchRecord.field.paidFlag', '有給'));
            if (row.freeFlag) parts.push(t('dispatchRecord.field.freeFlag', '無償'));
            if (row.atHiringFlag) parts.push(t('dispatchRecord.field.atHiringFlag', '入職時の訓練'));
            if (row.content) parts.push(row.content);
        } else if (row.kind === 'consultings') {
            if (row.method) parts.push(row.method);
            if (row.content) parts.push(row.content);
        } else if (row.kind === 'stability') {
            if (row.recordKind) parts.push(t('dispatchRecord.recordKind.' + row.recordKind, row.recordKind));
            if (row.measureType) parts.push(t('dispatchRecord.measure.' + row.measureType, row.measureType));
            if (row.expectedPeriodBand) parts.push(t('dispatchRecord.band.' + row.expectedPeriodBand, row.expectedPeriodBand));
            if (row.hearingContent) parts.push(row.hearingContent);
            if (row.action) parts.push(row.action);
            // 2号の結果（#1112）。旧・完全一致値も選択値の表示に寄せる。
            if (row.outcome === '就業した' || row.outcome === '就業') {
                parts.push(t('dispatchRecord.outcome.STARTED', '就業した'));
            } else if (row.outcome === '就業しなかった' || row.outcome === '就業に至らなかった') {
                parts.push(t('dispatchRecord.outcome.NOT_STARTED', '就業しなかった'));
            } else if (row.outcome) {
                parts.push(row.outcome);
            }
        }
        return parts.join(' / ');
    }

    /** 訓練の「13:00〜15:00（2.0時間）」。日をまたぐときは終了日も出す。 */
    function trainingTimeRange(row) {
        if (!row.startedAt) return '';
        const start = String(row.startedAt);
        let text = start.slice(11, 16);
        if (row.endedAt) {
            const end = String(row.endedAt);
            text += '〜' + (end.slice(0, 10) === start.slice(0, 10)
                ? end.slice(11, 16) : end.replace('T', ' ').slice(0, 16));
        }
        if (row.minutes != null) {
            const hours = (Number(row.minutes) / 60).toFixed(1);
            text += '（' + t('dispatchRecord.training.hours', [hours], hours + '時間') + '）';
        }
        return text;
    }

    function renderRows(rows) {
        rowsByEventId = {};
        const tbody = $('#dr-table-body');
        tbody.empty();
        if (!rows.length) {
            tbody.append('<tr><td colspan="7" class="text-center text-muted py-4">'
                + esc(t('dispatchRecord.empty', '記録はまだありません')) + '</td></tr>');
            return;
        }
        rows.forEach(function (row) {
            rowsByEventId[row.eventId] = row;
            const status = row.kind === 'complaints' && row.resolved != null
                ? (row.resolved
                    ? '<span class="status-badge status-success">' + esc(t('dispatchRecord.status.resolved', '処理済み')) + '</span>'
                    : '<span class="status-badge status-warning">' + esc(t('dispatchRecord.status.unresolved', '未処理')) + '</span>')
                : '';
            // eventId は自由な文字列なので onclick へ入れず data 属性で渡し、委譲したhandlerで読む。
            const button = function (action, style, label) {
                return '<button type="button" class="btn btn-sm ' + style + '" data-dr-action="' + action
                    + '" data-kind="' + esc(row.kind) + '" data-event-id="' + esc(row.eventId) + '">'
                    + esc(label) + '</button>';
            };
            let actions = button('history', 'btn-outline-secondary', t('dispatchRecord.btn.history', '履歴'));
            if (canWrite()) {
                if (row.kind === 'complaints') {
                    actions += ' ' + button('processing', 'btn-outline-primary', t('dispatchRecord.btn.addProcessing', '処理を追加'));
                }
                actions += ' ' + button('correct', 'btn-outline-secondary', t('dispatchRecord.btn.correct', '訂正'))
                    + ' ' + button('cancel', 'btn-outline-danger', t('dispatchRecord.btn.cancelRecord', '取消し'));
            }
            const workerCell = mode === 'management'
                ? '<td class="py-3">' + esc(row.workerName || '-') + '</td>'
                + '<td class="py-3 text-muted">' + esc(row.customerName || '-') + '</td>'
                : '';
            tbody.append('<tr>'
                + '<td class="px-3 py-3 text-nowrap">' + esc(row.recordDate || '-') + '</td>'
                + '<td class="py-3 text-nowrap">' + esc(kindLabel(row.kind)) + '</td>'
                + workerCell
                + '<td class="py-3">' + esc(summary(row)) + '</td>'
                + '<td class="py-3 text-nowrap">' + status + '</td>'
                + '<td class="px-3 py-3 text-end text-nowrap">' + actions + '</td>'
                + '</tr>');
        });
    }

    function selectKind(kind, button) {
        currentKind = kind;
        $('.dr-kind-tab').removeClass('active').attr('aria-selected', 'false');
        if (button) {
            $(button).addClass('active').attr('aria-selected', 'true');
            // #1233: tabpanel の名前を選択中タブへ追従させる
            if (button.id) $('#dr-panel').attr('aria-labelledby', button.id);
        }
        $('#dr-add-btn').text(kind === 'complaints'
            ? t('dispatchRecord.btn.addComplaint', '受付を追加')
            : t('dispatchRecord.btn.add', '追加'));
        loadList();
    }

    // ---------------------------------------------------------------
    // 選択肢
    // ---------------------------------------------------------------

    function loadOptions(callback) {
        if (options) {
            if (callback) callback();
            return;
        }
        $.ajax({
            url: '/api/dispatch-management/records/options',
            method: 'GET',
            success: function (res) {
                if (res.code === 200) {
                    options = res.data;
                    fillModalOptions();
                }
                if (callback) callback();
            },
            error: function () {
                if (callback) callback();
            }
        });
    }

    function fillSelect(selector, items, emptyLabel) {
        const select = $(selector);
        select.empty();
        if (emptyLabel != null) {
            select.append($('<option>').val('').text(emptyLabel));
        }
        (items || []).forEach(function (item) {
            select.append($('<option>').val(item.id).text(item.name || ('#' + item.id)));
        });
    }

    function fillFilterOptions() {
        if (!options) return;
        fillSelect('#dr-filter-worker', options.workers, t('dispatchRecord.field.allWorkers', 'すべての要員'));
        fillSelect('#dr-filter-customer', options.customers, t('dispatchRecord.field.allCustomers', 'すべての派遣先'));
    }

    function fillModalOptions() {
        if (!options) return;
        fillSelect('#dr-worker', options.workers, t('dispatchRecord.selectPlaceholder', '選択してください'));
        fillSelect('#dr-workers', options.workers, null);
        fillSelect('#dr-contract', options.contracts, t('dispatchRecord.field.noContract', '契約に付けない'));
        fillSelect('#dr-courseId', options.courses, t('dispatchRecord.field.courseNone', '指定しない'));
    }

    function syncWorkerFromContract() {
        if (!options) return;
        const contractIdValue = $('#dr-contract').val();
        const contract = (options.contracts || []).find(function (c) {
            return String(c.id) === String(contractIdValue);
        });
        if (contract && contract.workerId) {
            $('#dr-worker').val(String(contract.workerId));
        }
    }

    // ---------------------------------------------------------------
    // 追加・訂正・取消・一括
    // ---------------------------------------------------------------

    function openModal(titleKey, fallback) {
        $('#dr-modal-title').text(t(titleKey, fallback));
        currentEventId = newEventId();
        $('.dr-date').attr('max', localToday());
        applyFieldVisibility();
        modal.show();
    }

    function resetForm() {
        $('#dr-form')[0].reset();
        $('#dr-reason').val('');
    }

    function openAdd() {
        editMode = 'add';
        targetRow = null;
        if (mode === 'management') {
            const filterKind = $('#dr-filter-kind').val();
            currentKind = filterKind || 'complaints';
            $('#dr-kind').val(currentKind);
        }
        resetForm();
        if (mode === 'management') $('#dr-kind').val(currentKind);
        loadOptions(function () {
            openModal('dispatchRecord.modal.add', '記録の追加');
        });
    }

    function openProcessing(eventId) {
        editMode = 'processing';
        targetRow = rowsByEventId[eventId] || null;
        currentKind = 'complaints';
        resetForm();
        if (targetRow) {
            $('#dr-complaintType').val(targetRow.complaintType || 'SOURCE');
            $('#dr-receivedAt').val(targetRow.receivedAt || '');
            $('#dr-processedOn').val(localToday());
        }
        loadOptions(function () {
            openModal('dispatchRecord.btn.addProcessing', '処理を追加');
        });
    }

    function openCorrect(kind, eventId) {
        editMode = 'correct';
        currentKind = kind;
        targetRow = rowsByEventId[eventId] || null;
        resetForm();
        if (targetRow) fillForm(targetRow);
        loadOptions(function () {
            if (targetRow) fillForm(targetRow);
            openModal('dispatchRecord.modal.correct', '記録の訂正');
        });
    }

    function openCancel(kind, eventId) {
        editMode = 'cancel';
        currentKind = kind;
        targetRow = rowsByEventId[eventId] || null;
        resetForm();
        openModal('dispatchRecord.modal.cancel', '記録の取消し');
    }

    function openBulk() {
        editMode = 'bulk';
        targetRow = null;
        currentKind = 'trainings';
        resetForm();
        loadOptions(function () {
            openModal('dispatchRecord.modal.bulk', '教育訓練の一括登録');
        });
    }

    function fillForm(row) {
        $('#dr-worker').val(row.workerId != null ? String(row.workerId) : '');
        $('#dr-contract').val(row.contractId != null ? String(row.contractId) : '');
        $('#dr-complaintType').val(row.complaintType || 'SOURCE');
        $('#dr-receivedAt').val(row.receivedAt || '');
        $('#dr-notifiedAt').val(row.notifiedAt || '');
        $('#dr-processedOn').val(row.processedOn || '');
        $('#dr-startedAt').val(row.startedAt ? row.startedAt.slice(0, 16) : '');
        $('#dr-endedAt').val(row.endedAt ? row.endedAt.slice(0, 16) : '');
        $('#dr-trainingMethod').val(row.method || 'OFF_JT');
        $('#dr-category').val(row.category || 'CAREER_PLAN');
        $('#dr-courseId').val(row.courseId != null ? String(row.courseId) : '');
        $('#dr-paidFlag').prop('checked', row.paidFlag === true);
        $('#dr-freeFlag').prop('checked', row.freeFlag === true);
        $('#dr-atHiringFlag').prop('checked', row.atHiringFlag === true);
        $('#dr-consultingDate').val(row.consultingDate || '');
        $('#dr-requestedOn').val(row.requestedOn || '');
        $('#dr-consultantName').val(row.consultantName || '');
        $('#dr-consultingMethod').val(row.method || '');
        $('#dr-recordKind').val(row.recordKind || 'HEARING');
        $('#dr-hearingOn').val(row.hearingOn || '');
        $('#dr-hearingContent').val(row.hearingContent || '');
        $('#dr-measureType').val(row.measureType || 'DIRECT_HIRE_REQUEST');
        $('#dr-implementedOn').val(row.implementedOn || '');
        $('#dr-expectedPeriodBand').val(row.expectedPeriodBand || '');
        $('#dr-clientAccepted').prop('checked', row.clientAccepted === true);
        // 旧・完全一致値は選択値へ寄せ、自由文は未選択にして選び直させる（#1113）。
        $('#dr-outcome').val(row.outcome === '就業' ? '就業した'
            : row.outcome === '就業に至らなかった' ? '就業しなかった'
            : (row.outcome === '就業した' || row.outcome === '就業しなかった') ? row.outcome : '');
        $('#dr-content').val(row.content || '');
        $('#dr-action').val(row.action || '');
        $('#dr-resolution').val(row.resolution || '');
    }

    function applyFieldVisibility() {
        const cancel = editMode === 'cancel';
        $('#dr-cancel-note').toggleClass('d-none', !cancel);
        $('#dr-reason-wrap').toggleClass('d-none', !(editMode === 'correct' || cancel));
        $('#dr-kind-wrap').toggleClass('d-none', !(mode === 'management' && editMode === 'add'));
        $('#dr-workers-wrap').toggleClass('d-none', editMode !== 'bulk');
        const showWorkerContract = mode === 'management' && editMode !== 'bulk' && !cancel;
        $('#dr-worker-wrap').toggleClass('d-none', !showWorkerContract);
        $('#dr-contract-wrap').toggleClass('d-none', !showWorkerContract);
        $('.dr-fields').each(function () {
            const kinds = ($(this).data('kinds') || '').split(' ');
            $(this).toggleClass('d-none', cancel || kinds.indexOf(currentKind) < 0);
        });
        if (currentKind === 'stability' && !cancel) {
            const hearing = $('#dr-recordKind').val() === 'HEARING';
            $('.dr-hearing').toggleClass('d-none', !hearing);
            $('.dr-measure').toggleClass('d-none', hearing);
            // 結果の選択は2号措置のときだけ出す（#1112）。
            $('.dr-measure2').toggleClass('d-none',
                hearing || $('#dr-measureType').val() !== 'NEW_DISPATCH_DESTINATION');
            // 希望聴取では実施内容欄を出さない
            $('#dr-action').closest('.dr-fields').toggleClass('d-none', hearing);
        }
    }

    function valueOrNull(selector) {
        const value = $(selector).val();
        return value === '' || value == null ? null : value;
    }

    function collectPayload() {
        const payload = { eventId: currentEventId };
        if (mode === 'management' && editMode !== 'bulk') {
            const workerId = valueOrNull('#dr-worker');
            const contractIdValue = valueOrNull('#dr-contract');
            payload.workerId = workerId ? Number(workerId) : null;
            payload.contractId = contractIdValue ? Number(contractIdValue) : null;
        }
        if (currentKind === 'complaints') {
            payload.complaintType = $('#dr-complaintType').val();
            payload.receivedAt = valueOrNull('#dr-receivedAt');
            payload.notifiedAt = valueOrNull('#dr-notifiedAt');
            payload.processedOn = valueOrNull('#dr-processedOn');
            payload.content = valueOrNull('#dr-content');
            payload.action = valueOrNull('#dr-action');
            payload.resolution = valueOrNull('#dr-resolution');
            if (editMode === 'processing' && targetRow) {
                payload.caseId = targetRow.caseId;
                payload.workerId = targetRow.workerId;
                payload.contractId = targetRow.contractId;
            }
        } else if (currentKind === 'trainings') {
            payload.startedAt = valueOrNull('#dr-startedAt');
            payload.endedAt = valueOrNull('#dr-endedAt');
            payload.method = $('#dr-trainingMethod').val();
            payload.category = $('#dr-category').val();
            const courseId = valueOrNull('#dr-courseId');
            payload.courseId = courseId ? Number(courseId) : null;
            payload.paidFlag = $('#dr-paidFlag').prop('checked');
            payload.freeFlag = $('#dr-freeFlag').prop('checked');
            payload.atHiringFlag = $('#dr-atHiringFlag').prop('checked');
            payload.content = valueOrNull('#dr-content');
        } else if (currentKind === 'consultings') {
            payload.consultingDate = valueOrNull('#dr-consultingDate');
            payload.requestedOn = valueOrNull('#dr-requestedOn');
            payload.consultantName = valueOrNull('#dr-consultantName');
            payload.method = valueOrNull('#dr-consultingMethod');
            payload.content = valueOrNull('#dr-content');
        } else if (currentKind === 'stability') {
            payload.recordKind = $('#dr-recordKind').val();
            if (payload.recordKind === 'HEARING') {
                payload.hearingOn = valueOrNull('#dr-hearingOn');
                payload.hearingContent = valueOrNull('#dr-hearingContent');
                // 事業報告書は聴取も見込みの期間の区分ごとに数える（#1101）。
                payload.expectedPeriodBand = valueOrNull('#dr-expectedPeriodBand');
            } else {
                payload.measureType = $('#dr-measureType').val();
                payload.implementedOn = valueOrNull('#dr-implementedOn');
                payload.expectedPeriodBand = valueOrNull('#dr-expectedPeriodBand');
                payload.clientAccepted = $('#dr-clientAccepted').prop('checked');
                payload.action = valueOrNull('#dr-action');
                if (payload.measureType === 'NEW_DISPATCH_DESTINATION') {
                    payload.outcome = valueOrNull('#dr-outcome');
                }
            }
        }
        if (editMode === 'correct' || editMode === 'cancel') {
            payload.reason = valueOrNull('#dr-reason');
        }
        return payload;
    }

    function saveUrl() {
        if (editMode === 'bulk') {
            return '/api/dispatch-management/records/trainings/bulk';
        }
        if (mode === 'contract') {
            const base = '/api/contracts/' + contractId + '/dispatch-records/' + currentKind;
            if (editMode === 'correct') return base + '/' + encodeURIComponent(targetRow.eventId) + '/correct';
            if (editMode === 'cancel') return base + '/' + encodeURIComponent(targetRow.eventId) + '/cancel';
            return base;
        }
        const base = '/api/dispatch-management/records/' + currentKind;
        if (editMode === 'correct') return base + '/' + encodeURIComponent(targetRow.eventId) + '/correct';
        if (editMode === 'cancel') return base + '/' + encodeURIComponent(targetRow.eventId) + '/cancel';
        return base;
    }

    function save() {
        if (saving) return;
        const payload = collectPayload();
        if (editMode === 'bulk') {
            payload.workerIds = ($('#dr-workers').val() || []).map(Number);
        }
        saving = true;
        $('#dr-save-btn').prop('disabled', true);
        $.ajax({
            complete: function () {
                saving = false;
                $('#dr-save-btn').prop('disabled', false);
            },
            url: saveUrl(),
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify(payload),
            success: function (res) {
                if (res.code === 200) {
                    if (editMode === 'bulk') {
                        const count = (res.data || []).length;
                        Toast.success(SES.i18n.t('dispatchRecord.msg.bulkSaved', [count],
                            count + '人分の訓練を登録しました'));
                    } else if (editMode === 'correct') {
                        Toast.success(t('dispatchRecord.msg.corrected', '訂正を保存しました'));
                    } else if (editMode === 'cancel') {
                        Toast.success(t('dispatchRecord.msg.cancelled', '取消しを保存しました'));
                    } else {
                        Toast.success(t('dispatchRecord.msg.saved', '記録を保存しました'));
                    }
                    modal.hide();
                    loadList(currentPage);
                } else {
                    Toast.error(res.message || t('common.msg.saveFail', '保存に失敗しました'));
                }
            },
            error: function (err) {
                Toast.error(errorMessage(err) || t('common.msg.saveFail', '保存に失敗しました'));
                if (err && err.status === 409) {
                    loadList(currentPage);
                }
            }
        });
    }

    // ---------------------------------------------------------------
    // 履歴
    // ---------------------------------------------------------------

    function showHistory(kind, eventId) {
        const url = mode === 'contract'
            ? '/api/contracts/' + contractId + '/dispatch-records/' + kind + '/' + encodeURIComponent(eventId) + '/history'
            : '/api/dispatch-management/records/' + kind + '/' + encodeURIComponent(eventId) + '/history';
        $.ajax({
            url: url,
            method: 'GET',
            success: function (res) {
                if (res.code !== 200) {
                    Toast.error(res.message || t('dispatchRecord.loadFailed', '派遣の記録の取得に失敗しました'));
                    return;
                }
                const body = $('#dr-history-body');
                body.empty();
                (res.data || []).forEach(function (row) {
                    const meta = [];
                    if (row.occurredAt) meta.push(t('dispatchRecord.history.occurredAt', '操作時刻') + ': ' + row.occurredAt.replace('T', ' ').slice(0, 16));
                    if (row.actorName) meta.push(t('dispatchRecord.history.actor', '操作した人') + ': ' + row.actorName);
                    if (row.correctionReason) meta.push(t('dispatchRecord.history.reason', '理由') + ': ' + row.correctionReason);
                    body.append('<div class="border-bottom border-theme py-3">'
                        + '<div class="fw-bold">' + esc(t('dispatchRecord.event.' + row.eventType, row.eventType))
                        + ' <span class="text-muted small">' + esc(row.recordDate || '') + '</span></div>'
                        + '<div class="small">' + esc(summary(row)) + '</div>'
                        + '<div class="text-muted small">' + esc(meta.join(' / ')) + '</div>'
                        + '</div>');
                });
                if (historyModal) historyModal.show();
            },
            error: function (err) {
                Toast.error(errorMessage(err) || t('dispatchRecord.loadFailed', '派遣の記録の取得に失敗しました'));
            }
        });
    }

    function errorMessage(err) {
        return err && err.responseJSON && err.responseJSON.message ? err.responseJSON.message : null;
    }

    $(document).ready(init);

    return {
        selectKind: selectKind,
        loadList: loadList,
        showForContract: showForContract,
        openAdd: openAdd,
        openProcessing: openProcessing,
        openCorrect: openCorrect,
        openCancel: openCancel,
        openBulk: openBulk,
        save: save,
        showHistory: showHistory
    };
})();
