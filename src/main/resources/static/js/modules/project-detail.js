// 案件詳細画面
$(function () {
    const projectId = new URLSearchParams(window.location.search).get('id');
    if (!projectId) {
        showError(SES.i18n.t('projectDetail.msg.idMissing'));
        return;
    }

    // staffing-capacity-planning（T077）: 募集ポジションボード
    if (window.SES_staffing) {
        SES_staffing.initProjectBoard(projectId);
    }

    $.ajax({
        url: '/api/projects/' + projectId,
        method: 'GET',
        success: function (res) {
            if (res.code !== 200 || !res.data) {
                showError(SES.i18n.t('projectDetail.msg.notFound'));
                return;
            }
            render(res.data);
        },
        error: function (xhr) {
            showError(xhr.status === 404 || xhr.status === 403 ? SES.i18n.t('projectDetail.msg.notFound') : SES.i18n.t('projectDetail.msg.fetchFailed'));
        }
    });

    function render(p) {
        $('#project-detail-loading').addClass('d-none');
        $('#project-detail-error').addClass('d-none');
        $('#pd-name').text(p.projectName || '—');
        $('#pd-status').text(SES.i18n.e('projectStatus', p.status) || '—');
        $('#pd-priority').text(SES.i18n.e('priority', p.priority) || '—');
        // #281: 顧客は番号でなく顧客名を表示し、顧客詳細へリンクする（textContent で XSS 回避）。
        // 顧客の詳細を見られない時は、開くと404・403になるため文字だけにする（#1505・#1508）。
        const customerEl = document.getElementById('pd-customerId');
        customerEl.textContent = '';
        if (p.customerName && !(p.customerViewable && SES.menu.can('customer'))) {
            customerEl.textContent = p.customerName;
        } else if (p.customerName) {
            const link = document.createElement('a');
            link.href = '/customer/' + encodeURIComponent(p.customerId);
            link.className = 'text-light text-decoration-none hover-text-white';
            link.textContent = p.customerName;
            customerEl.appendChild(link);
        } else {
            customerEl.textContent = '—';
        }
        // #281: 要求スキル（一覧と同じバッジ表示。必須は赤）
        const skillsEl = document.getElementById('pd-skills');
        skillsEl.textContent = '';
        if (Array.isArray(p.skills) && p.skills.length > 0) {
            p.skills.forEach(function (skill) {
                const badge = document.createElement('span');
                badge.className = skill.isMust === 1
                    ? 'badge bg-danger me-1 mb-1'
                    : 'badge bg-secondary border border-secondary text-light me-1 mb-1';
                badge.textContent = skill.skillName || '';
                skillsEl.appendChild(badge);
            });
        } else {
            skillsEl.textContent = '—';
        }
        $('#pd-flow').text(p.commercialFlow || '—');
        $('#pd-opportunity').text(p.sourceOpportunityId != null ? '#' + p.sourceOpportunityId : '—');
        $('#pd-unitMin').text(p.unitPriceMin != null ? '¥' + Number(p.unitPriceMin).toLocaleString() : '—');
        $('#pd-unitMax').text(p.unitPriceMax != null ? '¥' + Number(p.unitPriceMax).toLocaleString() : '—');
        $('#pd-count').text(p.requiredCount != null ? p.requiredCount + SES.i18n.t('project.requiredCount.unit', '名') : '—');
        $('#pd-location').text(p.workLocation || '—');
        $('#pd-remote').text(SES.i18n.e('remoteType', p.remoteType) || '—');
        $('#pd-period').text([p.startDate, p.endDate].filter(Boolean).join(' 〜 ') || '—');
        $('#pd-description').text(p.description || '—');
        $('#pd-remarks').text(p.remarks || '—');
        $('#project-detail-body').removeClass('d-none');
    }

    function showError(message) {
        $('#project-detail-loading').addClass('d-none');
        $('#project-detail-error').text(SES.escapeHtml(message)).removeClass('d-none');
    }
});
