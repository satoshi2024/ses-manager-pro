// 権限の無い操作のボタンは出さない（#1776）。サーバー側の403は別に効く。
function canWriteProject(operation) {
    return SES.action?.can('project.' + operation) ?? true;
}

let allSkillTags = [];

let customersPromise = null;

$(document).ready(function() {
    loadProjects(SES.listState.page());
    // 商流の候補（値は顧客マスタと同じ日本語の内部値、表示名は画面の言語）。一覧に無い値も手で入れられる（#1827）
    SES.autocomplete.attach(document.getElementById('proj-commercialFlow'), {
        minChars: 0,
        items: [['エンド直', 'prime'], ['元請け', 'primary'], ['二次請け', 'secondary'], ['それ以降', 'other']].map(
            ([value, key]) => {
                const label = SES.i18n.t('customer.commercialFlow.' + key);
                return label === value ? { value } : { value, label };
            })
    });
    Promise.all([loadCustomersForSelect(), loadAllSkillTags()]).catch(e => console.error(e));
    // #320: ヘッダー「案件を登録」から来たら登録モーダルを開く
    if (SES.util.consumeNewActionParam() && canWriteProject('create')) {
        openNewProject();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('projectModal')).show();
    }
});

let skillTagsPromise = null;
function loadAllSkillTags() {
    if (!skillTagsPromise) {
        skillTagsPromise = new Promise((resolve, reject) => {
            $.ajax({
                url: '/api/skill-tags',
                method: 'GET',
                success: function(res) {
                    if (res.code === 200 && res.data) {
                        allSkillTags = res.data;
                        resolve();
                    } else {
                        skillTagsPromise = null;
                        reject();
                    }
                },
                error: function(xhr) {
                    skillTagsPromise = null;
                    reject(xhr);
                }
            });
        });
    }
    return skillTagsPromise;
}

function loadProjects(page = 1) {
    const data = {
        current: page,
        size: 10,
        projectName: $('#searchProjectName').val(),
        customerName: $('#searchCustomer').val(),
        status: $('#searchStatus').val()
    };

    $.ajax({
        url: '/api/projects',
        method: 'GET',
        data: data,
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderProjects(res.data.records || res.data);
                if (res.data.total !== undefined) {
                    renderPagination(res.data, 'loadProjects');
                }
            } else {
                Toast.error(SES.i18n.t('js.common.error_fetch'));
            }
        },
        error: function(err) {
            console.error(err);
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
        }
    });
}

function renderPagination(pageData, loadFuncName) {
    const paginationContainer = $('.card-footer');
    if (pageData.total === 0) {
        paginationContainer.html(`<div class="text-muted small ps-2">${SES.i18n.t('common.page.totalZero')}</div>`);
        return;
    }
    
    const start = (pageData.current - 1) * pageData.size + 1;
    const end = Math.min(pageData.current * pageData.size, pageData.total);
    
    let html = `
        <div class="text-muted small ps-2">
            ${SES.i18n.t('common.page.info', [pageData.total, start, end])}
        </div>
        <nav aria-label="Page navigation">
            <ul class="pagination pagination-sm mb-0 pe-2">
    `;
    
    if (pageData.current > 1) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current - 1})"><i class="bi bi-chevron-left"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-muted" href="javascript:void(0)" tabindex="-1" aria-disabled="true"><i class="bi bi-chevron-left"></i></a></li>`;
    }
    
    for (let i = 1; i <= pageData.pages; i++) {
        if (i === pageData.current) {
            html += `<li class="page-item active" aria-current="page"><a class="page-link bg-success border-success text-white" href="javascript:void(0)">${i}</a></li>`;
        } else if (i <= 3 || i >= pageData.pages - 2 || Math.abs(i - pageData.current) <= 1) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${i})">${i}</a></li>`;
        } else if (i === 4 && pageData.current > 5) {
            html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light disabled border-0"><span class="bg-transparent border-0 text-muted">...</span></a></li>`;
        } else if (i === pageData.pages - 3 && pageData.current < pageData.pages - 4) {
             html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light disabled border-0"><span class="bg-transparent border-0 text-muted">...</span></a></li>`;
        }
    }
    
    if (pageData.current < pageData.pages) {
        html += `<li class="page-item"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)" onclick="${loadFuncName}(${pageData.current + 1})"><i class="bi bi-chevron-right"></i></a></li>`;
    } else {
        html += `<li class="page-item disabled"><a class="page-link bg-dark border-secondary text-light" href="javascript:void(0)"><i class="bi bi-chevron-right"></i></a></li>`;
    }
    
    html += `</ul></nav>`;
    paginationContainer.html(html);
}

