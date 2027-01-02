$(document).ready(function() {
    // Get engineer ID from URL
    const urlParams = new URLSearchParams(window.location.search);
    const id = urlParams.get('id');
    
    if (id) {
        loadEngineerDetail(id);
        // staffing-capacity-planning（T077）: 配置計画タイムライン
        if (typeof SES_staffing !== 'undefined') {
            SES_staffing.initEngineerTimeline(Number(id));
        }
    } else {
        renderEngineerLoadError(400, SES.i18n.t('error.noEngineerId'));
    }
});

function loadEngineerDetail(id) {
    beginEngineerDetailLoading();
    $.ajax({
        url: '/api/engineers/' + id,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderEngineerDetail(res.data);
            } else {
                renderEngineerLoadError(res.code, res.message);
            }
        },
        error: function(xhr) {
            console.error(xhr);
            const message = xhr.responseJSON && xhr.responseJSON.message;
            renderEngineerLoadError(xhr.status, message);
        }
    });
}

// 現在表示中の要員（写真アップロード等で参照）
let detailEngineer = null;

function beginEngineerDetailLoading() {
    detailEngineer = null;
    if (typeof currentEngineerId !== 'undefined') currentEngineerId = null;
    if (typeof currentEngineerName !== 'undefined') currentEngineerName = null;
    $('#engineer-detail-container').attr('aria-busy', 'true');
    $('#engineer-detail-loading').removeClass('d-none');
    $('#engineer-detail-error').addClass('d-none');
    $('#engineer-detail-content').addClass('d-none');
    $('.engineer-detail-action').prop('disabled', true);
}

/** 403/404・ApiResult非200・network failureを同じ安全な画面状態へ集約する。 */
function renderEngineerLoadError(status, message) {
    detailEngineer = null;
    if (typeof currentEngineerId !== 'undefined') currentEngineerId = null;
    if (typeof currentEngineerName !== 'undefined') currentEngineerName = null;
    if (typeof currentEngineerExpectedPrice !== 'undefined') currentEngineerExpectedPrice = null;
    if (typeof currentEngineerSkills !== 'undefined') currentEngineerSkills = [];

    const displayMessage = status === 403 || status === 404
        ? SES.i18n.t('error.scope.notFound')
        : (message || (status === 0
            ? SES.i18n.t('error.networkError')
            : SES.i18n.t('error.getDataFailed')));

    $('#eng-name, #eng-initial, #det-name, #det-avatar, #det-status, #det-experience, #det-price, #det-station, #det-prefecture, #det-railway, #det-remarks').empty();
    $('#det-skills, #det-resume, #career-table-body, #proposal-history-table-body, #sales-rep-list, #followup-list, #account-link-current').empty();
    $('.engineer-detail-action').prop('disabled', true);
    $('#engineer-detail-content').addClass('d-none');
    $('#engineer-detail-loading').addClass('d-none');
    $('#engineer-detail-error-message').text(displayMessage);
    $('#engineer-detail-error').removeClass('d-none');
    $('#engineer-detail-container').attr('aria-busy', 'false');
}

function renderEngineerDetail(eng) {
    detailEngineer = eng;

    // Update global variables for AI matching
    if (typeof currentEngineerId !== 'undefined') {
        currentEngineerId = eng.id;
        currentEngineerName = eng.fullName;
    }
    if (typeof currentEngineerExpectedPrice !== 'undefined') {
        currentEngineerExpectedPrice = eng.expectedUnitPrice != null ? eng.expectedUnitPrice : null;
    }

    // Update Header
    $('#eng-name').text(eng.fullName);
    $('#eng-initial').text(`(${eng.initialName || '-'})`);
    $('#eng-avatar-initial').text(eng.initialName || '-');
    // Update Profile Card
    $('#det-name').text(eng.fullName);

    // Photo / Avatar
    renderAvatar(eng);
    
    let statusColor = 'text-muted';
    let statusIcon = 'bi-circle';
    if (eng.status === '稼動中') { statusColor = 'text-accent-green'; statusIcon = 'bi-check-circle-fill'; }
    if (eng.status === '提案中') { statusColor = 'text-info'; statusIcon = 'bi-arrow-right-circle-fill'; }
    if (eng.status === 'Bench') { statusColor = 'text-warning'; statusIcon = 'bi-pause-circle-fill'; }
    if (eng.status === '退場予定') { statusColor = 'text-danger'; statusIcon = 'bi-exclamation-circle-fill'; }
    
    // 退社済みは一覧と同じ印（退社済み（日付））を状態の横に出す（#767）。
    // status自体は退社で変えないため、これが無いと「待機」だけに見える。
    const resignedBadge = eng.resignedAt
        ? ' <span class="badge bg-secondary">' + SES.escapeHtml(SES.i18n.t('engineer.resigned.badge', [eng.resignedAt])) + '</span>' : '';
    $('#det-status').html(`<span class="${statusColor}"><i class="bi ${statusIcon} me-1"></i>${SES.escapeHtml(eng.status ? SES.i18n.e('engineerStatus', eng.status) : SES.i18n.t('common.notSet'))}</span>${resignedBadge}`);
    
    // Experience
    $('#det-experience').text(eng.experienceYears != null ? eng.experienceYears + SES.i18n.t('engineer.experience.unit') : '-');
    
    // Price
    const priceStr = eng.expectedUnitPrice ? '¥' + eng.expectedUnitPrice.toLocaleString() + ' / ' + SES.i18n.t('engineer.expectedPrice.month') : '-';
    $('#det-price').text(priceStr);
    
    // Station / Prefecture / Railway
    $('#det-station').text(eng.nearestStation || '-');
    $('#det-prefecture').text(eng.prefecture || '-');
    $('#det-railway').text(eng.railwayCompany || '-');
    // 備考（#1441。要員化時のBP会社名・取込備考・未確定スキル確認待ちメモ）
    $('#det-remarks').text(eng.remarks || '-');
    
    // Load Skills
    loadSkills(eng.id);
    
    // Load Careers
    loadCareers(eng.id);
    
    // Load Sales Reps
    loadSalesReps(eng.id);

    // 所属BP（雇用形態がBPの要員だけ。#984）
    $('#bp-affiliation-card').toggleClass('d-none', eng.employmentType !== 'BP');
    if (eng.employmentType === 'BP') loadBpAffiliations(eng.id);

    // Load Followups (FR-11)
    loadFollowups(eng.id);
    loadRetentionRisk(eng.id);

    // Load Lifecycle Workflow Cases
    loadEngineerLifecycleCases(eng.id);

    // Load Proposal History
    loadProposalHistory(eng.id);

    // Resume Summary Timeline
    if (eng.resumeSummary) {
        // Just show it as one block for now
        $('#det-resume').html(`
            <div class="position-relative mb-4">
                <div class="position-absolute bg-accent-blue rounded-circle" style="width: 12px; height: 12px; left: -1.85rem; top: 0.3rem;"></div>
                <div class="text-muted small mb-1">${SES.i18n.t('engineer.resumeSummary')}</div>
                <p class="text-light small mb-2" style="white-space: pre-wrap;">${SES.escapeHtml(eng.resumeSummary)}</p>
            </div>
        `);
    } else {
        $('#det-resume').html('<div class="text-muted small">' + SES.i18n.t('engineer.career.empty') + '</div>');
    }

    $('.engineer-detail-action').prop('disabled', false);
    $('#engineer-detail-loading, #engineer-detail-error').addClass('d-none');
    $('#engineer-detail-content').removeClass('d-none');
    $('#engineer-detail-container').attr('aria-busy', 'false');
}

