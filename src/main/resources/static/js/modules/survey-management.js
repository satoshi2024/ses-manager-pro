// サーベイ管理（engineer-self-service-portal-v2 B2 / design §5/§6.2）
document.addEventListener('DOMContentLoaded', () => {
    loadTemplates();
    loadCampaigns();
    loadTargetEngineers();
    // テンプレート/キャンペーン作成は管理者・HRのみ（#1194）。権限が無い人にはモーダル自体を出さないため、要素が無い場合がある。
    const campaignSave = document.getElementById('campaign-save');
    if (campaignSave) campaignSave.addEventListener('click', createCampaign);
    const templateSave = document.getElementById('template-save');
    if (templateSave) templateSave.addEventListener('click', createTemplate);
    const questionAdd = document.getElementById('question-add');
    if (questionAdd) questionAdd.addEventListener('click', () => {
        document.getElementById('question-rows').insertAdjacentHTML('beforeend', questionRow());
    });
});

function surveyStatusBadge(status) {
    let cls = 'status-secondary';
    let label = status || '-';
    if (status === 'DRAFT') {
        cls = 'status-secondary';
        label = SES.i18n.t('survey.status.draft', '下書き');
    } else if (status === 'ACTIVE') {
        cls = 'status-success';
        label = SES.i18n.t('survey.status.active', '配信中');
    } else if (status === 'CLOSED') {
        cls = 'status-info';
        label = SES.i18n.t('survey.status.closed', '締切済');
    } else if (status === 'ARCHIVED') {
        cls = 'status-secondary';
        label = SES.i18n.t('survey.status.archived', 'アーカイブ');
    }
    return `<span class="status-badge ${cls} text-nowrap">${SES.escapeHtml(label)}</span>`;
}

function surveyQuestionTypeLabel(type) {
    if (type === 'SCALE1_5') return SES.i18n.t('survey.questionType.scale1_5', '5段階評価');
    if (type === 'COMMENT') return SES.i18n.t('survey.questionType.comment', '自由記述');
    if (type === 'SCALE1_5_COMMENT') return SES.i18n.t('survey.questionType.scale1_5_comment', '5段階評価＋コメント');
    return type;
}

// 対象要員の選択肢（#1155）。未選択なら従来どおり全員対象。
function loadTargetEngineers() {
    const sel = document.getElementById('campaign-targets');
    if (!sel) return;
    SES.api.get('/api/engineers', { current: 1, size: 100 }).then(d => {
        const rows = d.records || [];
        sel.innerHTML = rows.map(e => `<option value="${e.id}">${SES.escapeHtml(e.fullName || '')}</option>`).join('');
    }).catch(error => {
        console.error(error);
    });
}

function loadTemplates() {
    SES.api.get('/api/surveys/templates', { current: 1, size: 100 }).then(d => {
        const body = document.getElementById('template-body');
        const rows = d.records || [];
        body.innerHTML = rows.length ? rows.map(t => `<tr><td>${SES.escapeHtml(t.templateKey)}</td><td class="prose-cell">${SES.escapeHtml(t.title)}</td>
            <td class="text-nowrap">${surveyStatusBadge(t.status)}</td><td class="text-end text-nowrap">${(t.questions || []).length}</td></tr>`).join('')
            : SES.emptyRowHtml(4);
        const sel = document.getElementById('campaign-template');
        if (!sel) return;
        sel.innerHTML = rows.map(t => `<option value="${t.id}">${SES.escapeHtml(t.title)}</option>`).join('');
    }).catch(error => {
        console.error(error);
        console.error(error.message || 'サーベイテンプレートの取得に失敗しました');
    });
}

// 配信開始・締め切りの確認ダイアログで対象キャンペーン名を示すための id → タイトル（#526）
const surveyCampaignTitles = new Map();

// 配信・催促・締切も管理者・HRのみ（#1194）。集計はマネージャーも使える。
function canWriteSurvey() {
    return document.getElementById('survey-write-permission') !== null;
}