function loadCustomersForSelect() {
    if (!customersPromise) {
        customersPromise = new Promise((resolve, reject) => {
            $.ajax({
                url: '/api/customers/options',
                method: 'GET',
                success: function(res) {
                    if (res.code === 200 && res.data) {
                        const customers = res.data;
                        const select = $('#proj-customerId');
                        select.empty();
                        select.append(`<option value="">${SES.escapeHtml(SES.i18n.t('project.modal.customer.placeholder'))}</option>`);
                        customers.forEach(c => {
                            select.append(`<option value="${c.id}">${SES.escapeHtml(c.name)}</option>`);
                        });
                        resolve();
                    } else {
                        customersPromise = null;
                        reject();
                    }
                },
                error: function(xhr) {
                    customersPromise = null;
                    // 応答を渡さないと呼び出し側が通信エラーと誤判定して二重表示になる（レビュー低3）。
                    reject(xhr);
                }
            });
        });
    }
    return customersPromise;
}

function renderProjects(records) {
    const tbody = $('#project-table-body');
    tbody.empty();
    
    if (!records || records.length === 0) {
        tbody.append(`<tr><td colspan="7" class="text-center text-muted py-4">${SES.escapeHtml(SES.i18n.t('common.noData'))}</td></tr>`);
        return;
    }
    
    records.forEach(proj => {
        // Remote Badge
        let remoteIcon = '';
        // #282: 保存値から enum 表示名を引く（フル出社を「不可」と出さない）
        const remoteStr = SES.i18n.e('remoteType', proj.remoteType);
        if (proj.remoteType === 'フルリモート') remoteIcon = `<i class="bi bi-check-circle-fill text-success" title="${remoteStr}"></i> ${remoteStr}`;
        else if (proj.remoteType === 'ハイブリッド') remoteIcon = `<i class="bi bi-check-circle text-success" title="${remoteStr}"></i> ${remoteStr}`;
        else if (proj.remoteType === 'フル出社') remoteIcon = `<i class="bi bi-x-circle text-danger" title="${remoteStr}"></i> ${remoteStr}`;
        else remoteIcon = '-';

        // Status Badge
        const localizedStatus = SES.i18n.e('projectStatus', proj.status);
        let statusBadge = `<span class="status-badge status-secondary">${localizedStatus || '-'}</span>`;
        if (proj.status === '募集中') statusBadge = `<span class="status-badge status-success">${localizedStatus}</span>`;
        else if (proj.status === '選考中') statusBadge = `<span class="status-badge status-warning">${localizedStatus}</span>`;
        else if (proj.status === '充足') statusBadge = `<span class="status-badge status-primary">${localizedStatus}</span>`;

        const min = proj.unitPriceMin ? '¥' + proj.unitPriceMin.toLocaleString() : '-';
        const max = proj.unitPriceMax ? '¥' + proj.unitPriceMax.toLocaleString() : '-';
        const priceStr = `${min} 〜 ${max}`;

        const tr = `
            <tr>
                <td class="ps-4 py-3 name-cell">
                    <a href="/project/detail?id=${proj.id}" class="fw-bold text-light text-decoration-none hover-text-white">${SES.escapeHtml(proj.projectName)}</a>
                    <div class="text-muted small ses-clamp-2" title="${SES.escapeHtml(String(proj.description || '').slice(0, 300))}"><i class="bi bi-code-slash me-1"></i>${SES.escapeHtml(proj.description || '')}</div>
                </td>
                <td class="name-cell">${SES.escapeHtml(proj.customerName || '')}</td>
                <td class="font-monospace text-end tabular-nums text-nowrap">${priceStr}</td>
                <td class="text-end tabular-nums text-nowrap">${proj.requiredCount != null ? proj.requiredCount + (SES.i18n.t('project.requiredCount.unit') || '名') : (SES.i18n.t('common.label.notSet') || '未設定')}</td>
                <td class="text-center">${remoteIcon}</td>
                <td id="list-skills-${proj.id}">${Array.isArray(proj.skills) ? buildProjectSkillBadgesHtml(proj.skills) : '<div class="spinner-border spinner-border-sm text-secondary" role="status"></div>'}</td>
                <td>${statusBadge}</td>
                <td class="text-end pe-4">
<div class="d-flex flex-wrap justify-content-end align-items-center gap-1"><div class="btn-group btn-group-sm" role="group">
                        <a href="/project/detail?id=${proj.id}" class="btn btn-outline-secondary" title="${SES.escapeHtml(SES.i18n.t('common.detail'))}" aria-label="${SES.escapeHtml(SES.i18n.t('common.detail'))}"><i class="bi bi-eye"></i></a>
                        <button type="button" class="btn btn-outline-success text-success border-success" title="${SES.i18n.t('js.project.search_candidate')}" onclick="findMatchingEngineers(${proj.id})"><i class="bi bi-robot"></i></button>
                        ${proj.operable && canWriteProject('update') ? `<button type="button" class="btn btn-outline-info text-info border-info" title="${SES.i18n.t('common.edit')}" onclick="editProject(${proj.id})"><i class="bi bi-pencil"></i></button>` : ''}
                        ${proj.operable && canWriteProject('delete') ? `<button type="button" class="btn btn-outline-danger text-danger border-danger" title="${SES.i18n.t('common.delete')}" onclick="deleteProject(${proj.id})"><i class="bi bi-trash"></i></button>` : ''}
                    </div>
                </div>
</td>
            </tr>
        `;
        tbody.append(tr);
        if (!Array.isArray(proj.skills)) {
            fetchAndRenderProjectSkills(proj.id);
        }
    });
}

