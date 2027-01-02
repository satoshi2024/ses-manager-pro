$(document).ready(function() {
    // AIのキーはサーバー側設定(ai.api-key)のみを使用する。
    // ブラウザでの入力・保存(ブラウザストレージ)・送信は廃止した（ACC-SEC-P1-004）。

    // Load contexts (engineers and projects)
    loadContextData();

    // #724 AI-09: チャット入口は外部AI許可時だけ描画される。無い画面では初期化しない。
    if (document.getElementById('chatInput')) {
        // Welcome message typing animation
        startWelcomeAnimation();
    }

    $('#runMatchingBtn').click(function() {
        runMatching();
    });

    // 要員→案件・案件→要員のどちらか一方で探す。片方を選んだらもう片方を外し、選んだ対象が無視されないようにする（#1732）
    $('#matchEngineer').on('change', function() { if (this.value) $('#matchProject').val(''); syncMatchingButton(); });
    $('#matchProject').on('change', function() { if (this.value) $('#matchEngineer').val(''); syncMatchingButton(); });
    syncMatchingButton();

    // Enter key to send
    $('#chatInput').on('keypress', function(e) {
        if (e.which == 13 && !e.shiftKey) {
            e.preventDefault();
            sendMessage();
        }
    });

    // Send button click
    $('#sendBtn').click(function() {
        sendMessage();
    });

    // 設定パネル展開分だけチャット領域を縮める（見出しの見切れ防止。#445）
    const settingsPanel = document.getElementById('settingsPanel');
    if (settingsPanel) {
        settingsPanel.addEventListener('shown.bs.collapse', function() {
            document.documentElement.style.setProperty(
                '--ai-settings-h', (settingsPanel.offsetHeight + 24) + 'px');
        });
        settingsPanel.addEventListener('hidden.bs.collapse', function() {
            document.documentElement.style.setProperty('--ai-settings-h', '0px');
        });
    }
});

// --- Typing Animation Functions ---

function startWelcomeAnimation() {
    const welcomeText = SES.i18n.t('ai.chat.welcome');

    // Show typing dots for 2 seconds, then start typewriter
    setTimeout(function() {
        const contentEl = $('#welcomeContent');
        contentEl.empty();
        typeWriter(contentEl[0], welcomeText, 35, function() {
            // Animation complete - finalize with proper HTML structure
            contentEl.html('<p class="mb-0">' + welcomeText.replace(/\n/g, '<br>') + '</p>');
        });
    }, 2000);
}

/**
 * Typewriter effect for plain text content.
 * Types out text character by character with a blinking cursor.
 */
function typeWriter(element, text, speed, callback) {
    const $el = $(element);
    let index = 0;
    $el.html('<span class="typewriter-text"></span><span class="typewriter-cursor"></span>');
    const $textSpan = $el.find('.typewriter-text');
    const chatBox = $('#chatBox');

    function type() {
        if (index < text.length) {
            const char = text.charAt(index);
            if (char === '\n') {
                $textSpan.append('<br>');
            } else {
                $textSpan.append(document.createTextNode(char));
            }
            index++;
            // Scroll to bottom during typing
            chatBox.scrollTop(chatBox[0].scrollHeight);
            setTimeout(type, speed);
        } else {
            // Remove cursor when done
            $el.find('.typewriter-cursor').remove();
            if (callback) callback();
        }
    }

    type();
}

/**
 * Typewriter effect for markdown/HTML AI responses.
 * Renders the full HTML but reveals it progressively by walking text nodes.
 */
function typeWriterHtml(element, htmlContent, speed, callback) {
    const $el = $(element);
    const chatBox = $('#chatBox');

    // Create a hidden container with the full rendered HTML
    $el.html('<div class="typewriter-html-container"></div><span class="typewriter-cursor"></span>');
    const $container = $el.find('.typewriter-html-container');
    $container.html(htmlContent);

    // Collect all text nodes in document order
    const textNodes = [];
    function collectTextNodes(node) {
        if (node.nodeType === 3) { // Text node
            textNodes.push(node);
        } else {
            for (let i = 0; i < node.childNodes.length; i++) {
                collectTextNodes(node.childNodes[i]);
            }
        }
    }
    collectTextNodes($container[0]);

    // Store original text and clear all text nodes
    const originalTexts = textNodes.map(n => n.textContent);
    textNodes.forEach(n => { n.textContent = ''; });

    let nodeIndex = 0;
    let charIndex = 0;

    function revealNext() {
        if (nodeIndex >= textNodes.length) {
            // All done - remove cursor
            $el.find('.typewriter-cursor').remove();
            if (callback) callback();
            return;
        }

        const currentText = originalTexts[nodeIndex];
        if (charIndex < currentText.length) {
            textNodes[nodeIndex].textContent = currentText.substring(0, charIndex + 1);
            charIndex++;
            chatBox.scrollTop(chatBox[0].scrollHeight);
            setTimeout(revealNext, speed);
        } else {
            // Move to next text node
            nodeIndex++;
            charIndex = 0;
            revealNext();
        }
    }

    revealNext();
}

