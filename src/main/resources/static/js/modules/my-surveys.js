// サーベイ回答（engineer-self-service-portal-v2 B2）
document.addEventListener('DOMContentLoaded', () => {
    loadCampaigns();
});

let currentCampaign = null;
let focusDone = false;

function loadCampaigns() {
    SES.api.get('/api/my/surveys')
        .then(list => {
            renderCampaigns(list || []);
            // 通知から開いた時（?campaignId=）は対象のサーベイを開く（#991）。
            if (!focusDone && new URLSearchParams(window.location.search).has('campaignId')) {
                focusDone = true;
                const id = SES.focusTarget.id('campaignId');
                const button = document.querySelector(`#campaign-list button[data-id="${id}"]`);
                if (SES.focusTarget.row(button)) openCampaign(Number(id));
            }
        })
        .catch(error => {
            console.error(error);
            console.error(error.message || 'サーベイ一覧の取得に失敗しました');
        });
}

function renderCampaigns(list) {
    const el = document.getElementById('campaign-list');
    if (!list.length) { el.innerHTML = '<div class="text-muted small">' + SES.escapeHtml(SES.i18n.t('my.survey.noCampaign', '回答対象のサーベイはありません')) + '</div>'; return; }
    // #934: 一覧の1件はタイトル・状態・期間を行に分ける（横並びの折り返しで
    // 3行に崩れて読みにくくならないようにする）。
    el.innerHTML = list.map(c => `<button class="list-group-item list-group-item-action bg-dark text-light border-secondary text-start survey-campaign-item" data-id="${c.id}">
        <div class="fw-bold survey-campaign-title">${SES.escapeHtml(c.title)}</div>
        <div class="mt-1 survey-campaign-status"><span class="badge ${c.answered ? 'bg-success' : 'bg-warning text-dark'}">${SES.escapeHtml(SES.i18n.t(c.answered ? 'my.survey.answered' : 'my.survey.unanswered', c.answered ? '回答済' : '未回答'))}</span></div>
        <div class="small text-muted mt-1 survey-campaign-period">${SES.escapeHtml(c.periodFrom || '')} 〜 ${SES.escapeHtml(c.periodTo || '')}</div>
    </button>`).join('');
    el.querySelectorAll('button[data-id]').forEach(btn => btn.addEventListener('click', () => openCampaign(Number(btn.dataset.id))));
}

function openCampaign(campaignId) {
    SES.api.get('/api/my/surveys/' + campaignId)
        .then(detail => renderDetail(detail))
        .catch(error => {
            console.error(error);
            console.error(error.message || 'サーベイ詳細の取得に失敗しました');
        });
}

function renderDetail(detail) {
    currentCampaign = detail;
    document.getElementById('answer-title').textContent = detail.title;
    document.getElementById('answer-card').style.display = '';
    const body = document.getElementById('answer-body');
    // #934: 同意チェックはラベル全体（高さ44px以上）を押せる範囲にする。
    // id は従来どおり survey-consent で、送信時の取得方法は変えない。
    body.innerHTML = `<label class="survey-consent mb-3" for="survey-consent">
        <input class="form-check-input" type="checkbox" id="survey-consent">
        <span>${SES.escapeHtml(SES.i18n.t('my.survey.consent', '回答を送信することに同意します'))}</span>
    </label>`;
    (detail.questions || []).forEach((q, i) => {
        const scale = q.type === 'SCALE1_5' || q.type === 'SCALE1_5_COMMENT';
        const comment = q.type === 'COMMENT' || q.type === 'SCALE1_5_COMMENT';
        const current = detail.answers && detail.answers[q.key] != null ? detail.answers[q.key] : null;
        let html = `<div class="border-bottom py-2" data-qkey="${SES.escapeHtml(q.key)}" data-qtext="${SES.escapeHtml(q.text)}" data-scale="${scale ? '1' : ''}">
            <label class="fw-bold">${i + 1}. ${SES.escapeHtml(q.text)}${scale ? ` <span class="text-danger" aria-hidden="true">*</span><span class="badge bg-danger ms-1">${SES.escapeHtml(SES.i18n.t('my.survey.required', '必須'))}</span>` : ''}</label>`;
        if (q.confidential) {
            html += `<div class="small text-warning"><i class="bi bi-lock me-1"></i>${SES.escapeHtml(SES.i18n.t('my.survey.hrOnly', 'HR限定（機密）: この設問の回答はHR・管理者のみが閲覧できます'))}</div>`;
        }
        if (scale) {
            // #934: 1〜5 は横に広い5つのボタン状ラベルにし、ラベル全体
            // （44px以上・間隔8px）を押せる範囲にする。name・value・checked の
            // 付け方は従来どおりで、送信値は変わらない。
            const opts = [1, 2, 3, 4, 5].map(v =>
                `<label class="survey-scale-option"><input class="form-check-input" type="radio" name="q-${SES.escapeHtml(q.key)}" value="${v}" ${String(current) === String(v) ? 'checked' : ''}><span>${v}</span></label>`).join('');
            html += `<div class="survey-scale-options mt-2">${opts}</div>`;
        }
        if (comment) {
            html += `<textarea class="form-control form-control-sm bg-dark border-secondary text-light mt-1" rows="2" placeholder="${SES.escapeHtml(SES.i18n.t('my.survey.comment','コメント（任意）'))}"></textarea>`;
        }
        html += '</div>';
        body.insertAdjacentHTML('beforeend', html);
        // #496: 既存コメントを復元する（value 代入なので本文中の記号もそのまま入る）。
        const textarea = body.lastElementChild ? body.lastElementChild.querySelector('textarea') : null;
        if (textarea && detail.comments && detail.comments[q.key] != null) {
            textarea.value = detail.comments[q.key];
        }
    });
    // #934追記: 未入力の赤枠は、入力された項目から外す。
    body.onchange = event => {
        const row = event.target.closest('[data-qkey]');
        if (row && row.querySelector('input[type="radio"]:checked')) {
            row.classList.remove('survey-question-missing');
            row.querySelectorAll('input[type="radio"]').forEach(r => {
                r.removeAttribute('aria-invalid');
                r.removeAttribute('aria-describedby');
            });
        }
        if (event.target.id === 'survey-consent' && event.target.checked) {
            const consentLabel = event.target.closest('.survey-consent');
            if (consentLabel) consentLabel.classList.remove('survey-consent-missing');
            event.target.removeAttribute('aria-invalid');
            event.target.removeAttribute('aria-describedby');
        }
    };
    const submit = document.createElement('button');
    submit.type = 'button';
    submit.className = 'btn btn-primary mt-3 survey-submit-btn';
    submit.textContent = SES.i18n.t('my.survey.submit', '回答を送信');
    submit.addEventListener('click', submitAnswers);
    body.appendChild(submit);
    if (detail.consentFlag) document.getElementById('survey-consent').checked = true;
}

