// プロフィール・スキル申請（engineer-self-service-portal-v2 A1）
document.addEventListener('click', (e) => {
    const remove = e.target.closest('.skill-remove, .career-remove');
    if (remove) remove.closest('.skill-row, .career-row').remove();
});

document.addEventListener('DOMContentLoaded', () => {
    window.myProfileData = null;
    window._masterSkills = [];
    loadMasterSkills();
    loadProfile();
    loadSkillSheet();
    loadRequests();

    document.getElementById('change-type').addEventListener('change', buildChangeForm);
    document.getElementById('change-submit').addEventListener('click', submitChangeRequest);
    // 圏外下書きが同期送信されたら申請一覧だけ読み直す（#1241追加指摘と同型）。
    // loadProfileは変更申請フォームを作り直して入力中の内容を消すため、ここでは呼ばない。
    window.addEventListener('ses:pwa-synced', event => {
        const screens = (event.detail && event.detail.screens) || [];
        if (screens.includes('change-request')) loadRequests();
    });
});

function loadMasterSkills() {
    SES.api.get('/api/my/profile/skill-options')
        .then(res => {
            window._masterSkills = Array.isArray(res) ? res : ((res && res.records) ? res.records : []);
            if (window.myProfileData) buildChangeForm();
        })
        .catch(error => {
            console.error(error);
            window._masterSkills = [];
            console.error(error.message || 'スキル候補の取得に失敗しました');
        });
}

function loadProfile() {
    SES.api.get('/api/my/profile')
        .then(data => {
            window.myProfileData = data;
            renderProfile(data);
            renderContracts(data.contracts || []);
            renderSkills(data.skills || []);
            renderCareers(data.careers || []);
            buildChangeForm();
        })
        .catch(error => {
            console.error(error);
            console.error(error.message || 'プロフィールの取得に失敗しました');
        });
}

function loadRequests() {
    SES.api.get('/api/my/change-requests', { current: 1, size: 100 })
        .then(data => renderRequests(data.records || []))
        .catch(error => {
            console.error(error);
            console.error(error.message || '変更申請一覧の取得に失敗しました');
        });
}

const ENGINEER_STATUS_KEYS = { '稼動中': 'engineer.status.active', '稼働中': 'engineer.status.active', '退場予定': 'engineer.status.leavingScheduled', Bench: 'engineer.status.bench', '提案中': 'engineer.status.proposed' };
const CONTRACT_STATUS_KEYS = { '稼動中': 'contract.status.active', '稼働中': 'contract.status.active', '準備中': 'contract.status.preparing', '終了': 'contract.status.ended', '解約': 'contract.status.cancelled' };
const CONTRACT_TYPE_KEYS = { '準委任': 'enum.contractType.ses', '請負': 'enum.contractType.contract', '派遣': 'enum.contractType.dispatch' };
const PROFICIENCY_KEYS = { '初級': 'my.skill.proficiency.beginner', '中級': 'my.skill.proficiency.intermediate', '上級': 'my.skill.proficiency.advanced' };
const CHANGE_REQUEST_STATUS_KEYS = { '下書き': 'changeRequest.status.draft', '申請中': 'changeRequest.status.applied', '承認済': 'changeRequest.status.approved', '反映済': 'changeRequest.status.reflected', '取下げ': 'changeRequest.status.withdrawn', '差戻し': 'changeRequest.status.returned', '却下': 'changeRequest.status.rejected', '競合': 'changeRequest.status.conflict' };
function labelFromKeys(keys, value) {
    if (!value) return value || '';
    return keys[value] ? SES.i18n.t(keys[value], value) : value;
}

function renderProfile(data) {
    const b = (v, fallback) => v == null || v === '' ? (fallback || '—') : SES.escapeHtml(String(v));
    document.getElementById('profile-body').innerHTML = `
        <div class="row">
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.name','氏名'))}</label> ${b(data.fullName)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.kana','カナ'))}</label> ${b(data.fullNameKana)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.station','最寄駅'))}</label> ${b(data.nearestStation)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.prefecture','都道府県'))}</label> ${b(data.prefecture)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.available','稼働可能日'))}</label> ${b(data.availableDate)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.experience','経験年数'))}</label> ${b(data.experienceYears)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.japanese','日本語レベル'))}</label> ${b(data.japaneseLevel)}</div>
            <div class="col-6"><label class="text-muted">${SES.escapeHtml(SES.i18n.t('my.profile.field.status','ステータス'))}</label> ${b(labelFromKeys(ENGINEER_STATUS_KEYS, data.status))}</div>
        </div>`;
}