// --- End Typing Animation Functions ---

function loadContextData() {
    // Load Engineers（チャット用contextとマッチング欄の両方へ入れる）
    $.get('/api/engineers/options', function(res) {
        if (res.code === 200 && res.data) {
            const records = res.data.records || res.data;
            const selects = [$('#contextEngineer'), $('#matchEngineer')];
            (records || []).forEach(eng => {
                selects.forEach(select => select.append(
                    `<option value="${eng.id}">${SES.escapeHtml(eng.name || eng.fullName || '')}</option>`));
            });
            const engId = new URLSearchParams(location.search).get('engineerId');
            if (engId) {
                selects.forEach(select => select.val(engId));
                $('#matchEngineer').trigger('change');
            }
        }
    });

    // Load Projects
    $.get('/api/projects/options?scope=viewable', function(res) {
        if (res.code === 200 && res.data) {
            const records = res.data.records || res.data;
            const selects = [$('#contextProject'), $('#matchProject')];
            (records || []).forEach(proj => {
                selects.forEach(select => select.append(
                    `<option value="${proj.id}">${SES.escapeHtml(proj.name || proj.projectName || '')}</option>`));
            });
            const projId = new URLSearchParams(location.search).get('projectId');
            if (projId) {
                $('#contextProject').val(projId);
                // 両方がURLにあるときは要員を優先する（マッチングは片方だけで探す）
                if (!new URLSearchParams(location.search).get('engineerId')) {
                    $('#matchProject').val(projId).trigger('change');
                }
            }
        }
    });
}

// 対象を選ぶまで実行ボタンを押せないようにする（#1732）。実行中は終わるまで押せないままにする。
let matchingRunning = false;
function syncMatchingButton() {
    const selected = !!($('#matchEngineer').val() || $('#matchProject').val());
    $('#runMatchingBtn').prop('disabled', matchingRunning || !selected)
        .attr('title', selected ? null : SES.i18n.t('ai.matching.required'));
}

/** 総合点の内訳（必須50・尚可20・単価20・稼働日10）。同点でも、どこで差が付いたか分かるようにする（#1849）。 */
function matchBreakdownText(result) {
    return (result.scoreBreakdown || []).map(function (item) {
        return SES.i18n.t('ai.matching.breakdown.' + item.code) + ' ' + item.score + '/' + item.max;
    }).join('・');
}