function buildProjectSkillBadgesHtml(skills) {
    if (!skills || skills.length === 0) {
        return '<span class="text-muted small">-</span>';
    }
    let badges = '';
    skills.forEach(s => {
        const skillName = SES.escapeHtml(s.skillName);
        if (s.isMust === 1) {
            badges += `<span class="badge bg-danger me-1 mb-1">${skillName}</span>`;
        } else {
            badges += `<span class="badge bg-secondary border border-secondary text-light me-1 mb-1">${skillName}</span>`;
        }
    });
    return badges;
}

function fetchAndRenderProjectSkills(projectId) {
    $.ajax({
        url: '/api/projects/' + projectId + '/skills',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                $('#list-skills-' + projectId).html(buildProjectSkillBadgesHtml(res.data));
            } else {
                $('#list-skills-' + projectId).html('<span class="text-muted small">-</span>');
            }
        },
        error: function() {
            $('#list-skills-' + projectId).html('<span class="text-muted small">-</span>');
        }
    });
}

// #280: 新規/編集でモーダル見出し・保存ボタン文言を切り替える
function setProjectModalMode(isEdit) {
    $('#project-modal-title-text').text(SES.i18n.t(isEdit ? 'project.edit' : 'project.modal.title'));
    $('#project-save-button-text').text(SES.i18n.t(isEdit ? 'common.update' : 'common.register'));
}

function openNewProject() {
    // 前回の編集対象・版を引き継がない（#854）。
    $('#proj-id').val('');
    $('#proj-version').val('');
    setProjectModalMode(false);
}