function renderContracts(contracts) {
    const el = document.getElementById('contracts-body');
    if (!contracts.length) { el.textContent = SES.i18n.t('my.profile.noData', 'データがありません'); return; }
    el.innerHTML = contracts.map(c => {
        const parties = [c.customerName, c.projectName].filter(v => v).join(' / ');
        const location = [c.workLocation, c.jobDescription].filter(v => v).join(' / ');
        return `
        <div class="border-bottom py-2">
            <div class="fw-bold">${SES.escapeHtml(c.contractNo || '')} <span class="badge bg-primary">${SES.escapeHtml(labelFromKeys(CONTRACT_STATUS_KEYS, c.status))}</span></div>
            ${parties ? `<div>${SES.escapeHtml(parties)}</div>` : ''}
            <div class="text-muted">${SES.escapeHtml(c.startDate || '')} 〜 ${SES.escapeHtml(c.endDate || SES.i18n.t('my.profile.undecided', '未定'))}・${SES.escapeHtml(labelFromKeys(CONTRACT_TYPE_KEYS, c.contractType))}</div>
            ${location ? `<div class="text-muted small">${SES.escapeHtml(location)}</div>` : ''}
        </div>`;
    }).join('');
}

function renderSkills(skills) {
    const el = document.getElementById('skills-body');
    if (!skills.length) { el.textContent = SES.i18n.t('my.profile.noData', 'データがありません'); return; }
    el.innerHTML = skills.map(s => `<div class="d-flex justify-content-between border-bottom py-1">
        <span>${SES.escapeHtml(s.skillName || '')}</span><span class="text-muted">${SES.escapeHtml(labelFromKeys(PROFICIENCY_KEYS, s.proficiency))}${s.experienceYears == null ? '' : '・' + SES.escapeHtml(SES.i18n.t('my.skill.years', [s.experienceYears], '{0}年'))}</span>
    </div>`).join('');
}

function renderCareers(careers) {
    const el = document.getElementById('careers-body');
    if (!careers.length) { el.textContent = SES.i18n.t('my.profile.noData', 'データがありません'); return; }
    el.innerHTML = careers.map(c => `<div class="border-bottom py-2">
        <div class="fw-bold">${SES.escapeHtml(c.projectName || '')}</div>
        <div class="text-muted">${SES.escapeHtml(c.periodFrom || '')} 〜 ${SES.escapeHtml(c.periodTo || '')}・${SES.escapeHtml(c.clientIndustry || '')}・${SES.escapeHtml(c.role || '')}</div>
        <div class="small">${SES.escapeHtml(c.description || '')} ${SES.escapeHtml(c.techStack || '')}</div>
    </div>`).join('');
}

const CHANGE_REQUEST_TYPE_KEYS = { 'profile.change': 'my.changeRequest.type.profile', 'skill.change': 'my.changeRequest.type.skill', 'career.change': 'my.changeRequest.type.career' };
const APPROVAL_STATUS_KEYS = { draft: 'changeRequest.status.draft', requested: 'approval.status.requested', in_review: 'approval.status.inReview', returned: 'approval.status.returned', approved: 'approval.status.approved', rejected: 'approval.status.rejected', withdrawn: 'approval.status.withdrawn', conflict: 'approval.status.conflict' };
function approvalStatusLabel(status) {
    if (!status) return '—';
    return APPROVAL_STATUS_KEYS[status] ? SES.i18n.t(APPROVAL_STATUS_KEYS[status], status) : status;
}

