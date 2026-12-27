// 自分の健康（#1260〜#1263）。自分の分だけ。申出の窓口と、誰が見たか。
(function (window, $) {
    'use strict';
    function t(key) { return SES.i18n.t(key); }
    function esc(v) { return SES.escapeHtml(v == null ? '' : String(v)); }
    function failed(xhr) { Toast.error((xhr && xhr.responseJSON && xhr.responseJSON.message) || t('common.msg.networkError')); }
    function label(prefix, code) { return code == null || code === '' ? '' : t(prefix + code); }
    // 内部形式（2026-12-25T20:48:20）を画面の形（2026/12/25 20:48）にする（#1337）。
    function dateTime(value) {
        if (!value) { return ''; }
        return String(value).replace('T', ' ').slice(0, 16).replace(/-/g, '/');
    }
    function duration(minutes) {
        if (minutes == null) { return ''; }
        return Math.floor(minutes / 60) + t('health.unit.hour') + (minutes % 60) + t('health.unit.minute');
    }
    function card(title, body) {
        return '<div class="card mb-3"><div class="card-body"><h6 class="fw-bold">' + esc(title) + '</h6>' + body + '</div></div>';
    }
    function table(headers, rows) {
        return '<div class="table-responsive"><table class="table table-sm align-middle"><thead><tr>'
            + headers.map(function (h) { return '<th>' + esc(h) + '</th>'; }).join('')
            + '</tr></thead><tbody>' + (rows.length ? rows.join('') : '<tr><td colspan="' + headers.length + '" class="text-muted text-center py-3">' + esc(t('common.msg.noData')) + '</td></tr>')
            + '</tbody></table></div>';
    }
    // 失敗を数秒のお知らせだけで終わらせず、「もう一度」を画面に残す（#1455）。
    function showLoadFailed() {
        var box = document.getElementById('profileHealthMain');
        box.innerHTML = '<div class="text-center small py-4"></div>';
        SES.listLoadError.show(box.firstChild, 1, load);
    }
    function load() {
        $.get('/api/profile/health').done(function (res) {
            if (res.code !== 200) { Toast.error(res.message); showLoadFailed(); return; }
            var data = res.data;
            var policy = data.effectivePolicy;
            var policyCard = policy
                ? card(t('health.policy.title'),
                    '<dl class="row g-2 mb-0 small">'
                    + '<dt class="col-12 col-sm-4 text-muted">' + esc(t('health.field.version')) + '</dt>'
                    + '<dd class="col-12 col-sm-8 mb-0 text-break">' + esc(policy.versionLabel) + '</dd>'
                    + '<dt class="col-12 col-sm-4 text-muted">' + esc(t('health.field.effectiveFrom')) + '</dt>'
                    + '<dd class="col-12 col-sm-8 mb-0">' + esc(policy.effectiveFrom || '-') + '</dd>'
                    + '<dt class="col-12 col-sm-4 text-muted">' + esc(t('health.field.notifiedOn')) + '</dt>'
                    + '<dd class="col-12 col-sm-8 mb-0">' + esc(policy.notifiedOn) + '</dd>'
                    + '</dl>'
                    + (policy.hasDocument
                        ? '<div class="mt-2"><a href="/api/profile/health/policy/download" target="_blank" rel="noopener">'
                            + esc(t('health.document.open')) + '</a></div>'
                        : ''))
                : '';
            // 集団分析の閲覧者に指名された人・健康情報の担当者は、対象者として
            // 登録されていなくても開ける結果への入口が要る（#1429）。
            // 有効な取扱い方針は全員が対象のため、未登録の人にも出す（#1534 KA-23b）。
            if (!data.worker && !(data.groupAnalyses || []).length) {
                $('#profileHealthMain').html(policyCard + card(t('health.profile.title'),
                    '<p class="text-muted mb-0">' + esc(t('health.profile.notRegistered')) + '</p>'));
                return;
            }
            var checkupRows = (data.checkups || []).map(function (v) {
                var c = v.checkup;
                return '<tr><td>' + esc(label('health.checkupType.', c.checkupType)) + '</td><td>' + esc(label('health.checkupStatus.', c.status)) + '</td><td>' + esc(c.dueDate)
                    + '</td><td>' + esc(c.takenDate) + '</td><td>'
                    + (c.documentId ? '<a href="/api/profile/health/checkups/' + c.id + '/document/download">' + esc(t('health.document.download')) + '</a>' : '')
                    + (c.submittedStatus ? ' <span class="badge ' + (c.submittedStatus === 'REJECTED' ? 'bg-danger' : 'bg-secondary') + '">'
                        + esc(t('health.submission.' + c.submittedStatus)) + '</span>' : '')
                    + (c.submittedStatus === 'REJECTED' ? ' <span class="small text-warning">' + esc(t('health.submission.resubmit')) + '</span>' : '')
                    + ' <form class="d-inline" data-submit-doc="' + c.id + '"><input type="file" accept="application/pdf" class="form-control form-control-sm d-inline-block w-auto">'
                    + '<button class="btn btn-sm btn-outline-secondary" type="submit">' + esc(t('health.profile.submitDocument')) + '</button></form>'
                    + '</td></tr>';
            });
            var interviewRows = (data.interviews || []).map(function (v) {
                var i = v.interview;
                return '<tr><td>' + esc(label('health.trigger.', i.triggerType)) + '</td><td>' + esc(label('health.interviewStatus.', i.status)) + '</td><td>'
                    + esc(i.targetMonth ? String(i.targetMonth).slice(0, 7) : '') + '</td><td>' + esc(duration(i.excessMinutes)) + '</td><td>'
                    + esc(dateTime(i.scheduledAt)) + '</td><td>' + esc(i.implementedDate) + '</td><td>'
                    + (i.requestedFlag === 1 || i.implementedDate || ['IMPLEMENTED', 'OPINION_HEARD', 'MEASURED'].indexOf(i.status) >= 0 ? '' : '<button class="btn btn-sm btn-outline-primary" data-request="' + i.id + '">' + esc(t('health.profile.requestInterview')) + '</button>')
                    + '</td></tr>';
            });
            var stressRows = (data.stressTargets || []).map(function (v) {
                return '<tr><td>' + esc(v.fiscalYear) + '</td><td>' + esc(v.periodFrom) + ' - ' + esc(v.periodTo)
                    + '</td><td>' + esc(label('health.yesNo.', v.target.takenFlag)) + '</td></tr>';
            });
            var logRows = (data.accessLogs || []).map(function (log) {
                return '<tr><td>' + esc(dateTime(log.createdAt)) + '</td><td>' + esc(log.actorName) + '</td><td>'
                    + esc(label('health.accessCategory.', log.category)) + '</td><td>' + esc(label('health.accessAction.', log.actionKind)) + '</td></tr>';
            });
            var groupRows = (data.groupAnalyses || []).map(function (g) {
                return '<tr><td>' + esc(g.workplaceName) + '</td><td>' + esc(g.fiscalYear) + '</td><td>'
                    + esc(g.groupName) + '</td><td>' + esc(g.expiresOn) + '</td><td>'
                    + '<a href="/api/stress-checks/group-analyses/' + g.analysisId + '/document/download" target="_blank" rel="noopener">'
                    + esc(t('health.stress.groupDocumentOpen')) + '</a></td></tr>';
            });
            var groupCard = groupRows.length
                ? card(t('health.profile.groupAnalysis'),
                    table([t('health.field.workplace'), t('health.field.fiscalYear'), t('health.field.groupName'), t('health.field.expiresOn'), ''], groupRows))
                : '';
            if (!data.worker) {
                $('#profileHealthMain').html(policyCard + groupCard);
                return;
            }
            $('#profileHealthMain').html(policyCard + groupCard
                + card(t('health.tab.checkups'), table([t('health.field.type'), t('health.field.status'), t('health.field.dueDate'), t('health.field.takenDate'), ''], checkupRows))
                + card(t('health.tab.interviews'),
                    table([t('health.field.type'), t('health.field.status'), t('health.field.month'), t('health.field.excessMinutes'), t('health.field.scheduledAt'), t('health.field.implementedDate'), ''], interviewRows)
                    + '<button class="btn btn-sm btn-outline-primary me-2" id="requestLongHoursInterview">' + esc(t('health.profile.requestLongHoursInterview')) + '</button>'
                    + '<button class="btn btn-sm btn-outline-primary" id="requestStressInterview">' + esc(t('health.profile.requestStressInterview')) + '</button>')
                + card(t('health.tab.stress'), table([t('health.field.fiscalYear'), t('health.field.period'), t('health.field.taken')], stressRows))
                + card(t('health.profile.accessLog'), table([t('health.field.viewedAt'), t('health.field.viewer'), t('health.field.category'), t('health.field.action')], logRows)));
            $('#profileHealthMain').off('click', '[data-request]').on('click', '[data-request]', function () {
                $.ajax({url: '/api/profile/health/interviews/request', method: 'POST', contentType: 'application/json',
                    data: JSON.stringify({interviewId: Number($(this).attr('data-request'))})})
                    .done(function () { Toast.success(t('common.msg.saved')); load(); }).fail(failed);
            });
            $('#requestLongHoursInterview').on('click', function () {
                $.ajax({url: '/api/profile/health/interviews/request', method: 'POST', contentType: 'application/json',
                    data: JSON.stringify({triggerType: 'LONG_HOURS'})})
                    .done(function () { Toast.success(t('common.msg.saved')); load(); }).fail(failed);
            });
            $('#requestStressInterview').on('click', function () {
                // 最新の回の番号を送り、報告の人数に数えられるようにする（#1431）。
                var latest = (data.stressTargets || [])[0];
                $.ajax({url: '/api/profile/health/interviews/request', method: 'POST', contentType: 'application/json',
                    data: JSON.stringify({triggerType: 'STRESS_CHECK',
                        stressRoundId: latest && latest.target ? latest.target.roundId : null})})
                    .done(function () { Toast.success(t('common.msg.saved')); load(); }).fail(failed);
            });
            $('#profileHealthMain').off('submit', '[data-submit-doc]').on('submit', '[data-submit-doc]', function (e) {
                e.preventDefault();
                var file = $(this).find('input[type=file]')[0].files[0];
                if (!file) { Toast.error(t('health.document.choose')); return; }
                if (!file.size || !/\.pdf$/i.test(file.name || '')) {
                    Toast.error(t('health.document.pdfOnly')); return;
                }
                if (file.size > 10 * 1024 * 1024) { Toast.error(t('health.document.tooLarge')); return; }
                var fd = new FormData();
                fd.append('file', file);
                $.ajax({url: '/api/profile/health/checkups/' + $(this).attr('data-submit-doc') + '/submit-document',
                    method: 'POST', data: fd, processData: false, contentType: false})
                    .done(function () { Toast.success(t('common.msg.saved')); load(); }).fail(failed);
            });
        }).fail(function (xhr) { failed(xhr); showLoadFailed(); });
    }
    $(load);
}(window, jQuery));