function editProject(id) {
    Promise.all([
        loadCustomersForSelect(),
        loadAllSkillTags(),
        $.ajax({ url: '/api/projects/' + id, method: 'GET' })
    ]).then(([_, __, res]) => {
        if (res.code === 200 && res.data) {
            const proj = res.data;
            $('#proj-id').val(proj.id);
            $('#proj-version').val(proj.version != null ? proj.version : '');
            $('#proj-projectName').val(proj.projectName);
            
            if (proj.customerId) {
                if ($('#proj-customerId option[value="' + proj.customerId + '"]').length === 0) {
                    $('#proj-customerId').append(`<option value="${proj.customerId}">${SES.escapeHtml(proj.customerName || 'Unknown')}</option>`);
                }
            }
            $('#proj-customerId').val(proj.customerId || '');
            $('#proj-unitPriceMin').val(proj.unitPriceMin);
            $('#proj-unitPriceMax').val(proj.unitPriceMax);
            $('#proj-requiredCount').val(proj.requiredCount != null ? proj.requiredCount : '');
            $('#proj-remoteType').val(proj.remoteType);
            $('#proj-status').val(proj.status);
            // #1560: 詳細に出る項目は編集でも読み戻し、空欄保存で消せるようにする
            $('#proj-startDate').val(proj.startDate || '');
            $('#proj-endDate').val(proj.endDate || '');
            $('#proj-workLocation').val(proj.workLocation || '');
            $('#proj-commercialFlow').val(proj.commercialFlow || '');
            $('#proj-priority').val(proj.priority || '');
            $('#proj-description').val(proj.description || '');
            $('#proj-remarks').val(proj.remarks || '');
            
            // Fetch skills
            $.ajax({
                url: '/api/projects/' + id + '/skills',
                method: 'GET',
                success: function(skillRes) {
                    $('#project-skills-container').empty();
                    if (skillRes.code === 200 && skillRes.data) {
                        skillRes.data.forEach(s => addProjectSkillRow(s));
                    }
                    setProjectModalMode(true);
                    bootstrap.Modal.getOrCreateInstance(document.getElementById('projectModal')).show();
                }
            });
        } else {
            Toast.error(SES.i18n.t('js.common.error_fetch'));
        }
    }).catch(err => {
        if (!err || !err.status) {
            Toast.error(SES.i18n.t('js.common.error_network'));
        }
    });
}