function loadCampaigns() {
    SES.api.get('/api/surveys', { current: 1, size: 100 }).then(d => {
        const body = document.getElementById('campaign-body');
        const rows = d.records || [];
        surveyCampaignTitles.clear();
        rows.forEach(c => surveyCampaignTitles.set(Number(c.id), c.title || ''));
        body.innerHTML = rows.length ? rows.map(c => `<tr>
            <td class="prose-cell">${SES.escapeHtml(c.title)}${(c.targetEngineerIds || []).length ? `<div class="text-muted small">${SES.escapeHtml(SES.i18n.t('survey.targetCount', '対象{n}人').replace('{n}', c.targetEngineerIds.length))}</div>` : ''}</td>
            <td class="text-nowrap">${SES.escapeHtml(c.periodFrom || '')} 〜 ${SES.escapeHtml(c.periodTo || '')}</td>
            <td class="text-nowrap">${surveyStatusBadge(c.status)}</td>
            <td class="text-end text-nowrap"><div class="d-inline-flex flex-nowrap justify-content-end align-items-center gap-2">${canWriteSurvey() && c.status === 'DRAFT' ? `<button type="button" class="btn btn-sm btn-outline-primary text-nowrap survey-state-btn" data-act="activate" data-id="${c.id}">${SES.escapeHtml(SES.i18n.t('survey.activate','配信開始'))}</button>` : ''}${canWriteSurvey() && c.status === 'ACTIVE' ? `<button type="button" class="btn btn-sm btn-outline-warning text-nowrap" data-act="remind" data-id="${c.id}">${SES.escapeHtml(SES.i18n.t('survey.remind','未回答者へ催促'))}</button><button type="button" class="btn btn-sm btn-outline-secondary text-nowrap survey-state-btn" data-act="close" data-id="${c.id}">${SES.escapeHtml(SES.i18n.t('survey.close','締め切り'))}</button>` : ''}<button type="button" class="btn btn-sm btn-outline-info text-nowrap" data-act="aggregate" data-id="${c.id}">${SES.escapeHtml(SES.i18n.t('survey.aggregate','集計'))}</button></div></td></tr>`).join('')
            : SES.emptyRowHtml(4);
        body.querySelectorAll('button[data-act]').forEach(b => b.addEventListener('click', () => {
            const id = Number(b.dataset.id);
            const act = b.dataset.act;
            if (act === 'activate') runSurveyAction(id, 'activate');
            else if (act === 'close') runSurveyAction(id, 'close');
            else if (act === 'remind') remindNonRespondents(id);
            else if (act === 'aggregate') loadAggregate(id);
        }));
    }).catch(error => {
        console.error(error);
        console.error(error.message || 'サーベイ一覧の取得に失敗しました');
    });
}

function loadAggregate(campaignId) {
    SES.api.get('/api/surveys/' + campaignId + '/aggregate').then(a => {
        const el = document.getElementById('aggregate-body');
        // 非表示は理由（機密設問 / 回答数不足）を出し分け、コメント形式は平均ではなくコメント件数を表示する（#525）
        const commentText = q => SES.i18n.t('survey.aggregate.commentCount', 'コメント{n}件').replace('{n}', q.commentCount);
        const hiddenText = q => q.hiddenReason === 'CONFIDENTIAL'
            ? SES.i18n.t('survey.aggregate.hiddenConfidential', '機密設問のため非表示（HR・管理者のみ閲覧可）')
            : SES.i18n.t('survey.hidden', '回答数不足のため非表示（最低{n}件）').replace('{n}', a.minAnswers);
        const fmt = q => {
            if (q.hidden) {
                return `<div class="text-muted">${SES.escapeHtml(hiddenText(q))} : ${SES.escapeHtml(q.text)}</div>`;
            }
            // 自由記述本文（#1154。全体集計でHR/管理者のときだけ入る。名前は付かない）
            const commentsHtml = (q.comments || []).length
                ? '<ul class="mb-1">' + q.comments.map(c => `<li>${SES.escapeHtml(c)}</li>`).join('') + '</ul>'
                : '';
            if (q.type === 'COMMENT') {
                return `<div>${SES.escapeHtml(q.text)} — ${SES.escapeHtml(commentText(q))}${commentsHtml}</div>`;
            }
            const answered = SES.i18n.t('survey.aggregate.answeredCount', '{n}件回答').replace('{n}', q.answeredCount);
            return `<div>${SES.escapeHtml(q.text)} — ${SES.escapeHtml(SES.i18n.t('survey.average','平均'))}: ${q.average != null ? q.average : '—'}（${SES.escapeHtml(answered)}）${q.commentCount > 0 ? '・' + SES.escapeHtml(commentText(q)) : ''}${commentsHtml}</div>`;
        };
        let html = `<h6>${SES.escapeHtml(a.title)}</h6>`;
        // 回答率（#1155）
        if (a.targetCount != null && a.answeredCount != null) {
            const rate = a.responseRatePercent != null ? a.responseRatePercent + '%' : '—';
            html += `<div class="mb-2">${SES.escapeHtml(SES.i18n.t('survey.aggregate.responseRate', { answered: a.answeredCount, target: a.targetCount, rate: rate }, '回答 {answered}／対象 {target} 人（{rate}）'))}</div>`;
        }
        html += (a.questions || []).map(fmt).join('');
        html += '<hr><div class="text-muted small">' + SES.escapeHtml(SES.i18n.t('survey.segments','組織別（匿名閾値適用）')) + '</div>';
        html += (a.segments || []).map(s => `<div class="mt-1"><b>${SES.escapeHtml(s.organizationName)}</b>${s.hidden ? '' : SES.escapeHtml(SES.i18n.t('survey.aggregate.respondents', '（回答要員{n}名）').replace('{n}', s.answeredEngineers))}
            ${s.hidden ? '<span class="badge bg-warning text-dark">' + SES.escapeHtml(SES.i18n.t('survey.hiddenSegment','非表示')) + '</span>' : (s.questions || []).map(fmt).join('')}</div>`).join('');
        el.innerHTML = html;
        const card = document.getElementById('aggregate-card') || el.closest('.card');
        if (card) {
            if (typeof card.scrollIntoView === 'function') {
                card.scrollIntoView({ behavior: 'smooth', block: 'start' });
            }
            card.classList.remove('border-dark');
            card.classList.add('border-primary');
            setTimeout(() => {
                card.classList.remove('border-primary');
                card.classList.add('border-dark');
            }, 1800);
        }
    }).catch(error => {
        console.error(error);
        console.error(error.message || 'サーベイ集計の取得に失敗しました');
    });
}