// ==========================================
// Photo / Avatar
// ==========================================
// #914: 詳細アバター（100pxの丸）内のイニシャルは折り返さず、文字数で縮小して
// 1行に収める（例: 「U.長.Y.花」は40px固定だと3行に割れて上下が切れた）。
// 一覧の小さいアバター（engineer.js）は対象外。
function avatarInitialFontSize(label) {
    const length = Array.from(label || '').length;
    if (length <= 3) return '2.5rem';
    if (length === 4) return '1.875rem';
    if (length === 5) return '1.625rem';
    if (length === 6) return '1.375rem';
    if (length === 7) return '1.25rem';
    if (length === 8) return '1.125rem';
    if (length === 9) return '1rem';
    return '0.875rem';
}

function renderAvatar(eng) {
    const $avatar = $('#det-avatar');
    if (eng.photoUrl) {
        $avatar.css('font-size', '').removeAttr('title');
        $avatar.html(`<img src="/api/files/${SES.escapeHtml(eng.photoUrl)}" alt="${SES.i18n.t('engineer.photo')}" style="width:100%;height:100%;object-fit:cover;">`);
    } else {
        // 写真が無い場合はイニシャル or 氏名先頭文字
        const label = (eng.initialName && eng.initialName.trim())
            ? eng.initialName
            : (eng.fullName ? eng.fullName.charAt(0) : '?');
        $avatar.css({ 'white-space': 'nowrap', 'font-size': avatarInitialFontSize(label) })
            .attr('title', label)
            .text(label);
    }
}

function uploadPhoto(input) {
    if (!input.files || input.files.length === 0) return;
    if (!detailEngineer) { Toast.error(SES.i18n.t('error.engineerNotLoaded')); return; }

    const formData = new FormData();
    formData.append('file', input.files[0]);
    formData.append('kind', 'PHOTO');

    $.ajax({
        url: '/api/files',
        method: 'POST',
        data: formData,
        processData: false,
        contentType: false,
        success: function(res) {
            if (res.code === 200 && res.data) {
                // 要員の photoUrl を保存名で更新
                const updated = Object.assign({}, detailEngineer, { photoUrl: res.data.storedName });
                $.ajax({
                    url: '/api/engineers/' + updated.id,
                    method: 'PUT',
                    contentType: 'application/json',
                    data: JSON.stringify(updated),
                    success: function(r2) {
                        if (r2.code === 200) {
                            // 楽観ロック版を進める（更新APIは Boolean のみ返す）
                            detailEngineer = Object.assign({}, updated, {
                                version: updated.version != null ? updated.version + 1 : updated.version
                            });
                            renderAvatar(detailEngineer);
                            Toast.success(SES.i18n.t('success.updatePhoto'));
                        } else {
                            Toast.error(r2.message || SES.i18n.t('error.savePhotoFailed'));
                        }
                    },
                    error: function (err) { if (!err || !err.status) Toast.error(SES.i18n.t('error.savePhotoFailed')); }
                });
            } else {
                Toast.error(res.message || SES.i18n.t('error.uploadFailed'));
            }
        },
        error: function(xhr) {
            const msg = (xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.uploadFailed');
            Toast.error(msg || SES.i18n.t('error.uploadFailed'));
        }
    }).always(function() { input.value = ''; });
}

// ==========================================
// Skills
// ==========================================
function loadSkills(engineerId) {
    $.ajax({
        url: '/api/engineers/' + engineerId + '/skills',
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                renderSkills(res.data);
            }
        }
    });
}