function saveProject() {
    const projectName = $('#proj-projectName').val();
    if (!projectName) {
        Toast.error(SES.i18n.t('js.project.error.name_required'));
        return;
    }
    
    if (!$('#proj-customerId').val()) {
        Toast.error(SES.i18n.t('error.project.validation.customerRequired'));
        return;
    }
    
    // 単価の負数・募集人数0以下はサーバーでも400になるが、送信前に項目が分かる文言で止める（#279）
    const unitPriceMinVal = $('#proj-unitPriceMin').val();
    const unitPriceMaxVal = $('#proj-unitPriceMax').val();
    if ((unitPriceMinVal !== '' && Number(unitPriceMinVal) < 0)
            || (unitPriceMaxVal !== '' && Number(unitPriceMaxVal) < 0)) {
        Toast.error(SES.i18n.t('js.project.error.unit_price_negative'));
        return;
    }
    // 桁が多い数は送る時に丸められて別の金額になり、小数は黙って切り捨てられるため、送る前に止める（#1819）
    if ([unitPriceMinVal, unitPriceMaxVal].some(v => v && !/^\d{1,10}$/.test(String(v).trim()))) {
        Toast.error(SES.i18n.t('js.project.error.unit_price_integer'));
        return;
    }
    const requiredCountVal = $('#proj-requiredCount').val();
    if (requiredCountVal !== '' && Number(requiredCountVal) < 1) {
        Toast.error(SES.i18n.t('js.project.error.required_count_positive'));
        return;
    }
    // 期間の前後はサーバーでも400になるが、送信前に項目が分かる文言で止める（#1560）
    const startDateVal = $('#proj-startDate').val();
    const endDateVal = $('#proj-endDate').val();
    if (startDateVal && endDateVal && endDateVal < startDateVal) {
        Toast.error(SES.i18n.t('error.project.validation.dateRange'));
        return;
    }

    const id = $('#proj-id').val();
    const data = {
        projectName: projectName,
        customerId: $('#proj-customerId').val() ? parseInt($('#proj-customerId').val()) : null,
        unitPriceMin: $('#proj-unitPriceMin').val() ? parseInt($('#proj-unitPriceMin').val()) : null,
        unitPriceMax: $('#proj-unitPriceMax').val() ? parseInt($('#proj-unitPriceMax').val()) : null,
        requiredCount: $('#proj-requiredCount').val() ? parseInt($('#proj-requiredCount').val()) : null,
        remoteType: $('#proj-remoteType').val(),
        status: $('#proj-status').val(),
        // #1560: 空欄は明示 null で送り、編集で消した項目を NULL に戻す
        startDate: startDateVal || null,
        endDate: endDateVal || null,
        workLocation: $('#proj-workLocation').val().trim() || null,
        commercialFlow: $('#proj-commercialFlow').val().trim() || null,
        priority: $('#proj-priority').val() || null,
        description: $('#proj-description').val().trim() || null,
        remarks: $('#proj-remarks').val().trim() || null
    };

    if (id) {
        data.id = parseInt(id);
        // #854: 編集開始時点の版を送る。同時編集はサーバが409で止める。
        const version = $('#proj-version').val();
        data.version = version !== '' ? parseInt(version) : null;
    }

    // Collect skills data
    const skills = [];
    let hasError = false;
    $('#project-skills-container .skill-row').each(function() {
        const skillId = $(this).find('.skill-select').val();
        if (!skillId) {
            hasError = true;
            return false; // break loop
        }
        skills.push({
            skillId: parseInt(skillId),
            requiredLevel: $(this).find('.level-select').val(),
            isMust: $(this).find('.is-must-check').is(':checked') ? 1 : 0
        });
    });

    if (hasError) {
        Toast.error(SES.i18n.t('js.project.error.skill_required'));
        return;
    }

    data.skills = skills;

    // 連打の2回目が、1回目で進んだ版と食い違って「ほかの人が更新」と出るのを防ぐ（#1819）
    SES.once('project.save', () => $.ajax({
        url: '/api/projects',
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t(id ? 'success.update' : 'js.project.success.save'));
                finishSave();
            } else {
                Toast.error(res.message || SES.i18n.t('js.project.error.save'));
            }
        },
        error: function(err) {
            console.error(err);
            // サーバーの項目別バリデーション文言（400）をそのまま表示する（#279）
            const msg = err.responseJSON && err.responseJSON.message
                ? err.responseJSON.message : SES.i18n.t('js.common.error_network');
            Toast.error(msg);
        }
    }));
}

function finishSave() {
    bootstrap.Modal.getOrCreateInstance(document.getElementById('projectModal')).hide();
    $('#project-form')[0].reset();
    $('#proj-id').val('');
    $('#proj-version').val('');
    $('#project-skills-container').empty();
    loadProjects(1);
}

