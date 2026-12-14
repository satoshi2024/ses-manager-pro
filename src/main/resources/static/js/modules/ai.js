$(document).ready(function() {
    // AIのキーはサーバー側設定(ai.api-key)のみを使用する。
    // ブラウザでの入力・保存(ブラウザストレージ)・送信は廃止した（ACC-SEC-P1-004）。

    // Load contexts (engineers and projects)
    loadContextData();

    // Welcome message typing animation
    startWelcomeAnimation();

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
    // Load Engineers
    $.get('/api/engineers/options', function(res) {
        if (res.code === 200 && res.data) {
            const records = res.data.records || res.data;
            const select = $('#contextEngineer');
            (records || []).forEach(eng => {
                select.append(`<option value="${eng.id}">${SES.escapeHtml(eng.name || eng.fullName || '')}</option>`);
            });
            const engId = new URLSearchParams(location.search).get('engineerId');
            if (engId) {
                select.val(engId);
            }
        }
    });

    // Load Projects
    $.get('/api/projects/options', function(res) {
        if (res.code === 200 && res.data) {
            const records = res.data.records || res.data;
            const select = $('#contextProject');
            (records || []).forEach(proj => {
                select.append(`<option value="${proj.id}">${SES.escapeHtml(proj.name || proj.projectName || '')}</option>`);
            });
        }
    });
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
            appendMessage('ai', SES.i18n.t('ai.chat.networkError'), false);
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
        return DOMPurify.sanitize(html);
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