// #724 AI-09: /ai/matching のマッチング欄。既定 rule では規則スコアが返る。
// 要員を選べば要員→案件、案件を選べば案件→要員（同時には選べない）。
function runMatching() {
    const engineerId = $('#matchEngineer').val();
    const projectId = $('#matchProject').val();
    const box = $('#matchingResults');
    if (!engineerId && !projectId) {
        Toast.warning(SES.i18n.t('ai.matching.required'));
        return;
    }
    matchingRunning = true;
    syncMatchingButton();
    // 前の結果を残すと処理中か分からないため、読込中の表示へ置き換える（#1732）
    box.html('<p class="mb-0 text-muted small"><span class="spinner-border spinner-border-sm me-2" aria-hidden="true"></span>'
        + SES.escapeHtml(SES.i18n.t('ai.matching.running')) + '</p>');
    const done = function() { matchingRunning = false; syncMatchingButton(); };
    const render = function(res) {
        done();
        if (!res || res.code !== 200) {
            box.html('<p class="mb-0 text-danger small">'
                + SES.escapeHtml((res && res.message) || SES.i18n.t('ai.msg.matchFailed')) + '</p>');
            return;
        }
        const results = Array.isArray(res.data) ? res.data : [];
        if (results.length === 0) {
            // 探した側（要員を選べば案件、案件だけなら要員）に合わせた文言を出す（#1685）
            const emptyKey = engineerId ? 'ai.msg.matchEmptyProject' : 'ai.msg.matchEmptyEngineer';
            box.html('<p class="mb-0 text-muted small">' + SES.escapeHtml(SES.i18n.t(emptyKey)) + '</p>');
            return;
        }
        // #927: 見出し行（要員/案件・スコア・理由）を付け、名前列は1行で収まる幅を確保する。
        // 狭い幅では名前を割らず、表の枠内（table-responsive）で横スクロールさせる。
        const nameHeaderKey = engineerId ? 'ai.matching.col.project' : 'ai.matching.col.engineer';
        let html = '<div class="table-responsive"><table class="table table-dark table-hover align-middle mb-0">'
            + '<thead><tr>'
            + '<th scope="col" class="text-nowrap" style="min-width: 12rem;">'
            + SES.escapeHtml(SES.i18n.t(nameHeaderKey)) + '</th>'
            + '<th scope="col" class="text-end text-nowrap" style="width: 6rem;">'
            + SES.escapeHtml(SES.i18n.t('ai.matching.col.score')) + '</th>'
            + '<th scope="col" style="min-width: 16rem;">'
            + SES.escapeHtml(SES.i18n.t('ai.matching.col.reason')) + '</th>'
            + '</tr></thead><tbody>';
        results.forEach(r => {
            const name = r.projectName || r.engineerName || '';
            // 要員名は1行に保つ（#927）。案件名は長いので折り返す（#960）。
            html += '<tr><td class="' + (r.projectName ? 'text-break' : 'text-nowrap') + '">' + SES.escapeHtml(name) + '</td>'
                + '<td class="text-end fw-bold text-nowrap">' + SES.escapeHtml(String(r.score == null ? '' : r.score)) + '</td>'
                + '<td class="small text-muted">' + SES.escapeHtml(r.reason || '')
                + '<div class="mt-1">' + SES.escapeHtml(matchBreakdownText(r)) + '</div></td></tr>';
        });
        box.html(html + '</tbody></table></div>');
    };
    const fail = function(xhr) {
        done();
        box.html('<p class="mb-0 text-danger small">'
            + SES.escapeHtml((xhr.responseJSON && xhr.responseJSON.message) || SES.i18n.t('ai.msg.matchFailed')) + '</p>');
    };
    if (engineerId) {
        $.ajax({
            url: '/api/ai/match/engineer-to-projects',
            method: 'POST',
            contentType: 'application/json',
            data: JSON.stringify({ engineerId: Number(engineerId) }),
            success: render,
            error: fail
        });
    } else {
        $.ajax({
            url: '/api/ai/matching/project/' + encodeURIComponent(projectId),
            method: 'GET',
            success: render,
            error: fail
        });
    }
}

function sendMessage() {
    const prompt = $('#chatInput').val().trim();

    if (!prompt) return;

    // Add user message to UI
    appendMessage('user', prompt);
    $('#chatInput').val('');
    
    // Show loading state
    $('#sendIcon').addClass('d-none');
    $('#sendSpinner').removeClass('d-none');
    $('#sendBtn').prop('disabled', true);
    $('#chatInput').prop('disabled', true);

    // Show thinking dots in chat area
    const thinkingHtml = `
        <div class="message ai d-flex align-items-start" id="thinkingMessage">
            <div class="avatar bg-gradient-purple text-white rounded-circle me-2 d-flex align-items-center justify-content-center flex-shrink-0" style="width: 40px; height: 40px;">
                <i class="bi bi-robot"></i>
            </div>
            <div class="message-content shadow-sm">
                <div class="typing-dots">
                    <span></span><span></span><span></span>
                </div>
            </div>
        </div>
    `;
    $('#chatBox').append(thinkingHtml);
    $('#chatBox').scrollTop($('#chatBox')[0].scrollHeight);

    // APIキーは送らない。サーバーが ai.api-key 設定のみを使用する（ACC-SEC-P1-004）。
    const data = {
        prompt: prompt,
        engineerId: $('#contextEngineer').val() || null,
        projectId: $('#contextProject').val() || null
    };

    $.ajax({
        url: '/api/ai/chat',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify(data),
        success: function(res) {
            // Remove thinking dots
            $('#thinkingMessage').remove();

            if (res.code === 200) {
                // タイプライター完了まで入力欄を再有効化しない（#445）
                appendMessage('ai', res.data, true, restoreSendUi);
            } else {
                appendMessage('ai', SES.i18n.t('ai.chat.error', [res.message || '']), false);
                restoreSendUi();
            }
        },
        error: function(err) {
            console.error(err);
            // Remove thinking dots
            $('#thinkingMessage').remove();
            // #820 利用上限429はサーバーの文言（error.ai.usageLimitExceeded）を出す。
            // それ以外のエラー本文は内部情報を含み得るため通信エラー文言に倒す。
            var serverMessage = err && err.status === 429 && err.responseJSON
                ? err.responseJSON.message : null;
            appendMessage('ai', serverMessage || SES.i18n.t('ai.chat.networkError'), false);
            restoreSendUi();
        }
    });
}