function renderSkills(skills) {
    // AIパネルの要約は実データのみで組み立てるため、取得済みスキルを共有する
    if (typeof currentEngineerSkills !== 'undefined') {
        currentEngineerSkills = Array.isArray(skills) ? skills : [];
    }
    if (!skills || skills.length === 0) {
        $('#det-skills').html('<span class="badge bg-secondary border border-dark text-light">' + SES.i18n.t('common.notRegistered') + '</span>');
        return;
    }
    
    let html = '';
    skills.forEach(skill => {
        const name = (skill.skillName || '').trim();
        if (!name) {
            return;
        }
        let badgeClass = 'bg-secondary';
        if (skill.proficiency === '上級') badgeClass = 'bg-info';
        if (skill.proficiency === '中級') badgeClass = 'bg-primary';
        
        let expText = skill.experienceYears != null ? ` (${skill.experienceYears}${SES.i18n.t('engineer.experience.unit')})` : '';
        html += `<span class="badge ${badgeClass} border border-dark text-white">${SES.escapeHtml(name)}${expText}</span> `;
    });
    if (!html) {
        $('#det-skills').html('<span class="badge bg-secondary border border-dark text-light">' + SES.i18n.t('common.notRegistered') + '</span>');
        return;
    }
    $('#det-skills').html(html);
}

let skillOptionsHtml = '';
// スキルタグマスタ（id -> {skillName, category}）。カテゴリは技術サマリの分類に使う（#830）
let skillTagById = {};
const SKILL_CATEGORIES = ['言語', 'FW', 'DB', 'OS', 'クラウド', 'ツール', 'その他'];
function fetchSkillOptions(callback) {
    if (skillOptionsHtml) {
        if (callback) callback();
        return;
    }
    $.ajax({
        url: '/api/skill-tags',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const groups = {};
                skillTagById = {};
                res.data.forEach(s => {
                    skillTagById[s.id] = s;
                    if (!groups[s.category]) groups[s.category] = [];
                    groups[s.category].push(s);
                });
                
                skillOptionsHtml = '<option value="">' + SES.i18n.t('engineer.placeholder.selectSkill') + '</option>';
                for (const cat in groups) {
                    skillOptionsHtml += `<optgroup label="${SES.escapeHtml(cat)}">`;
                    groups[cat].forEach(s => {
                        skillOptionsHtml += `<option value="${s.id}">${SES.escapeHtml(s.skillName)}</option>`;
                    });
                    skillOptionsHtml += `</optgroup>`;
                }
                if (callback) callback();
            }
        }
    });
}

function openSkillModal() {
    if (typeof currentEngineerId === 'undefined') {
        Toast.error(SES.i18n.t('error.engineerNotLoaded'));
        return;
    }
    
    fetchSkillOptions(() => {
        $.ajax({
            url: '/api/engineers/' + currentEngineerId + '/skills',
            method: 'GET',
            success: function(res) {
                if (res.code === 200) {
                    const tbody = $('#skill-edit-tbody');
                    tbody.empty();
                    
                    if (res.data && res.data.length > 0) {
                        res.data.forEach(skill => {
                            addSkillRow(skill);
                        });
                    } else {
                        addSkillRow();
                    }
                    
                    bootstrap.Modal.getOrCreateInstance(document.getElementById('skillEditModal')).show();
                }
            }
        });
    });
}

/** カテゴリ表示（表示専用）。想定外のマスタ値でも実値をそのまま出す。 */
function showSkillCategory(categorySelect, category) {
    if (!category) return;
    let exists = false;
    categorySelect.find('option').each(function() {
        if ($(this).val() === category) exists = true;
    });
    if (!exists) categorySelect.append($('<option>').val(category).text(category));
    categorySelect.val(category);
}

function addSkillRow(skill = null) {
    const tr = $('<tr>');
    
    // Skill Select
    const select = $(`<select class="form-select form-select-sm form-select-dark bg-secondary text-white border-dark skill-id-select">`).html(skillOptionsHtml);
    if (skill && skill.skillId) select.val(skill.skillId);

    // カテゴリは共有マスタ（m_skill_tag）の分類で、全要員の技術サマリに効く。
    // 要員単位のこの画面から書き換えると他要員にも波及し、更新権限の無いロール
    // （営業等）ではスキル保存全体が止まるため、ここでは表示のみとする。
    // 変更はスキルタグ管理側で行う（#830レビュー）。
    const categorySelect = $(`<select class="form-select form-select-sm form-select-dark bg-secondary text-white border-dark skill-category-select" disabled>`)
        .html(SKILL_CATEGORIES.map(c => `<option value="${c}">${SES.escapeHtml(SES.i18n.t('skill.category.' + ({'言語':'language','FW':'framework','DB':'database','クラウド':'cloud','OS':'os','ツール':'tool','その他':'other'}[c] || 'other')) || c)}</option>`).join(''));
    categorySelect.attr('title', SES.i18n.t('skill.title'));
    const initialCategory = (skill && skill.category)
        || (skill && skill.skillId && skillTagById[skill.skillId] ? skillTagById[skill.skillId].category : null);
    showSkillCategory(categorySelect, initialCategory);
    select.on('change', function() {
        const tag = skillTagById[$(this).val()];
        if (tag && tag.category) showSkillCategory(categorySelect, tag.category);
    });
    
    // Proficiency Select
    const profSelect = $(`
        <select class="form-select form-select-sm form-select-dark bg-secondary text-white border-dark skill-prof-select">
            <option value="初級">${SES.i18n.t('engineer.skill.proficiency.beginner')}</option>
            <option value="中級">${SES.i18n.t('engineer.skill.proficiency.intermediate')}</option>
            <option value="上級">${SES.i18n.t('engineer.skill.proficiency.advanced')}</option>
        </select>
    `);
    if (skill && skill.proficiency) profSelect.val(skill.proficiency);
    
    // Experience Years Input
    const expInput = $(`<input type="number" class="form-control form-control-sm form-control-dark bg-secondary text-white border-dark skill-exp-input" min="0" step="1" placeholder="${SES.i18n.t('engineer.experience.unit')}">`);
    if (skill && skill.experienceYears != null) expInput.val(skill.experienceYears);
    
    // Delete Button
    const delBtn = $('<button type="button" class="btn btn-sm btn-outline-danger border-danger"><i class="bi bi-trash"></i></button>');
    delBtn.on('click', function() {
        $(this).closest('tr').remove();
    });
    
    tr.append($('<td>').append(select));
    tr.append($('<td>').append(categorySelect));
    tr.append($('<td>').append(profSelect));
    tr.append($('<td>').append(expInput));
    tr.append($('<td class="text-center">').append(delBtn));
    
    $('#skill-edit-tbody').append(tr);
}

