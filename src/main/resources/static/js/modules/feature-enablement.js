/**
 * 画面「機能の開放」（feature-enablement-console design §15.2・FE-RQ-011、requirements §2 の D-11〜D-14。ENT-FE-C1）。
 *
 * - 開くのも閉じるのも設定を変えるのも管理者1名。開く前に「内容の確認」（条件の検査の結果・関係する設定の値）を読み直して見せ、理由と
 *   確認の印を付けて実行する。確かめた内容（版・操作の指紋）と違えば API が 409 を返すので、最新の内容を見せ直す。
 * - 画面は業務の言葉だけを出す。機能・条件・理由の key や code は出さず、区分（guide）ごとの文「何が足りないか」「誰が何をすればよいか」
 *   を出す（区分は API が返す。FeatureConditionGuide）。直す画面の名前も API が返した key から出す（文に画面の名前を直接書かない）。
 *   code の代わりに「システムの管理担当に伝える番号」を出し、管理担当が log から code を追う（FeatureConditionTrace）。
 * - 規約: SES.csrf.header()、res.code === 200、Toast、Swal.fire。文字は全て esc() を通す（html に埋める値は text に限る）。
 */
const FeatureEnablement = (function () {
    'use strict';

    const API = '/api/feature-enablement';
    const REASON_MAX = 500;
    /** 単位の付く値と1行の文の設定（未設定ではその機能を開けない）。 */
    const PERIOD_KINDS = ['DAYS', 'DURATION', 'TEXT'];
    const CODE_LIST_MAX = 50;
    const state = {catalog: null, units: [], settings: [], eventsPage: 1};
    /** 履歴の事象のうち、画面に名前を持つもの（それ以外は「その他の記録」）。 */
    const EVENT_TYPES = ['OPENED', 'CLOSED', 'AUTO_CLOSED', 'RESTART_APPLIED', 'EVALUATION_UNVERIFIABLE',
        'EVALUATION_RECOVERED', 'BOOT_READ_FAILED', 'BOOT_UNVERIFIABLE', 'OPENED_CONFIGURATION', 'CHANGED', 'CHANGED_DETAIL',
        'SUBGATE_OPENED', 'SUBGATE_CLOSED', 'OTHER'];
    /** 履歴の対象の種類のうち、画面に名前を持つもの（それ以外は「以前の記録」。無くした種類の古い行も読める）。 */
    const SUBJECT_TYPES = ['FEATURE', 'SETTING', 'SUBGATE', 'OTHER'];
    /** 開いているのに今は使えない理由のうち、画面に名前を持つもの（それ以外は「その他」）。 */
    const EFFECTIVE_REASONS = ['snapshot.stale', 'master.closed', 'evaluation.unverifiable',
        'property.disabled', 'source.missing', 'runtime.unverifiable', 'nf05.boot.readFailed', 'nf05.boot.closed',
        'nf05.boot.unverifiable', 'nf05.boot.safetyNet', 'nf05.boot.superseded', 'nf05.boot.notRestarted', 'overlay', 'state',
        'parent', 'other'];
    function t(key) {
        const args = Array.prototype.slice.call(arguments, 1);
        return SES.i18n.t.apply(SES.i18n, [key].concat(args));
    }

    function esc(value) {
        return SES.escapeHtml(value === null || value === undefined ? '' : String(value));
    }

    /** 行為者の表示名（#384。内部の利用者IDは出さない。削除済みはその旨を添え、見つからなければ不明と出す）。 */
    function actorText(name, deleted) {
        if (!name) return t('featureEnablement.actor.unknown');
        return deleted ? t('featureEnablement.actor.deleted', name) : name;
    }

    function dateTime(value) {
        return value ? esc(String(value).replace('T', ' ').substring(0, 16)) : '-';
    }

    function label(prefix, code) {
        return t(prefix + code, code);
    }

    function unitName(key) {
        return t('featureEnablement.unitName.' + key);
    }

    // ---------------------------------------------------------------- 通信

    /** {@code handledByScreen} は、失敗を画面が dialog の中に示す要求（共通のエラートーストを重ねない。#383）。 */
    function ajax(method, url, body, handledByScreen) {
        return new Promise(function (resolve, reject) {
            $.ajax({
                url: url,
                type: method,
                sesErrorHandledByScreen: !!handledByScreen,
                headers: SES.csrf.header(),
                contentType: body === undefined ? undefined : 'application/json',
                data: body === undefined ? undefined : JSON.stringify(body),
                dataType: 'json'
            }).done(function (res) {
                if (res && res.code === 200) {
                    resolve(res.data);
                } else {
                    reject(res);
                }
            }).fail(function (xhr) {
                reject(failure(xhr));
            });
        });
    }

    /** 確認の dialog（画面の theme に合わせる）。 */
    function dialog(options) {
        return Swal.fire(Object.assign({}, SES.swal.themeConfig(), options));
    }

    /**
     * 失敗した応答。管理担当が log から追える番号（応答の header）を correlation に持ち、システムの失敗（5xx）は画面にも出す（reference）。
     */
    function failure(xhr) {
        const correlation = xhr.getResponseHeader('X-Correlation-ID');
        return Object.assign({}, xhr.responseJSON, {correlation: correlation, reference: xhr.status >= 500 ? correlation : null});
    }

    function failed(res) {
        const text = (res && res.message) || t('featureEnablement.error.failed');
        Toast.error(res && res.reference ? text + ' ' + t('featureEnablement.reference', res.reference) : text);
    }

    function request(method, url, body) {
        return ajax(method, url, body).catch(function (res) {
            failed(res);
            throw res;
        });
    }

    // ---------------------------------------------------------------- 読込み

    function loadAll() {
        return request('GET', API + '/catalog').then(function (catalog) {
            state.catalog = catalog;
            fillEventUnits();
            // 設定の種類（日時・名単）は一覧・履歴の表示でも使うので、先に読む
            return loadSettings();
        }).then(function () {
            return Promise.all([loadUnits(), loadEvents(state.eventsPage)]);
        }).catch(function () { /* Toast で通知済み */ });
    }

    function loadUnits() {
        return request('GET', API + '/units').then(function (units) {
            state.units = units || [];
            renderUnits();
        });
    }

    function loadSettings() {
        return request('GET', API + '/settings').then(function (settings) {
            state.settings = settings || [];
            renderSettings();
        });
    }

    function loadEvents(page) {
        state.eventsPage = page || 1;
        const params = new URLSearchParams({page: String(state.eventsPage), size: '20'});
        const unit = $('#feEventUnit').val();
        const subjectType = unit ? 'FEATURE' : $('#feEventSubjectType').val();
        const from = $('#feEventFrom').val();
        const to = $('#feEventTo').val();
        if (subjectType) params.set('subjectType', subjectType);
        if (unit) params.set('subjectKey', unit);
        if (from) params.set('from', from);
        if (to) params.set('to', to);
        return request('GET', API + '/events?' + params.toString()).then(renderEvents).catch(function () {});
    }

    /** 操作の後の読み直し（1つの失敗で他の表示を止めない）。 */
    function reloadViews() {
        return Promise.all([loadUnits(), loadSettings(), loadEvents(1)]).catch(function () {});
    }

    // ---------------------------------------------------------------- 条件と理由（業務の言葉）

    /** 条件を区分ごとにまとめる（同じ区分の中で一番悪い結果を採る。警告だけの条件は分ける）。 */
    function groupedChecks(evaluation) {
        const rank = {SATISFIED: 0, NOT_APPLICABLE: 0, UNVERIFIABLE: 1, UNSATISFIED: 2};
        const groups = [];
        ((evaluation && evaluation.checks) || []).forEach(function (check) {
            if (check.status === 'NOT_APPLICABLE') return;
            const advisory = check.category === 'ADVISORY';
            let group = groups.find(function (g) {
                return g.guide === check.guide && g.unit === (check.guideUnit || null) && g.advisory === advisory;
            });
            if (!group) {
                group = {guide: check.guide, unit: check.guideUnit || null, screen: check.guideScreen || null, advisory: advisory,
                    status: 'SATISFIED', validUntil: null};
                groups.push(group);
            }
            if (rank[check.status] > rank[group.status]) group.status = check.status;
            if (check.validUntil && (!group.validUntil || check.validUntil < group.validUntil)) group.validUntil = check.validUntil;
        });
        return groups;
    }

    /** 条件の文（何が足りないか・誰が何をすればよいか）。 */
    function conditionText(group) {
        const name = group.unit ? unitName(group.unit) : '';
        const screen = group.screen ? t('featureEnablement.screen.' + group.screen) : '';
        const action = t('featureEnablement.conditionAction.' + group.guide, name, screen);
        return {
            missing: t('featureEnablement.conditionMissing.' + group.guide, name),
            // 確かめられなかった条件も区分ごとの文を出し、その後に確かめ直し方を足す
            action: group.status === 'UNVERIFIABLE' ? action + ' ' + t('featureEnablement.condition.unverifiableAction') : action
        };
    }

    function conditionsHtml(evaluation) {
        if (!evaluation) {
            return '<p class="text-muted small">' + esc(t('featureEnablement.notEvaluated')) + '</p>';
        }
        const badges = {SATISFIED: 'bg-success', UNSATISFIED: 'bg-danger', UNVERIFIABLE: 'bg-warning text-dark'};
        const rows = groupedChecks(evaluation).map(function (group) {
            const ok = group.status === 'SATISFIED';
            const text = ok ? null : conditionText(group);
            return '<li class="border-bottom border-secondary py-2" data-fe-condition="' + esc(group.guide)
                + '" data-fe-status="' + esc(group.status) + '"><span class="badge '
                + (group.advisory && !ok ? 'bg-warning text-dark' : badges[group.status]) + ' me-2">'
                + esc(group.advisory && !ok ? t('featureEnablement.condition.advisory')
                    : label('featureEnablement.checkStatus.', group.status)) + '</span>'
                + esc(t('featureEnablement.conditionLabel.' + group.guide))
                + (group.unit ? '<span class="text-muted"> ' + esc(unitName(group.unit)) + '</span>' : '')
                + (group.validUntil ? '<div class="small text-muted">' + esc(t('featureEnablement.condition.validUntil', group.validUntil))
                    + '</div>' : '')
                + (ok ? '' : '<div class="small mt-1">' + esc(text.missing) + '</div><div class="small text-info">' + esc(text.action)
                    + '</div>') + '</li>';
        }).join('');
        return '<ul class="list-unstyled text-start mb-0">' + rows + '</ul>'
            + '<div class="small text-muted mt-1">' + esc(t('featureEnablement.condition.checkedAt')) + ' '
            + dateTime(localTime(evaluation.evaluatedAt)) + '</div>';
    }

    /** システムの管理担当に伝える番号（log の条件の code を追える番号。無ければ何も出さない）。 */
    function referenceHtml(reference) {
        return reference ? '<p class="small text-muted text-start mt-2 mb-0 text-break" data-fe-reference>'
            + esc(t('featureEnablement.reference', reference)) + '</p>' : '';
    }

    /** 足りない条件がある時だけ、番号を出す。 */
    function missingReferenceHtml(evaluation, reference) {
        return groupedChecks(evaluation).some(function (group) { return group.status !== 'SATISFIED'; })
            ? referenceHtml(reference) : '';
    }

    /** UTC の時刻を利用者の時刻で出す（読めなければそのまま）。 */
    function localTime(value) {
        const date = value ? new Date(value) : null;
        if (!date || isNaN(date.getTime())) return value;
        const pad = n => String(n).padStart(2, '0');
        return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate()) + ' ' + pad(date.getHours())
            + ':' + pad(date.getMinutes());
    }

    /** 閉じている理由の文（条件の不成立なら、何が足りないかを続ける）。 */
    function closedReasonText(reasonKey, guide) {
        if (!reasonKey) return '';
        const text = t('featureEnablement.closedReason.' + reasonKey);
        return guide ? text + ' ' + t('featureEnablement.conditionLabel.' + guide) : text;
    }

    function effectiveReasonText(code) {
        let key = code;
        if (code.indexOf('overlay.') === 0) key = 'overlay';
        if (code.indexOf('state.') === 0) key = 'state';
        if (code.indexOf('parent.') === 0) key = 'parent';
        if (EFFECTIVE_REASONS.indexOf(key) < 0) key = 'other';
        return t('featureEnablement.reason.' + key);
    }

    // ---------------------------------------------------------------- 機能の一覧

    function stateCell(unit) {
        const classes = {
            OPEN: 'bg-success', OPEN_PENDING_RESTART: 'bg-warning text-dark', AUTO_CLOSED: 'bg-danger',
            MANUALLY_CLOSED: 'bg-secondary', CLOSED: 'bg-dark border border-secondary'
        };
        if (!unit.databaseManaged) {
            return '<span class="badge ' + (unit.effectiveOpen ? 'bg-success' : 'bg-dark border border-secondary') + '">'
                + esc(unit.effectiveOpen ? t('featureEnablement.state.OPEN') : t('featureEnablement.state.CLOSED')) + '</span>'
                + '<div class="small text-muted mt-1">' + esc(t('featureEnablement.unit.propertyManaged')) + '</div>';
        }
        if (unit.state === 'OPEN' && !unit.effectiveOpen) {
            const reasons = (unit.closedReasons || []).map(function (code) {
                return '<li>' + esc(effectiveReasonText(code)) + '</li>';
            }).join('');
            return '<span class="badge bg-warning text-dark">' + esc(t('featureEnablement.effective.paused')) + '</span>'
                + (reasons ? '<ul class="small text-muted mb-0 ps-3 mt-1">' + reasons + '</ul>' : '');
        }
        let html = '<span class="badge ' + (classes[unit.state] || 'bg-secondary') + '" data-fe-state="' + esc(unit.state) + '">'
            + esc(label('featureEnablement.state.', unit.state)) + '</span>';
        if (unit.state !== 'OPEN' && unit.state !== 'OPEN_PENDING_RESTART' && unit.closedReasonKey) {
            html += '<div class="small text-muted mt-1">' + esc(closedReasonText(unit.closedReasonKey, unit.closedReasonGuide)) + '</div>';
        }
        return html;
    }

    function conditionSummary(evaluation) {
        if (!evaluation) {
            return '<span class="text-muted small">' + esc(t('featureEnablement.notEvaluated')) + '</span>';
        }
        const missing = groupedChecks(evaluation).filter(function (group) {
            return !group.advisory && group.status !== 'SATISFIED';
        }).length;
        return '<span class="small">' + esc(missing ? t('featureEnablement.condition.missingCount', missing)
            : t('featureEnablement.condition.allMet')) + '</span>'
            + '<div class="small text-muted">' + dateTime(localTime(evaluation.evaluatedAt)) + '</div>';
    }

    function masterClosed() {
        return state.units.some(function (unit) {
            return (unit.closedReasons || []).indexOf('master.closed') >= 0;
        });
    }

    function unitOf(key) {
        return state.units.find(function (unit) { return unit.key === key; }) || null;
    }

    function parentSentence(unit) {
        const parent = unit.parentKey ? unitOf(unit.parentKey) : null;
        return parent && parent.state !== 'OPEN' && unit.state !== 'OPEN'
            ? t('featureEnablement.unit.openParentFirst', unitName(unit.parentKey)) : '';
    }

    function button(action, key, style, textKey) {
        return '<button type="button" class="btn btn-sm ' + style + '" data-fe-action="' + action + '" data-key="' + esc(key) + '">'
            + esc(t(textKey)) + '</button>';
    }

    function renderUnits() {
        const body = $('#featureEnablementUnits');
        $('#featureEnablementMasterAlert').toggleClass('d-none', !masterClosed());
        $('#featureEnablementPropertyAlert').toggleClass('d-none', state.units.some(function (unit) {
            return unit.databaseManaged;
        }));
        if (!state.units.length) {
            body.html('<tr><td colspan="4" class="text-center text-muted py-4">' + esc(t('featureEnablement.empty')) + '</td></tr>');
            return;
        }
        body.html(state.units.map(function (unit) {
            const openable = unit.databaseManaged && ['CLOSED', 'AUTO_CLOSED', 'MANUALLY_CLOSED'].indexOf(unit.state) >= 0
                && !masterClosed();
            const closable = unit.databaseManaged && (unit.state === 'OPEN' || unit.state === 'OPEN_PENDING_RESTART');
            const parent = parentSentence(unit);
            const buttons = [button('detail', unit.key, 'btn-outline-secondary text-nowrap', 'featureEnablement.btn.detail')];
            if (unit.databaseManaged) {
                buttons.push(button('evaluate', unit.key, 'btn-outline-secondary text-nowrap', 'featureEnablement.btn.evaluate'));
            }
            if (openable) buttons.push(button('open', unit.key, 'btn-outline-primary text-nowrap', 'featureEnablement.btn.open'));
            if (closable) buttons.push(button('close', unit.key, 'btn-outline-danger text-nowrap', 'featureEnablement.btn.close'));
            return '<tr data-fe-unit="' + esc(unit.key) + '">'
                + '<td class="ps-3"><div>' + esc(unitName(unit.key)) + '</div>'
                + (parent ? '<div class="small text-muted">' + esc(parent) + '</div>' : '') + '</td>'
                + '<td>' + stateCell(unit) + '</td>'
                + '<td>' + conditionSummary(unit.lastEvaluation) + '</td>'
                + '<td class="text-end pe-3"><div class="d-inline-flex flex-wrap gap-1 justify-content-end">' + buttons.join('')
                + '</div></td></tr>';
        }).join(''));
    }

    // ---------------------------------------------------------------- 機能の説明（詳細と確認画面で共用）

    function settingsHtml(settings) {
        if (!settings || !settings.length) return '';
        return '<h6 class="mt-3">' + esc(t('featureEnablement.detail.settings')) + '</h6><ul class="small text-start mb-0">'
            + settings.map(function (s) {
                return '<li>' + esc(t('featureEnablement.setting.label.' + s.key)) + ': ' + esc(settingValueText(s)) + '</li>';
            }).join('') + '</ul>';
    }

    /** 配備の設定の内容（NF05。管理者だけの API が返す。鍵と password は含まない）。 */
    function configurationHtml(items) {
        if (!items || !items.length) return '';
        return '<h6 class="mt-3 text-start">' + esc(t('featureEnablement.detail.configuration')) + '</h6>'
            + '<dl class="row small text-start mb-1" data-fe-configuration>' + items.map(function (item) {
                return '<dt class="col-sm-5">' + esc(t('featureEnablement.configItem.' + item.key)) + '</dt><dd class="col-sm-7 text-break">'
                    + (item.values.length ? item.values.map(esc).join('<br>') : esc(t('featureEnablement.configItemEmpty'))) + '</dd>';
            }).join('') + '</dl><p class="small text-warning text-start">' + esc(t('featureEnablement.open.configurationNote')) + '</p>';
    }

    function childrenHtml(children) {
        return children && children.length ? '<p class="small text-start mb-1">' + esc(t('featureEnablement.detail.childrenText',
            children.map(unitName).join(t('featureEnablement.listSeparator')))) + '</p>' : '';
    }

    /** 条件ではない今の状態（個人情報の管理者の人数等）と、この機能の中の操作が使える状態か。 */
    function informationHtml(preview) {
        const items = (preview.information || []).map(function (item) {
            return t('featureEnablement.information.' + item.key, item.args[0], item.args[1]);
        }).concat((preview.subgates || []).map(function (subgate) {
            return t(subgate.ready ? 'featureEnablement.subgateReady' : 'featureEnablement.subgateNotReady',
                t('featureEnablement.subgateName.' + subgate.code));
        }));
        return items.length ? '<h6 class="mt-3 text-start">' + esc(t('featureEnablement.detail.information'))
            + '</h6><ul class="small text-start mb-0" data-fe-information>' + items.map(function (text) {
                return '<li>' + esc(text) + '</li>';
            }).join('') + '</ul>' : '';
    }

    function aboutHtml(key) {
        return '<p class="text-start mb-1">' + esc(t('featureEnablement.unitAbout.' + key)) + '</p>'
            + '<p class="small text-muted text-start mb-2">' + esc(t('featureEnablement.unitImpact.' + key)) + '</p>';
    }

    function showDetail(key) {
        request('GET', API + '/units/' + encodeURIComponent(key)).then(function (detail) {
            const unit = detail.unit;
            const parent = parentSentence(unit);
            const subgates = (detail.subgates || []).map(function (code) {
                return t('featureEnablement.subgateName.' + code);
            }).join(t('featureEnablement.listSeparator'));
            $('#featureEnablementDetailTitle').text(unitName(unit.key));
            $('#featureEnablementDetailBody').html(aboutHtml(unit.key)
                + '<div class="mb-3">' + stateCell(unit) + '</div>'
                + (parent ? '<p class="small">' + esc(parent) + '</p>' : '')
                + (detail.opened ? '<p class="small text-muted mb-1">' + esc(t('featureEnablement.detail.opened', actorText(detail.opened.openedByName, detail.opened.openedByDeleted)))
                    + ' ' + dateTime(detail.opened.openedAt) + '</p>' + (detail.opened.reason || detail.opened.restricted
                        ? '<p class="small text-muted">' + esc(t('featureEnablement.detail.openReason')) + ': '
                        + esc(detail.opened.restricted ? t('featureEnablement.event.restricted') : detail.opened.reason) + '</p>' : '') : '')
                + '<h6>' + esc(t('featureEnablement.detail.conditions')) + '</h6>' + conditionsHtml(unit.lastEvaluation)
                + referenceHtml(detail.reference)
                + settingsHtml(detail.settings)
                + (detail.children.length ? '<h6 class="mt-3">' + esc(t('featureEnablement.detail.children')) + '</h6>'
                    + childrenHtml(detail.children) : '')
                + (subgates ? '<h6 class="mt-3">' + esc(t('featureEnablement.detail.subgates')) + '</h6><p class="small">'
                    + esc(subgates) + '</p>' : ''));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('featureEnablementDetailModal')).show();
        }).catch(function () {});
    }

    function evaluate(key) {
        request('POST', API + '/units/' + encodeURIComponent(key) + '/evaluate').then(function () {
            Toast.success(t('featureEnablement.toast.evaluated'));
            return loadUnits();
        }).catch(function () {});
    }

    // ---------------------------------------------------------------- 開く（内容の確認 → 理由と確認の印 → 実行）

    function openUnit(key, notice) {
        request('POST', API + '/units/' + encodeURIComponent(key) + '/open-preview').then(function (preview) {
            showOpenDialog(key, preview, notice);
        }).catch(function () {});
    }

    function showOpenDialog(key, preview, notice) {
        const html = (notice ? '<div class="alert alert-warning small text-start" data-fe-open-notice>' + esc(notice) + '</div>' : '')
            + aboutHtml(key) + childrenHtml(preview.children)
            + (preview.restartRequired ? '<p class="small text-warning text-start">'
                + esc(t('featureEnablement.open.restartRequired')) + '</p>' : '')
            + '<h6 class="text-start">' + esc(t('featureEnablement.detail.conditions')) + '</h6>' + conditionsHtml(preview.evaluation)
            + missingReferenceHtml(preview.evaluation, preview.reference)
            + configurationHtml(preview.configuration) + settingsHtml(preview.settings) + informationHtml(preview);
        if (!preview.allowed) {
            dialog({
                titleText: t('featureEnablement.open.notReadyTitle', unitName(key)),
                html: '<div class="alert alert-secondary small text-start">' + esc(preview.openable
                    ? t('featureEnablement.open.notReady') : t('featureEnablement.open.alreadyOpen')) + '</div>' + html,
                width: 720,
                showConfirmButton: false,
                showCancelButton: true,
                cancelButtonText: t('featureEnablement.btn.closeDialog')
            }).then(reloadViews);
            return;
        }
        dialog({
            titleText: t('featureEnablement.confirm.open.title', unitName(key)),
            html: html + '<div class="mt-3 text-start"><label class="form-label small" for="feOpenReason">'
                + esc(t('featureEnablement.field.openReason')) + '</label><textarea id="feOpenReason" rows="2" maxlength="' + REASON_MAX
                + '" class="form-control" placeholder="' + esc(t('featureEnablement.field.openReasonHint')) + '"></textarea>'
                + '<div class="form-text">' + esc(t('featureEnablement.field.noPersonalData')) + '</div></div>'
                + '<div class="form-check mt-2 text-start"><input type="checkbox" class="form-check-input" id="feOpenAck">'
                + '<label class="form-check-label small" for="feOpenAck">' + esc(t('featureEnablement.field.openAck')) + '</label></div>'
                + (preview.configurationRequired ? '<div class="form-check mt-2 text-start"><input type="checkbox" class="form-check-input"'
                    + ' id="feOpenConfigurationAck"><label class="form-check-label small" for="feOpenConfigurationAck">'
                    + esc(t('featureEnablement.field.openConfigurationAck')) + '</label></div>' : ''),
            width: 720,
            showCancelButton: true,
            confirmButtonText: t('featureEnablement.btn.open'),
            cancelButtonText: t('featureEnablement.btn.cancel'),
            preConfirm: function () {
                const reason = ($('#feOpenReason').val() || '').trim();
                if (!reason) {
                    Swal.showValidationMessage(esc(t('featureEnablement.field.openReason')));
                    return false;
                }
                if (!$('#feOpenAck').prop('checked')) {
                    Swal.showValidationMessage(esc(t('featureEnablement.field.ackRequired')));
                    return false;
                }
                if (preview.configurationRequired && !$('#feOpenConfigurationAck').prop('checked')) {
                    Swal.showValidationMessage(esc(t('featureEnablement.field.configurationAckRequired')));
                    return false;
                }
                return reason;
            }
        }).then(function (result) {
            if (!result.isConfirmed) return;
            executeOpen(key, preview, result.value);
        });
    }

    function executeOpen(key, preview, reason) {
        ajax('POST', API + '/units/' + encodeURIComponent(key) + '/open', {
            expectedVersion: preview.version, operationFingerprint: preview.operationFingerprint, reason: reason, acknowledged: true,
            configurationAcknowledged: !!preview.configurationRequired
        }).then(function (opened) {
            const pending = opened && opened.state === 'OPEN_PENDING_RESTART';
            dialog({
                icon: 'success',
                titleText: t('featureEnablement.open.doneTitle', unitName(key)),
                text: pending ? t('featureEnablement.open.donePending') : t('featureEnablement.open.done'),
                confirmButtonText: t('featureEnablement.btn.closeDialog')
            });
            return reloadViews();
        }).catch(function (res) {
            const kind = res && res.data ? res.data.kind : null;
            if (kind === 'CONTENT_CHANGED') {
                openUnit(key, t('featureEnablement.open.contentChanged'));
            } else if (kind === 'CONDITIONS_UNSATISFIED') {
                openUnit(key, t('featureEnablement.open.conditionsChanged'));
            } else {
                // 緊急の総スイッチ・状態の変化（409）は、log に同じ番号の行がある時だけ番号を添える（入力の誤り・権限の不足には付けない）
                failed(res && res.code === 409 ? Object.assign({}, res, {reference: res.correlation}) : res);
            }
            return reloadViews();
        });
    }

    // ---------------------------------------------------------------- 閉じる

    function closeUnit(key) {
        // 閉鎖の警告（例: 二者確認を含む有効なテンプレートの件数）と、閉鎖に添える版は詳細の API から読む
        request('GET', API + '/units/' + encodeURIComponent(key)).then(function (detail) {
            const shown = unitOf(key);
            if (shown && detail.state !== shown.state) {
                // 一覧に見せている状態と DB の状態が違う（別の管理者が先に変えた等）: 読み直した内容を見てからやり直す
                Toast.error(t('featureEnablement.close.stateChanged'));
                return loadUnits();
            }
            return confirmClose(key, detail);
        }).catch(function () {});
    }

    function confirmClose(key, detail) {
        const options = {};
        (state.catalog ? state.catalog.manualCloseReasons : []).forEach(function (code) {
            options[code] = label('featureEnablement.closeReason.', code);
        });
        const warningText = (detail.closeWarnings || []).map(function (warning) {
            return t('featureEnablement.closeWarning.' + warning.code, warning.count);
        }).join(' ');
        const openChildren = (detail.children || []).filter(function (child) {
            const unit = unitOf(child);
            return unit && (unit.state === 'OPEN' || unit.state === 'OPEN_PENDING_RESTART');
        });
        dialog({
            titleText: t('featureEnablement.confirm.close.title', unitName(key)),
            html: '<p>' + esc(t('featureEnablement.confirm.close.text')
                + (openChildren.length ? ' ' + t('featureEnablement.confirm.close.children',
                    openChildren.map(unitName).join(t('featureEnablement.listSeparator'))) : '')
                + (warningText ? ' ' + warningText : '')) + '</p><div class="text-start"><label class="form-label small" for="feCloseNote">'
                + esc(t('featureEnablement.field.closeNote')) + '</label><textarea id="feCloseNote" rows="2" maxlength="' + REASON_MAX
                + '" class="form-control"></textarea><div class="form-text">' + esc(t('featureEnablement.field.noPersonalData'))
                + '</div></div>',
            icon: 'warning',
            input: 'select',
            inputOptions: options,
            inputPlaceholder: t('featureEnablement.field.reasonCode'),
            showCancelButton: true,
            confirmButtonColor: '#dc3545',
            confirmButtonText: t('featureEnablement.btn.close'),
            cancelButtonText: t('featureEnablement.btn.cancel'),
            inputValidator: function (value) {
                return value ? undefined : t('featureEnablement.field.reasonCode');
            },
            preConfirm: function (value) {
                return {reason: value, note: ($('#feCloseNote').val() || '').trim() || null};
            }
        }).then(function (result) {
            if (!result.isConfirmed) return;
            request('POST', API + '/units/' + encodeURIComponent(key) + '/close',
                {expectedVersion: detail.version, reason: result.value.reason, note: result.value.note}).then(function () {
                Toast.success(t('featureEnablement.toast.closed'));
            }).catch(function () {}).then(reloadViews);
        });
    }

    // ---------------------------------------------------------------- 設定（管理者1名が値を確かめて変える）

    /** 設定の値の種類（DATETIME / CODE_LIST / DAYS / DURATION / TEXT）。 */
    function settingKind(key) {
        const setting = state.settings.find(function (s) { return s.key === key; });
        return setting ? setting.kind : '';
    }

    /** 設定の値の表示（種類ごと。未設定・読めない値は文で出す）。 */
    function settingText(key, value) {
        if (settingKind(key) === 'CODE_LIST') {
            const codes = codeList(value);
            return codes.length ? t('featureEnablement.setting.codes', codes.length) + ' '
                + codes.join(t('featureEnablement.listSeparator')) : t('featureEnablement.setting.codesUnset');
        }
        if (PERIOD_KINDS.indexOf(settingKind(key)) >= 0) {
            return value ? periodText(settingKind(key), String(value)) : t('featureEnablement.setting.unsetRequired');
        }
        return visibleSinceText(value);
    }

    /** 設定の今の値の表示（個人情報の機能の設定は、個人情報の管理者でなければ設定済みか否かだけ）。 */
    function settingValueText(setting) {
        if (!setting.restricted) return settingText(setting.key, setting.value);
        return t(setting.set ? 'featureEnablement.setting.restrictedSet' : 'featureEnablement.setting.restrictedUnset');
    }

    /** 日数は「日」、期間は「日」か「時間」（「30」は日数、「12h」は時間数）を付け、文はそのまま出す（文の「2026」を日数にしない）。 */
    function periodText(kind, value) {
        if ((kind === 'DAYS' || kind === 'DURATION') && /^\d+$/.test(value)) return t('featureEnablement.setting.days', value);
        if (kind === 'DURATION' && /^\d+h$/.test(value)) return t('featureEnablement.setting.hours', value.slice(0, -1));
        return value;
    }

    /** 名単の値（カンマ区切り）→ code の一覧。 */
    function codeList(value) {
        return value ? String(value).split(',').map(function (code) { return code.trim(); }).filter(Boolean) : [];
    }

    /** 公開範囲の値（offset 付きの日時）を日本時間の表示にする（未設定・読めない値は文で出す）。 */
    function visibleSinceText(value) {
        if (!value) return t('featureEnablement.setting.unset');
        const local = toJstInput(value);
        return local ? t('featureEnablement.setting.jst', local.replace('T', ' ')) : t('featureEnablement.setting.unreadable');
    }

    /** offset 付きの日時 → 日本時間の入力欄の値（YYYY-MM-DDTHH:mm）。読めなければ空。 */
    function toJstInput(value) {
        const date = value ? new Date(value) : null;
        if (!date || isNaN(date.getTime())) return '';
        return new Date(date.getTime() + 9 * 60 * 60 * 1000).toISOString().substring(0, 16);
    }

    function renderSettings() {
        const body = $('#featureEnablementSettings');
        if (!state.settings.length) {
            body.html('<tr><td colspan="4" class="text-center text-muted py-4">' + esc(t('featureEnablement.empty')) + '</td></tr>');
            return;
        }
        body.html(state.settings.map(function (s) {
            const changeButton = masterClosed() || !s.effective || s.restricted ? '' : button('settingChange', s.key, 'btn-primary',
                'featureEnablement.btn.changeSetting');
            // property の源（dev の既定）では配備の設定の値で動くため、ここでは変えられない（API も 409）
            const notEffective = s.effective ? '' : '<div class="small text-warning mt-1">'
                + esc(t('featureEnablement.setting.notEffective')) + '</div>';
            return '<tr><td class="ps-3"><div>' + esc(t('featureEnablement.setting.label.' + s.key)) + '</div>'
                + '<div class="small text-muted">' + esc(unitName(s.unitKey)) + '</div>' + notEffective + '</td>'
                + '<td class="text-break">' + esc(settingValueText(s)) + '</td>'
                + '<td class="small text-muted">' + (s.changedAt ? dateTime(s.changedAt) + ' '
                    + esc(actorText(s.changedByName, s.changedByDeleted)) : '-') + '</td>'
                + '<td class="text-end pe-3">' + changeButton + '</td></tr>';
        }).join(''));
    }

    function changeSetting(key) {
        const setting = state.settings.find(function (s) { return s.key === key; }) || {};
        if (setting.kind === 'CODE_LIST') {
            changeCodeList(setting);
            return;
        }
        if (PERIOD_KINDS.indexOf(setting.kind) >= 0) {
            changePeriodOrText(setting);
            return;
        }
        dialog({
            titleText: t('featureEnablement.setting.changeTitle', t('featureEnablement.setting.label.' + key)),
            html: '<p class="small text-start">' + esc(t('featureEnablement.settingHelp.' + key)) + '</p>'
                + '<label class="form-label small" for="feSettingValue">' + esc(t('featureEnablement.field.settingValue')) + '</label>'
                + '<input type="datetime-local" id="feSettingValue" class="form-control" value="' + esc(toJstInput(setting.value)) + '">',
            showCancelButton: true,
            confirmButtonText: t('featureEnablement.btn.next'),
            cancelButtonText: t('featureEnablement.btn.cancel'),
            preConfirm: function () {
                const value = ($('#feSettingValue').val() || '').trim();
                return previewSettingInDialog(key, value ? value.substring(0, 16) + ':00+09:00' : null);
            }
        }).then(function (result) {
            if (result.isConfirmed) confirmSetting(key, result.value);
        });
    }

    /** 日数・期間・文の設定（値の形は API が検査する）。空にもできるが、その機能が開いている間は API が拒む。 */
    function changePeriodOrText(setting) {
        const value = setting.value ? String(setting.value) : '';
        const hours = /^\d+h$/.test(value);
        const number = /^\d+h?$/.test(value) ? value.replace('h', '') : '';
        let label = 'featureEnablement.field.settingText';
        let input = '<input type="text" id="feSettingValue" class="form-control" maxlength="64" autocomplete="off" value="'
            + esc(value) + '">';
        if (setting.kind === 'DAYS') {
            label = 'featureEnablement.field.settingDays';
            input = '<input type="number" id="feSettingValue" class="form-control" min="1" max="366" step="1" value="' + esc(number) + '">';
        } else if (setting.kind === 'DURATION') {
            label = 'featureEnablement.field.settingDuration';
            input = '<div class="input-group"><input type="number" id="feSettingValue" class="form-control" min="1" step="1" value="'
                + esc(number) + '"><select id="feSettingUnit" class="form-select" aria-label="'
                + esc(t('featureEnablement.setting.unitLabel')) + '"><option value="">' + esc(t('featureEnablement.setting.unitDays'))
                + '</option><option value="h"' + (hours ? ' selected' : '') + '>' + esc(t('featureEnablement.setting.unitHours'))
                + '</option></select></div>';
        }
        dialog({
            titleText: t('featureEnablement.setting.changeTitle', t('featureEnablement.setting.label.' + setting.key)),
            html: '<p class="small text-start">' + esc(t('featureEnablement.settingHelp.' + setting.key)) + '</p>'
                + '<label class="form-label small" for="feSettingValue">' + esc(t(label)) + '</label>' + input
                + (setting.set ? '<div class="form-check mt-2 text-start"><input type="checkbox" class="form-check-input"'
                    + ' id="feSettingClear"><label class="form-check-label small" for="feSettingClear">'
                    + esc(t('featureEnablement.field.settingClear')) + '</label></div>' : ''),
            showCancelButton: true,
            confirmButtonText: t('featureEnablement.btn.next'),
            cancelButtonText: t('featureEnablement.btn.cancel'),
            preConfirm: function () {
                // 未設定に戻すのは印を付けた時だけ（数値でない入力・画面で編集できない書き方の値は、欄の値が空になる）
                if ($('#feSettingClear').prop('checked')) return previewSettingInDialog(setting.key, null);
                const entered = ($('#feSettingValue').val() || '').trim();
                if (!entered) {
                    Swal.showValidationMessage(esc(t('featureEnablement.field.settingValueRequired')));
                    return false;
                }
                return previewSettingInDialog(setting.key, entered + ($('#feSettingUnit').val() || ''));
            }
        }).then(function (result) {
            if (result.isConfirmed) confirmSetting(setting.key, result.value);
        });
    }

    /** 名単の設定（1行1 code。追加・削除。空にもできるが、その機能が開いている間は API が拒む）。 */
    function changeCodeList(setting) {
        let codes = codeList(setting.value);
        const render = function () {
            $('#feCodeRows').html(codes.length ? codes.map(function (code) {
                return '<li class="d-flex justify-content-between align-items-center border-bottom border-secondary py-1">'
                    + '<span class="text-break" data-fe-code>' + esc(code) + '</span><button type="button" class="btn btn-sm btn-outline-danger"'
                    + ' data-fe-code-remove="' + esc(code) + '">' + esc(t('featureEnablement.btn.removeCode')) + '</button></li>';
            }).join('') : '<li class="text-muted small py-1">' + esc(t('featureEnablement.setting.codesUnset')) + '</li>');
            $('#feCodeCount').text(t('featureEnablement.setting.codes', codes.length));
        };
        const add = function () {
            const code = ($('#feCodeInput').val() || '').trim().toLowerCase();
            if (!code) return true;
            if (!/^[a-z][a-z0-9_-]{0,63}$/.test(code)) {
                Swal.showValidationMessage(esc(t('featureEnablement.setting.codeInvalid')));
                return false;
            }
            if (codes.indexOf(code) < 0) {
                if (codes.length >= CODE_LIST_MAX) {
                    Swal.showValidationMessage(esc(t('featureEnablement.setting.codesTooMany', CODE_LIST_MAX)));
                    return false;
                }
                codes = codes.concat([code]).sort();
            }
            Swal.resetValidationMessage();
            $('#feCodeInput').val('');
            render();
            return true;
        };
        dialog({
            titleText: t('featureEnablement.setting.changeTitle', t('featureEnablement.setting.label.' + setting.key)),
            html: '<p class="small text-start">' + esc(t('featureEnablement.settingHelp.' + setting.key)) + '</p>'
                + '<div class="d-flex gap-2 mb-2"><input type="text" id="feCodeInput" class="form-control" maxlength="64" autocomplete="off"'
                + ' aria-label="' + esc(t('featureEnablement.field.settingCode')) + '" placeholder="'
                + esc(t('featureEnablement.field.settingCode')) + '"><button type="button" class="btn btn-outline-info text-nowrap"'
                + ' id="feCodeAdd">' + esc(t('featureEnablement.btn.addCode')) + '</button></div>'
                + '<div class="small text-muted text-start" id="feCodeCount"></div>'
                + '<ul class="list-unstyled text-start mb-0" id="feCodeRows" style="max-height: 16rem; overflow-y: auto;"></ul>',
            showCancelButton: true,
            confirmButtonText: t('featureEnablement.btn.next'),
            cancelButtonText: t('featureEnablement.btn.cancel'),
            didOpen: function () {
                render();
                $('#feCodeAdd').on('click', add);
                $('#feCodeInput').on('keydown', function (event) {
                    if (event.key === 'Enter') {
                        event.preventDefault();
                        event.stopPropagation();
                        add();
                    }
                });
                $('#feCodeRows').on('click', '[data-fe-code-remove]', function () {
                    const code = String($(this).attr('data-fe-code-remove'));
                    codes = codes.filter(function (each) { return each !== code; });
                    render();
                });
            },
            preConfirm: function () {
                // 入力欄に残っている code も足してから進む
                return add() ? previewSettingInDialog(setting.key, codes.length ? codes.join(',') : null) : false;
            }
        }).then(function (result) {
            if (result.isConfirmed) confirmSetting(setting.key, result.value);
        });
    }

    /**
     * 入力の dialog の中で変える前の確認を server に問い合わせる（#383）。値の形が違う・今の値と同じ・開いている間に空にできない時は、
     * dialog を閉じずに入力欄の下へ理由を示し、入力した値を残す（false を返せば Swal は閉じない）。共通のエラートーストは重ねない。
     */
    function previewSettingInDialog(key, value) {
        return ajax('POST', API + '/settings/' + encodeURIComponent(key) + '/preview', {value: value}, true)
            .catch(function (res) {
                showDialogFailure(res);
                return false;
            });
    }

    /** dialog の中の失敗表示（システムの失敗は管理担当に伝える番号も添える）。 */
    function showDialogFailure(res) {
        const text = (res && res.message) || t('featureEnablement.error.failed');
        Swal.showValidationMessage(esc(res && res.reference ? text + ' ' + t('featureEnablement.reference', res.reference) : text));
    }

    function confirmSetting(key, preview) {
        // 初めての設定と未設定に戻す変更は、長くする・短くするのどちらでもない（どちらも目立つ警告を出す）
        const widen = ['WIDEN', 'SET', 'CLEAR'].indexOf(preview.direction) >= 0;
        const texts = {SET: 'featureEnablement.settingSet', CLEAR: 'featureEnablement.settingClear'};
        // 手順書の名称は、初めての設定・未設定に戻す変更でも、本人確認を済ませた請求に影響する
        const inProgress = key === 'nf07.dsar.identity-rule-ref'
            ? ' ' + t('featureEnablement.settingInProgress.nf07.dsar.identity-rule-ref') : '';
        const warning = texts[preview.direction] ? t(texts[preview.direction]) + inProgress : preview.direction === 'WIDEN'
            ? t('featureEnablement.settingWiden.' + key) : t('featureEnablement.settingNarrow.' + key);
        dialog({
            titleText: t('featureEnablement.setting.confirmTitle', t('featureEnablement.setting.label.' + key)),
            icon: widen ? 'warning' : 'question',
            html: '<div class="alert ' + (widen ? 'alert-danger fw-bold' : 'alert-secondary') + ' text-start" data-fe-direction="'
                + esc(preview.direction) + '">' + esc(warning)
                + '</div><dl class="row text-start mb-0"><dt class="col-4">' + esc(t('featureEnablement.setting.before'))
                + '</dt><dd class="col-8">' + esc(settingText(key, preview.before)) + '</dd><dt class="col-4">'
                + esc(t('featureEnablement.setting.after')) + '</dt><dd class="col-8">' + esc(settingText(key, preview.after)) + '</dd></dl>'
                + '<div class="mt-2 text-start"><label class="form-label small" for="feSettingReason">'
                + esc(t('featureEnablement.field.settingReason')) + '</label><textarea id="feSettingReason" rows="2" maxlength="' + REASON_MAX
                + '" class="form-control"></textarea><div class="form-text">' + esc(t('featureEnablement.field.noPersonalData'))
                + '</div></div>'
                + '<div class="form-check mt-2 text-start"><input type="checkbox" class="form-check-input" id="feSettingAck">'
                + '<label class="form-check-label small" for="feSettingAck">' + esc(t('featureEnablement.field.settingAck'))
                + '</label></div>',
            showCancelButton: true,
            confirmButtonColor: widen ? '#dc3545' : undefined,
            confirmButtonText: t('featureEnablement.btn.changeSetting'),
            cancelButtonText: t('featureEnablement.btn.cancel'),
            preConfirm: function () {
                const reason = ($('#feSettingReason').val() || '').trim();
                if (!reason) {
                    Swal.showValidationMessage(esc(t('featureEnablement.field.settingReason')));
                    return false;
                }
                if (!$('#feSettingAck').prop('checked')) {
                    Swal.showValidationMessage(esc(t('featureEnablement.field.ackRequired')));
                    return false;
                }
                // 実行も dialog の中で行い、競合等で失敗したら理由の入力を残したまま理由を示す（#383）
                return ajax('PUT', API + '/settings/' + encodeURIComponent(key),
                    {expectedVersion: preview.version, value: preview.after, reason: reason, acknowledged: true}, true)
                    .then(function () { return reason; })
                    .catch(function (res) {
                        showDialogFailure(res);
                        return false;
                    });
            }
        }).then(function (result) {
            if (result.isConfirmed) Toast.success(t('featureEnablement.toast.settingChanged'));
            reloadViews();
        });
    }

    // ---------------------------------------------------------------- 履歴と頁

    function fillEventUnits() {
        const select = $('#feEventUnit');
        if (!state.catalog || select.find('option').length > 1) return;
        select.append(state.catalog.units.map(function (unit) {
            return '<option value="' + esc(unit.key) + '">' + esc(unitName(unit.key)) + '</option>';
        }).join(''));
    }

    function eventSubject(e) {
        if (e.subjectType === 'FEATURE') return unitName(e.subjectKey);
        if (e.subjectType === 'SETTING') return t('featureEnablement.setting.label.' + e.subjectKey);
        if (e.subjectType === 'SUBGATE') return t('featureEnablement.subgateName.' + e.subjectKey);
        return e.subjectId ? '#' + e.subjectId : '-';
    }

    /** 履歴の本文（JSON。読めなければ null）。 */
    function eventDetail(detail) {
        try {
            return JSON.parse(detail);
        } catch (e) {
            return null;
        }
    }

    /** 複数の行に分けた本文の何番目か（1行だけなら何も付けない）。 */
    function partText(detail) {
        return detail.parts > 1 ? ' ' + t('featureEnablement.event.part', detail.part, detail.parts) : '';
    }

    /** 開いた時に確かめた接続の内容（項目ごとに1行）。 */
    function configurationText(detail) {
        const content = eventDetail(detail);
        if (!content || !content.items) return '-';
        return Object.keys(content.items).map(function (key) {
            const values = content.items[key] || [];
            return t('featureEnablement.configItem.' + key) + ': ' + (values.length
                ? values.join(t('featureEnablement.listSeparator')) : t('featureEnablement.configItemEmpty'));
        }).join('\n') + partText(content);
    }

    /** 設定の変更の本文（JSON。以前の版の行は {@code before=値;after=値} で、{@code -} は未設定）。 */
    function settingChange(detail) {
        const legacy = /^before=(.*);after=(.*)$/.exec(detail);
        const value = function (text) { return text === '-' ? null : text; };
        return legacy ? {before: value(legacy[1]), after: value(legacy[2])} : eventDetail(detail);
    }

    /** 設定の変更の履歴（変更前・変更後、または名単の増減。理由は履歴の reason）。 */
    function settingChangeText(key, detail) {
        const change = settingChange(detail);
        if (!change) return '-';
        if (change.before !== undefined || change.after !== undefined) {
            return settingText(key, change.before) + ' → ' + settingText(key, change.after);
        }
        const items = change.items || {};
        const list = function (codes) {
            return codes && codes.length ? codes.join(t('featureEnablement.listSeparator')) : '-';
        };
        return t('featureEnablement.setting.codesDiff', list(items.added), list(items.removed)) + partText(change);
    }

    function eventTransition(e) {
        // 個人情報の機能の値と理由は、個人情報の管理者だけが見られる
        if (e.restricted && e.subjectType === 'SETTING') return t('featureEnablement.event.restricted');
        if (e.eventType === 'OPENED_CONFIGURATION') return configurationText(e.detail);
        if (e.subjectType === 'SETTING' && e.detail) return settingChangeText(e.subjectKey, e.detail);
        if (e.subjectType !== 'FEATURE' && e.subjectType !== 'SUBGATE') return '-';
        const from = e.fromState ? label('featureEnablement.state.', e.fromState) : '-';
        return from + ' → ' + (e.toState ? label('featureEnablement.state.', e.toState) : '-');
    }

    /** 履歴の理由（区分の文と、管理者が書いた理由）。 */
    function eventReasonHtml(e) {
        const written = e.restricted && e.subjectType !== 'SETTING' ? t('featureEnablement.event.restricted') : e.reason || '';
        return [closedReasonText(e.reasonKey, e.reasonGuide), written].filter(Boolean).map(function (text) {
            return '<div class="text-break" style="white-space: pre-line">' + esc(text) + '</div>';
        }).join('');
    }

    function renderEvents(data) {
        const body = $('#featureEnablementEvents');
        const records = (data && data.records) || [];
        body.html(records.length ? records.map(function (e) {
            const type = EVENT_TYPES.indexOf(e.eventType) >= 0 ? e.eventType : 'OTHER';
            const subject = SUBJECT_TYPES.indexOf(e.subjectType) >= 0 ? e.subjectType : 'OTHER';
            return '<tr><td class="ps-3 small">' + dateTime(e.occurredAt) + '</td><td>' + esc(t('featureEnablement.subject.'
                    + subject)) + '</td><td>' + esc(eventSubject(e)) + '</td><td>' + esc(t('featureEnablement.eventType.' + type))
                + '</td><td class="small text-break" style="white-space: pre-line">' + esc(eventTransition(e)) + '</td><td class="small">'
                + eventReasonHtml(e) + '</td><td class="small">'
                + esc(e.actorUserId ? actorText(e.actorName, e.actorDeleted) : t('featureEnablement.actor.system')) + '</td></tr>';
        }).join('') : '<tr><td colspan="7" class="text-center text-muted py-4">' + esc(t('featureEnablement.empty')) + '</td></tr>');
        renderPager('#featureEnablementEventsPager', data);
    }

    function renderPager(selector, data) {
        if (!data || !data.size) {
            $(selector).html('');
            return;
        }
        const pages = Math.max(1, Math.ceil(data.total / data.size));
        const current = data.current;
        $(selector).html('<div class="d-flex justify-content-between align-items-center small text-muted"><span>'
            + esc(t('featureEnablement.pager', data.total, current, pages)) + '</span><div class="btn-group btn-group-sm">'
            + '<button type="button" class="btn btn-outline-secondary" data-fe-page data-page="' + (current - 1) + '"'
            + (current <= 1 ? ' disabled' : '') + '>&lsaquo;</button>'
            + '<button type="button" class="btn btn-outline-secondary" data-fe-page data-page="' + (current + 1) + '"'
            + (current >= pages ? ' disabled' : '') + '>&rsaquo;</button></div></div>');
    }

    // ---------------------------------------------------------------- 配線

    function bind() {
        $('#featureEnablementReload').on('click', loadAll);
        $('#featureEnablementPage').on('click', '[data-fe-page]', function () {
            loadEvents(Number($(this).data('page')));
        });
        $('#featureEnablementPage').on('click', '[data-fe-action]', function () {
            const action = $(this).data('fe-action');
            const key = $(this).data('key');
            switch (action) {
                case 'detail': showDetail(key); break;
                case 'evaluate': evaluate(key); break;
                case 'open': openUnit(key); break;
                case 'close': closeUnit(key); break;
                case 'settingChange': changeSetting(key); break;
                default: break;
            }
        });
    }

    $(function () {
        if (!document.getElementById('featureEnablementPage')) return;
        bind();
        loadAll();
    });

    return {loadEvents: loadEvents, reload: loadAll};
})();