function renderRequests(requests) {
    const el = document.getElementById('requests-body');
    if (!requests || !requests.length) { el.innerHTML = '<tr><td colspan="4">—</td></tr>'; return; }
    el.innerHTML = requests.map(r => {
        const type = CHANGE_REQUEST_TYPE_KEYS[r.requestType] ? SES.i18n.t(CHANGE_REQUEST_TYPE_KEYS[r.requestType], r.requestType) : r.requestType;
        const ops = r.status === '下書き'
            ? `<button class="btn btn-sm btn-outline-primary" data-id="${r.id}" data-action="submit">${SES.escapeHtml(SES.i18n.t('my.changeRequest.apply','申請'))}</button>`
            : (r.approvalStatus === 'returned' || r.approvalStatus === 'conflict')
                ? `<button class="btn btn-sm btn-outline-warning" data-id="${r.id}" data-action="resubmit">${SES.escapeHtml(SES.i18n.t('my.changeRequest.resubmit','再申請'))}</button>`
                : (r.status === '申請中' ? `<button class="btn btn-sm btn-outline-secondary" data-id="${r.id}" data-action="withdraw">${SES.escapeHtml(SES.i18n.t('my.changeRequest.withdraw','取下げ'))}</button>` : '&nbsp;');
        // 差戻し・却下・競合はサーバーが導出状態で返す（#1707）。承認状態でも同じ表示になるよう二重に合わせる（#1152）。
        const effectiveStatus = (r.approvalStatus === 'returned' || r.approvalStatus === 'rejected' || r.approvalStatus === 'conflict')
            ? approvalStatusLabel(r.approvalStatus)
            : labelFromKeys(CHANGE_REQUEST_STATUS_KEYS, r.status);
        const reasonHtml = r.approvalComment
            ? `<div class="small text-muted mt-1">${SES.escapeHtml(SES.i18n.t('my.changeRequest.approvalComment', '却下・差戻しの理由'))}: ${SES.escapeHtml(r.approvalComment)}</div>`
            : '';
        return `<tr><td>${SES.escapeHtml(type)}</td><td>${SES.escapeHtml(effectiveStatus)}${r.unappliedApproved ? ' <span class="badge bg-warning text-dark">' + SES.escapeHtml(SES.i18n.t('my.changeRequest.unapplied', '未反映')) + '</span>' : ''}${reasonHtml}</td><td>${SES.escapeHtml(approvalStatusLabel(r.approvalStatus))}</td><td>${ops}</td></tr>`;
    }).join('');
    el.querySelectorAll('button[data-action]').forEach(btn => {
        btn.addEventListener('click', () => changeRequestAction(btn.dataset.action, btn.dataset.id));
    });
}

async function changeRequestAction(action, id) {
    const confirmKeys = { submit: 'my.changeRequest.confirmApply', withdraw: 'my.changeRequest.confirmWithdraw', resubmit: 'my.changeRequest.confirmResubmit' };
    const buttonKeys = { submit: 'my.changeRequest.apply', withdraw: 'my.changeRequest.withdraw', resubmit: 'my.changeRequest.resubmit' };
    const result = await Swal.fire({
        title: SES.i18n.t(confirmKeys[action], '実行しますか？'),
        showCancelButton: true,
        confirmButtonText: SES.i18n.t(buttonKeys[action], action),
        cancelButtonText: SES.i18n.t('common.back', '戻る')
    });
    if (!result.isConfirmed) return;
    try {
        await SES.api.post('/api/my/change-requests/' + id + '/' + action, {});
        loadProfile();
        loadRequests();
    } catch (e) {
        console.error(e);
        SES.toast.error(SES.errorText(e, SES.i18n.t('myProfile.msg.changeRequestFailed')));
    }
}

