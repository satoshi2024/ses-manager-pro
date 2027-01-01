// 健康管理（#1260〜#1263）。指名者だけの画面。数値・点数・回答の入力欄は作らない。
(function (window, $) {
    'use strict';
    var tab = window.HEALTH_TAB || 'workers';
    function t(key) { return SES.i18n.t(key); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }
    function failed(xhr) { Toast.error((xhr && xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError')); }
    function get(url, data) { return $.get(url, data || {}).fail(failed); }
    function send(method, url, body) {
        return $.ajax({url: url, method: method, contentType: 'application/json', data: JSON.stringify(body || {})}).fail(failed);
    }
    function ok(res, fn) { if (res.code === 200) { fn(res.data); } else { Toast.error(res.message); } }
    function field(id, label, type, value, maxlength) {
        return '<div class="col-md-3"><label class="form-label small" for="' + id + '">' + esc(label) + '</label>'
            + '<input class="form-control form-control-sm" id="' + id + '" type="' + (type || 'text') + '" value="' + esc(value || '') + '"'
            + (maxlength ? ' maxlength="' + maxlength + '"' : '') + '></div>';
    }
    function selectField(id, label) {
        return '<div class="col-md-3"><label class="form-label small" for="' + id + '">' + esc(label) + '</label>'
            + '<select class="form-select form-select-sm" id="' + id + '"><option value=""></option></select></div>';
    }
    function fillSelect(id, rows, labelOf) {
        var select = document.getElementById(id);
        if (!select) { return; }
        var current = select.value;
        select.innerHTML = '<option value=""></option>' + (rows || []).map(function (r) {
            return '<option value="' + r.id + '">' + esc(labelOf(r)) + '</option>';
        }).join('');
        if (current) { select.value = current; }
    }

    // ---------- 必須の印と検査（#1456） ----------
    /** 欄に必須の印を付ける。検査は checkRequired が data-required を見て行う。 */
    function required(html) {
        return html.replace('</label>', ' <span class="text-danger" aria-hidden="true">*</span></label>')
            .replace(/<(input|select) class=/, '<$1 data-required="1" aria-required="true" class=');
    }
    function nameOf(el) {
        var labelEl = el.id && document.querySelector('label[for="' + el.id + '"]');
        return labelEl ? labelEl.firstChild.textContent.trim() : (el.getAttribute('aria-label') || '');
    }
    /** 欄を赤くして移動し、理由を出す。直し始めたら赤を消す。 */
    function rejectFields(elements, message) {
        elements.forEach(function (el) {
            $(el).addClass('is-invalid').attr('aria-invalid', 'true')
                .off('input.required change.required')
                .on('input.required change.required', function () {
                    $(elements).removeClass('is-invalid').removeAttr('aria-invalid');
                });
        });
        Toast.error(message);
        elements[0].focus();
        return false;
    }
    /** 空の必須欄があれば、その名前を出して false を返す。 */
    function checkRequired(container) {
        var empty = Array.from(container.querySelectorAll('[data-required]')).filter(function (el) {
            return !String(el.value || '').trim();
        });
        return !empty.length || rejectFields(empty,
            SES.i18n.t('health.requiredMissing', [empty.map(nameOf).join('、')]));
    }

    // ---------- 読み込み中と失敗の表示（#1455） ----------
    function showLoadFailed(id, retry) {
        var box = document.getElementById(id);
        if (!box) { return; }
        box.innerHTML = '<div class="text-center small py-4"></div>';
        SES.listLoadError.show(box.firstChild, 1, retry);
    }
    /** 一覧を取る。空の間は読み込み中を出し、失敗したら「もう一度」を画面に残す。 */
    function loadInto(id, url, data, retry, render) {
        var box = document.getElementById(id);
        if (box && !box.children.length) {
            box.innerHTML = '<div class="text-center text-muted small py-4">' + esc(t('common.loading')) + '</div>';
        }
        get(url, data).done(function (res) {
            if (res.code === 200) { render(res.data); return; }
            Toast.error(res.message);
            showLoadFailed(id, retry);
        }).fail(function () { showLoadFailed(id, retry); });
    }

    // ---------- 詳細の入力途中の注意（#1463） ----------
    // 共通の unsavedGuard は開いている窓だけを見るため、画面の下に出す詳細はここで守る。
    var detailBaseline = new Map();
    var leaving = false;
    function controlValue(el) {
        if (el.type === 'checkbox') { return el.checked ? '1' : '0'; }
        if (el.type === 'file') { return String(el.files.length); }
        return el.value;
    }
    function detailControls() {
        return Array.from(document.querySelectorAll('#healthDetail input, #healthDetail select, #healthDetail textarea'));
    }
    function captureDetail() {
        detailBaseline = new Map(detailControls().map(function (el) { return [el, controlValue(el)]; }));
    }
    function clearDetail() { detailBaseline = new Map(); }
    /** 後から選択肢や初期値が入る欄。触られていなければ、入った値を基準にする。 */
    function keepClean(el, change) {
        var clean = el && detailBaseline.has(el) && controlValue(el) === detailBaseline.get(el);
        change();
        if (clean) { detailBaseline.set(el, controlValue(el)); }
    }
    /** own: これから保存する欄の入れ物（保存されるので、失われる入力には数えない）。 */
    function dirtyDetail(own) {
        return detailControls().some(function (el) {
            return detailBaseline.has(el) && controlValue(el) !== detailBaseline.get(el)
                && !(own || []).some(function (box) { return box && box.contains(el); });
        });
    }
    /** 詳細を描き直す・離れる操作の前に、保存していない入力があれば聞く。 */
    function guardDetail(proceed, own) {
        if (!dirtyDetail(own)) { proceed(); return; }
        Swal.fire({
            icon: 'warning', title: t('common.unsaved.title'), text: t('common.unsaved.leaveText'),
            showCancelButton: true, confirmButtonText: t('common.unsaved.leave'),
            cancelButtonText: t('common.unsaved.stay')
        }).then(function (result) { if (result.isConfirmed) { proceed(); } });
    }
    $(document).on('click', '#healthTabs a', function (e) {
        if (e.ctrlKey || e.metaKey || e.shiftKey || !dirtyDetail()) { return; }
        e.preventDefault();
        var href = this.href;
        guardDetail(function () { leaving = true; window.location.href = href; });
    });
    // ファイルを開く操作では画面は変わらないので、離れる時の注意を出さない。
    $(document).on('click', 'a[href*="/download"]', function () {
        leaving = true;
        setTimeout(function () { leaving = false; }, 1000);
    });
    window.addEventListener('beforeunload', function (e) {
        if (!leaving && dirtyDetail()) { e.preventDefault(); e.returnValue = ''; }
    });
    function loadWorkplaceOptions(id, value) {
        // 選択肢が取れない権限でも画面自体は開けるよう、ここではエラーを出さない。
        $.get('/api/health-workers/foundation').done(function (res) {
            if (res.code === 200 && res.data) {
                fillSelect(id, (res.data.workplaces || []).map(function (v) { return v.workplace; }),
                    function (w) { return w.name; });
                if (value != null) { setVal(id, value); }
            }
        });
    }
    var CHECKUP_TYPES = ['PERIODIC', 'HIRE', 'SPECIFIC', 'OVERSEAS_BEFORE', 'OVERSEAS_AFTER'];
    var CHECKUP_STATUSES = ['UNBOOKED', 'BOOKED', 'TAKEN', 'RESULT_RECEIVED', 'COMPLETED', 'EXCLUDED'];
    function options(codes, toLabel, blank) {
        return (blank == null ? [] : [['', blank]]).concat(codes.map(function (c) { return [c, toLabel(c)]; }));
    }
    function typeLabel(c) { return label('health.checkupType.', c); }
    function statusLabel(c) { return label('health.checkupStatus.', c); }
    // 1 と 0 は「あり・なし」、分は「○時間○分」で出す。
    function yesNo(flag) { return flag == null ? '' : label('health.yesNo.', flag); }
    function flagOptions() { return [['', '-'], ['1', yesNo(1)], ['0', yesNo(0)]]; }
    function duration(minutes) {
        if (minutes == null) { return ''; }
        return Math.floor(minutes / 60) + t('health.unit.hour') + (minutes % 60) + t('health.unit.minute');
    }
    function val(id) { var v = $('#' + id).val(); return v === '' ? null : v; }
    // 年度は4月始まり（1〜3月は前年度）。
    function fiscalYear() { var d = new Date(); return d.getMonth() >= 3 ? d.getFullYear() : d.getFullYear() - 1; }
    function todayText() {
        var d = new Date();
        return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
    }
    function num(id) { var v = val(id); return v == null ? null : Number(v); }
    function table(headers, rows) {
        return '<div class="table-responsive"><table class="table table-sm align-middle"><thead><tr>'
            + headers.map(function (h) { return '<th>' + esc(h) + '</th>'; }).join('')
            + '</tr></thead><tbody>' + (rows.length ? rows.join('') : '<tr><td colspan="' + headers.length + '" class="text-muted text-center py-3">' + esc(t('common.msg.noData')) + '</td></tr>')
            + '</tbody></table></div>';
    }
    function card(title, body) {
        return '<div class="card mb-3"><div class="card-body"><h6 class="fw-bold">' + esc(title) + '</h6>' + body + '</div></div>';
    }

    // 内部の番号は画面に出さず、業務の言葉にする。
    function label(prefix, code) { return code == null || code === '' ? '' : t(prefix + code); }
    // 健診項目名は項目コードで引く（#1356）。未知コードはDBの名前を出す。
    function itemName(def) {
        var translated = t('health.item.' + def.itemCode);
        return translated === 'health.item.' + def.itemCode ? def.itemName : translated;
    }
    // 判定・理由・「実施が望ましい」を目的ごとに同じ形で出す（#1334）。
    function eligibilityCell(eligibility, reason, recommended) {
        return esc(label('health.eligibility.', eligibility))
            + ' <span class="text-muted small">' + esc(label('health.reason.', reason)) + '</span>'
            + (recommended ? ' <span class="badge bg-info text-dark">' + esc(t('health.recommended')) + '</span>' : '');
    }
    // PDF登録の事前確認（#1379）。大きさの理由が分かるようにする。
    function pdfProblem(file) {
        if (!file) { return t('health.document.choose'); }
        if (!file.size) { return t('health.document.pdfOnly'); }
        if (file.size > 10 * 1024 * 1024) { return t('health.document.tooLarge'); }
        if (!/\.pdf$/i.test(file.name || '')) { return t('health.document.pdfOnly'); }
        return null;
    }
    // 編集は取得した全体に変更を重ねて送る（送らない項目は空に戻るため）。作成・更新の日時はサーバーに任せる。
    function merged(original, patch) {
        var body = Object.assign({}, original, patch);
        delete body.createdAt;
        delete body.updatedAt;
        return body;
    }
    function upload(url, file) {
        var fd = new FormData();
        fd.append('file', file);
        return $.ajax({url: url, method: 'POST', data: fd, processData: false, contentType: false}).fail(failed);
    }
    function saved(fn) {
        return function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); if (fn) { fn(r.data); } }); };
    }
    function confirmThen(text, fn) {
        Swal.fire({icon: 'warning', text: text, showCancelButton: true,
            confirmButtonText: t('common.ok'), cancelButtonText: t('common.btn.cancel')})
            .then(function (result) { if (result.isConfirmed) { fn(); } });
    }
    function selectOf(id, labelText, options, value) {
        return '<div class="col-md-3"><label class="form-label small" for="' + id + '">' + esc(labelText) + '</label>'
            + '<select class="form-select form-select-sm" id="' + id + '">' + options.map(function (o) {
                return '<option value="' + esc(o[0]) + '"' + (String(value == null ? '' : value) === String(o[0]) ? ' selected' : '')
                    + '>' + esc(o[1]) + '</option>';
            }).join('') + '</select></div>';
    }
    function button(cls, attrs, text) {
        return '<button type="button" class="btn btn-sm ' + cls + '" ' + attrs + '>' + esc(text) + '</button>';
    }
    function link(url, text) {
        return '<a class="btn btn-sm btn-outline-secondary" href="' + esc(url) + '">' + esc(text) + '</a>';
    }
    function setVal(id, value) { $('#' + id).val(value == null ? '' : value); }

    // ---------- 対象者・事業場 ----------
    function loadWorkers() {
        loadInto('healthMain', '/api/health-workers/foundation', {}, loadWorkers, function (data) {
            var wpRows = (data.workplaces || []).map(function (v) {
                var w = v.workplace;
                return '<tr><td>' + esc(w.name) + '</td><td>' + esc(w.address) + '</td><td>' + esc(w.confirmedHeadcount)
                    + (v.fiftyOrMore ? ' <span class="badge bg-warning text-dark">50+</span>' : '') + '</td><td>' + v.workerCount + '</td><td>'
                    + esc(w.industrialPhysicianName || w.referralName) + '</td><td>'
                    + button('btn-outline-primary', 'data-edit-workplace="' + w.id + '"', t('common.btn.edit')) + '</td></tr>';
            });
            var html = card(t('health.workplace.title'),
                '<p class="small text-muted">' + esc(t('health.workplace.headcountNote')) + '</p>'
                + table([t('health.field.name'), t('health.field.address'), t('health.field.headcount'), t('health.field.workerCount'), t('health.field.physician'), ''], wpRows)
                + '<form id="wpForm" class="row g-2">'
                + required(field('wpName', t('health.field.name'), 'text', '', 200))
                + field('wpAddress', t('health.field.address'), 'text', '', 500)
                + field('wpIndustry', t('health.field.industry'), 'text', '', 200) + field('wpHeadcount', t('health.field.headcount'), 'number')
                + field('wpHeadcountOn', t('health.field.headcountOn'), 'date')
                + field('wpPhysician', t('health.field.physician'), 'text', '', 200)
                + field('wpPhysicianAff', t('health.field.physicianAffiliation'), 'text', '', 300)
                + field('wpReferral', t('health.field.referral'), 'text', '', 300)
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button> '
                + button('btn-outline-secondary d-none', 'id="wpCancel"', t('common.btn.cancel'))
                + ' <span class="small text-info d-none" id="wpEditing"></span></div></form>');
            html += card(t('health.policy.title'),
                '<p class="small ' + (data.policyEffective ? 'text-success' : 'text-danger') + '">'
                + esc(data.policyEffective ? t('health.policy.effective') : t('health.policy.missing')) + '</p>'
                + table([t('health.field.version'), t('health.field.decidedOn'), t('health.field.notifiedOn'), ''],
                    (data.policies || []).map(function (p) {
                        return '<tr><td>' + esc(p.versionLabel) + '</td><td>' + esc(p.decidedOn) + '</td><td>' + esc(p.notifiedOn) + '</td><td>'
                            + (p.documentId ? link('/api/health-workers/policies/' + p.id + '/download', t('health.document.open')) : '') + '</td></tr>';
                    }))
                + '<form id="policyForm" class="row g-2" enctype="multipart/form-data">'
                + required(field('polVersion', t('health.field.version'))) + required(field('polDecided', t('health.field.decidedOn'), 'date'))
                + field('polNotified', t('health.field.notifiedOn'), 'date')
                + '<div class="col-md-3"><label class="form-label small" for="polFile">' + esc(t('health.field.file')) + '</label><input class="form-control form-control-sm" id="polFile" type="file" accept="application/pdf"></div>'
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            html += card(t('health.retention.title'),
                table([t('health.field.kind'), t('health.field.years'), ''],
                    ['CHECKUP', 'DOCTOR_INTERVIEW', 'STRESS_CHECK', 'ACCESS_LOG'].map(function (kind) {
                        var setting = (data.retention || []).find(function (r) { return r.recordKind === kind; });
                        return '<tr><td>' + esc(label('health.recordKind.', kind)) + '</td><td><input type="number" min="1" max="50" class="form-control form-control-sm w-auto" aria-label="'
                            + esc(t('health.field.years')) + '" data-retention-years="' + kind + '" value="' + esc(setting ? setting.retentionYears : 5) + '"></td><td>'
                            + button('btn-outline-primary', 'data-save-retention="' + kind + '"'
                                + ' data-retention-version="' + esc(setting && setting.version != null ? setting.version : '') + '"',
                                t('common.btn.save')) + '</td></tr>';
                    })));
            html += '<div id="healthDisposal"></div>';
            $('#healthMain').html(html);
            var editingWorkplace = null;
            var wpFields = {wpName: 'name', wpAddress: 'address', wpIndustry: 'industry', wpHeadcount: 'confirmedHeadcount',
                wpHeadcountOn: 'headcountConfirmedOn', wpPhysician: 'industrialPhysicianName',
                wpPhysicianAff: 'industrialPhysicianAffiliation', wpReferral: 'referralName'};
            $('#healthMain').off('click', '[data-edit-workplace]').on('click', '[data-edit-workplace]', function () {
                var id = Number($(this).attr('data-edit-workplace'));
                editingWorkplace = data.workplaces.find(function (v) { return v.workplace.id === id; }).workplace;
                Object.keys(wpFields).forEach(function (key) { setVal(key, editingWorkplace[wpFields[key]]); });
                $('#wpCancel').removeClass('d-none');
                $('#wpEditing').removeClass('d-none').text(t('health.editing') + ': ' + editingWorkplace.name);
                document.getElementById('wpForm').scrollIntoView({block: 'center'});
            });
            $('#wpCancel').on('click', function () { loadWorkers(); });
            $('#healthMain').off('click', '[data-save-retention]').on('click', '[data-save-retention]', function () {
                var btn = this;
                var kind = $(btn).attr('data-save-retention');
                var rawVersion = $(btn).attr('data-retention-version');
                var yearsInput = $('[data-retention-years="' + kind + '"]')[0];
                var years = Number(yearsInput.value);
                if (!Number.isInteger(years) || years < 1 || years > 50) {
                    rejectFields([yearsInput], t('health.retention.range'));
                    return;
                }
                if (btn.disabled) { return; }
                btn.disabled = true;
                var payload = {
                    recordKind: kind,
                    retentionYears: years,
                    version: rawVersion === '' ? null : Number(rawVersion)
                };
                send('PUT', '/api/health-workers/retention', payload)
                    .done(saved(loadWorkers))
                    .always(function () { btn.disabled = false; });
            });
            $('#wpForm').on('submit', function (e) {
                e.preventDefault();
                if (!checkRequired(this)) { return; }
                var body = {
                    name: val('wpName'), address: val('wpAddress'), industry: val('wpIndustry'),
                    confirmedHeadcount: num('wpHeadcount'), headcountConfirmedOn: val('wpHeadcountOn'),
                    industrialPhysicianName: val('wpPhysician'),
                    industrialPhysicianAffiliation: val('wpPhysicianAff'), referralName: val('wpReferral')
                };
                var request = editingWorkplace
                    ? send('PUT', '/api/health-workers/workplaces/' + editingWorkplace.id, merged(editingWorkplace, body))
                    : send('POST', '/api/health-workers/workplaces', body);
                request.done(saved(loadWorkers));
            });
            loadDisposal();
            $('#policyForm').on('submit', function (e) {
                e.preventDefault();
                if (!checkRequired(this)) { return; }
                var fd = new FormData();
                fd.append('versionLabel', val('polVersion') || '');
                fd.append('decidedOn', val('polDecided') || '');
                if (val('polNotified')) { fd.append('notifiedOn', val('polNotified')); }
                var f = $('#polFile')[0].files[0];
                if (f && pdfProblem(f)) { Toast.error(pdfProblem(f)); return; }
                if (f) { fd.append('file', f); }
                $.ajax({url: '/api/health-workers/policies', method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadWorkers(); }); }).fail(failed);
            });
            loadWorkerList(data.workplaces || []);
        });
    }
    function loadDisposal() {
        get('/api/health-workers/disposal-candidates').done(function (res) { ok(res, function (rows) {
            var body = (rows || []).map(function (c, index) {
                return '<tr><td>' + esc(label('health.recordKind.', c.recordKind)) + '</td><td>' + esc(c.targetName) + '</td><td>'
                    + esc(c.baseDate || '-') + '</td><td>' + esc(c.retentionUntil || '-') + '</td><td>'
                    + button('btn-outline-danger', 'data-dispose="' + index + '"', t('health.disposal.run')) + '</td></tr>';
            });
            $('#healthDisposal').html(card(t('health.disposal.title'),
                table([t('health.field.kind'), t('health.field.name'), t('health.field.baseDate'), t('health.field.retentionUntil'), ''], body)));
            $('#healthDisposal').off('click', '[data-dispose]').on('click', '[data-dispose]', function () {
                var c = rows[Number($(this).attr('data-dispose'))];
                confirmThen(t('health.disposal.confirm') + ' ' + label('health.recordKind.', c.recordKind) + ' / ' + c.targetName, function () {
                    send('DELETE', '/api/health-workers/disposal/' + c.recordKind + '/' + c.recordId)
                        .done(saved(loadDisposal));
                });
            });
        }); });
    }
    // 休職中の印（#1511）。要員一覧と同じ文言。対象から外すかどうかは担当者が決める。
    function onLeaveBadge(onLeave) {
        return onLeave ? ' <span class="badge bg-warning text-dark">' + esc(t('engineer.onLeave.badge')) + '</span>' : '';
    }
    function loadWorkerList(workplaces) {
        // 事業場や方針の保存で読み直しても、書きかけの対象者の入力は消さない（#1463）。
        if (dirtyDetail()) {
            fillSelect('wkWorkplaceId', (workplaces || []).map(function (v) { return v.workplace; }),
                function (w) { return w.name; });
            return;
        }
        loadInto('healthDetail', '/api/health-workers', {}, function () { loadWorkerList(workplaces); }, function (rows) {
            var body = (rows || []).map(function (v) {
                var w = v.worker;
                return '<tr><td>' + w.id + '</td><td>' + esc(w.displayName) + onLeaveBadge(v.onLeave) + '</td><td>' + esc(label('health.workerType.', w.workerType)) + '</td><td>'
                    + eligibilityCell(v.checkupEligibility, v.checkupReason, v.checkupRecommended)
                    + '</td><td>' + eligibilityCell(v.stressEligibility, v.stressReason, v.stressRecommended)
                    + '</td><td>' + eligibilityCell(v.specificEligibility, v.specificReason, false) + '</td><td>'
                    + button('btn-outline-primary', 'data-edit-worker="' + w.id + '"', t('common.btn.edit')) + '</td></tr>';
            });
            var html = card(t('health.worker.title'),
                table(['ID', t('health.field.workerName'), t('health.field.type'), t('health.tab.checkups'), t('health.tab.stress'), t('health.specific'), ''], body)
                + '<form id="workerForm" class="row g-2"><div class="col-12 small text-muted"><span class="text-danger" aria-hidden="true">*</span> '
                + esc(t('health.worker.linkRequired')) + '</div>'
                + selectField('wkEngineerId', t('health.field.engineerId'))
                + selectField('wkUserId', t('health.field.userId'))
                + field('wkName', t('health.field.workerName'), 'text', '', 200) + field('wkBirth', t('health.field.birthDate'), 'date')
                + field('wkHire', t('health.field.hireDate'), 'date')
                + selectField('wkWorkplaceId', t('health.field.workplaceId'))
                + field('wkWeekly', t('health.field.weeklyMinutes'), 'number')
                + field('wkStandard', t('health.field.standardMinutes'), 'number')
                + field('wkExpected', t('health.field.expectedMonths'), 'number')
                + '<div class="col-md-3 form-check mt-4"><input class="form-check-input" id="wkIndefinite" type="checkbox"><label class="form-check-label small" for="wkIndefinite">' + esc(t('health.field.indefinite')) + '</label></div>'
                + '<div class="col-md-3 form-check mt-4"><input class="form-check-input" id="wkSpecific" type="checkbox"><label class="form-check-label small" for="wkSpecific">' + esc(t('health.specific')) + '</label></div>'
                + field('wkSpecificSince', t('health.field.specificSince'), 'date')
                + field('wkPriorCheckup', t('health.field.priorCheckup'), 'date')
                + field('wkPriorStress', t('health.field.priorStress'), 'date')
                + field('wkRetired', t('health.field.retirementDate'), 'date')
                + ['Checkup', 'Stress', 'Specific'].map(function (kind) {
                    return selectOf('wkOverride' + kind, t('health.override.' + kind),
                        [['', t('health.override.auto')], ['ELIGIBLE', t('health.eligibility.ELIGIBLE')], ['INELIGIBLE', t('health.eligibility.INELIGIBLE')]], '');
                }).join('')
                + field('wkOverrideReason', t('health.override.reason'), 'text', '', 1000)
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button> '
                + button('btn-outline-secondary d-none', 'id="wkCancel"', t('common.btn.cancel'))
                + ' <span class="small text-info d-none" id="wkEditing"></span></div></form>');
            $('#healthDetail').html(html);
            fillSelect('wkWorkplaceId', (workplaces || []).map(function (v) { return v.workplace; }),
                function (w) { return w.name; });
            captureDetail();
            var editingWorker = null;
            var wkFields = {wkEngineerId: 'engineerId', wkUserId: 'userId', wkName: 'displayName', wkBirth: 'birthDate',
                wkHire: 'hireDate', wkWorkplaceId: 'workplaceId', wkWeekly: 'weeklyScheduledMinutes',
                wkStandard: 'standardWeeklyMinutes', wkExpected: 'expectedEmploymentMonths',
                wkSpecificSince: 'specificWorkSince', wkPriorCheckup: 'priorCheckupDate', wkPriorStress: 'priorStressCheckDate',
                wkRetired: 'retirementDate', wkOverrideCheckup: 'overrideCheckup', wkOverrideStress: 'overrideStress',
                wkOverrideSpecific: 'overrideSpecific', wkOverrideReason: 'overrideReason'};
            function fillEditingSelects() {
                if (!editingWorker) { return; }
                // 選択肢に無い値（退職者など）でも消さないように足してから選ぶ。
                ['wkEngineerId', 'wkUserId'].forEach(function (id) {
                    var value = editingWorker[wkFields[id]];
                    var select = document.getElementById(id);
                    if (value == null || !select) { return; }
                    if (!Array.from(select.options).some(function (o) { return o.value === String(value); })) {
                        var option = document.createElement('option');
                        option.value = value; option.textContent = editingWorker.displayName;
                        select.appendChild(option);
                    }
                    keepClean(select, function () { select.value = String(value); });
                });
            }
            $.get('/api/autocomplete/engineer-options').done(function (r) {
                if (r.code === 200) { fillSelect('wkEngineerId', r.data, function (o) { return o.name; }); fillEditingSelects(); }
            });
            $.get('/api/autocomplete/assignable-users').done(function (r) {
                if (r.code === 200) {
                    fillSelect('wkUserId', r.data, function (o) { return o.realName || o.username; });
                    fillEditingSelects();
                }
            });
            $('#healthDetail').off('click', '[data-edit-worker]').on('click', '[data-edit-worker]', function () {
                var id = Number($(this).attr('data-edit-worker'));
                guardDetail(function () { editWorker(id); });
            });
            function editWorker(id) {
                editingWorker = rows.find(function (v) { return v.worker.id === id; }).worker;
                Object.keys(wkFields).forEach(function (key) { setVal(key, editingWorker[wkFields[key]]); });
                $('#wkIndefinite').prop('checked', editingWorker.indefiniteFlag === 1);
                $('#wkSpecific').prop('checked', editingWorker.specificWorkFlag === 1);
                fillEditingSelects();
                captureDetail();
                $('#wkCancel').removeClass('d-none');
                $('#wkEditing').removeClass('d-none').text(t('health.editing') + ': ' + editingWorker.displayName);
                document.getElementById('workerForm').scrollIntoView({block: 'start'});
            }
            $('#wkCancel').on('click', function () { clearDetail(); loadWorkers(); });
            $('#workerForm').on('submit', function (e) {
                e.preventDefault();
                var submitBtn = this.querySelector('[type="submit"]');
                if (submitBtn && submitBtn.disabled) { return; }
                if (!val('wkEngineerId') && !val('wkUserId')) {
                    rejectFields([$('#wkEngineerId')[0], $('#wkUserId')[0]], t('health.worker.linkRequired'));
                    return;
                }
                if (submitBtn) { submitBtn.disabled = true; }
                var body = {
                    engineerId: num('wkEngineerId'), userId: num('wkUserId'), displayName: val('wkName'),
                    birthDate: val('wkBirth'), hireDate: val('wkHire'), workplaceId: num('wkWorkplaceId'),
                    weeklyScheduledMinutes: num('wkWeekly'), standardWeeklyMinutes: num('wkStandard'),
                    expectedEmploymentMonths: num('wkExpected'),
                    indefiniteFlag: $('#wkIndefinite').prop('checked') ? 1 : 0,
                    specificWorkFlag: $('#wkSpecific').prop('checked') ? 1 : 0,
                    specificWorkSince: val('wkSpecificSince'),
                    priorCheckupDate: val('wkPriorCheckup'), priorStressCheckDate: val('wkPriorStress'),
                    retirementDate: val('wkRetired'), overrideCheckup: val('wkOverrideCheckup'),
                    overrideStress: val('wkOverrideStress'), overrideSpecific: val('wkOverrideSpecific'),
                    overrideReason: val('wkOverrideReason')
                };
                var request = editingWorker
                    ? send('PUT', '/api/health-workers/' + editingWorker.id, merged(editingWorker, body))
                    : send('POST', '/api/health-workers', body);
                request.done(saved(function () { clearDetail(); loadWorkers(); }))
                    .always(function () { if (submitBtn) { submitBtn.disabled = false; } });
            });
        });
    }

    // ---------- 健康診断 ----------
    var checkupFilter = null;
    function loadCheckups() {
        if (!checkupFilter) { checkupFilter = {fiscalYear: fiscalYear(), workplaceId: '', status: '', checkupType: ''}; }
        var year = checkupFilter.fiscalYear || fiscalYear();
        var query = {};
        Object.keys(checkupFilter).forEach(function (key) { if (checkupFilter[key]) { query[key] = checkupFilter[key]; } });
        loadInto('healthMain', '/api/health-checks', query, loadCheckups, function (data) {
            var s = data.summary;
            $('#healthSummary').html([
                [t('health.summary.unbooked'), s.unbooked], [t('health.summary.overdue'), s.overdue],
                [t('health.summary.awaitingResult'), s.awaitingResult], [t('health.summary.awaitingOpinion'), s.awaitingOpinion]
            ].map(function (x) {
                return '<div class="col-md-3"><div class="card"><div class="card-body py-2"><div class="small text-muted">'
                    + esc(x[0]) + '</div><div class="fs-4 fw-bold">' + x[1] + '</div></div></div></div>';
            }).join(''));
            var rows = (data.checkups || []).map(function (v) {
                var c = v.checkup;
                return '<tr><td>' + c.id + '</td><td>' + esc(v.workerName) + '</td><td>' + esc(label('health.checkupType.', c.checkupType)) + '</td><td>'
                    + esc(label('health.checkupStatus.', c.status)) + '</td><td>' + esc(c.dueUnknownFlag ? t('health.dueUnknown') : c.dueDate) + '</td><td>'
                    + esc(c.takenDate) + '</td><td>' + esc(yesNo(c.findingFlag)) + '</td><td>' + esc(c.opinionDueDate) + '</td><td>'
                    + (c.submittedStatus ? '<span class="badge ' + (c.submittedStatus === 'PENDING' ? 'bg-warning text-dark' : 'bg-secondary') + '">'
                        + esc(label('health.submission.', c.submittedStatus)) + '</span>' : '') + '</td>'
                    + '<td><button class="btn btn-sm btn-outline-primary" data-checkup="' + c.id + '">' + esc(t('common.btn.edit')) + '</button></td></tr>';
            });
            var html = card(t('health.tab.checkups'),
                // 計画と絞り込みの欄が続くので、見出しと区切りで分ける（#1460）。
                '<h6 class="fw-bold small">' + esc(t('health.plan.heading')) + '</h6>'
                + '<form id="planForm" class="row g-2 mb-3">'
                + selectField('planWorkplaceId', t('health.field.workplaceId'))
                + required(field('planYear', t('health.field.fiscalYear'), 'number', year))
                + selectOf('planType', t('health.field.type'), options(CHECKUP_TYPES, typeLabel), 'PERIODIC')
                + '<div class="col-md-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('health.plan.preview')) + '</button> '
                + button('btn-outline-secondary', 'id="specificCandidates"', t('health.plan.specificCandidates')) + '</div></form>'
                + '<div id="planPreview" class="mb-3"></div>'
                + '<hr><h6 class="fw-bold small">' + esc(t('health.filter.heading')) + '</h6>'
                + '<form id="checkupFilterForm" class="row g-2 mb-2">'
                + field('fltYear', t('health.field.fiscalYear'), 'number', year)
                + selectField('fltWorkplaceId', t('health.field.workplaceId'))
                + selectOf('fltStatus', t('health.field.status'), options(CHECKUP_STATUSES, statusLabel, t('health.filter.all')), checkupFilter.status)
                + selectOf('fltType', t('health.field.type'), options(CHECKUP_TYPES, typeLabel, t('health.filter.all')), checkupFilter.checkupType)
                + '<div class="col-12"><button class="btn btn-sm btn-outline-primary" type="submit">' + esc(t('health.filter.apply')) + '</button></div></form>'
                + table(['ID', t('health.field.workerName'), t('health.field.type'), t('health.field.status'), t('health.field.dueDate'), t('health.field.takenDate'), t('health.field.finding'), t('health.field.opinionDueDate'), t('health.field.submission'), ''], rows)
                + '<form id="checkupCsvForm" class="row g-2 mt-3"><div class="col-md-4"><label class="form-label small" for="checkupCsv">'
                + esc(t('health.csv.import')) + '</label><input class="form-control form-control-sm" id="checkupCsv" type="file" accept=".csv"></div>'
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.csv.preview')) + '</button></div>'
                + '<div class="col-12 small text-muted" id="checkupCsvHeader"></div></form><div id="checkupCsvPreview"></div>');
            html += card(t('health.report.title'),
                '<form id="checkupReportForm" class="row g-2">'
                + required(selectField('rpWorkplaceId', t('health.field.workplaceId')))
                + required(field('rpYear', t('health.field.fiscalYear'), 'number', year))
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('health.report.show')) + '</button></div></form>'
                + '<div id="checkupReport" class="mt-3"></div>');
            $('#healthMain').html(html);
            loadWorkplaceOptions('planWorkplaceId');
            loadWorkplaceOptions('rpWorkplaceId');
            loadWorkplaceOptions('fltWorkplaceId', checkupFilter.workplaceId);
            $('#checkupFilterForm').on('submit', function (e) {
                e.preventDefault();
                guardDetail(function () {
                    checkupFilter = {fiscalYear: num('fltYear'), workplaceId: val('fltWorkplaceId'),
                        status: val('fltStatus'), checkupType: val('fltType')};
                    $('#healthDetail').empty();
                    loadCheckups();
                });
            });
            $('#specificCandidates').on('click', function () {
                get('/api/health-checks/specific-candidates').done(function (r) { ok(r, function (list) {
                    $('#planPreview').html(workerReasons(t('health.plan.specificCandidates'), list, 'specificReason'));
                }); });
            });
            $('#checkupReportForm').on('submit', function (e) {
                e.preventDefault();
                if (checkRequired(this)) { showCheckupReport(num('rpWorkplaceId'), num('rpYear')); }
            });
            $('#planForm').on('submit', function (e) {
                e.preventDefault();
                if (!checkRequired(this)) { return; }
                previewPlan({workplaceId: num('planWorkplaceId'), fiscalYear: num('planYear'), checkupType: val('planType')});
            });
            // 見出しの見本と項目コードを画面に出す（#1374）。
            get('/api/health-checks/item-defs').done(function (r) { ok(r, function (defs) {
                var codes = (defs || []).map(function (d) { return d.itemCode; });
                $('#checkupCsvHeader').text(SES.i18n.t('health.csv.headerSample',
                    ['worker_id,taken_date,institution_name,<item>_done,<item>_finding', codes.join(', ')]));
            }); });
            // 先に確認画面を出し、内容を見てから取り込む（#1374）。件数も出す。
            $('#checkupCsvForm').on('submit', function (e) {
                e.preventDefault();
                var file = $('#checkupCsv')[0].files[0];
                if (!file) { Toast.error(t('health.document.choose')); return; }
                // 上限（10MB）超過は送る前に理由と分け方を示す（#1664）
                if (file.size > 10 * 1024 * 1024) { Toast.error(t('error.import.csvTooLarge')); return; }
                var fd = new FormData();
                fd.append('file', file);
                $.ajax({url: '/api/health-checks/import-csv/preview', method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function (r) { ok(r, function (preview) {
                        var previewRows = (preview.rows || []).map(function (row) {
                            return '<tr><td>' + row.workerId + '</td><td>' + esc(row.workerName) + '</td><td>'
                                + esc(row.takenDate) + '</td><td>' + esc(row.institutionName) + '</td><td>'
                                + row.itemCount + '</td><td>' + esc(yesNo(row.findingFlag)) + '</td><td>'
                                + esc(label('health.checkupStatus.', row.existingStatus)) + '</td></tr>';
                        });
                        $('#checkupCsvPreview').html(table(['ID', t('health.field.workerName'), t('health.field.takenDate'),
                            t('health.field.institution'), t('health.field.item'), t('health.field.finding'),
                            t('health.csv.existingStatus')], previewRows)
                            + button('btn-primary', 'id="checkupCsvConfirm"', t('health.csv.confirmImport')));
                        $('#checkupCsvConfirm').on('click', function () {
                            var importFd = new FormData();
                            importFd.append('file', file);
                            $.ajax({url: '/api/health-checks/import-csv', method: 'POST', data: importFd, processData: false, contentType: false})
                                .done(function (r2) { ok(r2, function (result) {
                                    Toast.success(SES.i18n.t('health.csv.imported', [result.imported]));
                                    loadCheckups();
                                }); }).fail(failed);
                        });
                    }); }).fail(failed);
            });
            $('#healthMain').off('click', '[data-checkup]').on('click', '[data-checkup]', function () {
                guardDetail(function () { loadCheckupDetail($(this).attr('data-checkup'), true); }.bind(this));
            });
        });
    }
    function workerReasons(title, views, reasonField, alreadyPlannedIds) {
        var planned = alreadyPlannedIds || [];
        return '<h6 class="fw-bold small mt-2">' + esc(title) + ' (' + views.length + ')</h6>'
            + table([t('health.field.workerName'), t('health.field.reason')], views.map(function (v) {
                // 雇入れ時は入社日と、対象年度内かどうかを出す（#1355）。
                var reason = v[reasonField];
                var extra = '';
                if (reasonField === 'hire') {
                    reason = v.worker.retirementDate ? 'RETIRED'
                        : !v.worker.hireDate ? 'HIRE_DATE_UNKNOWN' : v.hireReason;
                    extra = ' <span class="text-muted small">' + esc(t('health.field.hireDate'))
                        + ': ' + esc(v.worker.hireDate) + '</span>';
                }
                var badge = planned.indexOf(v.worker.id) >= 0
                    ? ' <span class="badge bg-secondary">' + esc(t('health.plan.alreadyPlanned')) + '</span>' : '';
                return '<tr><td>' + esc(v.worker.displayName) + onLeaveBadge(v.onLeave) + badge + '</td><td>'
                    + esc(label('health.reason.', reason)) + extra + '</td></tr>';
            }));
    }
    // 予定を作る前に、対象者と対象外を理由つきで確かめる。
    function previewPlan(plan) {
        var query = {checkupType: plan.checkupType, fiscalYear: plan.fiscalYear};
        if (plan.workplaceId) { query.workplaceId = plan.workplaceId; }
        get('/api/health-checks/plan-preview', query).done(function (res) { ok(res, function (preview) {
            var reasonField = plan.checkupType === 'SPECIFIC' ? 'specificReason'
                : plan.checkupType === 'HIRE' ? 'hire' : 'checkupReason';
            // 雇入れ時の理由は入社日と対象年度の前後で決まる（#1468。対象・対象外の別では決めない）。
            function hireReason(v) {
                if (!v.worker.hireDate) { return 'HIRE_DATE_UNKNOWN'; }
                var from = plan.fiscalYear + '-04-01';
                var justBefore = (plan.fiscalYear - 1) + '-12-31';
                var to = (plan.fiscalYear + 1) + '-03-31';
                if (v.worker.hireDate > to) { return 'HIRE_AFTER_FISCAL_YEAR'; }
                if (v.worker.hireDate >= from) { return 'HIRE_RECENT'; }
                // 年度開始の直前3か月（1〜3月入社）は前年度内でもある旨をそのまま出す。
                if (v.worker.hireDate > justBefore) { return 'HIRE_JUST_BEFORE'; }
                return 'HIRE_NOT_RECENT';
            }
            (preview.targets || []).concat(preview.excluded || [])
                .forEach(function (v) { v.hireReason = hireReason(v); });
            $('#planPreview').html(workerReasons(t('health.plan.targets'), preview.targets, reasonField, preview.alreadyPlannedWorkerIds)
                + workerReasons(t('health.plan.excluded'), preview.excluded, reasonField, preview.alreadyPlannedWorkerIds)
                + button('btn-primary', 'id="planCreate"' + (preview.targets.length ? '' : ' disabled'), t('health.plan.create')));
            $('#planCreate').on('click', function () {
                // 作った件数を出す（0件でも分かる。#1344）。
                send('POST', '/api/health-checks/plan', plan).done(function (r) {
                    ok(r, function (result) {
                        Toast.success(SES.i18n.t('health.plan.created', [result.created]));
                        loadCheckups();
                    });
                });
            });
        }); });
    }
    function loadCheckupDetail(id, scrollToDetail) {
        get('/api/health-checks/' + id).done(function (res) { ok(res, function (v) {
            var c = v.checkup;
            var currentDefs = v.itemDefs || [];
            // 項目の表は受診日で切り替わる（#1357）。雇入れ時は医師の判断で省略を選べない（#1358）。
            function itemTable(defs, entered) {
                var rows = (defs || []).map(function (d) {
                    var existing = (entered || []).find(function (i) { return i.itemCode === d.itemCode; }) || {};
                    var statuses = c.checkupType === 'HIRE' ? ['DONE', 'SUBSTITUTED']
                        : ['DONE', 'OMITTED_BY_DOCTOR', 'SUBSTITUTED'];
                    return '<tr><td>' + esc(itemName(d)) + '</td><td><select class="form-select form-select-sm" data-item-status="' + esc(d.itemCode) + '">'
                        + '<option value=""' + (!existing.resultStatus ? ' selected' : '') + '>-</option>'
                        + statuses.map(function (s) {
                            return '<option value="' + s + '"' + (existing.resultStatus === s ? ' selected' : '') + '>' + esc(label('health.itemStatus.', s)) + '</option>';
                        }).join('') + '</select></td>'
                        + '<td><input class="form-control form-control-sm" maxlength="1000" data-item-reason="' + esc(d.itemCode) + '" value="' + esc(existing.omitReason) + '"></td>'
                        + '<td><select class="form-select form-select-sm" data-item-finding="' + esc(d.itemCode) + '">'
                        + flagOptions().map(function (o) {
                            return '<option value="' + o[0] + '"' + (String(existing.findingFlag) === o[0] ? ' selected' : '') + '>' + esc(o[1]) + '</option>';
                        }).join('') + '</select></td></tr>';
                });
                return table([t('health.field.item'), t('health.field.status'), t('health.field.omitReason'), t('health.field.finding')], rows);
            }
            function enteredItems() {
                return currentDefs.map(function (d) {
                    var finding = $('[data-item-finding="' + d.itemCode + '"]').val();
                    return {
                        itemCode: d.itemCode,
                        resultStatus: $('[data-item-status="' + d.itemCode + '"]').val() || null,
                        omitReason: $('[data-item-reason="' + d.itemCode + '"]').val() || null,
                        findingFlag: finding === '' || finding == null ? null : Number(finding)
                    };
                });
            }
            var html = card(t('health.checkup.detail') + ' #' + c.id + ' ' + esc(v.workerName),
                '<form id="checkupForm" class="row g-2">'
                + selectOf('ckStatus', t('health.field.status'), options(CHECKUP_STATUSES, statusLabel), c.status)
                + field('ckAppointment', t('health.field.appointmentDate'), 'date', c.appointmentDate)
                + field('ckTaken', t('health.field.takenDate'), 'date', c.takenDate)
                + field('ckInstitution', t('health.field.institution'), 'text', c.institutionName, 300)
                + field('ckResultReceived', t('health.field.resultReceivedDate'), 'date', c.resultReceivedDate)
                + field('ckNotified', t('health.field.notifiedDate'), 'date', c.notifiedDate)
                + selectOf('ckFinding', t('health.field.finding'), flagOptions(), c.findingFlag)
                + selectOf('ckInstruction', t('health.field.doctorInstruction'), flagOptions(), c.doctorInstructionFlag)
                + field('ckSubstitute', t('health.field.substituteDate'), 'date', c.substituteDate)
                + field('ckOpinionDate', t('health.field.opinionDate'), 'date', c.opinionDate)
                + '<div class="col-md-3"><label class="form-label small">' + esc(t('health.field.opinionDueDate'))
                + '</label><div class="form-control form-control-sm bg-light" id="ckOpinionDueDate">' + esc(c.opinionDueDate) + '</div></div>'
                + field('ckDoctor', t('health.field.doctorName'), 'text', c.doctorName, 200)
                + field('ckWorkCategory', t('health.field.workCategory'), 'text', c.workCategory, 30)
                + field('ckMeasureDate', t('health.field.measureDate'), 'date', c.measureDate)
                + field('ckExcludedReason', t('health.field.excludedReason'), 'text', c.excludedReason, 1000)
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.doctorOpinion')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ckOpinion" maxlength="10000">' + esc(c.doctorOpinion) + '</textarea></div>'
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.measure')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ckMeasure" maxlength="10000">' + esc(c.measureText) + '</textarea></div>'
                + '</form>'
                + '<div id="ckItems">' + itemTable(currentDefs, v.items) + '</div>'
                + '<button class="btn btn-sm btn-primary" id="ckSave" type="button">' + esc(t('common.btn.save')) + '</button> '
                + (c.documentId ? '<a class="btn btn-sm btn-outline-secondary" href="/api/health-checks/' + c.id + '/document/download">' + esc(t('health.document.download')) + '</a>' : '')
                + ' ' + button('btn-outline-warning', 'id="ckShare"', t('health.restriction.share'))
                + (c.submittedDocumentId ? '<div class="border rounded p-2 mt-3" id="ckSubmission"><span class="me-2">'
                    + esc(t('health.field.submission')) + ': ' + esc(label('health.submission.', c.submittedStatus)) + '</span>'
                    + link('/api/health-checks/' + c.id + '/submitted-document/download', t('health.submission.open'))
                    + (c.submittedStatus === 'PENDING'
                        ? ' ' + button('btn-success', 'data-submission="true"', t('health.submission.accept'))
                            + ' ' + button('btn-outline-danger', 'data-submission="false"', t('health.submission.reject'))
                        : '') + '</div>' : '')
                + '<form id="ckDocForm" class="row g-2 mt-3"><div class="col-md-4"><input class="form-control form-control-sm" aria-label="' + esc(t('health.field.file')) + '" id="ckDoc" type="file" accept="application/pdf"></div>'
                + '<div class="col-md-3"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.document.upload')) + '</button></div></form>');
            $('#healthDetail').html(html);
            captureDetail();
            var itemBaseline = {};
            keepItemBaseline();
            // 一覧の「編集」からは詳細まで動く（#1390）。保存後の読み直しでは動かさない。
            if (scrollToDetail) {
                document.getElementById('healthDetail').scrollIntoView({block: 'start'});
            }
            // 受診日を変えたら、その日に有効な項目に切り替える（#1357）。入力済みの値は引き継ぐ。
            $('#ckTaken').on('change', function () {
                var entered = enteredItems();
                var date = val('ckTaken');
                get('/api/health-checks/item-defs', date ? {date: date} : {}).done(function (r) {
                    ok(r, function (defs) {
                        currentDefs = defs || [];
                        $('#ckItems').html(itemTable(currentDefs, entered));
                        keepItemBaseline();
                    });
                });
            });
            /** 項目の表を作り直しても、開いた時の値を基準にして入力途中かを見る（#1463）。 */
            function keepItemBaseline() {
                document.querySelectorAll('#ckItems input, #ckItems select').forEach(function (el) {
                    var key = Object.keys(el.dataset).map(function (name) { return name + ':' + el.dataset[name]; }).join();
                    if (!(key in itemBaseline)) { itemBaseline[key] = controlValue(el); }
                    detailBaseline.set(el, itemBaseline[key]);
                });
            }
            var ownFields = [$('#checkupForm')[0], $('#ckItems')[0]];
            $('#ckSave').on('click', function () { guardDetail(saveCheckup, ownFields); });
            function saveCheckup() {
                // 未入力に戻した項目も含めて全部送る。サーバーは一覧に無い項目を消す（#1362）。
                var items = enteredItems();
                var checkup = Object.assign({}, c, {
                    status: val('ckStatus'), appointmentDate: val('ckAppointment'), takenDate: val('ckTaken'),
                    institutionName: val('ckInstitution'), resultReceivedDate: val('ckResultReceived'),
                    notifiedDate: val('ckNotified'), findingFlag: num('ckFinding'),
                    doctorInstructionFlag: num('ckInstruction'), substituteDate: val('ckSubstitute'),
                    opinionDate: val('ckOpinionDate'), doctorName: val('ckDoctor'),
                    workCategory: val('ckWorkCategory'), measureDate: val('ckMeasureDate'),
                    excludedReason: val('ckExcludedReason'),
                    doctorOpinion: $('#ckOpinion').val() || null, measureText: $('#ckMeasure').val() || null
                });
                send('PUT', '/api/health-checks/' + id, {checkup: checkup, items: items})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadCheckups(); loadCheckupDetail(id); }); });
            }
            $('#ckShare').on('click', function () { guardDetail(function () { shareRestriction(c); }); });
            $('[data-submission]').on('click', function () {
                var accept = $(this).attr('data-submission') === 'true';
                guardDetail(function () {
                    confirmThen(t(accept ? 'health.submission.acceptConfirm' : 'health.submission.rejectConfirm'), function () {
                        send('POST', '/api/health-checks/' + id + '/confirm-submission', {confirm: accept})
                            .done(saved(function () { loadCheckups(); loadCheckupDetail(id); }));
                    });
                });
            });
            $('#ckDocForm').on('submit', function (e) {
                e.preventDefault();
                var file = $('#ckDoc')[0].files[0];
                var problem = pdfProblem(file);
                if (problem) { rejectFields([$('#ckDoc')[0]], problem); return; }
                guardDetail(function () {
                    upload('/api/health-checks/' + id + '/document', file)
                        .done(saved(function () { loadCheckupDetail(id); }));
                }, [$('#ckDocForm')[0]]);
            });
        }); });
    }

    function shareRestriction(checkup) {
        get('/api/health-checks/managers').done(function (res) { ok(res, function (managers) {
            Swal.fire({
                title: t('health.restriction.share'),
                html: '<p class="small text-start">' + esc(t('health.restriction.hint')) + '</p>'
                    + '<label class="form-label small d-block text-start" for="shManager">' + esc(t('health.restriction.manager')) + '</label>'
                    + '<select class="form-select mb-2" id="shManager"><option value=""></option>' + managers.map(function (m) {
                        return '<option value="' + m.id + '">' + esc(m.name) + '</option>';
                    }).join('') + '</select>'
                    + '<label class="form-label small d-block text-start" for="shNote">' + esc(t('health.restriction.note')) + '</label>'
                    + '<textarea class="form-control" id="shNote" rows="3" maxlength="500">' + esc(checkup.restrictionNote) + '</textarea>',
                showCancelButton: true, confirmButtonText: t('health.restriction.send'), cancelButtonText: t('common.btn.cancel'),
                preConfirm: function () {
                    var manager = document.getElementById('shManager').value;
                    var note = document.getElementById('shNote').value.trim();
                    if (!manager || !note) { Swal.showValidationMessage(t('health.restriction.required')); return false; }
                    return {managerUserId: Number(manager), restrictionNote: note};
                }
            }).then(function (result) {
                if (!result.isConfirmed) { return; }
                send('POST', '/api/health-checks/' + checkup.id + '/share-restriction', result.value)
                    .done(saved(function () { loadCheckupDetail(checkup.id); }));
            });
        }); });
    }
    function reportRows(rows) {
        return rows.map(function (r) { return '<tr><th class="fw-normal">' + esc(r[0]) + '</th><td>' + esc(r[1]) + '</td></tr>'; }).join('');
    }
    function reportSubmitForm(submittedDate) {
        return '<div class="row g-2" id="rpSubmitBox">' + required(field('rpSubmitted', t('health.report.submittedDate'), 'date', submittedDate))
            + '<div class="col-md-3 align-self-end">' + button('btn-outline-primary', 'id="rpRecord"', t('health.report.record')) + '</div></div>';
    }
    function showCheckupReport(workplaceId, fiscal) {
        get('/api/health-checks/report', {workplaceId: workplaceId, fiscalYear: fiscal}).done(function (res) { ok(res, function (d) {
            // 様式の番号・年度・基準日を出す（#1381）。人数未入力は判定できないと出す（#1382）。
            var notice = d.reportRequired === true ? ''
                : '<div class="alert alert-' + (d.reportRequired === false ? 'info' : 'warning') + ' small">'
                    + esc(t(d.reportRequired === false
                        ? 'health.report.notRequired' : 'health.report.headcountUnknown')) + '</div>';
            var html = notice
                + '<div class="table-responsive"><table class="table table-sm"><tbody>' + reportRows([
                    [t('health.report.form'), SES.i18n.t('health.report.formName', [d.formNumber])],
                    [t('health.field.fiscalYear'), d.fiscalYear],
                    [t('health.report.asOfDate'), d.asOfDate],
                    [t('health.field.headcountEnrolled'), d.enrolledCount], [t('health.report.takenCount'), d.takenCount],
                    [t('health.report.findingPersons'), d.findingPersonCount], [t('health.report.instructionCount'), d.doctorInstructionCount]])
                + '</tbody></table></div>'
                + table([t('health.field.item'), t('health.report.done'), t('health.report.findings')], (d.items || []).map(function (i) {
                    return '<tr><td>' + esc(itemName(i)) + '</td><td>' + i.doneCount + '</td><td>' + i.findingCount + '</td></tr>';
                }))
                + (d.reportRequired === true ? reportSubmitForm(d.submittedDate) : '');
            $('#checkupReport').html(html);
            $('#rpRecord').on('click', function () {
                if (!checkRequired($('#rpSubmitBox')[0])) { return; }
                send('POST', '/api/health-checks/report-submitted',
                    {workplaceId: workplaceId, fiscalYear: fiscal, submittedDate: val('rpSubmitted')})
                    .done(saved(function () { showCheckupReport(workplaceId, fiscal); }));
            });
        }); });
    }

    // ---------- 面接指導 ----------
    var candidateMonth = '';
    // afterList: 一覧を描き終えてから詳細を開き直す（先に開くと一覧に上書きされる）。
    function loadInterviews(afterList) {
        var retry = function () { loadInterviews(afterList); };
        loadInto('healthMain', '/api/doctor-interviews/candidates', candidateMonth ? {month: candidateMonth} : {}, retry, function (candidates) {
            var rows = (candidates || []).map(function (c) {
                return '<tr><td>' + esc(c.workerName) + '</td><td>' + esc(c.month) + '</td><td>'
                    + esc(c.unknownHours ? t('health.hoursUnknown') : duration(c.workedMinutes)) + '</td><td>'
                    + esc(duration(c.excessMinutes)) + (c.provisional ? ' <span class="badge bg-secondary">' + esc(t('health.provisional')) + '</span>' : '')
                    + (c.mandatory ? ' <span class="badge bg-danger">' + esc(t('health.interview.mandatory')) + '</span>' : '')
                    + (c.lateNightHint ? ' <span class="badge bg-info text-dark">' + esc(t('health.lateNightHint')) + '</span>' : '')
                    + '</td><td>' + (c.excessMinutes > 0
                        ? '<button class="btn btn-sm btn-outline-primary" data-create-interview="' + c.workerId + '" data-month="' + esc(c.month) + '">' + esc(t('health.interview.createAndNotify')) + '</button>' : '')
                    + '</td></tr>';
            });
            $('#healthMain').html(card(t('health.interview.candidates'),
                '<form id="candidateForm" class="row g-2 mb-2">' + field('cdMonth', t('health.field.month'), 'month', candidateMonth)
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-outline-primary" type="submit">' + esc(t('health.filter.apply')) + '</button></div></form>'
                + table([t('health.field.workerName'), t('health.field.month'), t('health.field.workedMinutes'), t('health.field.excessMinutes'), ''], rows)));
            $('#candidateForm').on('submit', function (e) {
                e.preventDefault();
                guardDetail(function () {
                    candidateMonth = val('cdMonth') || '';
                    loadInterviews();
                });
            });
            $('#healthMain').off('click', '[data-create-interview]').on('click', '[data-create-interview]', function () {
                var button = this;
                guardDetail(function () { createInterview(button); });
            });
            function createInterview(button) {
                send('POST', '/api/doctor-interviews/create', {
                    workerId: Number($(button).attr('data-create-interview')),
                    month: $(button).attr('data-month'), notifyWorker: true
                }).done(function (r) { ok(r, function (interview) {
                    // 記録は残るが、アカウントが無く本人へ届いていない場合は
                    // 「保存しました」で済ませず担当者に分かるようにする。
                    if (interview && interview.notifiedWorkerDate) {
                        Toast.success(t('common.msg.saved'));
                    } else {
                        Toast.warning(t('health.interview.createdNotNotified'));
                    }
                    loadInterviews();
                }); });
            }
            loadInto('healthDetail', '/api/doctor-interviews', {}, retry, function (list) {
                var body = (list || []).map(function (v) {
                    var i = v.interview;
                    return '<tr><td>' + i.id + '</td><td>' + esc(v.workerName) + '</td><td>' + esc(label('health.trigger.', i.triggerType)) + '</td><td>'
                        + esc(i.targetMonth ? String(i.targetMonth).slice(0, 7) : '') + '</td><td>' + esc(duration(i.excessMinutes)) + '</td><td>'
                        + esc(label('health.interviewStatus.', i.status))
                        + (i.mandatoryFlag === 1 ? ' <span class="badge bg-danger">' + esc(t('health.interview.mandatory')) + '</span>' : '')
                        + '</td><td>' + esc(i.requestedDate) + '</td><td>' + esc(v.implementDueDate) + '</td><td>' + esc(i.implementedDate) + '</td><td>' + esc(v.opinionDueDate) + '</td>'
                        + '<td><button class="btn btn-sm btn-outline-primary" data-interview="' + i.id + '">' + esc(t('common.btn.edit')) + '</button></td></tr>';
                });
                $('#healthDetail').html(card(t('health.tab.interviews'),
                    table(['ID', t('health.field.workerName'), t('health.field.type'), t('health.field.month'), t('health.field.excessMinutes'), t('health.field.status'), t('health.field.requestedDate'), t('health.field.implementDueDate'), t('health.field.implementedDate'), t('health.field.opinionDueDate'), ''], body)));
                $('#healthDetail').off('click', '[data-interview]').on('click', '[data-interview]', function () {
                    var button = this;
                    guardDetail(function () { loadInterviewDetail($(button).attr('data-interview'), true); });
                });
                if (typeof afterList === 'function') { afterList(); }
            });
        });
    }
    function loadInterviewDetail(id, scrollToDetail) {
        get('/api/doctor-interviews/' + id).done(function (res) { ok(res, function (v) {
            var i = v.interview;
            var html = card(t('health.tab.interviews') + ' #' + i.id + ' ' + esc(v.workerName),
                '<form id="interviewForm" class="row g-2">'
                + '<div class="col-12 small">' + esc(t('health.field.status')) + ': <span class="badge bg-secondary">'
                + esc(label('health.interviewStatus.', i.status)) + '</span>'
                + (i.mandatoryFlag === 1 ? ' <span class="badge bg-danger">' + esc(t('health.interview.mandatory')) + '</span>' : '')
                + (i.targetMonth ? ' ' + esc(t('health.field.month')) + ': ' + esc(String(i.targetMonth).slice(0, 7)) : '')
                + (i.excessMinutes != null ? ' ' + esc(t('health.field.excessMinutes')) + ': ' + esc(duration(i.excessMinutes)) : '')
                + (v.implementDueDate ? ' ' + esc(t('health.field.implementDueDate')) + ': ' + esc(v.implementDueDate) : '')
                + (v.opinionDueDate ? ' ' + esc(t('health.field.opinionDueDate')) + ': ' + esc(v.opinionDueDate) : '')
                + '</div>'
                + selectOf('ivRequested', t('health.field.workerWish'),
                    [['', t('health.wish.unknown')], ['1', t('health.wish.requested')], ['0', t('health.wish.declined')]], i.requestedFlag)
                + field('ivRequestedDate', t('health.field.requestedDate'), 'date', i.requestedDate)
                + field('ivPhysicianNotified', t('health.field.notifiedPhysicianDate'), 'date', i.notifiedPhysicianDate)
                + field('ivScheduled', t('health.field.scheduledAt'), 'datetime-local', i.scheduledAt ? String(i.scheduledAt).slice(0, 16) : '')
                + field('ivImplemented', t('health.field.implementedDate'), 'date', i.implementedDate)
                + field('ivDoctor', t('health.field.doctorName'), 'text', i.doctorName, 200)
                + field('ivDoctorAff', t('health.field.doctorAffiliation'), 'text', i.doctorAffiliation, 300)
                + field('ivWorkCategory', t('health.field.workCategory'), 'text', i.workCategory, 30)
                + field('ivOpinionDate', t('health.field.opinionDate'), 'date', i.opinionDate)
                + field('ivMeasureDate', t('health.field.measureDate'), 'date', i.measureDate)
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.doctorOpinion')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ivOpinion" maxlength="10000">' + esc(i.doctorOpinion) + '</textarea></div>'
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.measure')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ivMeasure" maxlength="10000">' + esc(i.measureText) + '</textarea></div>'
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>'
                + '<form id="ivDocForm" class="row g-2 mt-3"><div class="col-md-4"><label class="form-label small" for="ivDoc">' + esc(t('health.interview.report')) + '</label>'
                + '<input class="form-control form-control-sm" id="ivDoc" type="file" accept="application/pdf"></div>'
                + '<div class="col-md-5 align-self-end"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.document.upload')) + '</button> '
                + (i.documentId ? link('/api/doctor-interviews/' + i.id + '/document/download', t('health.document.download')) : '')
                + '</div></form>');
            $('#healthDetail .iv-detail').remove();
            $('#healthDetail').append($(html).addClass('iv-detail'));
            captureDetail();
            // 一覧の「編集」からは詳細まで動く（#1390）。保存後の読み直しでは動かさない。
            if (scrollToDetail) {
                document.querySelector('#healthDetail .iv-detail')
                    .scrollIntoView({block: 'start'});
            }
            $('#ivRequested').on('change', function () {
                if ($(this).val() === '1' && !$('#ivRequestedDate').val()) { $('#ivRequestedDate').val(todayText()); }
            });
            $('#ivDocForm').on('submit', function (e) {
                e.preventDefault();
                var file = $('#ivDoc')[0].files[0];
                var problem = pdfProblem(file);
                if (problem) { rejectFields([$('#ivDoc')[0]], problem); return; }
                guardDetail(function () {
                    upload('/api/doctor-interviews/' + id + '/document', file)
                        .done(saved(function () { loadInterviewDetail(id); }));
                }, [$('#ivDocForm')[0]]);
            });
            $('#interviewForm').on('submit', function (e) {
                e.preventDefault();
                guardDetail(saveInterview, [this]);
            });
            function saveInterview() {
                // 状態はサーバーが入力内容から決める。
                var body = merged(i, {
                    status: null, scheduledAt: val('ivScheduled'),
                    requestedFlag: num('ivRequested'), requestedDate: val('ivRequestedDate'), notifiedPhysicianDate: val('ivPhysicianNotified'),
                    implementedDate: val('ivImplemented'), doctorName: val('ivDoctor'),
                    doctorAffiliation: val('ivDoctorAff'), workCategory: val('ivWorkCategory'),
                    opinionDate: val('ivOpinionDate'), measureDate: val('ivMeasureDate'),
                    doctorOpinion: $('#ivOpinion').val() || null, measureText: $('#ivMeasure').val() || null
                });
                send('PUT', '/api/doctor-interviews/' + id, body)
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadInterviews(function () { loadInterviewDetail(id); }); }); });
            }
        }); });
    }

    // ---------- ストレスチェック ----------
    function loadStress(afterList) {
        loadInto('healthMain', '/api/stress-checks', {}, function () { loadStress(afterList); }, function (rounds) {
            $('#healthDetail').empty();
            var rows = (rounds || []).map(function (v) {
                var r = v.round;
                return '<tr><td>' + r.id + '</td><td>' + esc(v.workplaceName) + '</td><td>' + esc(r.fiscalYear) + '</td><td>'
                    + esc(label('health.roundStatus.', r.status)) + '</td><td>' + esc(r.finishedDate) + '</td><td>' + esc(label('health.obligation.', v.obligation)) + '</td><td>'
                    + esc(missingText(v.missingSteps)) + '</td>'
                    + '<td><button class="btn btn-sm btn-outline-primary" data-round="' + r.id + '">' + esc(t('common.btn.edit')) + '</button></td></tr>';
            });
            var html = card(t('health.tab.stress'),
                table(['ID', t('health.field.workplace'), t('health.field.fiscalYear'), t('health.field.status'), t('health.field.finishedDate'), t('health.field.obligation'), t('health.field.missingSteps'), ''], rows)
                + '<form id="roundForm" class="row g-2">'
                + required(selectField('rdWorkplaceId', t('health.field.workplaceId')))
                + required(field('rdYear', t('health.field.fiscalYear'), 'number', fiscalYear()))
                + field('rdPolicyNotified', t('health.field.policyNotifiedDate'), 'date')
                + field('rdOpinionHeard', t('health.field.opinionHeardDate'), 'date')
                + field('rdOpinionMethod', t('health.field.opinionMethod'), 'text', '', 200)
                + field('rdRuleNotified', t('health.field.ruleNotifiedDate'), 'date')
                + field('rdVendor', t('health.field.vendor'), 'text', '', 300)
                + field('rdImplementer', t('health.field.implementer'), 'text', '', 200)
                + field('rdQualification', t('health.field.qualification'), 'text', '', 100)
                + field('rdPeriodFrom', t('health.field.periodFrom'), 'date')
                + field('rdPeriodTo', t('health.field.periodTo'), 'date')
                + field('rdCustodian', t('health.field.resultCustodian'), 'text', '', 300)
                + selectField('rdOperator', t('health.field.operator'))
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            $('#healthMain').html(html);
            loadStressWorkplaces('rdWorkplaceId');
            loadOperators('rdOperator', null);
            $('#roundForm').on('submit', function (e) {
                e.preventDefault();
                if (checkRequired(this)) { guardDetail(createRound); }
            });
            function createRound() {
                send('POST', '/api/stress-checks', {
                    workplaceId: num('rdWorkplaceId'), fiscalYear: num('rdYear'),
                    policyNotifiedDate: val('rdPolicyNotified'), opinionHeardDate: val('rdOpinionHeard'),
                    opinionMethod: val('rdOpinionMethod'), ruleNotifiedDate: val('rdRuleNotified'),
                    vendorName: val('rdVendor'), implementerName: val('rdImplementer'),
                    implementerQualification: val('rdQualification'),
                    periodFrom: val('rdPeriodFrom'), periodTo: val('rdPeriodTo'),
                    resultCustodian: val('rdCustodian'), operatorUserId: num('rdOperator')
                }).done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadStress(); }); });
            }
            $('#healthMain').off('click', '[data-round]').on('click', '[data-round]', function () {
                var button = this;
                guardDetail(function () { loadStressDetail($(button).attr('data-round'), true); });
            });
            if (typeof afterList === 'function') { afterList(); }
        });
    }
    function loadStressWorkplaces(id) {
        get('/api/stress-checks/workplaces').done(function (res) { ok(res, function (rows) {
            fillSelect(id, rows, function (w) { return w.name; });
        }); });
    }
    function loadOperators(id, current) {
        get('/api/stress-checks/operators').done(function (res) { ok(res, function (rows) {
            keepClean(document.getElementById(id), function () {
                fillSelect(id, rows, function (u) { return u.name; });
                if (current != null) { $('#' + id).val(String(current)); }
            });
        }); });
    }
    function missingText(steps) {
        return (steps || []).map(function (s) { return label('health.stressStep.', s); }).join('、');
    }
    function roundEditForm(v) {
        var r = v.round;
        return '<form id="roundEditForm" class="row g-2">'
            + field('edPolicyNotified', t('health.field.policyNotifiedDate'), 'date', r.policyNotifiedDate)
            + field('edOpinionHeard', t('health.field.opinionHeardDate'), 'date', r.opinionHeardDate)
            + field('edOpinionMethod', t('health.field.opinionMethod'), 'text', r.opinionMethod, 200)
            + field('edRuleNotified', t('health.field.ruleNotifiedDate'), 'date', r.ruleNotifiedDate)
            + field('edVendor', t('health.field.vendor'), 'text', r.vendorName, 300)
            + field('edImplementer', t('health.field.implementer'), 'text', r.implementerName, 200)
            + field('edQualification', t('health.field.qualification'), 'text', r.implementerQualification, 100)
            + selectField('edOperator', t('health.field.operator'))
            + field('edPeriodFrom', t('health.field.periodFrom'), 'date', r.periodFrom)
            + field('edPeriodTo', t('health.field.periodTo'), 'date', r.periodTo)
            + field('edCustodian', t('health.field.resultCustodian'), 'text', r.resultCustodian, 300)
            // 終わった日は終了した回だけ直せる。終了前に欄を出すと、入れた日付が
            // 保存で黙って捨てられる（終了にする日は当日で、終了後に直す）。
            + (r.status === 'FINISHED'
                ? field('edFinishedDate', t('health.field.finishedDate'), 'date', r.finishedDate) : '')
            + selectOf('edGroupFlag', t('health.field.groupAnalysisFlag'), [['1', t('common.yes')], ['0', t('common.no')]], r.groupAnalysisFlag == null ? '0' : r.groupAnalysisFlag)
            + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button> '
            + (r.status === 'PLANNING' ? button('btn-outline-success', 'data-round-status="IN_PROGRESS"', t('health.stress.start')) : '')
            + (r.status === 'IN_PROGRESS' ? button('btn-outline-success', 'data-round-status="FINISHED"', t('health.stress.finish')) : '')
            + ' <span class="small">' + esc(t('health.field.status')) + ': ' + esc(label('health.roundStatus.', r.status)) + '</span>'
            + (v.missingSteps && v.missingSteps.length ? '<div class="small text-warning">' + esc(t('health.field.missingSteps')) + ': ' + esc(missingText(v.missingSteps)) + '</div>' : '')
            + '</div></form>'
            + '<form id="ruleDocForm" class="row g-2 mt-2"><div class="col-md-4"><label class="form-label small" for="ruleDoc">' + esc(t('health.stress.rule')) + '</label>'
            + '<input class="form-control form-control-sm" id="ruleDoc" type="file" accept="application/pdf"></div>'
            + '<div class="col-md-5 align-self-end"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.document.upload')) + '</button> '
            + (r.ruleDocumentId ? link('/api/stress-checks/' + r.id + '/rule-document/download', t('health.document.open')) : '')
            + '</div></form><hr>';
    }
    function bindRoundEdit(v) {
        var r = v.round;
        function edited() {
            return merged(r, {
                policyNotifiedDate: val('edPolicyNotified'), opinionHeardDate: val('edOpinionHeard'),
                opinionMethod: val('edOpinionMethod'), ruleNotifiedDate: val('edRuleNotified'),
                vendorName: val('edVendor'), implementerName: val('edImplementer'),
                implementerQualification: val('edQualification'), operatorUserId: num('edOperator'),
                periodFrom: val('edPeriodFrom'), periodTo: val('edPeriodTo'), resultCustodian: val('edCustodian'),
                finishedDate: document.getElementById('edFinishedDate') ? val('edFinishedDate') : null,
                groupAnalysisFlag: num('edGroupFlag')
            });
        }
        function reload() { loadStress(function () { loadStressDetail(r.id); }); }
        loadOperators('edOperator', r.operatorUserId);
        $('#roundEditForm').on('submit', function (e) {
            e.preventDefault();
            guardDetail(function () {
                send('PUT', '/api/stress-checks/' + r.id, edited()).done(saved(reload));
            }, [this]);
        });
        $('[data-round-status]').on('click', function () {
            var next = $(this).attr('data-round-status');
            var body = Object.assign(edited(), {status: next});
            // 実施中にする前に、足りない手順を業務の言葉で知らせる（画面の未保存の入力も含めて見る）。
            var lacking = [];
            if (!body.policyNotifiedDate) { lacking.push('POLICY_NOTIFIED'); }
            if (!body.opinionHeardDate || !body.opinionMethod) { lacking.push('OPINION_HEARD'); }
            if (!body.ruleNotifiedDate) { lacking.push('RULE_NOTIFIED'); }
            if (!body.vendorName || !body.implementerName || !body.implementerQualification) { lacking.push('VENDOR_AND_IMPLEMENTER'); }
            if (next === 'IN_PROGRESS' && lacking.length) {
                Swal.fire({icon: 'warning', text: t('health.field.missingSteps') + ': ' + missingText(lacking)});
                return;
            }
            guardDetail(function () {
                confirmThen(t(next === 'FINISHED' ? 'health.stress.finishConfirm' : 'health.stress.startConfirm'), function () {
                    send('PUT', '/api/stress-checks/' + r.id, body).done(saved(reload));
                });
            }, [$('#roundEditForm')[0]]);
        });
        $('#ruleDocForm').on('submit', function (e) {
            e.preventDefault();
            var file = $('#ruleDoc')[0].files[0];
            var problem = pdfProblem(file);
            if (problem) { rejectFields([$('#ruleDoc')[0]], problem); return; }
            guardDetail(function () {
                upload('/api/stress-checks/' + r.id + '/rule-document', file).done(saved(reload));
            }, [this]);
        });
    }
    function showStressReport(id) {
        get('/api/stress-checks/' + id + '/report').done(function (res) { ok(res, function (d) {
            // 人数未入力は判定できないと出す（#1382同型。報告不要と言い切らない）。
            var notice = d.reportRequired === true ? ''
                : '<div class="alert alert-' + (d.reportRequired === false ? 'info' : 'warning') + ' small">'
                    + esc(t(d.reportRequired === false
                        ? 'health.report.notRequired' : 'health.report.headcountUnknown')) + '</div>';
            var html = notice
                + '<div class="table-responsive"><table class="table table-sm"><tbody>' + reportRows([
                    // 様式の番号・年度・基準日を出す（#1381）。人数は確定した対象者の数。
                    [t('health.report.form'), t('health.report.stressFormName')],
                    [t('health.field.fiscalYear'), d.fiscalYear],
                    [t('health.report.asOfDate'), d.asOfDate],
                    [t('health.report.confirmedTargets'), d.enrolledCount], [t('health.report.takenCount'), d.takenCount],
                    [t('health.report.interviewCount'), d.interviewCount],
                    [t('health.stress.groupAnalysis'), d.groupAnalysisDone ? t('common.yes') : t('common.no')],
                    [t('health.field.qualification'), d.implementerQualification || '']])
                + '</tbody></table></div>' + (d.reportRequired === true ? reportSubmitForm(d.submittedDate) : '');
            $('#stressReport').html(html);
            $('#rpRecord').on('click', function () {
                if (!checkRequired($('#rpSubmitBox')[0])) { return; }
                send('POST', '/api/stress-checks/' + id + '/report-submitted', {submittedDate: val('rpSubmitted')})
                    .done(saved(function () { showStressReport(id); }));
            });
        }); });
    }
    function loadStressDetail(id, scrollToDetail) {
        get('/api/stress-checks/' + id).done(function (res) { ok(res, function (v) {
            var targetRows = (v.targets || []).map(function (target) {
                return '<tr><td>' + target.workerId + '</td><td>' + esc(v.workerNames[target.workerId])
                    + onLeaveBadge((v.onLeaveWorkerIds || []).indexOf(target.workerId) >= 0) + '</td><td>'
                    + esc(target.invitedDate) + '</td><td>' + esc(yesNo(target.takenFlag)) + '</td><td>' + esc(target.takenDate)
                    + '</td><td>' + esc(target.reminderCount) + '</td></tr>';
            });
            var groupRows = (v.groupAnalyses || []).map(function (g) {
                // 開く権限が無い人にはリンクを出さず「登録済み」だけ出す（#1430）。
                var canOpen = (v.openableGroupAnalysisIds || []).indexOf(g.id) >= 0;
                var viewerRows = (v.groupViewers || []).filter(function (viewer) {
                    return viewer.analysisId === g.id;
                }).map(function (viewer) {
                    return '<div class="small">' + esc(t('health.stress.viewers')) + ': ' + esc(viewer.userName)
                        + ' (' + esc(t('health.field.expiresOn')) + ': ' + esc(viewer.expiresOn) + ') '
                        + '<button type="button" class="btn btn-sm btn-outline-danger" data-revoke-viewer="'
                        + g.id + ':' + viewer.userId + '">' + esc(t('health.stress.revokeViewer')) + '</button></div>';
                }).join('');
                return '<tr><td>' + esc(g.groupName) + '</td><td>' + esc(g.takenCount) + '</td><td>'
                    + esc(g.improvementNote) + '</td><td>'
                    + (g.documentId && canOpen
                        ? '<a href="/api/stress-checks/group-analyses/' + g.id + '/document/download" target="_blank" rel="noopener">' + esc(t('health.stress.groupDocumentOpen')) + '</a>'
                        : g.documentId ? '<span class="small text-muted">' + esc(t('health.stress.groupDocumentRegistered')) + '</span>' : '')
                    + viewerRows
                    + '<form class="row g-1 mt-1" data-group-doc="' + g.id + '">'
                    + '<div class="col-auto"><input class="form-control form-control-sm" type="file" accept="application/pdf" aria-label="' + esc(t('health.field.file')) + '" data-group-file="' + g.id + '"></div>'
                    + '<div class="col-auto"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.document.upload')) + '</button></div></form>'
                    + '<form class="row g-1 mt-1" data-group-viewer="' + g.id + '">'
                    + '<div class="col-auto"><select class="form-select form-select-sm" data-required="1" aria-required="true" aria-label="' + esc(t('health.stress.viewers')) + '" data-viewer-user="' + g.id + '"><option value=""></option></select></div>'
                    + '<div class="col-auto"><input class="form-control form-control-sm" type="date" data-required="1" aria-required="true" data-viewer-expires="' + g.id + '" aria-label="' + esc(t('health.field.expiresOn')) + '"></div>'
                    + '<div class="col-auto"><button class="btn btn-sm btn-outline-primary" type="submit">' + esc(t('health.stress.grantViewer')) + '</button></div></form>'
                    + '</td></tr>';
            });
            // どの事業場の何年度かを題に出す（#1460）。
            var html = card(t('health.tab.stress') + ' ' + SES.i18n.t('health.stress.roundTitle', [v.workplaceName || '', v.round.fiscalYear]) + ' #' + id,
                roundEditForm(v) + '<div class="mb-2"><button class="btn btn-sm btn-outline-primary" id="stConfirm">' + esc(t('health.stress.confirmTargets')) + '</button> '
                + '<button class="btn btn-sm btn-outline-primary" id="stInvite">' + esc(t('health.stress.invite')) + '</button> '
                + '<button class="btn btn-sm btn-outline-secondary" id="stRemind">' + esc(t('health.stress.remind')) + '</button></div>'
                + table(['ID', t('health.field.workerName'), t('health.field.invitedDate'), t('health.field.taken'), t('health.field.stressTakenDate'), t('health.field.reminders')], targetRows)
                + '<form id="stressCsvForm" class="row g-2 mt-2"><div class="col-md-4"><label class="form-label small" for="stressCsv">'
                + esc(t('health.csv.import')) + '</label><input class="form-control form-control-sm" id="stressCsv" type="file" accept=".csv"></div>'
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.csv.preview')) + '</button></div>'
                + '<div class="col-12 small text-muted">' + esc(t('health.csv.stressHeaderSample')) + '</div></form>'
                + '<div id="stressCsvPreview"></div>'
                + '<h6 class="fw-bold mt-3">' + esc(t('health.stress.groupAnalysis')) + '</h6>'
                + table([t('health.field.groupName'), t('health.field.takenCount'), t('health.field.improvementNote'), ''], groupRows)
                + '<form id="groupForm" class="row g-2">'
                + required(field('gaName', t('health.field.groupName'), 'text', '', 300))
                + required(field('gaCount', t('health.field.takenCount'), 'number'))
                + field('gaNote', t('health.field.improvementNote'), 'text', '', 10000)
                + '<div class="col-md-3"><label class="form-label small" for="gaFile">' + esc(t('health.field.file')) + '</label>'
                + '<input class="form-control form-control-sm" id="gaFile" type="file" accept="application/pdf"></div>'
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>'
                + '<h6 class="fw-bold mt-3">' + esc(t('health.report.title')) + '</h6><div id="stressReport"></div>');
            $('#healthDetail').html(html);
            captureDetail();
            // 一覧の「編集」からは詳細まで動く（#1390）。保存後の読み直しでは動かさない。
            if (scrollToDetail) {
                document.getElementById('healthDetail').scrollIntoView({block: 'start'});
            }
            bindRoundEdit(v);
            showStressReport(id);
            // 送った人数・アカウント未連携・上限で送らなかった人数をすべて出す（#1419・#1488）。
            function inviteDone(reminderOnly) {
                return function (r) { ok(r, function (result) {
                    var warnings = [];
                    if (result.skippedNoAccount > 0) {
                        // アカウントが無く届かなかった人を担当者に伝える（#1412）。
                        warnings.push(SES.i18n.t('health.stress.inviteNoAccount',
                            [result.skippedNoAccount, result.sent]));
                    }
                    if (result.skippedAtLimit > 0) {
                        warnings.push(SES.i18n.t('health.stress.reminderLimitReached',
                            [result.reminderLimit, result.skippedAtLimit, result.sent]));
                    }
                    if (warnings.length) {
                        Toast.warning(warnings.join(' '));
                    } else {
                        Toast.success(SES.i18n.t(reminderOnly
                            ? 'health.stress.reminded' : 'health.stress.invited', [result.sent]));
                    }
                    loadStressDetail(id);
                }); };
            }
            $('#stConfirm').on('click', function () { guardDetail(confirmTargets); });
            function confirmTargets() {
                send('POST', '/api/stress-checks/' + id + '/confirm-targets', {})
                    .done(function (r) { ok(r, function (result) {
                        Toast.success(SES.i18n.t('health.stress.targetsConfirmed', [result.created]));
                        loadStressDetail(id);
                    }); });
            }
            $('#stInvite').on('click', function () {
                var btn = this;
                if (btn.disabled) { return; }
                guardDetail(function () {
                    btn.disabled = true;
                    send('POST', '/api/stress-checks/' + id + '/invite', {})
                        .done(inviteDone(false))
                        .always(function () { btn.disabled = false; });
                });
            });
            $('#stRemind').on('click', function () {
                var btn = this;
                if (btn.disabled) { return; }
                guardDetail(function () {
                    btn.disabled = true;
                    send('POST', '/api/stress-checks/' + id + '/invite', {reminderOnly: true})
                        .done(inviteDone(true))
                        .always(function () { btn.disabled = false; });
                });
            });
            // 先に確認画面を出し、内容を見てから取り込む（#1374）。件数も出す。
            $('#stressCsvForm').on('submit', function (e) {
                e.preventDefault();
                var file = $('#stressCsv')[0].files[0];
                if (!file) { rejectFields([$('#stressCsv')[0]], t('health.document.choose')); return; }
                // 上限（10MB）超過は送る前に理由と分け方を示す（#1664）
                if (file.size > 10 * 1024 * 1024) { Toast.error(t('error.import.csvTooLarge')); return; }
                guardDetail(function () {
                    var fd = new FormData();
                    fd.append('file', file);
                    $.ajax({url: '/api/stress-checks/' + id + '/import-csv/preview', method: 'POST',
                        data: fd, processData: false, contentType: false})
                        .done(function (r) { ok(r, function (preview) {
                            var previewRows = (preview.rows || []).map(function (row) {
                                return '<tr><td>' + row.workerId + '</td><td>' + esc(row.workerName)
                                    + '</td><td>' + esc(yesNo(row.takenFlag)) + '</td><td>'
                                    + esc(row.takenDate) + '</td><td>'
                                    + esc(yesNo(row.existingTakenFlag)) + ' ' + esc(row.existingTakenDate)
                                    + '</td></tr>';
                            });
                            $('#stressCsvPreview').html(table(['ID', t('health.field.workerName'),
                                t('health.field.taken'), t('health.field.stressTakenDate'),
                                t('health.csv.existingTaken')], previewRows)
                                + button('btn-primary', 'id="stressCsvConfirm"', t('health.csv.confirmImport')));
                            $('#stressCsvConfirm').on('click', function () {
                                var importFd = new FormData();
                                importFd.append('file', file);
                                $.ajax({url: '/api/stress-checks/' + id + '/import-csv', method: 'POST',
                                    data: importFd, processData: false, contentType: false})
                                    .done(function (r2) { ok(r2, function (result) {
                                        Toast.success(SES.i18n.t('health.csv.imported', [result.imported]));
                                        loadStressDetail(id);
                                    }); }).fail(failed);
                            });
                        }); }).fail(failed);
                }, [this]);
            });
            $.get('/api/autocomplete/assignable-users').done(function (r) {
                if (r.code !== 200) { return; }
                document.querySelectorAll('[data-viewer-user]').forEach(function (select) {
                    select.innerHTML = '<option value=""></option>' + (r.data || []).map(function (o) {
                        return '<option value="' + o.id + '">' + esc(o.realName || o.username) + '</option>';
                    }).join('');
                });
            });
            document.querySelectorAll('[data-group-doc]').forEach(function (form) {
                form.addEventListener('submit', function (e) {
                    e.preventDefault();
                    var analysisId = form.getAttribute('data-group-doc');
                    var input = document.querySelector('[data-group-file="' + analysisId + '"]');
                    var file = input.files[0];
                    var problem = pdfProblem(file);
                    if (problem) { rejectFields([input], problem); return; }
                    guardDetail(function () {
                        upload('/api/stress-checks/group-analyses/' + analysisId + '/document', file)
                            .done(saved(function () { loadStressDetail(id); }));
                    }, [form]);
                });
            });
            document.querySelectorAll('[data-group-viewer]').forEach(function (form) {
                form.addEventListener('submit', function (e) {
                    e.preventDefault();
                    var analysisId = form.getAttribute('data-group-viewer');
                    var userId = document.querySelector('[data-viewer-user="' + analysisId + '"]').value;
                    var expiresOn = document.querySelector('[data-viewer-expires="' + analysisId + '"]').value;
                    if (!checkRequired(form)) { return; }
                    guardDetail(function () {
                        send('POST', '/api/stress-checks/group-analyses/' + analysisId + '/viewers',
                            {userId: Number(userId), expiresOn: expiresOn})
                            .done(saved(function () { loadStressDetail(id); }));
                    }, [form]);
                });
            });
            document.querySelectorAll('[data-revoke-viewer]').forEach(function (btn) {
                btn.addEventListener('click', function () {
                    var parts = btn.getAttribute('data-revoke-viewer').split(':');
                    guardDetail(function () {
                        confirmThen(t('health.stress.revokeViewerConfirm'), function () {
                            send('DELETE', '/api/stress-checks/group-analyses/' + parts[0] + '/viewers/' + parts[1], {})
                                .done(saved(function () { loadStressDetail(id); }));
                        });
                    });
                });
            });
            $('#groupForm').on('submit', function (e) {
                e.preventDefault();
                var file = $('#gaFile')[0].files[0];
                if (!checkRequired(this)) { return; }
                if (file && pdfProblem(file)) { rejectFields([$('#gaFile')[0]], pdfProblem(file)); return; }
                guardDetail(function () { saveGroup(file); }, [this]);
            });
            function saveGroup(file) {
                send('POST', '/api/stress-checks/' + id + '/group-analyses', {
                    groupName: val('gaName'), takenCount: num('gaCount'),
                    improvementNote: val('gaNote')
                }).done(function (r) { ok(r, function (created) {
                    if (!file || !created || !created.id) {
                        Toast.success(t('common.msg.saved')); loadStressDetail(id); return;
                    }
                    var fd = new FormData();
                    fd.append('file', file);
                    $.ajax({url: '/api/stress-checks/group-analyses/' + created.id + '/document',
                        method: 'POST', data: fd, processData: false, contentType: false})
                        .done(function (r2) { ok(r2, function () { Toast.success(t('common.msg.saved')); loadStressDetail(id); }); }).fail(failed);
                }); });
            }
        }); });
    }

    $(function () {
        if (tab === 'checkups') { loadCheckups(); }
        else if (tab === 'interviews') { loadInterviews(); }
        else if (tab === 'stress') { loadStress(); }
        else { loadWorkers(); }
    });
}(window, jQuery));