function questionRow(q) {
    q = q || {};
    // スマホ幅ではキー・質問文を1行ずつに折り返す（#938）。幅の確保は
    // common.css の .survey-question-fields が担い、送信値（key/text/type/confidential）は不変。
    // 可視ラベルを付ける（#1746。placeholderだけでは入力後に項目が分からなくなる）
    return `<div class="question-row border-bottom py-2">
        <div class="survey-question-fields mb-1">
            <div class="q-field q-field-key"><label class="form-label small mb-1">${SES.escapeHtml(SES.i18n.t('survey.questionKey', '質問キー'))}<input type="text" class="form-control form-control-sm bg-dark border-secondary text-light q-key" value="${SES.escapeHtml(q.key || '')}" placeholder="${SES.escapeHtml(SES.i18n.t('survey.questionKey', '質問キー'))}"></label></div>
            <div class="q-field q-field-text"><label class="form-label small mb-1">${SES.escapeHtml(SES.i18n.t('survey.questionText', '質問文'))}<input type="text" class="form-control form-control-sm bg-dark border-secondary text-light q-text" value="${SES.escapeHtml(q.text || '')}" placeholder="${SES.escapeHtml(SES.i18n.t('survey.questionText', '質問文'))}"></label></div>
            <div class="q-field q-field-type"><label class="form-label small mb-1">${SES.escapeHtml(SES.i18n.t('survey.questionType', '種類'))}<select class="form-select form-select-sm bg-dark border-secondary text-light q-type">
                ${['SCALE1_5','COMMENT','SCALE1_5_COMMENT'].map(t => `<option value="${t}" ${q.type === t ? 'selected' : ''}>${SES.escapeHtml(surveyQuestionTypeLabel(t))}</option>`).join('')}
            </select></label></div>
            <label class="form-check-label q-conf-label"><input type="checkbox" class="form-check-input q-conf" ${q.confidential ? 'checked' : ''}> ${SES.escapeHtml(SES.i18n.t('survey.hrOnly', 'HR限定'))}</label>
            <button type="button" class="btn btn-sm btn-outline-danger q-remove" aria-label="${SES.escapeHtml(SES.i18n.t('common.delete', '削除'))}">-</button>
        </div></div>`;
}

// 応答を待つ間の二度押しで、同じものが2件できないようにする（#1829）
function surveyBusy(buttonId, busy) {
    const button = document.getElementById(buttonId);
    if (button) button.disabled = busy;
}

let surveyCreating = false;

async function createCampaign() {
    if (surveyCreating) return;
    surveyCreating = true;
    surveyBusy('campaign-save', true);
    try {
        await SES.api.post('/api/surveys', {
            templateId: Number(document.getElementById('campaign-template').value),
            title: document.getElementById('campaign-title').value,
            periodFrom: document.getElementById('campaign-from').value || null,
            periodTo: document.getElementById('campaign-to').value || null,
            targetEngineerIds: Array.from(document.getElementById('campaign-targets').selectedOptions)
                .map(o => Number(o.value))
        });
        loadCampaigns();
        SES.toast.success(SES.i18n.t('survey.toast.campaignCreated', 'キャンペーンを作成しました'));
        const modal = bootstrap.Modal.getInstance(document.getElementById('campaignModal'));
        if (modal) modal.hide();
    } catch (e) {
        console.error(e);
        console.error(e.message || 'サーベイの作成に失敗しました');
    } finally {
        surveyCreating = false;
        surveyBusy('campaign-save', false);
    }
}