function buildChangeForm() {
    const data = window.myProfileData;
    const holder = document.getElementById('change-form');
    const type = document.getElementById('change-type').value;
    if (!data) return;
    let formHtml = '';
    if (type === 'profile.change') {
        const fields = [
            ['fullName', SES.i18n.t('my.profile.field.name', '氏名'), 'text'],
            ['fullNameKana', SES.i18n.t('my.profile.field.kana', '氏名カナ'), 'text'],
            ['email', SES.i18n.t('my.profile.field.email', 'メールアドレス'), 'email'],
            // 電話番号は tel 型にしてスマートフォンで数字キーボードを出す（#1240）。
            ['phone', SES.i18n.t('my.profile.field.phone', '電話番号'), 'tel'],
            ['prefecture', SES.i18n.t('my.profile.field.prefecture', '都道府県'), 'text'],
            ['nearestStation', SES.i18n.t('my.profile.field.station', '最寄駅'), 'text'],
            ['railwayCompany', SES.i18n.t('my.profile.field.railway', '鉄道会社・路線'), 'text'],
            ['availableDate', SES.i18n.t('my.profile.field.available', '稼働可能日'), 'date'],
            ['experienceYears', SES.i18n.t('my.profile.field.experience', '経験年数'), 'number'],
            ['japaneseLevel', SES.i18n.t('my.profile.field.japanese', '日本語レベル'), 'text'],
            ['resumeSummary', SES.i18n.t('my.profile.field.summary', '経歴要約'), 'textarea'],
            ['expectedUnitPrice', SES.i18n.t('my.profile.field.expectedUnitPrice', '希望単価（円/月）'), 'number']
        ];
        formHtml = fields.map(([key, labelText, inputType]) => {
            const val = data[key] ?? '';
            const autocomplete = key === 'phone' ? ' autocomplete="tel" inputmode="tel"'
                : key === 'email' ? ' autocomplete="email" inputmode="email"' : '';
            const input = inputType === 'textarea'
                ? `<textarea class="form-control bg-dark border-secondary text-light" data-field="${key}" rows="3">${SES.escapeHtml(String(val))}</textarea>`
                : `<input type="${inputType}"${autocomplete} class="form-control bg-dark border-secondary text-light" data-field="${key}" value="${SES.escapeHtml(String(val))}">`;
            return `<div class="mb-2"><label class="form-label text-muted small">${SES.escapeHtml(labelText)}</label>${input}</div>`;
        }).join('');
    } else if (type === 'skill.change') {
        const rows = (data.skills || []).map(s => skillRow(s));
        formHtml = `<div class="mb-2"><label class="form-label text-muted small">${SES.escapeHtml(SES.i18n.t('my.changeRequest.skillList', 'スキル一覧（熟練度・経験年数を更新または新規追加）'))}</label><div id="skill-rows">${rows.join('') || skillRow()}</div>
            <button type="button" class="btn btn-sm btn-outline-secondary mt-2" id="skill-add"><i class="bi bi-plus-lg me-1"></i>${SES.escapeHtml(SES.i18n.t('my.changeRequest.addSkill', 'スキルを追加'))}</button></div>`;
    } else {
        const rows = (data.careers || []).map(c => careerRow(c));
        formHtml = `<div class="mb-2"><label class="form-label text-muted small">${SES.escapeHtml(SES.i18n.t('my.changeRequest.careerList', '職務経歴（差し替え）'))}</label><div id="career-rows">${rows.join('') || careerRow()}</div>
            <button type="button" class="btn btn-sm btn-outline-secondary mt-2" id="career-add"><i class="bi bi-plus-lg me-1"></i>${SES.escapeHtml(SES.i18n.t('my.changeRequest.addCareer', '経歴を追加'))}</button></div>`;
    }

    const commonInputs = `
        <div class="mt-3 pt-2 border-top border-secondary">
            <div class="mb-2">
                <label class="form-label text-muted small">${SES.escapeHtml(SES.i18n.t('my.changeRequest.reason', '申請理由・備考'))}</label>
                <input type="text" id="change-reason" class="form-control form-control-sm bg-dark border-secondary text-light" maxlength="1000" placeholder="${SES.escapeHtml(SES.i18n.t('my.changeRequest.reason.placeholder', '変更理由（任意）'))}">
            </div>
            <div class="mb-2">
                <label class="form-label text-muted small">${SES.escapeHtml(SES.i18n.t('my.changeRequest.attachment', '証明書類・添付ファイル（任意）'))}</label>
                <!-- 内部の文書IDを手入力させる欄は出さない（#1240）。添付はファイル選択だけ。 -->
                <input type="file" id="change-attachment-file" class="form-control form-control-sm bg-dark border-secondary text-light">
            </div>
        </div>`;

    holder.innerHTML = formHtml + commonInputs;

    if (type === 'skill.change') {
        holder.querySelector('#skill-add').addEventListener('click', () => {
            holder.querySelector('#skill-rows').insertAdjacentHTML('beforeend', skillRow());
        });
    } else if (type === 'career.change') {
        holder.querySelector('#career-add').addEventListener('click', () => {
            holder.querySelector('#career-rows').insertAdjacentHTML('beforeend', careerRow());
        });
    }
}