function restoreSendUi() {
    $('#sendIcon').removeClass('d-none');
    $('#sendSpinner').addClass('d-none');
    $('#sendBtn').prop('disabled', false);
    const input = document.getElementById('chatInput');
    $('#chatInput').prop('disabled', false);
    // フォーカスでページがスクロールして見出しが見切れないようにする（#445）
    if (input) { input.focus({ preventScroll: true }); }
}

function appendMessage(sender, text, parseMarkdown = true, onDone) {
    const chatBox = $('#chatBox');
    
    if (sender === 'user') {
        const html = `
            <div class="message user d-flex align-items-end justify-content-end">
                <div class="message-content shadow-sm text-break">
                    ${escapeHtml(text).replace(/\n/g, '<br>')}
                </div>
            </div>
        `;
        chatBox.append(html);
        chatBox.scrollTop(chatBox[0].scrollHeight);
    } else {
        // AI message with typewriter effect
        const msgId = 'ai-msg-' + Date.now();
        const html = `
            <div class="message ai d-flex align-items-start">
                <div class="avatar bg-gradient-purple text-white rounded-circle me-2 d-flex align-items-center justify-content-center flex-shrink-0" style="width: 40px; height: 40px;">
                    <i class="bi bi-robot"></i>
                </div>
                <div class="message-content shadow-sm text-break w-100" id="${msgId}">
                </div>
            </div>
        `;
        chatBox.append(html);

        const contentEl = document.getElementById(msgId);

        if (parseMarkdown) {
            const rawHtml = marked.parse(text);
            const renderedHtml = sanitizeHtml(rawHtml);
            // Use HTML typewriter for markdown content
            typeWriterHtml(contentEl, renderedHtml, 20, function() {
                // Finalize: ensure the container has clean HTML (remove wrapper)
                const $container = $(contentEl).find('.typewriter-html-container');
                const finalHtml = $container.html();
                $(contentEl).html(sanitizeHtml(finalHtml));
                if (onDone) { onDone(); }
            });
        } else {
            // Error messages - render icon and escaped text safely
            const $errSpan = $('<span class="text-danger"><i class="bi bi-exclamation-triangle"></i> </span>');
            $errSpan.append(document.createTextNode(text));
            $(contentEl).empty().append($errSpan);
            chatBox.scrollTop(chatBox[0].scrollHeight);
            if (onDone) { onDone(); }
        }
    }
}

function sanitizeHtml(html) {
    if (window.DOMPurify) {
        // #1187 AI回答は外部入力。画像等の自動読込要素を残すと、回答中の外部URLへ
        // ブラウザが通信し、URL経由で画面内容を持ち出す道になる。外部host禁止方針に
        // 合わせ、自動読込する要素とstyle経由の読込を全て除去する（自サイト画像も含め
        // AI回答に画像は不要）。CSPのimg-src（SecurityConfig）と二重に止める。
        return DOMPurify.sanitize(html, {
            FORBID_TAGS: ['img', 'video', 'audio', 'source', 'track', 'iframe', 'object',
                'embed', 'link', 'meta', 'base', 'form', 'input', 'button'],
            FORBID_ATTR: ['style', 'srcset', 'poster', 'background', 'ping']
        });
    }
    return escapeHtml(html);
}

function escapeHtml(unsafe) {
    return unsafe
         .replace(/&/g, "&amp;")
         .replace(/</g, "&lt;")
         .replace(/>/g, "&gt;")
         .replace(/"/g, "&quot;")
         .replace(/'/g, "&#039;");
}