function saveSkills() {
    // カテゴリは共有マスタの表示のみで、ここからは更新しない（addSkillRow参照）。
    // マスタ更新を挟まないため、権限の無いロールでもスキル保存が止まらず、
    // 一部だけマスタが変わってスキル未保存になる経路も無い。

    const skills = [];
    let invalidExperience = false;
    $('#skill-edit-tbody tr').each(function() {
        const skillId = $(this).find('.skill-id-select').val();
        if (skillId) {
            // 小数の経験年数を parseInt で黙って切り捨てない（#1558）。
            const rawExperience = $(this).find('.skill-exp-input').val();
            const experienceYears = rawExperience ? Number(rawExperience) : null;
            if (experienceYears !== null && !Number.isInteger(experienceYears)) invalidExperience = true;
            skills.push({
                skillId: parseInt(skillId),
                proficiency: $(this).find('.skill-prof-select').val(),
                experienceYears: experienceYears
            });
        }
    });
    if (invalidExperience) {
        Toast.error(SES.i18n.t('validation.integer', [SES.i18n.t('engineer.experience')]));
        return;
    }
    
    // APIは SkillReplaceRequest（expectedVersion・reason・skills）を受け取る（#265）。
    // expectedVersion は表示中の要員の楽観ロック値、reason は変更イベントの理由として残る。
    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/skills',
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify({
            expectedVersion: detailEngineer ? detailEngineer.version : null,
            reason: SES.i18n.t('engineer.skill.updateReason'),
            skills: skills
        }),
        success: function(res) {
            if (res.code === 200) {
                // 保存で要員のversionが進むため、続けて保存できるよう画面側も進める
                if (detailEngineer && detailEngineer.version != null) {
                    detailEngineer.version += 1;
                }
                Toast.success(SES.i18n.t('success.saveSkills'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('skillEditModal')).hide();
                loadSkills(currentEngineerId);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        },
        error: function(err) {
            console.error(err);
            Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.saveFailed'));
        }
    });
}

// ==========================================
// Careers
// ==========================================
function loadCareers(engineerId) {
    $.ajax({
        url: '/api/engineers/' + engineerId + '/careers',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderCareers(res.data);
            }
        }
    });
}

function renderCareers(careers) {
    const tbody = $('#career-table-body');
    tbody.empty();
    
    if (!careers || careers.length === 0) {
        tbody.html('<tr><td colspan="4" class="text-center text-muted">' + SES.i18n.t('engineer.career.empty') + '</td></tr>');
        return;
    }
    
    careers.forEach(car => {
        const fromStr = car.periodFrom ? car.periodFrom.substring(0, 7) : '?';
        const toStr = car.periodTo ? car.periodTo.substring(0, 7) : SES.i18n.t('engineer.career.present');
        
        const tr = `
            <tr>
                <td>${fromStr} 〜 ${toStr}</td>
                <td class="prose-cell">
                    <div class="fw-bold">${SES.escapeHtml(car.projectName || '-')}</div>
                    <div class="small text-muted">${SES.escapeHtml(car.clientIndustry || '')} ${car.techStack ? ' / ' + SES.escapeHtml(car.techStack) : ''}</div>
                </td>
                <td>
                    <div>${SES.escapeHtml(car.role || '-')}</div>
                    ${car.teamSize ? `<div class="small text-muted">${car.teamSize}${SES.i18n.t('common.personUnit')}</div>` : ''}
                </td>
                <td class="text-end">
                    <div class="btn-group btn-group-sm">
                        <button class="btn btn-outline-info border-info" onclick="editCareer(${car.id})"><i class="bi bi-pencil"></i></button>
                        <button class="btn btn-outline-danger border-danger" onclick="deleteCareer(${car.id})"><i class="bi bi-trash"></i></button>
                    </div>
                </td>
            </tr>
        `;
        tbody.append(tr);
    });
}

let editingCareerVersion = null; // 編集画面を開いた時の版（#1696）

function openCareerModal() {
    editingCareerVersion = null;
    $('#career-form')[0].reset();
    $('#car-id').val('');
    bootstrap.Modal.getOrCreateInstance(document.getElementById('careerModal')).show();
}

function editCareer(id) {
    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/careers/' + id,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const car = res.data;
                editingCareerVersion = car.version;
                $('#car-id').val(car.id);
                $('#car-periodFrom').val(car.periodFrom);
                $('#car-periodTo').val(car.periodTo || '');
                $('#car-projectName').val(car.projectName);
                $('#car-clientIndustry').val(car.clientIndustry || '');
                $('#car-role').val(car.role || '');
                $('#car-teamSize').val(car.teamSize || '');
                $('#car-techStack').val(car.techStack || '');
                $('#car-description').val(car.description || '');
                const phases = (car.phases || '').split(',');
                $('.car-phase').each(function() { $(this).prop('checked', phases.includes($(this).val())); });
                $('#car-os').val(car.os || '');
                $('#car-db').val(car.db || '');
                $('#car-framework').val(car.framework || '');
                
                bootstrap.Modal.getOrCreateInstance(document.getElementById('careerModal')).show();
            }
        }
    });
}