function addProjectSkillRow(skill = null) {
    const container = $('#project-skills-container');
    
    let optionsHtml = `<option value="">${SES.escapeHtml(SES.i18n.t('common.select'))}</option>`;
    
    // Group skills by category
    const categories = [...new Set(allSkillTags.map(t => t.category))];
    categories.forEach(cat => {
        optionsHtml += `<optgroup label="${SES.escapeHtml(cat)}">`;
        allSkillTags.filter(t => t.category === cat).forEach(t => {
            const selected = (skill && skill.skillId === t.id) ? 'selected' : '';
            optionsHtml += `<option value="${t.id}" ${selected}>${SES.escapeHtml(t.skillName)}</option>`;
        });
        optionsHtml += `</optgroup>`;
    });

    const level = skill ? skill.requiredLevel : '中級';
    const isMustChecked = (skill && skill.isMust === 1) ? 'checked' : '';

    const rowHtml = `
        <div class="d-flex gap-2 mb-2 skill-row align-items-center">
            <div class="flex-grow-1" style="min-width:0">
                <select class="form-select form-select-sm form-select-dark bg-secondary text-white border-dark skill-select">
                    ${optionsHtml}
                </select>
            </div>
            <div style="flex:0 1 9rem;min-width:0">
                <select class="form-select form-select-sm form-select-dark bg-secondary text-white border-dark level-select">
                    <option value="初級" ${level === '初級' ? 'selected' : ''}>${SES.i18n.e('proficiency', '初級') || '初級'}</option>
                    <option value="中級" ${level === '中級' ? 'selected' : ''}>${SES.i18n.e('proficiency', '中級') || '中級'}</option>
                    <option value="上級" ${level === '上級' ? 'selected' : ''}>${SES.i18n.e('proficiency', '上級') || '上級'}</option>
                </select>
            </div>
            <div class="flex-shrink-0">
                <div class="form-check form-switch mt-1">
                    <input class="form-check-input is-must-check" type="checkbox" role="switch" ${isMustChecked}>
                    <label class="form-check-label text-light small">${SES.i18n.t('project.skill.must') || '必須'}</label>
                </div>
            </div>
            <div class="flex-shrink-0">
                <button type="button" class="btn btn-sm btn-outline-danger skill-remove" onclick="$(this).closest('.skill-row').remove(); renumberProjectSkillRows()">
                    <i class="bi bi-x-lg" aria-hidden="true"></i>
                </button>
            </div>
        </div>
    `;
    container.append(rowHtml);
    renumberProjectSkillRows();
}

/** 要求スキル行の読み上げ名を行番号で区別する（#1563）。追加・削除のたびに振り直す。 */
function renumberProjectSkillRows() {
    $('#project-skills-container .skill-row').each(function(index) {
        const label = SES.i18n.t('project.modal.skills') + ' ' + (index + 1);
        $(this).find('.skill-select').attr('aria-label', label);
        $(this).find('.level-select').attr('aria-label', label + ' ' + SES.i18n.t('project.skill.level'));
        $(this).find('.is-must-check').attr('aria-label', label + ' ' + SES.i18n.t('project.skill.must'));
        $(this).find('.skill-remove').attr('aria-label', label + ' ' + SES.i18n.t('common.delete'))
            .attr('title', SES.i18n.t('common.delete'));
    });
}

function deleteProject(id) {
    Swal.fire({
        title: SES.i18n.t('js.project.delete.title'),
        text: SES.i18n.t('js.project.delete.text'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        cancelButtonColor: '#6c757d',
        confirmButtonText: SES.i18n.t('js.project.delete.confirm'),
        cancelButtonText: SES.i18n.t('js.project.delete.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/projects/' + id,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('js.project.delete.success'));
                        loadProjects();
                    } else {
                        Toast.error(res.message || SES.i18n.t('js.project.delete.error'));
                    }
                },
                error: function(err) {
                    console.error(err);
                    // HTTP応答がある失敗（削除できない理由など）は共通処理が理由を1件だけ出す。
                    // 応答自体が無い通信失敗のときだけここで出す（#1559）。
                    if (!err || !err.status) {
                        Toast.error(SES.i18n.t('js.common.error_network'));
                    }
                }
            });
        }
    });
}

function findMatchingEngineers(projectId) {
    const modal = new bootstrap.Modal(document.getElementById('matchingResultModal'));
    modal.show();
    
    // 外部のAIへ送ることがあるため、開いただけでは実行しない（#1801）
    const body = $('#matchingResultModalBody');
    body.html('<div class="text-center py-4"><p class="text-muted">' + SES.escapeHtml(SES.i18n.t('project.matching.notice'))
        + '</p><button type="button" class="btn btn-primary" id="btn-run-project-matching"><i class="bi bi-robot me-1"></i>'
        + SES.escapeHtml(SES.i18n.t('project.matching.run')) + '</button></div>');
    $('#btn-run-project-matching').on('click', () => runProjectMatching(projectId));
}