function skillRow(s) {
    s = s || {};
    const profs = [
        { code: '初級', label: SES.i18n.t('my.skill.proficiency.beginner', '初級') },
        { code: '中級', label: SES.i18n.t('my.skill.proficiency.intermediate', '中級') },
        { code: '上級', label: SES.i18n.t('my.skill.proficiency.advanced', '上級') }
    ];
    const opts = profs.map(p => `<option value="${p.code}" ${s.proficiency === p.code ? 'selected' : ''}>${SES.escapeHtml(p.label)}</option>`).join('');
    const skillOptions = (window._masterSkills || []).map(m =>
        `<option value="${m.id}" ${s.skillId === m.id ? 'selected' : ''}>${SES.escapeHtml(m.name || m.skillName || '')}</option>`
    ).join('');

    const selectOrInput = (window._masterSkills && window._masterSkills.length > 0)
        ? `<select class="form-select form-select-sm skill-select"><option value="">-- ${SES.escapeHtml(SES.i18n.t('my.changeRequest.addSkill', 'スキル選択'))} --</option>${skillOptions}</select>`
        : `<input type="number" class="form-control form-control-sm skill-id" value="${SES.escapeHtml(String(s.skillId ?? ''))}" placeholder="Skill ID">`;

    return `<div class="row g-2 mb-1 skill-row align-items-center">
        <div class="col-12 col-sm-6">${selectOrInput}</div>
        <input type="hidden" class="skill-id" value="${SES.escapeHtml(String(s.skillId ?? ''))}">
        <div class="col-6 col-sm-3"><select class="form-select form-select-sm skill-proficiency">${opts}</select></div>
        <div class="col-4 col-sm-2"><input type="number" class="form-control form-control-sm skill-years" value="${SES.escapeHtml(String(s.experienceYears ?? ''))}" placeholder="${SES.escapeHtml(SES.i18n.t('my.skill.yearsPlaceholder', '年数'))}"></div>
        <div class="col-2 col-sm-1"><button type="button" class="btn btn-sm btn-outline-danger skill-remove">-</button></div>
    </div>`;
}

function careerRow(c) {
    c = c || {};
    const f = (k, ph, type, colClass) => `<div class="${colClass}"><input type="${type || 'text'}" class="form-control form-control-sm career-${k}" value="${SES.escapeHtml(String(c[k] ?? ''))}" placeholder="${SES.escapeHtml(SES.i18n.t('my.changeRequest.career.' + k, ph))}"></div>`;
    return `<div class="career-row border-bottom border-secondary py-2">
        <div class="row g-2 mb-1 align-items-center">
            ${f('periodFrom', '開始', 'date', 'col-6 col-sm-3')}
            ${f('periodTo', '終了', 'date', 'col-6 col-sm-3')}
            ${f('projectName', '案件名', 'text', 'col-12 col-sm-6')}
        </div>
        <div class="row g-2 mb-1 align-items-center">
            ${f('clientIndustry', '業界', 'text', 'col-6 col-sm-4')}
            ${f('role', '役割', 'text', 'col-6 col-sm-4')}
            <div class="col-6 col-sm-4"><input type="number" class="form-control form-control-sm career-teamSize" value="${SES.escapeHtml(String(c.teamSize ?? ''))}" placeholder="${SES.escapeHtml(SES.i18n.t('my.changeRequest.career.teamSize', '規模'))}"></div>
        </div>
        <div class="row g-2 mb-1">
            ${f('techStack', '使用技術', 'text', 'col-12')}
        </div>
        <div class="row g-2 mb-1">
            ${f('phases', '担当工程', 'text', 'col-12 col-sm-6')}
            ${f('os', 'OS', 'text', 'col-6 col-sm-2')}
            ${f('db', 'DB', 'text', 'col-6 col-sm-2')}
            ${f('framework', 'フレームワーク', 'text', 'col-12 col-sm-2')}
        </div>
        <textarea class="form-control form-control-sm career-description mt-1" rows="2" placeholder="${SES.escapeHtml(SES.i18n.t('my.changeRequest.career.description', '業務概要'))}">${SES.escapeHtml(String(c.description ?? ''))}</textarea>
        <button type="button" class="btn btn-sm btn-outline-danger mt-1 career-remove">- ${SES.escapeHtml(SES.i18n.t('common.delete', '削除'))}</button>
    </div>`;
}

async function submitChangeRequest() {
    const submitButton = document.getElementById('change-submit');
    if (submitButton && submitButton.disabled) return;
    if (submitButton) submitButton.disabled = true;
    try {
        await submitChangeRequestOnce();
    } finally {
        if (submitButton) submitButton.disabled = false;
    }
}