function saveCareer() {
    // 小数のチーム規模を parseInt で黙って切り捨てない（#1558）。
    const rawTeamSize = $('#car-teamSize').val();
    const teamSize = rawTeamSize ? Number(rawTeamSize) : null;
    if (teamSize !== null && !Number.isInteger(teamSize)) {
        Toast.error(SES.i18n.t('validation.integer', [SES.i18n.t('engineer.career.teamSize')]));
        $('#car-teamSize').focus();
        return;
    }
    const id = $('#car-id').val();
    const data = {
        engineerId: currentEngineerId,
        periodFrom: $('#car-periodFrom').val(),
        periodTo: $('#car-periodTo').val() || null,
        projectName: $('#car-projectName').val(),
        clientIndustry: $('#car-clientIndustry').val() || null,
        role: $('#car-role').val() || null,
        teamSize: teamSize,
        techStack: $('#car-techStack').val() || null,
        description: $('#car-description').val() || null,
        // 工程なしへ変更できるよう、未選択でも空文字で送る（nullでは既存値を消せない）
        phases: $('.car-phase:checked').map(function() { return $(this).val(); }).get().join(','),
        os: $('#car-os').val() || '',
        db: $('#car-db').val() || '',
        framework: $('#car-framework').val() || ''
    };
    
    if (id) {
        data.id = parseInt(id);
        data.version = editingCareerVersion;
    }
    
    if (!data.periodFrom || !data.projectName) {
        Toast.error(SES.i18n.t('error.requiredFields'));
        return;
    }
    
    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/careers' + (id ? '/' + id : ''),
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('success.saveCareer'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('careerModal')).hide();
                loadCareers(currentEngineerId);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        }
    });
}

function deleteCareer(id) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'),
        text: SES.i18n.t('confirm.deleteCareer'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/engineers/' + currentEngineerId + '/careers/' + id,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('success.delete'));
                        loadCareers(currentEngineerId);
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                }
            });
        }
    });
}

// ==========================================
// Sales Reps
// ==========================================
function loadSalesReps(engineerId) {
    if (!engineerId) return;
    const history = $('#toggle-sales-history').is(':checked');
    const url = '/api/engineers/' + engineerId + '/sales-reps' + (history ? '/history' : '');
    
    $.ajax({
        url: url,
        method: 'GET',
        success: function(res) {
            if (res.code === 200) {
                renderSalesReps(res.data);
            }
        }
    });
}

function renderSalesReps(reps) {
    const list = $('#sales-rep-list');
    list.empty();
    
    if (!reps || reps.length === 0) {
        list.html('<li class="list-group-item bg-transparent text-center text-muted small py-3 border-0">' + SES.i18n.t('engineer.salesUser.empty', '担当営業が設定されていません') + '</li>');
        return;
    }
    
    reps.forEach(rep => {
        const isActive = !rep.releasedAt;
        const primaryBadge = rep.primaryFlag === 1 && isActive 
            ? '<span class="badge bg-primary ms-2">' + SES.escapeHtml(SES.i18n.t('engineerSales.primary')) + '</span>' : '';
        const historyBadge = !isActive 
            ? '<span class="badge bg-secondary ms-2">' + SES.escapeHtml(SES.i18n.t('engineer.salesRep.pastBadge')) + '</span>' : '';
            
        const dateStr = rep.assignedAt + ' 〜 ' + (rep.releasedAt ? rep.releasedAt : '');
        
        // Actions
        let actionHtml = '';
        if (isActive) {
            actionHtml = `
                <div class="dropdown">
                    <button class="btn btn-sm btn-link text-muted p-0 tap-target-32" type="button" data-bs-toggle="dropdown" aria-expanded="false" aria-label="${SES.escapeHtml(SES.i18n.t('common.actions', '操作'))}">
                        <i class="bi bi-three-dots-vertical"></i>
                    </button>
                    <ul class="dropdown-menu dropdown-menu-end dropdown-menu-dark shadow">
                        ${rep.primaryFlag !== 1 ? `<li><a class="dropdown-item small" href="javascript:void(0)" onclick="setPrimarySalesRep(${rep.id})"><i class="bi bi-star me-2 text-warning"></i>${SES.escapeHtml(SES.i18n.t('engineer.salesRep.makePrimary'))}</a></li>` : ''}
                        <li><a class="dropdown-item small text-danger" href="javascript:void(0)" onclick="releaseSalesRep(${rep.id})"><i class="bi bi-person-x me-2"></i>${SES.escapeHtml(SES.i18n.t('engineer.salesRep.release'))}</a></li>
                    </ul>
                </div>
            `;
        }

        const html = `
            <li class="list-group-item bg-transparent border-bottom border-dark px-3 py-2 ${!isActive ? 'opacity-75' : ''}">
                <div class="d-flex justify-content-between align-items-center">
                    <div>
                        <div class="fw-bold text-light">${SES.escapeHtml(rep.salesUserName || '-')} ${primaryBadge}${historyBadge}</div>
                        <div class="small text-muted"><i class="bi bi-calendar-event me-1"></i>${dateStr}</div>
                        ${rep.remarks ? `<div class="small text-muted mt-1">${SES.escapeHtml(rep.remarks)}</div>` : ''}
                    </div>
                    ${actionHtml}
                </div>
            </li>
        `;
        list.append(html);
    });
}

// ==========================================
// 所属BP（#984）
// ==========================================
function loadBpAffiliations(engineerId) {
    $.ajax({
        url: '/api/engineers/' + engineerId + '/bp-affiliations',
        method: 'GET',
        success: function(res) {
            if (res.code === 200) renderBpAffiliations(res.data);
            else Toast.error(res.message || SES.i18n.t('engineer.bpAffiliation.loadFailed'));
        },
        error: function(xhr) {
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('engineer.bpAffiliation.loadFailed'));
        }
    });
}