function runProjectMatching(projectId) {
    const body = $('#matchingResultModalBody');
    body.html('<div class="text-center text-muted py-5"><div class="spinner-border text-primary" role="status"></div><div class="mt-2">' + SES.i18n.t('project.matching.loading') + '</div></div>');

    $.ajax({
        url: '/api/ai/matching/project/' + projectId,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const results = res.data;
                if (results.length === 0) {
                    body.html('<div class="text-center text-muted py-5">' + SES.i18n.t('js.project.match.not_found') + '</div>');
                    return;
                }
                
                let html = '<p class="mb-3">' + SES.i18n.t('js.project.match.recommend') + '</p>';
                results.forEach(match => {
                    const scoreColor = match.score >= 90 ? 'text-success' : (match.score >= 70 ? 'text-warning' : 'text-danger');
                    const priceText = match.proposedPrice ? '¥' + Number(match.proposedPrice).toLocaleString() : SES.i18n.t('js.project.match.expected_price_not_set');
                    const proposalPriceYen = match.proposedPrice ? match.proposedPrice : 'null';
                    html += `
                        <div class="card bg-secondary border-dark mb-3 shadow-sm">
                            <div class="card-body p-3">
                                <div class="d-flex justify-content-between align-items-start mb-2">
                                    <div>
                                        <h6 class="text-white fw-bold mb-1">
                                            ${match.isExternalBp ? 
                                                `<span class="text-light">${SES.escapeHtml(match.engineerName)} (${SES.escapeHtml(SES.i18n.t('search.type.bpAvailability'))})</span>` : 
                                                !SES.menu.can('engineer') ? `<span class="text-light">${SES.escapeHtml(match.engineerName)}</span>` :
                                                `<a href="/engineer/detail?id=${match.engineerId}" target="_blank" class="text-decoration-none text-light">${SES.escapeHtml(match.engineerName)}</a>`
                                            }
                                        </h6>
                                        <div class="small text-muted">${SES.i18n.t('js.project.match.expected_price')}: ${priceText}</div>
                                    </div>
                                    <div class="fs-6 fw-bold ${scoreColor}">${match.score}%</div>
                                </div>
                                <p class="small text-light mb-2"><span class="badge bg-primary bg-opacity-25 text-primary border border-primary border-opacity-50 me-1">${SES.i18n.t('js.project.match.ai_eval')}</span>${SES.escapeHtml(match.reason)}</p>
                                <p class="small text-muted mb-2"><i class="bi bi-star-fill text-warning me-1"></i>${SES.escapeHtml(match.sellingPoints || SES.i18n.t('js.project.match.no_remarks'))}</p>
                                <div class="text-end">
                                    ${!(SES.action?.can('proposal.create') ?? true) ? '' : match.isExternalBp ? 
                                        `<button class="btn btn-sm btn-outline-info rounded-pill px-3 shadow-sm" onclick="promoteAndProposeBp(this, ${match.bpAvailabilityId}, ${projectId}, ${match.score}, ${proposalPriceYen})">
                                            <i class="bi bi-person-plus-fill me-1"></i>${SES.escapeHtml(SES.i18n.t('project.convertToEngineerPropose'))}
                                        </button>` :
                                        `<button class="btn btn-sm btn-primary bg-gradient-blue border-0 rounded-pill px-3 shadow-sm" onclick="proposeEngineerToProject(this, ${match.engineerId}, ${projectId}, ${match.score}, ${proposalPriceYen})">
                                            <i class="bi bi-send-fill me-1"></i>${SES.i18n.t('js.project.match.propose_btn')}
                                        </button>`
                                    }
                                </div>
                            </div>
                        </div>
                    `;
                });
                body.html(html);
            } else {
                body.html('<div class="text-center text-danger py-5">' + SES.escapeHtml(SES.i18n.t('project.msg.fetchFailedWithDetail', [res.message || ''])) + '</div>');
            }
        },
        error: function() {
            body.html('<div class="text-center text-danger py-5">' + SES.escapeHtml(SES.i18n.t('error.networkError')) + '</div>');
        }
    });
}

