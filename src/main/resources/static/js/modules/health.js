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
    function field(id, label, type, value) {
        return '<div class="col-md-3"><label class="form-label small">' + esc(label) + '</label>'
            + '<input class="form-control form-control-sm" id="' + id + '" type="' + (type || 'text') + '" value="' + esc(value || '') + '"></div>';
    }
    function selectField(id, label) {
        return '<div class="col-md-3"><label class="form-label small">' + esc(label) + '</label>'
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
    function loadWorkplaceOptions(id) {
        // 選択肢が取れない権限でも画面自体は開けるよう、ここではエラーを出さない。
        $.get('/api/health-workers/foundation').done(function (res) {
            if (res.code === 200 && res.data) {
                fillSelect(id, (res.data.workplaces || []).map(function (v) { return v.workplace; }),
                    function (w) { return w.name; });
            }
        });
    }
    function val(id) { var v = $('#' + id).val(); return v === '' ? null : v; }
    // 年度は4月始まり（1〜3月は前年度）。
    function fiscalYear() { var d = new Date(); return d.getMonth() >= 3 ? d.getFullYear() : d.getFullYear() - 1; }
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

    // ---------- 対象者・事業場 ----------
    function loadWorkers() {
        get('/api/health-workers/foundation').done(function (res) { ok(res, function (data) {
            var wpRows = (data.workplaces || []).map(function (v) {
                var w = v.workplace;
                return '<tr><td>' + esc(w.name) + '</td><td>' + esc(w.address) + '</td><td>' + esc(w.confirmedHeadcount)
                    + (v.fiftyOrMore ? ' <span class="badge bg-warning text-dark">50+</span>' : '') + '</td><td>' + v.workerCount + '</td><td>'
                    + esc(w.industrialPhysicianName || w.referralName) + '</td></tr>';
            });
            var html = card(t('health.workplace.title'),
                '<p class="small text-muted">' + esc(t('health.workplace.headcountNote')) + '</p>'
                + table([t('health.field.name'), t('health.field.address'), t('health.field.headcount'), t('health.field.workerCount'), t('health.field.physician')], wpRows)
                + '<form id="wpForm" class="row g-2">'
                + field('wpName', t('health.field.name')) + field('wpAddress', t('health.field.address'))
                + field('wpIndustry', t('health.field.industry')) + field('wpHeadcount', t('health.field.headcount'), 'number')
                + field('wpHeadcountOn', t('health.field.headcountOn'), 'date')
                + field('wpPhysician', t('health.field.physician')) + field('wpPhysicianAff', t('health.field.physicianAffiliation'))
                + field('wpReferral', t('health.field.referral'))
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            html += card(t('health.policy.title'),
                '<p class="small ' + (data.policyEffective ? 'text-success' : 'text-danger') + '">'
                + esc(data.policyEffective ? t('health.policy.effective') : t('health.policy.missing')) + '</p>'
                + table([t('health.field.version'), t('health.field.decidedOn'), t('health.field.notifiedOn')],
                    (data.policies || []).map(function (p) {
                        return '<tr><td>' + esc(p.versionLabel) + '</td><td>' + esc(p.decidedOn) + '</td><td>' + esc(p.notifiedOn) + '</td></tr>';
                    }))
                + '<form id="policyForm" class="row g-2" enctype="multipart/form-data">'
                + field('polVersion', t('health.field.version')) + field('polDecided', t('health.field.decidedOn'), 'date')
                + field('polNotified', t('health.field.notifiedOn'), 'date')
                + '<div class="col-md-3"><label class="form-label small">' + esc(t('health.field.file')) + '</label><input class="form-control form-control-sm" id="polFile" type="file" accept="application/pdf"></div>'
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            html += card(t('health.retention.title'),
                table([t('health.field.kind'), t('health.field.years')],
                    (data.retention || []).map(function (r) {
                        return '<tr><td>' + esc(r.recordKind) + '</td><td>' + esc(r.retentionYears) + '</td></tr>';
                    })));
            $('#healthMain').html(html);
            $('#wpForm').on('submit', function (e) {
                e.preventDefault();
                send('POST', '/api/health-workers/workplaces', {
                    name: val('wpName'), address: val('wpAddress'), industry: val('wpIndustry'),
                    confirmedHeadcount: num('wpHeadcount'), headcountConfirmedOn: val('wpHeadcountOn'),
                    industrialPhysicianName: val('wpPhysician'),
                    industrialPhysicianAffiliation: val('wpPhysicianAff'), referralName: val('wpReferral')
                }).done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadWorkers(); }); });
            });
            $('#policyForm').on('submit', function (e) {
                e.preventDefault();
                var fd = new FormData();
                fd.append('versionLabel', val('polVersion') || '');
                fd.append('decidedOn', val('polDecided') || '');
                if (val('polNotified')) { fd.append('notifiedOn', val('polNotified')); }
                var f = $('#polFile')[0].files[0];
                if (f) { fd.append('file', f); }
                $.ajax({url: '/api/health-workers/policies', method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadWorkers(); }); }).fail(failed);
            });
            loadWorkerList(data.workplaces || []);
        }); });
    }
    function loadWorkerList(workplaces) {
        get('/api/health-workers').done(function (res) { ok(res, function (rows) {
            var body = (rows || []).map(function (v) {
                var w = v.worker;
                return '<tr><td>' + w.id + '</td><td>' + esc(w.displayName) + '</td><td>' + esc(w.workerType) + '</td><td>'
                    + esc(v.checkupEligibility) + ' <span class="text-muted small">' + esc(v.checkupReason) + '</span>'
                    + (v.checkupRecommended ? ' <span class="badge bg-info text-dark">' + esc(t('health.recommended')) + '</span>' : '')
                    + '</td><td>' + esc(v.stressEligibility) + '</td><td>' + esc(v.specificEligibility) + '</td></tr>';
            });
            var html = card(t('health.worker.title'),
                table(['ID', t('health.field.name'), t('health.field.type'), t('health.tab.checkups'), t('health.tab.stress'), t('health.specific')], body)
                + '<form id="workerForm" class="row g-2">'
                + selectField('wkEngineerId', t('health.field.engineerId'))
                + selectField('wkUserId', t('health.field.userId'))
                + field('wkName', t('health.field.name')) + field('wkBirth', t('health.field.birthDate'), 'date')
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
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            $('#healthDetail').html(html);
            fillSelect('wkWorkplaceId', (workplaces || []).map(function (v) { return v.workplace; }),
                function (w) { return w.name; });
            $.get('/api/autocomplete/engineer-options').done(function (r) {
                if (r.code === 200) { fillSelect('wkEngineerId', r.data, function (o) { return o.name; }); }
            });
            $.get('/api/autocomplete/assignable-users').done(function (r) {
                if (r.code === 200) {
                    fillSelect('wkUserId', r.data, function (o) { return o.realName || o.username; });
                }
            });
            $('#workerForm').on('submit', function (e) {
                e.preventDefault();
                send('POST', '/api/health-workers', {
                    engineerId: num('wkEngineerId'), userId: num('wkUserId'), displayName: val('wkName'),
                    birthDate: val('wkBirth'), hireDate: val('wkHire'), workplaceId: num('wkWorkplaceId'),
                    weeklyScheduledMinutes: num('wkWeekly'), standardWeeklyMinutes: num('wkStandard'),
                    expectedEmploymentMonths: num('wkExpected'),
                    indefiniteFlag: $('#wkIndefinite').prop('checked') ? 1 : 0,
                    specificWorkFlag: $('#wkSpecific').prop('checked') ? 1 : 0,
                    specificWorkSince: val('wkSpecificSince'),
                    priorCheckupDate: val('wkPriorCheckup'), priorStressCheckDate: val('wkPriorStress')
                }).done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadWorkers(); }); });
            });
        }); });
    }

    // ---------- 健康診断 ----------
    function loadCheckups() {
        var year = fiscalYear();
        get('/api/health-checks', {fiscalYear: year}).done(function (res) { ok(res, function (data) {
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
                return '<tr><td>' + c.id + '</td><td>' + esc(v.workerName) + '</td><td>' + esc(c.checkupType) + '</td><td>'
                    + esc(c.status) + '</td><td>' + esc(c.dueUnknownFlag ? t('health.dueUnknown') : c.dueDate) + '</td><td>'
                    + esc(c.takenDate) + '</td><td>' + esc(c.findingFlag == null ? '' : c.findingFlag) + '</td>'
                    + '<td><button class="btn btn-sm btn-outline-primary" data-checkup="' + c.id + '">' + esc(t('common.btn.edit')) + '</button></td></tr>';
            });
            var html = card(t('health.tab.checkups'),
                '<form id="planForm" class="row g-2 mb-3">'
                + selectField('planWorkplaceId', t('health.field.workplaceId'))
                + field('planYear', t('health.field.fiscalYear'), 'number', year)
                + '<div class="col-md-3"><label class="form-label small">' + esc(t('health.field.type')) + '</label>'
                + '<select class="form-select form-select-sm" id="planType"><option>PERIODIC</option><option>HIRE</option><option>SPECIFIC</option><option>OVERSEAS_BEFORE</option><option>OVERSEAS_AFTER</option></select></div>'
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('health.plan.create')) + '</button></div></form>'
                + table(['ID', t('health.field.name'), t('health.field.type'), t('health.field.status'), t('health.field.dueDate'), t('health.field.takenDate'), t('health.field.finding'), ''], rows)
                + '<form id="checkupCsvForm" class="row g-2 mt-3"><div class="col-md-4"><label class="form-label small">'
                + esc(t('health.csv.import')) + '</label><input class="form-control form-control-sm" id="checkupCsv" type="file" accept=".csv"></div>'
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.csv.import')) + '</button></div></form>');
            $('#healthMain').html(html);
            loadWorkplaceOptions('planWorkplaceId');
            $('#planForm').on('submit', function (e) {
                e.preventDefault();
                send('POST', '/api/health-checks/plan', {
                    workplaceId: num('planWorkplaceId'), fiscalYear: num('planYear'), checkupType: val('planType')
                }).done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadCheckups(); }); });
            });
            $('#checkupCsvForm').on('submit', function (e) {
                e.preventDefault();
                var fd = new FormData();
                fd.append('file', $('#checkupCsv')[0].files[0]);
                $.ajax({url: '/api/health-checks/import-csv', method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadCheckups(); }); }).fail(failed);
            });
            $('#healthMain').off('click', '[data-checkup]').on('click', '[data-checkup]', function () {
                loadCheckupDetail($(this).attr('data-checkup'));
            });
        }); });
    }
    function loadCheckupDetail(id) {
        get('/api/health-checks/' + id).done(function (res) { ok(res, function (v) {
            var c = v.checkup;
            var itemRows = (v.itemDefs || []).map(function (d) {
                var existing = (v.items || []).find(function (i) { return i.itemCode === d.itemCode; }) || {};
                // 未入力の項目は空のままにする。全項目DONEで送ると、予定の保存まで
                // 結果登録とみなされ、規程が無い間は保存できない（中2）。
                return '<tr><td>' + esc(d.itemName) + '</td><td><select class="form-select form-select-sm" data-item-status="' + esc(d.itemCode) + '">'
                    + '<option value=""' + (!existing.resultStatus ? ' selected' : '') + '>-</option>'
                    + ['DONE', 'OMITTED_BY_DOCTOR', 'SUBSTITUTED'].map(function (s) {
                        return '<option' + (existing.resultStatus === s ? ' selected' : '') + '>' + s + '</option>';
                    }).join('') + '</select></td>'
                    + '<td><input class="form-control form-control-sm" data-item-reason="' + esc(d.itemCode) + '" value="' + esc(existing.omitReason) + '"></td>'
                    + '<td><select class="form-select form-select-sm" data-item-finding="' + esc(d.itemCode) + '">'
                    + '<option value="">-</option><option value="0"' + (existing.findingFlag === 0 ? ' selected' : '') + '>0</option>'
                    + '<option value="1"' + (existing.findingFlag === 1 ? ' selected' : '') + '>1</option></select></td></tr>';
            });
            var html = card(t('health.checkup.detail') + ' #' + c.id + ' ' + esc(v.workerName),
                '<form id="checkupForm" class="row g-2">'
                + '<div class="col-md-3"><label class="form-label small">' + esc(t('health.field.status')) + '</label>'
                + '<select class="form-select form-select-sm" id="ckStatus">'
                + ['UNBOOKED', 'BOOKED', 'TAKEN', 'RESULT_RECEIVED', 'COMPLETED', 'EXCLUDED'].map(function (s) {
                    return '<option' + (c.status === s ? ' selected' : '') + '>' + s + '</option>';
                }).join('') + '</select></div>'
                + field('ckAppointment', t('health.field.appointmentDate'), 'date', c.appointmentDate)
                + field('ckTaken', t('health.field.takenDate'), 'date', c.takenDate)
                + field('ckInstitution', t('health.field.institution'), 'text', c.institutionName)
                + field('ckResultReceived', t('health.field.resultReceivedDate'), 'date', c.resultReceivedDate)
                + field('ckNotified', t('health.field.notifiedDate'), 'date', c.notifiedDate)
                + field('ckFinding', t('health.field.finding'), 'number', c.findingFlag)
                + field('ckOpinionDate', t('health.field.opinionDate'), 'date', c.opinionDate)
                + field('ckDoctor', t('health.field.doctorName'), 'text', c.doctorName)
                + field('ckWorkCategory', t('health.field.workCategory'), 'text', c.workCategory)
                + field('ckMeasureDate', t('health.field.measureDate'), 'date', c.measureDate)
                + field('ckExcludedReason', t('health.field.excludedReason'), 'text', c.excludedReason)
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.doctorOpinion')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ckOpinion">' + esc(c.doctorOpinion) + '</textarea></div>'
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.measure')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ckMeasure">' + esc(c.measureText) + '</textarea></div>'
                + '</form>'
                + table([t('health.field.item'), t('health.field.status'), t('health.field.omitReason'), t('health.field.finding')], itemRows)
                + '<button class="btn btn-sm btn-primary" id="ckSave" type="button">' + esc(t('common.btn.save')) + '</button> '
                + (c.documentId ? '<a class="btn btn-sm btn-outline-secondary" href="/api/health-checks/' + c.id + '/document/download">' + esc(t('health.document.download')) + '</a>' : '')
                + '<form id="ckDocForm" class="row g-2 mt-3"><div class="col-md-4"><input class="form-control form-control-sm" id="ckDoc" type="file" accept="application/pdf"></div>'
                + '<div class="col-md-3"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.document.upload')) + '</button></div></form>');
            $('#healthDetail').html(html);
            $('#ckSave').on('click', function () {
                var items = (v.itemDefs || []).map(function (d) {
                    var finding = $('[data-item-finding="' + d.itemCode + '"]').val();
                    return {
                        itemCode: d.itemCode,
                        resultStatus: $('[data-item-status="' + d.itemCode + '"]').val() || null,
                        omitReason: $('[data-item-reason="' + d.itemCode + '"]').val() || null,
                        findingFlag: finding === '' ? null : Number(finding)
                    };
                }).filter(function (item) { return item.resultStatus; });
                var checkup = Object.assign({}, c, {
                    status: val('ckStatus'), appointmentDate: val('ckAppointment'), takenDate: val('ckTaken'),
                    institutionName: val('ckInstitution'), resultReceivedDate: val('ckResultReceived'),
                    notifiedDate: val('ckNotified'), findingFlag: num('ckFinding'),
                    opinionDate: val('ckOpinionDate'), doctorName: val('ckDoctor'),
                    workCategory: val('ckWorkCategory'), measureDate: val('ckMeasureDate'),
                    excludedReason: val('ckExcludedReason'),
                    doctorOpinion: $('#ckOpinion').val() || null, measureText: $('#ckMeasure').val() || null
                });
                send('PUT', '/api/health-checks/' + id, {checkup: checkup, items: items})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadCheckups(); loadCheckupDetail(id); }); });
            });
            $('#ckDocForm').on('submit', function (e) {
                e.preventDefault();
                var fd = new FormData();
                fd.append('file', $('#ckDoc')[0].files[0]);
                $.ajax({url: '/api/health-checks/' + id + '/document', method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadCheckupDetail(id); }); }).fail(failed);
            });
        }); });
    }

    // ---------- 面接指導 ----------
    function loadInterviews() {
        get('/api/doctor-interviews/candidates').done(function (res) { ok(res, function (candidates) {
            var rows = (candidates || []).map(function (c) {
                return '<tr><td>' + esc(c.workerName) + '</td><td>' + esc(c.month) + '</td><td>'
                    + esc(c.unknownHours ? t('health.hoursUnknown') : c.workedMinutes) + '</td><td>'
                    + esc(c.excessMinutes) + (c.provisional ? ' <span class="badge bg-secondary">' + esc(t('health.provisional')) + '</span>' : '')
                    + (c.lateNightHint ? ' <span class="badge bg-info text-dark">' + esc(t('health.lateNightHint')) + '</span>' : '')
                    + '</td><td>' + (c.excessMinutes > 0
                        ? '<button class="btn btn-sm btn-outline-primary" data-create-interview="' + c.workerId + '" data-month="' + esc(c.month) + '">' + esc(t('health.interview.createAndNotify')) + '</button>' : '')
                    + '</td></tr>';
            });
            $('#healthMain').html(card(t('health.interview.candidates'),
                table([t('health.field.name'), t('health.field.month'), t('health.field.workedMinutes'), t('health.field.excessMinutes'), ''], rows)));
            $('#healthMain').off('click', '[data-create-interview]').on('click', '[data-create-interview]', function () {
                send('POST', '/api/doctor-interviews/create', {
                    workerId: Number($(this).attr('data-create-interview')),
                    month: $(this).attr('data-month'), notifyWorker: true
                }).done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadInterviews(); }); });
            });
            get('/api/doctor-interviews').done(function (r2) { ok(r2, function (list) {
                var body = (list || []).map(function (v) {
                    var i = v.interview;
                    return '<tr><td>' + i.id + '</td><td>' + esc(v.workerName) + '</td><td>' + esc(i.triggerType) + '</td><td>'
                        + esc(i.status) + '</td><td>' + esc(i.requestedDate) + '</td><td>' + esc(i.implementedDate) + '</td>'
                        + '<td><button class="btn btn-sm btn-outline-primary" data-interview="' + i.id + '">' + esc(t('common.btn.edit')) + '</button></td></tr>';
                });
                $('#healthDetail').html(card(t('health.tab.interviews'),
                    table(['ID', t('health.field.name'), t('health.field.type'), t('health.field.status'), t('health.field.requestedDate'), t('health.field.implementedDate'), ''], body)));
                $('#healthDetail').off('click', '[data-interview]').on('click', '[data-interview]', function () {
                    loadInterviewDetail($(this).attr('data-interview'));
                });
            }); });
        }); });
    }
    function loadInterviewDetail(id) {
        get('/api/doctor-interviews/' + id).done(function (res) { ok(res, function (v) {
            var i = v.interview;
            var html = card(t('health.tab.interviews') + ' #' + i.id + ' ' + esc(v.workerName),
                '<form id="interviewForm" class="row g-2">'
                + field('ivStatus', t('health.field.status'), 'text', i.status)
                + field('ivScheduled', t('health.field.scheduledAt'), 'datetime-local', i.scheduledAt ? String(i.scheduledAt).slice(0, 16) : '')
                + field('ivImplemented', t('health.field.implementedDate'), 'date', i.implementedDate)
                + field('ivDoctor', t('health.field.doctorName'), 'text', i.doctorName)
                + field('ivDoctorAff', t('health.field.doctorAffiliation'), 'text', i.doctorAffiliation)
                + field('ivWorkCategory', t('health.field.workCategory'), 'text', i.workCategory)
                + field('ivOpinionDate', t('health.field.opinionDate'), 'date', i.opinionDate)
                + field('ivMeasureDate', t('health.field.measureDate'), 'date', i.measureDate)
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.doctorOpinion')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ivOpinion">' + esc(i.doctorOpinion) + '</textarea></div>'
                + '<div class="col-12"><label class="form-label small">' + esc(t('health.field.measure')) + '</label>'
                + '<textarea class="form-control form-control-sm" id="ivMeasure">' + esc(i.measureText) + '</textarea></div>'
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            $('#healthDetail').append(html);
            $('#interviewForm').on('submit', function (e) {
                e.preventDefault();
                var body = Object.assign({}, i, {
                    status: val('ivStatus'), scheduledAt: val('ivScheduled'),
                    implementedDate: val('ivImplemented'), doctorName: val('ivDoctor'),
                    doctorAffiliation: val('ivDoctorAff'), workCategory: val('ivWorkCategory'),
                    opinionDate: val('ivOpinionDate'), measureDate: val('ivMeasureDate'),
                    doctorOpinion: $('#ivOpinion').val() || null, measureText: $('#ivMeasure').val() || null
                });
                send('PUT', '/api/doctor-interviews/' + id, body)
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadInterviews(); }); });
            });
        }); });
    }

    // ---------- ストレスチェック ----------
    function loadStress() {
        get('/api/stress-checks').done(function (res) { ok(res, function (rounds) {
            var rows = (rounds || []).map(function (v) {
                var r = v.round;
                return '<tr><td>' + r.id + '</td><td>' + esc(v.workplaceName) + '</td><td>' + esc(r.fiscalYear) + '</td><td>'
                    + esc(r.status) + '</td><td>' + esc(v.obligation) + '</td><td>'
                    + esc((v.missingSteps || []).join(', ')) + '</td>'
                    + '<td><button class="btn btn-sm btn-outline-primary" data-round="' + r.id + '">' + esc(t('common.btn.edit')) + '</button></td></tr>';
            });
            var html = card(t('health.tab.stress'),
                table(['ID', t('health.field.workplace'), t('health.field.fiscalYear'), t('health.field.status'), t('health.field.obligation'), t('health.field.missingSteps'), ''], rows)
                + '<form id="roundForm" class="row g-2">'
                + selectField('rdWorkplaceId', t('health.field.workplaceId'))
                + field('rdYear', t('health.field.fiscalYear'), 'number', fiscalYear())
                + field('rdPolicyNotified', t('health.field.policyNotifiedDate'), 'date')
                + field('rdOpinionHeard', t('health.field.opinionHeardDate'), 'date')
                + field('rdOpinionMethod', t('health.field.opinionMethod'))
                + field('rdRuleNotified', t('health.field.ruleNotifiedDate'), 'date')
                + field('rdVendor', t('health.field.vendor'))
                + field('rdImplementer', t('health.field.implementer'))
                + field('rdQualification', t('health.field.qualification'))
                + field('rdPeriodFrom', t('health.field.periodFrom'), 'date')
                + field('rdPeriodTo', t('health.field.periodTo'), 'date')
                + field('rdCustodian', t('health.field.resultCustodian'))
                + '<div class="col-md-3"><label class="form-label small">' + esc(t('health.field.status')) + '</label>'
                + '<select class="form-select form-select-sm" id="rdStatus"><option>PLANNING</option><option>IN_PROGRESS</option><option>FINISHED</option></select></div>'
                + '<div class="col-12"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            $('#healthMain').html(html);
            loadWorkplaceOptions('rdWorkplaceId');
            $('#roundForm').on('submit', function (e) {
                e.preventDefault();
                send('POST', '/api/stress-checks', {
                    workplaceId: num('rdWorkplaceId'), fiscalYear: num('rdYear'),
                    policyNotifiedDate: val('rdPolicyNotified'), opinionHeardDate: val('rdOpinionHeard'),
                    opinionMethod: val('rdOpinionMethod'), ruleNotifiedDate: val('rdRuleNotified'),
                    vendorName: val('rdVendor'), implementerName: val('rdImplementer'),
                    implementerQualification: val('rdQualification'),
                    periodFrom: val('rdPeriodFrom'), periodTo: val('rdPeriodTo'),
                    resultCustodian: val('rdCustodian'), status: val('rdStatus')
                }).done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadStress(); }); });
            });
            $('#healthMain').off('click', '[data-round]').on('click', '[data-round]', function () {
                loadStressDetail($(this).attr('data-round'));
            });
        }); });
    }
    function loadStressDetail(id) {
        get('/api/stress-checks/' + id).done(function (res) { ok(res, function (v) {
            var targetRows = (v.targets || []).map(function (target) {
                return '<tr><td>' + target.workerId + '</td><td>' + esc(v.workerNames[target.workerId]) + '</td><td>'
                    + esc(target.invitedDate) + '</td><td>' + esc(target.takenFlag) + '</td><td>' + esc(target.takenDate)
                    + '</td><td>' + esc(target.reminderCount) + '</td></tr>';
            });
            var groupRows = (v.groupAnalyses || []).map(function (g) {
                return '<tr><td>' + esc(g.groupName) + '</td><td>' + esc(g.takenCount) + '</td><td>'
                    + esc(g.improvementNote) + '</td><td>'
                    + (g.documentId ? '<a href="/api/stress-checks/group-analyses/' + g.id + '/document/download">' + esc(t('health.document.download')) + '</a>' : '')
                    + '<form class="row g-1 mt-1" data-group-doc="' + g.id + '">'
                    + '<div class="col-auto"><input class="form-control form-control-sm" type="file" accept="application/pdf" data-group-file="' + g.id + '"></div>'
                    + '<div class="col-auto"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.document.upload')) + '</button></div></form>'
                    + '<form class="row g-1 mt-1" data-group-viewer="' + g.id + '">'
                    + '<div class="col-auto"><select class="form-select form-select-sm" data-viewer-user="' + g.id + '"><option value=""></option></select></div>'
                    + '<div class="col-auto"><input class="form-control form-control-sm" type="date" data-viewer-expires="' + g.id + '" aria-label="' + esc(t('health.field.expiresOn')) + '"></div>'
                    + '<div class="col-auto"><button class="btn btn-sm btn-outline-primary" type="submit">' + esc(t('health.stress.grantViewer')) + '</button></div></form>'
                    + '</td></tr>';
            });
            var html = card(t('health.tab.stress') + ' #' + id,
                '<div class="mb-2"><button class="btn btn-sm btn-outline-primary" id="stConfirm">' + esc(t('health.stress.confirmTargets')) + '</button> '
                + '<button class="btn btn-sm btn-outline-primary" id="stInvite">' + esc(t('health.stress.invite')) + '</button> '
                + '<button class="btn btn-sm btn-outline-secondary" id="stRemind">' + esc(t('health.stress.remind')) + '</button></div>'
                + table(['ID', t('health.field.name'), t('health.field.invitedDate'), t('health.field.taken'), t('health.field.takenDate'), t('health.field.reminders')], targetRows)
                + '<form id="stressCsvForm" class="row g-2 mt-2"><div class="col-md-4"><input class="form-control form-control-sm" id="stressCsv" type="file" accept=".csv"></div>'
                + '<div class="col-md-3"><button class="btn btn-sm btn-secondary" type="submit">' + esc(t('health.csv.import')) + '</button></div></form>'
                + '<h6 class="fw-bold mt-3">' + esc(t('health.stress.groupAnalysis')) + '</h6>'
                + table([t('health.field.groupName'), t('health.field.takenCount'), t('health.field.improvementNote'), ''], groupRows)
                + '<form id="groupForm" class="row g-2">'
                + field('gaName', t('health.field.groupName')) + field('gaCount', t('health.field.takenCount'), 'number')
                + field('gaNote', t('health.field.improvementNote'))
                + '<div class="col-md-3"><label class="form-label small">' + esc(t('health.field.file')) + '</label>'
                + '<input class="form-control form-control-sm" id="gaFile" type="file" accept="application/pdf"></div>'
                + '<div class="col-md-3 align-self-end"><button class="btn btn-sm btn-primary" type="submit">' + esc(t('common.btn.save')) + '</button></div></form>');
            $('#healthDetail').html(html);
            $('#stConfirm').on('click', function () {
                send('POST', '/api/stress-checks/' + id + '/confirm-targets', {})
                    .done(function (r) { ok(r, function () { loadStressDetail(id); }); });
            });
            $('#stInvite').on('click', function () {
                send('POST', '/api/stress-checks/' + id + '/invite', {})
                    .done(function (r) { ok(r, function () { loadStressDetail(id); }); });
            });
            $('#stRemind').on('click', function () {
                send('POST', '/api/stress-checks/' + id + '/invite', {reminderOnly: true})
                    .done(function (r) { ok(r, function () { loadStressDetail(id); }); });
            });
            $('#stressCsvForm').on('submit', function (e) {
                e.preventDefault();
                var fd = new FormData();
                fd.append('file', $('#stressCsv')[0].files[0]);
                $.ajax({url: '/api/stress-checks/' + id + '/import-csv', method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadStressDetail(id); }); }).fail(failed);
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
                    var file = document.querySelector('[data-group-file="' + analysisId + '"]').files[0];
                    if (!file) { return; }
                    var fd = new FormData();
                    fd.append('file', file);
                    $.ajax({url: '/api/stress-checks/group-analyses/' + analysisId + '/document',
                        method: 'POST', data: fd, processData: false, contentType: false})
                        .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); loadStressDetail(id); }); }).fail(failed);
                });
            });
            document.querySelectorAll('[data-group-viewer]').forEach(function (form) {
                form.addEventListener('submit', function (e) {
                    e.preventDefault();
                    var analysisId = form.getAttribute('data-group-viewer');
                    var userId = document.querySelector('[data-viewer-user="' + analysisId + '"]').value;
                    var expiresOn = document.querySelector('[data-viewer-expires="' + analysisId + '"]').value;
                    if (!userId || !expiresOn) { return; }
                    send('POST', '/api/stress-checks/group-analyses/' + analysisId + '/viewers',
                        {userId: Number(userId), expiresOn: expiresOn})
                        .done(function (r) { ok(r, function () { Toast.success(t('common.msg.saved')); }); });
                });
            });
            $('#groupForm').on('submit', function (e) {
                e.preventDefault();
                var file = $('#gaFile')[0].files[0];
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
            });
        }); });
    }

    $(function () {
        if (tab === 'checkups') { loadCheckups(); }
        else if (tab === 'interviews') { loadInterviews(); }
        else if (tab === 'stress') { loadStress(); }
        else { loadWorkers(); }
    });
}(window, jQuery));