function renderBpAffiliations(rows) {
    const list = rows || [];
    $('#bp-affiliation-missing').toggleClass('d-none', list.some(row => row.current));
    $('#bp-affiliation-list').html(list.map(row => `
        <li class="list-group-item bg-transparent border-bottom border-dark px-3 py-2 ${row.current ? '' : 'opacity-75'}">
            <div class="fw-bold text-light">${SES.escapeHtml(row.bpCompanyName || '#' + row.bpCompanyId)}
                ${row.current ? '<span class="badge bg-primary ms-2">' + SES.escapeHtml(SES.i18n.t('engineer.bpAffiliation.current')) + '</span>' : ''}</div>
            <div class="small text-muted"><i class="bi bi-calendar-event me-1"></i>${SES.escapeHtml(row.validFrom)} 〜 ${SES.escapeHtml(row.validTo || '')}</div>
        </li>`).join(''));
}

function openBpAffiliationModal() {
    if (!detailEngineer) { Toast.error(SES.i18n.t('error.engineerNotLoaded')); return; }
    $.ajax({
        url: '/api/engineers/bp-company-options',
        method: 'GET',
        success: function(res) {
            if (res.code !== 200) { Toast.error(res.message || SES.i18n.t('engineer.bpAffiliation.loadFailed')); return; }
            const select = $('#bpa-bpCompanyId').empty()
                .append($('<option>').val('').text(SES.i18n.t('engineer.bpAffiliation.selectPlaceholder')));
            (res.data || []).forEach(c => select.append($('<option>').val(c.id).text(c.name)));
            const now = new Date();
            $('#bpa-validFrom').val(now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0')
                + '-' + String(now.getDate()).padStart(2, '0'));
            bootstrap.Modal.getOrCreateInstance(document.getElementById('bpAffiliationModal')).show();
        },
        error: function(xhr) {
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('engineer.bpAffiliation.loadFailed'));
        }
    });
}

function saveBpAffiliation() {
    const bpCompanyId = $('#bpa-bpCompanyId').val();
    const validFrom = $('#bpa-validFrom').val();
    if (!bpCompanyId) { Toast.error(SES.i18n.t('error.engineer.validation.bpCompanyRequired')); return; }
    if (!validFrom) { Toast.error(SES.i18n.t('error.bpAffiliation.validation.validFromRequired')); return; }
    $('#bpa-save').prop('disabled', true);
    $.ajax({
        url: '/api/engineers/' + detailEngineer.id + '/bp-affiliations',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ bpCompanyId: Number(bpCompanyId), validFrom: validFrom }),
        success: function(res) {
            if (res.code !== 200) { Toast.error(res.message || SES.i18n.t('error.saveFailed')); return; }
            bootstrap.Modal.getOrCreateInstance(document.getElementById('bpAffiliationModal')).hide();
            Toast.success(SES.i18n.t('engineer.bpAffiliation.saved'));
            renderBpAffiliations(res.data);
        },
        error: function(xhr) {
            Toast.error((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('error.saveFailed'));
        },
        complete: function() { $('#bpa-save').prop('disabled', false); }
    });
}

function openSalesRepModal() {
    $.ajax({
        url: '/api/engineers/sales-user-options',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const select = $('#sr-salesUserId');
                select.empty();
                select.append('<option value="">' + SES.escapeHtml(SES.i18n.t('engineer.salesRep.selectPlaceholder')) + '</option>');
                res.data.forEach(u => {
                    select.append($('<option>').val(u.id).text(u.realName));
                });
                $('#sales-rep-form')[0].reset();
                bootstrap.Modal.getOrCreateInstance(document.getElementById('salesRepModal')).show();
            }
        }
    });
}

function saveSalesRep() {
    const salesUserId = $('#sr-salesUserId').val();
    if (!salesUserId) {
        Toast.error(SES.i18n.t('error.requiredFields'));
        return;
    }
    
    const data = {
        salesUserId: parseInt(salesUserId),
        primaryFlag: $('#sr-primaryFlag').is(':checked') ? 1 : 0,
        remarks: $('#sr-remarks').val() || null
    };
    
    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/sales-reps',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('success.save'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('salesRepModal')).hide();
                loadSalesReps(currentEngineerId);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        }
    });
}

function setPrimarySalesRep(assignmentId) {
    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/sales-reps/' + assignmentId + '/primary',
        method: 'PUT',
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('success.update'));
                loadSalesReps(currentEngineerId);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        }
    });
}

function releaseSalesRep(assignmentId) {
    Swal.fire({
        title: SES.i18n.t('common.confirm'),
        text: SES.i18n.t('engineerSales.confirmRelease'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('engineerSales.release'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/engineers/' + currentEngineerId + '/sales-reps/' + assignmentId,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        // 削除ではなく解除（履歴に残る）なので文言を分ける（#272）
                        Toast.success(SES.i18n.t('success.releaseSalesRep'));
                        loadSalesReps(currentEngineerId);
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                }
            });
        }
    });
}

// ==========================================
// Proposal History
// ==========================================
function loadProposalHistory(engineerId) {
    $.ajax({
        url: '/api/engineers/' + engineerId + '/proposal-history',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderProposalHistory(res.data);
            }
        }
    });
}