async function submitChangeRequestOnce() {
    const type = document.getElementById('change-type').value;
    const reason = document.getElementById('change-reason') ? document.getElementById('change-reason').value.trim() : null;
    let attachmentDocumentId = null;

    const fileInput = document.getElementById('change-attachment-file');
    if (fileInput && fileInput.files && fileInput.files[0]) {
        const formData = new FormData();
        formData.append('file', fileInput.files[0]);
        try {
            const uploadRes = await fetch('/api/my/change-requests/attachment', {
                method: 'POST',
                headers: SES.csrf.header(),
                body: formData
            }).then(r => r.json());
            if (uploadRes.code === 200 && uploadRes.data && uploadRes.data.documentId) {
                attachmentDocumentId = uploadRes.data.documentId;
            } else {
                SES.toast.error(uploadRes.message || SES.i18n.t('error.file.uploadFailed', 'ファイルのアップロードに失敗しました'));
                return;
            }
        } catch (e) {
            SES.toast.error(SES.i18n.t('error.file.uploadFailed', 'ファイルのアップロードに失敗しました'));
            return;
        }
    }

    if (type === 'profile.change') {
        const payload = {};
        document.querySelectorAll('#change-form [data-field]').forEach(inp => {
            let val = inp.value;
            if (inp.type === 'number' && val !== '') val = Number(val);
            payload[inp.dataset.field] = val;
        });
        delete emptyStrings(payload);
        await doCreate(type, payload, reason, attachmentDocumentId);
    } else if (type === 'skill.change') {
        const skills = [];
        document.querySelectorAll('#change-form .skill-row').forEach(row => {
            const selectEl = row.querySelector('.skill-select');
            const idInput = row.querySelector('.skill-id');
            const skillId = selectEl ? (selectEl.value || idInput.value) : idInput.value;
            if (!skillId) return;
            skills.push({
                skillId: Number(skillId),
                proficiency: row.querySelector('.skill-proficiency').value,
                experienceYears: row.querySelector('.skill-years').value === '' ? null : Number(row.querySelector('.skill-years').value)
            });
        });
        await doCreate(type, { skills }, reason, attachmentDocumentId);
    } else {
        const careers = [];
        document.querySelectorAll('#change-form .career-row').forEach(row => {
            const projectName = row.querySelector('.career-projectName').value;
            if (!projectName) return;
            careers.push({
                periodFrom: row.querySelector('.career-periodFrom').value || null,
                periodTo: row.querySelector('.career-periodTo').value || null,
                projectName,
                clientIndustry: row.querySelector('.career-clientIndustry').value || null,
                role: row.querySelector('.career-role').value || null,
                description: row.querySelector('.career-description').value || null,
                techStack: row.querySelector('.career-techStack').value || null,
                teamSize: row.querySelector('.career-teamSize').value === '' ? null : Number(row.querySelector('.career-teamSize').value),
                // 担当工程・OS・DB・フレームワークも持ち回る（#1692。空は明示クリアとして送る）。
                phases: row.querySelector('.career-phases').value,
                os: row.querySelector('.career-os').value,
                db: row.querySelector('.career-db').value,
                framework: row.querySelector('.career-framework').value
            });
        });
        await doCreate(type, { careers }, reason, attachmentDocumentId);
    }
}

function emptyStrings(obj) {
    Object.keys(obj).forEach(k => { if (obj[k] === '') delete obj[k]; });
    return obj;
}

/**
 * 「申請する」は下書き作成で終わらせず、続けて申請（承認フロー開始）まで行う（#1240）。
 * 申請はオンライン専用のため、オフラインで端末に保存した場合は
 * 「まだ申請されていない」ことを明示し、同期後の一覧からの申請を案内する。
 */