async function createTemplate() {
    const questions = [];
    let incompleteRow = null;
    document.querySelectorAll('#question-rows .question-row').forEach(row => {
        const key = row.querySelector('.q-key').value.trim();
        const text = row.querySelector('.q-text').value.trim();
        // 両方空の行は未入力として扱うが、片方だけ入力された行を黙って捨てると
        // 質問が減ったことに気づけないため、エラーにして作成しない（#288）。
        if (!key && !text) return;
        if (!key || !text) {
            if (!incompleteRow) incompleteRow = row;
            return;
        }
        questions.push({ key, text, type: row.querySelector('.q-type').value, confidential: row.querySelector('.q-conf').checked });
    });
    if (incompleteRow) {
        SES.toast.error(SES.i18n.t('survey.questionIncomplete', '質問行のkeyと質問文の両方を入力してください'));
        const emptyField = incompleteRow.querySelector('.q-key').value.trim()
            ? incompleteRow.querySelector('.q-text') : incompleteRow.querySelector('.q-key');
        if (emptyField && typeof emptyField.focus === 'function') emptyField.focus();
        return;
    }
    if (surveyCreating) return;
    surveyCreating = true;
    surveyBusy('template-save', true);
    try {
        await SES.api.post('/api/surveys/templates', {
            templateKey: document.getElementById('template-key').value,
            title: document.getElementById('template-title').value,
            description: '',
            questions
        });
        loadTemplates();
        SES.toast.success(SES.i18n.t('common.saved', '保存しました'));
        // 次に開いたときに前回の入力が残らないようリセットする（#289）。
        document.getElementById('template-key').value = '';
        document.getElementById('template-title').value = '';
        document.getElementById('question-rows').innerHTML = '';
        const modal = bootstrap.Modal.getInstance(document.getElementById('templateModal'));
        if (modal) modal.hide();
    } catch (e) {
        console.error(e);
        console.error(e.message || 'サーベイテンプレートの作成に失敗しました');
    } finally {
        surveyCreating = false;
        surveyBusy('template-save', false);
    }
}

// 未回答の対象者へ催促通知を送る（#1155）。
function remindNonRespondents(id) {
    const name = surveyCampaignTitles.get(Number(id)) || '';
    Swal.fire({
        title: SES.i18n.t('survey.confirm.remind.title', '未回答者へ催促しますか？'),
        text: SES.i18n.t('survey.confirm.remind.text', { name: name },
            '「{name}」にまだ答えていない対象者へお知らせを送ります。'),
        icon: 'question',
        showCancelButton: true,
        confirmButtonText: SES.i18n.t('survey.remind', '未回答者へ催促'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.post('/api/surveys/' + encodeURIComponent(id) + '/remind', {})
            .then(d => {
                SES.toast.success(SES.i18n.t('survey.toast.reminded', '{n}人へ催促しました')
                    .replace('{n}', d && d.sentCount != null ? d.sentCount : 0));
            })
            .catch(error => {
                console.error(error);
                SES.toast.error(SES.errorText(error));
            });
    });
}

// 配信開始は全対象要員へ配信され、締め切りは以後回答できなくなる（どちらも取り消せない）ため、
// 対象キャンペーン名と影響を示して確認してから実行し、成功時にトーストを出す（#526）。
function runSurveyAction(id, action) {
    const activate = action === 'activate';
    const name = surveyCampaignTitles.get(Number(id)) || '';
    Swal.fire({
        title: activate
            ? SES.i18n.t('survey.confirm.activate.title', '配信を開始しますか？')
            : SES.i18n.t('survey.confirm.close.title', '締め切りますか？'),
        text: activate
            ? SES.i18n.t('survey.confirm.activate.text', { name: name },
                '「{name}」を対象の全要員へ配信します。配信後は取り消せません。')
            : SES.i18n.t('survey.confirm.close.text', { name: name },
                '「{name}」を締め切ります。以後は回答できなくなり、元に戻せません。'),
        icon: 'warning',
        showCancelButton: true,
        confirmButtonText: activate
            ? SES.i18n.t('survey.activate', '配信開始')
            : SES.i18n.t('survey.close', '締め切り'),
        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
    }).then(result => {
        if (!result.isConfirmed) return;
        SES.api.post('/api/surveys/' + encodeURIComponent(id) + '/' + action, {})
            .then(() => {
                SES.toast.success(activate
                    ? SES.i18n.t('survey.toast.activated', '配信を開始しました')
                    : SES.i18n.t('survey.toast.closed', '締め切りました'));
                loadCampaigns();
            })
            .catch(error => {
                console.error(error);
                SES.toast.error(SES.errorText(error));
            });
    });
}

document.addEventListener('click', (e) => {
    const remove = e.target.closest('.q-remove');
    if (remove) remove.closest('.question-row').remove();
});