function renderProposalHistory(historyList) {
    const tbody = $('#proposal-history-table-body');
    tbody.empty();
    
    if (!historyList || historyList.length === 0) {
        tbody.html('<tr><td colspan="5" class="text-center text-muted">' + SES.i18n.t('proposal.history.empty', '提案履歴がありません') + '</td></tr>');
        return;
    }
    
    historyList.forEach(p => {
        let statusBadge = 'bg-secondary';
        if (p.status === '書類選考中' || p.status === '一次面接' || p.status === '二次面接' || p.status === '結果待ち') statusBadge = 'bg-primary';
        if (p.status === '成約') statusBadge = 'bg-success';
        if (p.status === '見送り') statusBadge = 'bg-danger';

        const proposedAtStr = p.proposedAt ? p.proposedAt.replace('T', ' ').substring(0, 10) : '-';
        const priceStr = p.proposedUnitPrice ? '¥' + p.proposedUnitPrice.toLocaleString() : '-';

        const tr = `
            <tr>
                <td>${proposedAtStr}</td>
                <td><div class="fw-bold">${SES.escapeHtml(p.customerName || '-')}</div></td>
                <td><div>${SES.escapeHtml(p.projectName || '-')}</div></td>
                <td><span class="badge ${statusBadge}">${SES.escapeHtml(SES.i18n.e('proposalStatus', p.status) || p.status)}</span></td>
                <td class="text-end tabular-nums text-nowrap">${priceStr}</td>
            </tr>
        `;
        tbody.append(tr);
    });
}

// ==========================================
// Followups (FR-11 要員フォロー・定着リスク管理)
// ==========================================
function followupTypeLabel(type) {
    if (type === '1on1') return SES.i18n.t('engineerFollowup.type.oneOnOne');
    if (type === '面談') return SES.i18n.t('engineerFollowup.type.interview');
    if (type === '連絡') return SES.i18n.t('engineerFollowup.type.contact');
    return type || '-';
}

function loadFollowups(engineerId) {
    $.ajax({
        url: '/api/engineers/' + engineerId + '/followups',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                renderFollowups(res.data);
            }
        }
    });
}

// 定着リスクの加点理由（#1156）。code→文言は i18n、value/points を差し込む。
function retentionRiskReasonText(reason) {
    if (!reason) return '';
    const keys = {
        BENCH: 'engineerFollowup.riskReason.bench',
        SATISFACTION: 'engineerFollowup.riskReason.satisfaction',
        FOLLOWUP_GAP: 'engineerFollowup.riskReason.followupGap'
    };
    const fallbacks = {
        BENCH: '待機{0}日（+{1}）',
        SATISFACTION: '満足度が低い（{0}）（+{1}）',
        FOLLOWUP_GAP: '最後のフォローから{0}日（+{1}）'
    };
    if (!keys[reason.code]) return '';
    return SES.i18n.t(keys[reason.code], [reason.value, reason.points], fallbacks[reason.code]);
}
function retentionRiskReasonsHtml(reasons) {
    const texts = (reasons || []).map(retentionRiskReasonText).filter(Boolean);
    if (!texts.length) return '';
    return '<div class="text-muted small mt-1">' + texts.map(t => SES.escapeHtml(t)).join('<br>') + '</div>';
}

function loadRetentionRisk(engineerId) {
    $.ajax({
        url: '/api/engineers/' + engineerId + '/retention-risk',
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const risk = res.data;
                const badgeClass = risk.highRisk ? 'text-danger fw-bold' : 'text-white';
                $('#followup-risk-score').html(`<span class="${badgeClass}">${risk.score}</span>` +
                    (risk.highRisk ? ` <span class="badge bg-danger ms-1">${SES.i18n.t('engineerFollowup.riskLevel.high')}</span>` : '') +
                    retentionRiskReasonsHtml(risk.reasons));
            }
        }
    });
}

function renderFollowups(followups) {
    const list = $('#followup-list');
    list.empty();

    // 次回フォロー期日: 最新(followupDate降順の先頭)のnextDateを採用
    const latest = followups && followups.length > 0 ? followups[0] : null;
    if (latest && latest.nextDate) {
        const overdue = new Date(latest.nextDate) < new Date(new Date().toDateString());
        $('#followup-next-due').html(`<span class="${overdue ? 'text-danger' : 'text-white'}">${SES.escapeHtml(latest.nextDate)}</span>`);
    } else {
        $('#followup-next-due').html(`<span class="text-muted">${SES.i18n.t('engineerFollowup.noNextDue')}</span>`);
    }

    if (!followups || followups.length === 0) {
        list.html('<li class="list-group-item bg-transparent border-dark text-muted small text-center py-3">' + SES.i18n.t('engineerFollowup.empty') + '</li>');
        return;
    }

    followups.forEach(fu => {
        const satisfactionStr = fu.satisfaction ? '★'.repeat(fu.satisfaction) + '☆'.repeat(5 - fu.satisfaction) : '-';
        const item = `
            <li class="list-group-item bg-transparent border-dark px-3 py-2">
                <div class="d-flex justify-content-between align-items-start gap-2">
                    <div class="text-break">
                        <span class="badge bg-secondary border border-dark text-light me-1">${SES.escapeHtml(followupTypeLabel(fu.followupType))}</span>
                        <span class="text-white small text-nowrap">${SES.escapeHtml(fu.followupDate || '-')}</span>
                        ${fu.topic ? `<div class="text-light small mt-1">${SES.escapeHtml(fu.topic)}</div>` : ''}
                        <div class="text-muted small">${SES.i18n.t('engineerFollowup.satisfaction')}: ${satisfactionStr}</div>
                        ${fu.nextDate ? `<div class="text-muted small">${SES.i18n.t('engineerFollowup.nextDate')}: <span class="text-nowrap">${SES.escapeHtml(fu.nextDate)}</span></div>` : ''}
                    </div>
                    <div class="btn-group btn-group-sm flex-shrink-0">
                        <button class="btn btn-outline-info border-info btn-sm" onclick="editFollowup(${fu.id})"><i class="bi bi-pencil"></i></button>
                        <button class="btn btn-outline-danger border-danger btn-sm" onclick="deleteFollowup(${fu.id})"><i class="bi bi-trash"></i></button>
                    </div>
                </div>
            </li>
        `;
        list.append(item);
    });
}