async function submitAnswers() {
    const consentEl = document.getElementById('survey-consent');
    const consent = consentEl.checked;
    // #498/#934追記: 未入力の必須項目（必須設問の全件と同意チェック）を
    // 送信前に特定し、通知に全件列挙して設問側にも赤枠で示す。
    // 最初の1件だけ知らせると、残りの未入力に気づけない。
    document.querySelectorAll('#answer-body .survey-question-missing, #answer-body .survey-consent-missing')
        .forEach(el => el.classList.remove('survey-question-missing', 'survey-consent-missing'));
    const missingRows = [];
    const missingItems = [];
    document.querySelectorAll('#answer-body [data-qkey]').forEach((row, i) => {
        if (row.dataset.scale === '1' && !row.querySelector('input[type="radio"]:checked')) {
            missingRows.push(row);
            missingItems.push((i + 1) + '. ' + (row.dataset.qtext || ''));
            row.classList.add('survey-question-missing');
            row.querySelectorAll('input[type="radio"]').forEach(r => r.setAttribute('aria-invalid', 'true'));
        }
    });
    if (!consent) {
        missingItems.push(SES.i18n.t('my.survey.consentRequiredItem', '同意チェック'));
        const consentLabel = consentEl.closest('.survey-consent');
        if (consentLabel) consentLabel.classList.add('survey-consent-missing');
        consentEl.setAttribute('aria-invalid', 'true');
    }
    if (missingItems.length) {
        const message = SES.i18n.t('my.survey.missingRequiredItems', missingItems.join(' / '));
        // 全件列挙は既定の3秒では読み切れないため、文量に応じて表示を延ばす
        // （最低8秒、1文字あたり約120ms、上限20秒）。
        const delay = Math.min(20000, Math.max(8000, message.length * 120));
        SES.toast.error(message, { delay: delay });
        // トーストが消えた後も未入力の一覧を辿れるよう、説明文を置いて
        // 未入力の各入力から aria-describedby で参照する。
        let summary = document.getElementById('survey-missing-summary');
        if (!summary) {
            summary = document.createElement('div');
            summary.id = 'survey-missing-summary';
            summary.className = 'visually-hidden';
            document.getElementById('answer-body').appendChild(summary);
        }
        summary.textContent = message;
        document.querySelectorAll(
                '#answer-body .survey-question-missing input[type="radio"], #survey-consent[aria-invalid="true"]')
            .forEach(el => el.setAttribute('aria-describedby', 'survey-missing-summary'));
        const target = missingRows[0] || consentEl.closest('.survey-consent');
        const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
        if (target) {
            target.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'center' });
        }
        const first = missingRows[0] ? missingRows[0].querySelector('input[type="radio"]') : consentEl;
        // focus の既定スクロールが上の scrollIntoView と競合しないよう抑える
        if (first) first.focus({ preventScroll: true });
        return;
    }
    const summary = document.getElementById('survey-missing-summary');
    if (summary) summary.textContent = '';
    const answers = [];
    document.querySelectorAll('#answer-body [data-qkey]').forEach(row => {
        const key = row.dataset.qkey;
        const radio = row.querySelector('input[type="radio"]:checked');
        const comment = row.querySelector('textarea');
        answers.push({
            questionKey: key,
            answerValue: radio ? Number(radio.value) : null,
            comment: comment ? comment.value : null,
            commentVisibility: 'PUBLIC'
        });
    });
    try {
        await SES.api.post('/api/my/surveys/' + currentCampaign.campaignId + '/answers', { consent, answers });
        Toast.success(SES.i18n.t('my.survey.submitted', '回答を送信しました'));
        loadCampaigns();
    } catch (e) {
        console.error(e);
        console.error(e.message || 'サーベイ回答の送信に失敗しました');
    }
}