async function doCreate(type, payload, reason, attachmentDocumentId) {
    const command = {
        requestType: type,
        payload,
        reason: reason || null
    };
    const hideModal = () => {
        const modal = bootstrap.Modal.getInstance(document.getElementById('changeModal'));
        if (modal) modal.hide();
    };
    try {
        let draftId = null;
        // 添付付き申請はオンライン専用。ファイルをoffline queueへ入れない。
        if (attachmentDocumentId) {
            if (!navigator.onLine) {
                SES.toast.warning(SES.i18n.t('error.pwa.onlineOnly', 'この操作はオンラインで実行してください'));
                return;
            }
            const created = await SES.api.post('/api/my/change-requests', Object.assign({}, command, {
                attachmentDocumentId: attachmentDocumentId
            }));
            draftId = created && created.id;
        } else {
            const result = await SES.pwaQueue.request({
                screen: 'change-request', method: 'POST', path: '/api/my/pwa/change-requests/drafts',
                month: null, baseVersion: Number(window.myProfileData?.version || 0),
                resourceKey: `change-request:${type}`, payload: command
            });
            if (result && result.conflict) {
                SES.toast.error(SES.i18n.t('error.pwa.conflict', 'サーバー側で変更がありました。下部の競合内容を確認してください'));
                return;
            }
            if (result && (result.skipped || result.paused || result.expired)) {
                SES.toast.error(SES.i18n.t('pwa.notConfirmed', '保存できたか確認できませんでした。一覧を確認し、無ければもう一度操作してください'));
                loadRequests();
                return;
            }
            if (result && result.queued) {
                hideModal();
                SES.toast.info(SES.i18n.t('my.changeRequest.queuedNotSubmitted',
                    '端末に保存しました。まだ申請されていません。オンライン復帰後に同期され、下書きとして保存されます。一覧の「申請」から申請してください'));
                return;
            }
            draftId = result && result.data && result.data.result && result.data.result.id;
        }
        if (!draftId) {
            // 作成結果を確認できない場合は申請済みと誤認させない。
            loadProfile();
            loadRequests();
            hideModal();
            SES.toast.warning(SES.i18n.t('my.changeRequest.draftOnly',
                '下書きとして保存しました。まだ申請されていません。一覧の「申請」から申請してください'));
            return;
        }
        try {
            await SES.api.post('/api/my/change-requests/' + draftId + '/submit', {});
        } catch (submitError) {
            // 下書きは作成済み。再送で二重作成しないよう窓を閉じ、一覧からの申請を案内する。
            loadProfile();
            loadRequests();
            hideModal();
            // 失敗理由はSES.apiが表示済み。ここでは下書きのままであることだけ知らせる。
            SES.toast.warning(SES.i18n.t('my.changeRequest.draftOnly',
                '下書きとして保存しました。まだ申請されていません。一覧の「申請」から申請してください'));
            return;
        }
        loadProfile();
        loadRequests();
        hideModal();
        Toast.success(SES.i18n.t('my.changeRequest.submitted', '変更申請を申請しました'));
    } catch (e) {
        SES.toast.error(SES.errorText(e, SES.i18n.t('common.error', '処理に失敗しました')));
    }
}

// ---- スキルシート確認 ----
function loadSkillSheet() {
    SES.api.get('/api/my/profile/skill-sheet').then(renderSkillSheet).catch(error => {
        console.error(error);
        console.error(error.message || 'スキルシートの取得に失敗しました');
    });
}

function renderSkillSheet(preview) {
    const el = document.getElementById('skillsheet-body');
    if (!el) return;
    const status = preview.current
        ? `<span class="badge bg-success">${SES.escapeHtml(SES.i18n.t('my.skillSheet.current','最新版を確認済み'))}</span>`
        : `<span class="badge bg-warning text-dark">${SES.escapeHtml(SES.i18n.t('my.skillSheet.stale','未確認（客先提出前チェック対象）'))}</span>`;
    const confirmed = preview.confirmedAt
        ? SES.i18n.t('my.skillSheet.confirmedAt', [preview.confirmedAt], '確認日時: {0}')
        : SES.i18n.t('my.skillSheet.notConfirmed', '未確認');
    el.innerHTML = `<p>${status}</p><p class="text-muted small">${SES.escapeHtml(confirmed)}</p>
        <button type="button" class="btn btn-sm btn-outline-primary" id="skillsheet-confirm-btn">${SES.escapeHtml(SES.i18n.t('my.skillSheet.confirm','この内容で確認する（客先提出前）'))}</button>`;
    document.getElementById('skillsheet-confirm-btn').addEventListener('click', () => confirmSkillSheet(preview.fingerprint));
    window._skillSheetFingerprint = preview.fingerprint;
}

async function confirmSkillSheet(fingerprint) {
    try {
        await SES.api.post('/api/my/profile/skill-sheet/confirm', { fingerprint });
        loadSkillSheet();
        Toast.success(SES.i18n.t('my.skillSheet.confirmed', '確認を記録しました'));
    } catch (e) {
        console.error(e);
        SES.toast.error(SES.errorText(e, SES.i18n.t('myProfile.msg.skillSheetConfirmSaveFailed')));
    }
}
