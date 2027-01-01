/* 会計帳簿: 正式な帳簿への切り替え確認表（#1574 段8） */
(function (root) {
    'use strict';

    function t(key, args, fallback) {
        if (!root.SES || !SES.i18n || typeof SES.i18n.t !== 'function') {
            return typeof args === 'string' ? args : (fallback || key);
        }
        if (fallback !== undefined) return SES.i18n.t(key, args, fallback);
        return args === undefined ? SES.i18n.t(key) : SES.i18n.t(key, args);
    }

    /* 非同期読み込みの世代管理。切り替え後に届いた古い応答・失敗を捨てる（gl-eltax.jsと同じ）。 */
    function createRequestGate() {
        let seq = 0;
        return {
            next: function () { return ++seq; },
            invalidate: function () { seq++; },
            isCurrent: function (token) { return token === seq; }
        };
    }

    /* 会計期間の初期選択。periods は期番号の昇順。選択中の期が一覧にあれば保ち
       （読み直しで戻さない）、無ければ第1期（切り替えの対象期）を選ぶ。 */
    function defaultPeriodId(periods, selectedId) {
        const list = Array.isArray(periods) ? periods : [];
        if (!list.length) return null;
        if (selectedId != null && list.some(function (p) { return String(p.id) === String(selectedId); })) {
            return selectedId;
        }
        const first = list.find(function (p) { return Number(p.periodNumber) === 1; });
        return (first || list[0]).id;
    }

    function isSwitched(state) {
        return !!state && state.status === 'SWITCHED';
    }

    function progressOf(items) {
        const list = Array.isArray(items) ? items : [];
        return {
            done: list.filter(function (i) { return i && i.done; }).length,
            total: list.length
        };
    }

    /* 切り替えボタンは、サーバーが canSwitch と判定し、まだ切り替えていないときだけ有効。
       全部済むまで押せないことはサーバー側でも強制される（受入れ基準）。 */
    function canExecute(state) {
        return !!state && state.canSwitch === true && !isSwitched(state);
    }

    function itemLabelKey(key) {
        return 'gl.switch.item.' + key;
    }

    /* 競合（楽観ロック・状態変化）の409か。GL.api の失敗は {status} か {res:{code}} で届く。
       文言（再読み込みの案内）はサーバーの error.gl.switch.conflict 等をそのまま出す。 */
    function isConflictError(err) {
        return !!err && (err.status === 409 || !!(err.res && err.res.code === 409));
    }

    function itemDescKey(key) {
        return 'gl.switch.item.' + key + '.desc';
    }

    /* 自動項目の根拠は message key + 位置引数の断片で届く。表示言語で組み立て、
       断片同士は言語に寄らない区切りでつなぐ。 */
    const PROVIDER_LABELS = {
        freee: ['gl.switch.provider.freee', 'freeeへ送信'],
        ledger: ['gl.switch.provider.ledger', '自社帳簿へ計上'],
        manual: ['gl.switch.provider.manual', '自動送信しない'],
        mock: ['gl.switch.provider.mock', '送信しない（開発用）']
    };

    /* 経費の会計連携先は設定の内部値で届くため、画面の言葉に直す（#1728）。 */
    function detailParams(part) {
        const params = Array.isArray(part.params) ? part.params : [];
        if (part.key !== 'gl.switch.detail.expenseProvider') return params;
        return params.map(function (value) {
            const entry = PROVIDER_LABELS[value];
            return entry ? t(entry[0], entry[1]) : value;
        });
    }

    function detailText(item) {
        const parts = item && Array.isArray(item.detailParts) ? item.detailParts : [];
        return parts.filter(function (part) { return part && part.key; })
            .map(function (part) { return t(part.key, detailParams(part)); })
            .join(' / ');
    }

    root.GLSwitch = {
        createRequestGate: createRequestGate,
        defaultPeriodId: defaultPeriodId,
        isSwitched: isSwitched,
        progressOf: progressOf,
        canExecute: canExecute,
        isConflictError: isConflictError,
        itemLabelKey: itemLabelKey,
        itemDescKey: itemDescKey,
        detailText: detailText
    };

    if (typeof $ === 'undefined') return;

    $(function () {
        let entityId = null;
        let periods = [];
        let state = null;
        /* 読み終えた確認表の法人・期間。切り替えで消し、古い条件で実行できないようにする。 */
        let loadedFor = null;
        const periodsGate = createRequestGate();
        const stateGate = createRequestGate();

        function periodId() {
            const v = $('#glSwitchPeriodSelect').val();
            return v ? Number(v) : null;
        }

        function isCurrentSelection(requestedEntity, requestedPeriod) {
            return requestedEntity === entityId && requestedPeriod === periodId();
        }

        function loadedMatchesSelection() {
            return !!loadedFor && isCurrentSelection(loadedFor.entityId, loadedFor.periodId);
        }

        /* 法人・期間の切り替え時に前の一覧・状態を残さず、読み終えるまで
           切り替え・戻し・保存を一切押せないようにする。 */
        function clearState() {
            state = null;
            loadedFor = null;
            $('#switchStatusBanner').attr('class', 'alert alert-secondary py-2 small mb-3').empty();
            $('#switchStoppedJobs').addClass('d-none').empty();
            $('#switchProgress').empty();
            $('#switchItemsBody').empty();
            $('#btnSwitchExecute').prop('disabled', true);
            $('#switchExecuteHint').empty();
            $('#switchExecuteCard').removeClass('d-none');
            $('#switchRevertCard').addClass('d-none');
            $('#switchRevertReason').val('');
            $('#btnSwitchRevert').prop('disabled', true);
        }

        function showNoPeriod() {
            $('#switchStatusBanner').attr('class', 'alert alert-warning py-2 small mb-3')
                .html(GL.noticeHtml(t('gl.switch.noPeriod'), 'general-ledger', '/general-ledger/settings', 'gl.link.settings', '会計設定を開く'));
        }

        function formatDateTime(v) {
            return v ? String(v).replace('T', ' ').slice(0, 19) : '';
        }

        function render() {
            if (!state || !loadedMatchesSelection()) {
                clearState();
                return;
            }
            const switched = isSwitched(state);
            const items = Array.isArray(state.items) ? state.items : [];
            const progress = progressOf(items);

            const $banner = $('#switchStatusBanner');
            if (switched) {
                $banner.attr('class', 'alert alert-success py-2 small mb-3')
                    .text(t('gl.switch.switchedBanner', [formatDateTime(state.switchedAt)]));
            } else {
                $banner.attr('class', 'alert alert-secondary py-2 small mb-3')
                    .text(t('gl.switch.status.' + (state.status || 'NOT_SWITCHED'),
                        state.status || 'NOT_SWITCHED'));
            }
            $('#switchProgress').text(t('gl.switch.progress', [progress.done, progress.total]));

            /* 切り替え中に送信停止で止まったジョブ。戻しても自動では再開しないため、
               件数・一覧と「送り直しが必要」であることを明示する（切り替え中・戻した後のどちらでも出す）。 */
            const stoppedCount = Number(state.stoppedJobCount || 0);
            const stoppedJobs = Array.isArray(state.stoppedJobs) ? state.stoppedJobs : [];
            const $stopped = $('#switchStoppedJobs');
            if (stoppedCount > 0) {
                let stoppedHtml = '<div class="fw-bold">'
                    + GL.esc(t('gl.switch.stoppedJobs', [stoppedCount],
                        '切り替え中に送信が止まったfreee連携ジョブが{0}件あります。'))
                    + '</div><div>'
                    + GL.esc(t('gl.switch.stoppedJobsResend', undefined,
                        '切り替えを戻しても自動では再開しません。戻した後、各対象の画面から送信・取消・入金消込の反映を送り直してください（取消済みジョブの再試行では再開しません）。'))
                    + '</div>';
                if (stoppedJobs.length) {
                    stoppedHtml += '<ul class="mb-0 mt-1">'
                        + stoppedJobs.map(function (j) {
                            return '<li>#' + GL.esc(j.id) + ' ' + GL.esc(j.jobType || '')
                                + ' ' + GL.esc(j.targetType || '') + ':' + GL.esc(j.targetId)
                                + (j.cancelledAt ? ' (' + GL.esc(formatDateTime(j.cancelledAt)) + ')' : '')
                                + '</li>';
                        }).join('')
                        + '</ul>';
                }
                if (stoppedCount > stoppedJobs.length) {
                    stoppedHtml += '<div>'
                        + GL.esc(t('gl.switch.stoppedJobsMore', [stoppedCount - stoppedJobs.length],
                            '他{0}件あります。連携ジョブ一覧で確認してください。'))
                        + '</div>';
                }
                $stopped.removeClass('d-none').html(stoppedHtml);
            } else {
                $stopped.addClass('d-none').empty();
            }

            const html = items.map(function (item) {
                const key = item.key || '';
                const auto = item.auto === true;
                const done = item.done === true;
                const statusBadge = done
                    ? '<span class="badge bg-success">' + GL.esc(t('gl.switch.done')) + '</span>'
                    : '<span class="badge bg-light text-dark">' + GL.esc(t('gl.switch.notDone')) + '</span>';
                const kindBadge = auto
                    ? '<span class="badge bg-info text-dark ms-1">' + GL.esc(t('gl.switch.auto')) + '</span>'
                    : '<span class="badge bg-secondary ms-1">' + GL.esc(t('gl.switch.manual')) + '</span>';
                let detail = '<div>' + GL.esc(t(itemDescKey(key), '')) + '</div>';
                const basis = detailText(item);
                if (basis) {
                    detail += '<div class="small text-muted mt-1">' + (key === 'EXPENSE_LEDGER_PROVIDER'
                        ? GL.noticeHtml(basis, 'system-config', '/system-config', 'gl.link.systemConfig', 'システム設定を開く')
                        : GL.esc(basis)) + '</div>';
                }
                if (item.doneAt) {
                    detail += '<div class="small text-muted mt-1">' + GL.esc(t('gl.switch.doneAt'))
                        + ': ' + GL.esc(formatDateTime(item.doneAt)) + '</div>';
                }
                let noteCell;
                let actionCell = '';
                if (auto) {
                    /* 自動判定は只読。判定の内容（detail）だけを見せ、手では変えられない。 */
                    noteCell = '<span class="small text-muted">' + GL.esc(item.note || '') + '</span>';
                } else {
                    noteCell = '<input type="text" class="form-control form-control-sm switch-item-note" maxlength="500"'
                        + ' placeholder="' + GL.esc(t('gl.switch.notePlaceholder')) + '"'
                        + ' value="' + GL.esc(item.note || '') + '"' + (switched ? ' disabled' : '') + '>';
                    actionCell = '<button type="button" data-gl-write class="btn btn-sm btn-outline-primary btn-switch-save text-nowrap"'
                        + (switched ? ' disabled' : '') + '>' + GL.esc(t('common.save')) + '</button>';
                }
                /* 画面が持った version（未保存は -1）。保存で送り返し、古い画面の上書きを409で止める。 */
                return '<tr data-item-key="' + GL.esc(key) + '" data-version="'
                    + GL.esc(item.version != null ? item.version : -1) + '">'
                    + '<td><label class="form-check gl-check mb-0">'
                    + '<input type="checkbox" class="form-check-input switch-item-done"'
                    + (done ? ' checked' : '') + ((auto || switched) ? ' disabled' : '') + '>'
                    + '<span class="form-check-label fw-bold">' + GL.esc(t(itemLabelKey(key), key)) + '</span>'
                    + kindBadge + '</label></td>'
                    + '<td class="text-nowrap">' + statusBadge + '</td>'
                    + '<td class="small">' + detail + '</td>'
                    + '<td>' + noteCell + '</td>'
                    + '<td>' + actionCell + '</td>'
                    + '</tr>';
            }).join('');
            $('#switchItemsBody').html(html);

            $('#switchExecuteCard').toggleClass('d-none', switched);
            $('#switchRevertCard').toggleClass('d-none', !switched);
            $('#btnSwitchExecute').prop('disabled', !canExecute(state));
            if (switched) {
                $('#switchExecuteHint').empty();
            } else if (canExecute(state)) {
                $('#switchExecuteHint').text(t('gl.switch.allDone'));
            } else {
                $('#switchExecuteHint').text(t('gl.switch.remaining', [progress.total - progress.done]));
            }
            $('#btnSwitchRevert').prop('disabled',
                !switched || !$('#switchRevertReason').val().trim());
        }

        function applyState(res, requestedEntity, requestedPeriod) {
            state = res || { status: 'NOT_SWITCHED', items: [], canSwitch: false, switchedAt: null };
            loadedFor = { entityId: requestedEntity, periodId: requestedPeriod };
            render();
        }

        function loadState() {
            clearState();
            const pid = periodId();
            if (!entityId || !pid) {
                if (entityId && !periods.length) {
                    showNoPeriod();
                }
                return;
            }
            const seq = stateGate.next();
            const requestedEntity = entityId;
            const requestedPeriod = pid;
            GL.api('/api/general-ledger/switch?legalEntityId=' + requestedEntity
                + '&periodId=' + requestedPeriod).then(function (res) {
                if (!stateGate.isCurrent(seq)
                        || !isCurrentSelection(requestedEntity, requestedPeriod)) return;
                applyState(res, requestedEntity, requestedPeriod);
            }).fail(function (err) {
                if (!stateGate.isCurrent(seq)
                        || !isCurrentSelection(requestedEntity, requestedPeriod)) return;
                clearState();
                GL.notifyError(err);
            });
        }

        /* POST の応答が更新後の状態ならそのまま出し、そうでなければ読み直す。 */
        function afterPost(res, requestedEntity, requestedPeriod) {
            if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
            if (res && Array.isArray(res.items)) {
                applyState(res, requestedEntity, requestedPeriod);
            } else {
                loadState();
            }
        }

        function loadPeriods() {
            clearState();
            if (!entityId) {
                $('#switchStatusBanner').text(t('gl.switch.noEntity'));
                return;
            }
            const seq = periodsGate.next();
            const requested = entityId;
            GL.api('/api/general-ledger/periods?legalEntityId=' + requested).then(function (list) {
                if (!periodsGate.isCurrent(seq) || requested !== entityId) return;
                const selected = $('#glSwitchPeriodSelect').val();
                periods = list || [];
                const $sel = $('#glSwitchPeriodSelect').empty();
                if (!periods.length) {
                    $sel.append(GL.noPeriodOption());
                    clearState();
                    showNoPeriod();
                    return;
                }
                periods.forEach(function (p) {
                    $sel.append('<option value="' + GL.esc(p.id) + '">'
                        + GL.esc(GL.periodLabel(p))
                        + '</option>');
                });
                const initial = defaultPeriodId(periods, selected ? Number(selected) : null);
                if (initial != null) $sel.val(String(initial));
                loadState();
            }).fail(function (err) {
                if (!periodsGate.isCurrent(seq) || requested !== entityId) return;
                periods = [];
                $('#glSwitchPeriodSelect').empty();
                clearState();
                GL.notifyError(err);
            });
        }

        $('#switchItemsBody').on('click', '.btn-switch-save', function () {
            if (!loadedMatchesSelection() || isSwitched(state)) return;
            const $row = $(this).closest('tr');
            const requestedEntity = entityId;
            const requestedPeriod = periodId();
            const payload = {
                legalEntityId: requestedEntity,
                periodId: requestedPeriod,
                itemKey: $row.data('item-key'),
                done: $row.find('.switch-item-done').prop('checked') === true,
                note: $row.find('.switch-item-note').val() || '',
                version: Number($row.data('version'))
            };
            $row.find('input, button').prop('disabled', true);
            GL.api('/api/general-ledger/switch/checks', { method: 'POST', json: payload })
                .then(function (res) {
                    if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
                    GL.notifyOk(t('gl.switch.saved'));
                    afterPost(res, requestedEntity, requestedPeriod);
                }).fail(function (err) {
                    if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
                    GL.notifyError(err);
                    if (isConflictError(err)) {
                        /* 他人が先に保存した（文言で再読み込みを案内）。最新の状態を読み直す。 */
                        loadState();
                        return;
                    }
                    /* 入力中のメモを消さないよう、行の操作だけ戻す。 */
                    $row.find('input, button').prop('disabled', false);
                });
        });

        $('#btnSwitchExecute').on('click', function () {
            if (!loadedMatchesSelection() || !canExecute(state)) return;
            const requestedEntity = entityId;
            const requestedPeriod = periodId();
            Swal.fire({
                icon: 'warning',
                title: t('gl.switch.executeConfirmTitle'),
                text: t('gl.switch.executeConfirmText'),
                showCancelButton: true,
                confirmButtonText: t('gl.switch.execute'),
                cancelButtonText: t('common.cancel'),
                confirmButtonColor: '#dc3545'
            }).then(function (r) {
                if (!r.isConfirmed) return;
                if (!isCurrentSelection(requestedEntity, requestedPeriod)
                        || !loadedMatchesSelection() || !canExecute(state)) return;
                $('#btnSwitchExecute').prop('disabled', true);
                GL.api('/api/general-ledger/switch/execute', {
                    method: 'POST',
                    json: {
                        legalEntityId: requestedEntity, periodId: requestedPeriod,
                        version: state && state.version != null ? state.version : null
                    }
                }).then(function (res) {
                    if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
                    GL.notifyOk(t('gl.switch.executed'));
                    afterPost(res, requestedEntity, requestedPeriod);
                }).fail(function (err) {
                    if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
                    GL.notifyError(err);
                    /* 競合・未完の409は状態が変わっている。読み直して最新の判定を見せる。 */
                    if (isConflictError(err)) loadState(); else render();
                });
            });
        });

        $('#switchRevertReason').on('input', function () {
            $('#btnSwitchRevert').prop('disabled',
                !loadedMatchesSelection() || !isSwitched(state) || !$(this).val().trim());
        });

        $('#btnSwitchRevert').on('click', function () {
            if (!loadedMatchesSelection() || !isSwitched(state)) return;
            const reason = $('#switchRevertReason').val().trim();
            if (!reason) {
                GL.notifyError({ message: t('error.gl.switch.reasonRequired') });
                return;
            }
            const requestedEntity = entityId;
            const requestedPeriod = periodId();
            Swal.fire({
                icon: 'warning',
                title: t('gl.switch.revertConfirmTitle'),
                text: t('gl.switch.revertConfirmText', [reason]),
                showCancelButton: true,
                confirmButtonText: t('gl.switch.revert'),
                cancelButtonText: t('common.cancel')
            }).then(function (r) {
                if (!r.isConfirmed) return;
                if (!isCurrentSelection(requestedEntity, requestedPeriod)
                        || !loadedMatchesSelection() || !isSwitched(state)) return;
                $('#btnSwitchRevert').prop('disabled', true);
                GL.api('/api/general-ledger/switch/revert', {
                    method: 'POST',
                    json: {
                        legalEntityId: requestedEntity, periodId: requestedPeriod, reason: reason,
                        version: state && state.version != null ? state.version : null
                    }
                }).then(function (res) {
                    if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
                    $('#switchRevertReason').val('');
                    GL.notifyOk(t('gl.switch.reverted'));
                    afterPost(res, requestedEntity, requestedPeriod);
                }).fail(function (err) {
                    if (!isCurrentSelection(requestedEntity, requestedPeriod)) return;
                    GL.notifyError(err);
                    if (isConflictError(err)) loadState(); else render();
                });
            });
        });

        $('#glSwitchPeriodSelect').on('change', function () {
            stateGate.invalidate();
            clearState();
            loadState();
        });

        $('#btnSwitchReload').on('click', function () {
            periodsGate.invalidate();
            stateGate.invalidate();
            clearState();
            loadPeriods();
        });

        function entityChanged(id) {
            entityId = id;
            /* 前の法人の期間・確認表が残ったまま実行できないよう、先に空にする。
               飛行中の応答・失敗も世代を進めて捨てる。 */
            periodsGate.invalidate();
            stateGate.invalidate();
            periods = [];
            $('#glSwitchPeriodSelect').empty();
            clearState();
            loadPeriods();
        }

        GL.loadLegalEntities('#glLegalEntitySelect', entityChanged).then(entityChanged).fail(GL.notifyError);
    });
})(typeof window !== 'undefined' ? window : globalThis);