function proposeEngineerToProject(btnElement, engineerId, projectId, score, price) {
    const btn = $(btnElement);
    if (btn.prop('disabled')) return; // 連打による提案の二重作成を防ぐ
    btn.prop('disabled', true);

    const data = {
        engineerId: engineerId,
        projectId: projectId,
        proposedUnitPrice: price,
        status: '書類選考中',
        aiMatchScore: score,
        matchReason: SES.i18n.t('proposal.matchReason')
    };

    $.ajax({
        url: '/api/proposals',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('js.project.propose.success'));
                setTimeout(() => window.location.href = '/proposal/kanban', 1500);
            } else {
                Toast.error(SES.i18n.t('js.project.propose.error') + ' ' + (res.message || ''));
                btn.prop('disabled', false);
            }
        },
        error: function(err) {
            if (!err || !err.status) {
                Toast.error(SES.i18n.t('js.common.error_network'));
            }
            btn.prop('disabled', false);
        }
    });
}

function promoteAndProposeBp(btnElement, bpAvailabilityId, projectId, score, price) {
    if (!bpAvailabilityId) return;
    
    // Disable the button to prevent multiple clicks
    const btn = $(btnElement);
    const originalHtml = btn.html();
    btn.html('<span class="spinner-border spinner-border-sm" role="status" aria-hidden="true"></span> ' + SES.escapeHtml(SES.i18n.t('common.processing'))).prop('disabled', true);
    
    // First, promote the BP to an Engineer
    $.ajax({
        url: '/api/bp-availabilities/' + bpAvailabilityId + '/promote',
        method: 'POST',
        success: function(res) {
            if (res.code === 200 && res.data && res.data.id) {
                // Successfully promoted, now propose the new engineer
                const newEngineerId = res.data.id;
                
                // Call the existing propose function manually (without closing modal first to keep context if it fails)
                const data = {
                    engineerId: newEngineerId,
                    projectId: projectId,
                    proposedUnitPrice: price,
                    status: '書類選考中',
                    aiMatchScore: score,
                    matchReason: SES.i18n.t('proposal.matchReason')
                };

                $.ajax({
                    url: '/api/proposals',
                    method: 'POST',
                    sesErrorHandledByScreen: true,
                    contentType: 'application/json',
                    data: JSON.stringify(data),
                    success: function(resProp) {
                        if (resProp.code === 200) {
                            $('#matchingResultModal').modal('hide');
                            Toast.success(SES.i18n.t('js.project.propose.success'));
                            setTimeout(() => window.location.href = '/proposal/kanban', 1500);
                        } else {
                            Toast.error(SES.i18n.t('project.msg.convertedProposeFailedWithDetail', [resProp.message || '']));
                            btn.html(originalHtml).prop('disabled', false);
                        }
                    },
                    error: function(err) {
                        // 要員化済みであることはサーバー文だけでは分からないため、
                        // 詳細付き文言で出す（レビュー低4）。共通ハンドラの重ね表示は
                        // sesErrorHandledByScreen で止める。
                        const detail = err && err.responseJSON && err.responseJSON.message;
                        Toast.error(detail
                            ? SES.i18n.t('project.msg.convertedProposeFailedWithDetail', [detail])
                            : SES.i18n.t('project.msg.convertedProposeFailed'));
                        btn.html(originalHtml).prop('disabled', false);
                    }
                });
            } else {
                Toast.error(SES.i18n.t('project.msg.convertFailedWithDetail', [res.message || '']));
                btn.html(originalHtml).prop('disabled', false);
            }
        },
        error: function(xhr) {
            let msg = SES.i18n.t('project.msg.convertError');
            if (xhr.responseJSON && xhr.responseJSON.message) {
                msg = xhr.responseJSON.message;
            }
            Toast.error(msg);
            btn.html(originalHtml).prop('disabled', false);
        }
    });
}