let editingFollowupVersion = null; // 編集画面を開いた時の版（#1696）

function openFollowupModal() {
    editingFollowupVersion = null;
    $('#followup-form')[0].reset();
    $('#fu-id').val('');
    bootstrap.Modal.getOrCreateInstance(document.getElementById('followupModal')).show();
}

function editFollowup(id) {
    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/followups/' + id,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data) {
                const fu = res.data;
                editingFollowupVersion = fu.version;
                $('#fu-id').val(fu.id);
                $('#fu-followupType').val(fu.followupType);
                $('#fu-followupDate').val(fu.followupDate);
                $('#fu-satisfaction').val(fu.satisfaction || '');
                $('#fu-nextDate').val(fu.nextDate || '');
                $('#fu-topic').val(fu.topic || '');
                $('#fu-content').val(fu.content || '');

                bootstrap.Modal.getOrCreateInstance(document.getElementById('followupModal')).show();
            }
        }
    });
}

function saveFollowup() {
    const id = $('#fu-id').val();
    const data = {
        engineerId: currentEngineerId,
        followupType: $('#fu-followupType').val(),
        followupDate: $('#fu-followupDate').val(),
        satisfaction: $('#fu-satisfaction').val() ? parseInt($('#fu-satisfaction').val()) : null,
        nextDate: $('#fu-nextDate').val() || null,
        topic: $('#fu-topic').val() || null,
        content: $('#fu-content').val() || null
    };

    if (id) {
        data.id = parseInt(id);
        data.version = editingFollowupVersion;
    }

    if (!data.followupType || !data.followupDate) {
        Toast.error(SES.i18n.t('error.requiredFields'));
        return;
    }

    $.ajax({
        url: '/api/engineers/' + currentEngineerId + '/followups' + (id ? '/' + id : ''),
        method: id ? 'PUT' : 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            if (res.code === 200) {
                Toast.success(SES.i18n.t('success.saveFollowup'));
                bootstrap.Modal.getOrCreateInstance(document.getElementById('followupModal')).hide();
                loadFollowups(currentEngineerId);
                loadRetentionRisk(currentEngineerId);
            } else {
                Toast.error(res.message || SES.i18n.t('error.saveFailed'));
            }
        }
    });
}

function deleteFollowup(id) {
    Swal.fire({
        title: SES.i18n.t('common.deleteConfirmTitle'),
        text: SES.i18n.t('confirm.deleteFollowup'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonColor: '#dc3545',
        confirmButtonText: SES.i18n.t('common.delete'),
        cancelButtonText: SES.i18n.t('common.cancel')
    }).then((result) => {
        if (result.isConfirmed) {
            $.ajax({
                url: '/api/engineers/' + currentEngineerId + '/followups/' + id,
                method: 'DELETE',
                success: function(res) {
                    if (res.code === 200) {
                        Toast.success(SES.i18n.t('success.delete'));
                        loadFollowups(currentEngineerId);
                        loadRetentionRisk(currentEngineerId);
                    } else {
                        Toast.error(res.message || SES.i18n.t('error.deleteFailed'));
                    }
                }
            });
        }
    });
}

function loadEngineerLifecycleCases(engineerId) {
    const list = $('#lifecycle-cases-list');
    if (!list.length) return;
    $.ajax({
        url: '/api/lifecycle/cases?engineerId=' + engineerId,
        method: 'GET',
        success: function(res) {
            if (res.code === 200 && res.data && res.data.length > 0) {
                let html = '';
                res.data.forEach(c => {
                    const typeKeys = { 'JOIN': 'engineer.lifecycle.type.JOIN', 'ASSIGNMENT': 'engineer.lifecycle.type.ASSIGNMENT', 'TRANSFER': 'engineer.lifecycle.type.TRANSFER', 'LEAVE': 'engineer.lifecycle.type.LEAVE', 'REINSTATEMENT': 'engineer.lifecycle.type.REINSTATEMENT', 'RESIGNATION': 'engineer.lifecycle.type.RESIGNATION' };
                    const statusClass = c.status === 'COMPLETED' ? 'bg-success' : (c.status === 'ACTIVE' ? 'bg-primary' : 'bg-secondary');
                    html += `
                        <li class="list-group-item bg-transparent text-light border-dark d-flex justify-content-between align-items-center py-2">
                            <div class="min-w-0">
                                <span class="badge ${statusClass} me-1">${SES.escapeHtml(typeKeys[c.lifecycleType] ? SES.i18n.t(typeKeys[c.lifecycleType]) : c.lifecycleType)}</span>
                                <span class="small font-monospace">${SES.escapeHtml(c.caseNo)}</span>
                                <div class="text-muted" style="font-size: 0.75rem;">${SES.escapeHtml(SES.i18n.t('engineer.lifecycle.anchorDate'))}: ${SES.escapeHtml(c.anchorDate || '-')}</div>
                            </div>
                            ${SES.menu.can('lifecycle') ? `<a href="/lifecycle/${c.id}" class="btn btn-sm btn-outline-light py-0 px-2 text-nowrap flex-shrink-0 ms-2" style="font-size: 0.75rem;">${SES.escapeHtml(SES.i18n.t('common.detail'))}</a>` : ''}
                        </li>
                    `;
                });
                list.html(html);
            } else {
                list.html('<li class="list-group-item bg-transparent text-muted small py-3 text-center">' + SES.escapeHtml(SES.i18n.t('engineer.lifecycle.empty')) + '</li>');
            }
        },
        error: function() {
            list.html('<li class="list-group-item bg-transparent text-muted small py-3 text-center">' + SES.escapeHtml(SES.i18n.t('engineer.lifecycle.empty')) + '</li>');
        }
    });
}

