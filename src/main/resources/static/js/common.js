/**
 * ========================================
 * SES Manager Pro - 共通JavaScriptユーティリティ
 * ========================================
 */

const SES = {
    
    /**
     * i18n (Internationalization)
     */
    i18n: {
        t: function(key, ...args) {
            let msg = (window.SES_MESSAGES && window.SES_MESSAGES[key]) ? window.SES_MESSAGES[key] : null;
            let fallback = null;
            // trailing string: 配列/オブジェクト引数 + 末尾文字列なら明示fallback、それ以外はメッセージにプレースホルダーが無ければfallback
            if (args.length >= 2 && typeof args[args.length - 1] === 'string'
                    && (Array.isArray(args[0]) || (args[0] !== null && typeof args[0] === 'object'))) {
                fallback = args.pop();
            } else if (args.length >= 1 && typeof args[args.length - 1] === 'string') {
                var hasPlaceholder = msg && /\{(\d+|[a-zA-Z_][a-zA-Z0-9_]*)\}/.test(msg);
                if (!hasPlaceholder) {
                    fallback = args.pop();
                }
            }
            if (!msg) msg = fallback || key;
            if (args.length === 0) return msg;

            // 引数がオブジェクト1つの場合: 名前付きプレースホルダー {key} を置換
            if (args.length === 1 && args[0] !== null && typeof args[0] === 'object' && !Array.isArray(args[0])) {
                var params = args[0];
                Object.keys(params).forEach(function(k) {
                    // 置換文字列の $& や $` 等を解釈させない（名前等の利用者データに $ が含まれ得る）。
                    var value = String(params[k]);
                    msg = msg.replace(new RegExp('\\{' + k + '\\}', 'g'), function() { return value; });
                });
                return msg;
            }

            // 配列が渡された場合、配列要素を位置引数として展開
            if (Array.isArray(args[0])) {
                args = args[0];
            }

            // 位置プレースホルダー {0},{1},{2}... を置換
            for (var i = 0; i < args.length; i++) {
                var arg = String(args[i]);
                msg = msg.replace(new RegExp('\\{' + i + '\\}', 'g'), function() { return arg; });
            }
            return msg;
        },
        e: function(group, dbValue) {
            if (!dbValue) return '';
            const code = (window.SES_ENUMS && window.SES_ENUMS[group] && window.SES_ENUMS[group][dbValue]);
            if (!code) return dbValue;
            return this.t('enum.' + group + '.' + code);
        },
        get lang() {
            return window.SES_LANG || 'ja';
        }
    },
    
    /**
     * 管理の変更の直前の確認（step-up。ENT-AUTH-F1 裁定7）。security-common.js の共通の modal を開き、確かめたら true。同時に複数の要求が
     * 確認を求めても modal は1つだけ開く。modal が無い画面（未ログイン等）は false。
     */
    stepUp: {
        pending: null,
        confirm: function() {
            if (!window.SesSecurity || typeof window.SesSecurity.stepUp !== 'function') {
                return Promise.resolve(false);
            }
            if (!SES.stepUp.pending) {
                SES.stepUp.pending = Promise.resolve(window.SesSecurity.stepUp()).finally(function() {
                    SES.stepUp.pending = null;
                });
            }
            return SES.stepUp.pending;
        }
    },

    /**
     * 要員未紐付けアカウントの本人ポータル案内（#1192）。
     * どの /my 画面でも同じ案内を出し、入力欄・ボタンを無効化する。
     * 判定はサーバーの文言（error.my.notLinked / error.attendance.notLinked）で行い、
     * 本当の権限エラー（403）を未紐付けの説明で覆わない。
     */
    myNotLinked: {
        shown: false,
        isMessage: function(message) {
            if (!message) return false;
            return message === SES.i18n.t('error.my.notLinked')
                || message === SES.i18n.t('error.attendance.notLinked')
                // MyLifecycleApiController の fallback 文言
                || message === '要員アカウントが紐付けられていません';
        },
        show: function() {
            if (!document.querySelector) return;
            const main = document.querySelector('main.content-area') || document.querySelector('main');
            if (!main) return;
            if (!document.getElementById('my-not-linked-guide')) {
                const box = document.createElement('div');
                box.id = 'my-not-linked-guide';
                box.className = 'alert alert-warning mb-3';
                box.setAttribute('role', 'alert');
                const title = document.createElement('div');
                title.className = 'fw-bold mb-1';
                title.textContent = SES.i18n.t('error.my.notLinked');
                const guide = document.createElement('div');
                guide.className = 'small';
                guide.textContent = SES.i18n.t('my.notLinked.guide');
                box.appendChild(title);
                box.appendChild(guide);
                main.insertBefore(box, main.firstChild);
            }
            this.shown = true;
            // 案内だけでは入力欄が使えてしまう画面（勤怠・休暇・給与等）があるため、
            // 本文内の入力・ボタンを止める。ナビ・ログアウトは main の外なので触らない。
            main.querySelectorAll('input, select, textarea, button').forEach(function(el) {
                el.disabled = true;
            });
            main.querySelectorAll('a.btn').forEach(function(el) {
                el.classList.add('disabled');
                el.setAttribute('aria-disabled', 'true');
                el.setAttribute('tabindex', '-1');
            });
        },
        /** /my 配下では最初に紐付けを確認し、未紐付けなら画面ごとのAPI結果を待たず案内する。 */
        checkPage: function() {
            const path = window.location.pathname || '';
            if (path !== '/my' && path.indexOf('/my/') !== 0) return;
            SES.api.get('/api/my/session-context', {}, { suppressForbiddenToast: true })
                .catch(function(err) {
                    if (err && SES.myNotLinked.isMessage(err.serverMessage)) {
                        SES.myNotLinked.show();
                    }
                    // それ以外の失敗は各画面の取得結果に任せる（ここでは何も出さない）。
                });
        }
    },

    /**
     * API呼出ユーティリティ
     * fetch APIのラッパー。CSRF対策、共通エラーハンドリングを含む。
     */
    api: {
        // options.suppressForbiddenToast: 403を画面側で表示する呼出し向け（#770）。
        // 共通トーストを出さず、例外の status / serverMessage で画面が表示を決める。
        get: async function(url, params = {}, options = {}) {
            if (Object.keys(params).length > 0) {
                const searchParams = new URLSearchParams(params);
                url += '?' + searchParams.toString();
            }
            return this._fetch(url, Object.assign({ method: 'GET' }, options));
        },
        
        post: async function(url, data) {
            return this._fetch(url, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(data)
            });
        },
        
        put: async function(url, data) {
            return this._fetch(url, {
                method: 'PUT',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(data)
            });
        },
        
        delete: async function(url) {
            return this._fetch(url, { method: 'DELETE' });
        },

        /**
         * バイナリダウンロード。実体は SES.download（共通helper）で、こちらは
         * SES.api.download(...) と呼ぶ画面（マイ経費・経費管理の領収書等）向けの委譲。
         * 実体を二重に持たず、エラー通知・ファイル名解決は SES.download に一本化する（#580）。
         */
        download: function(url, fallbackName) {
            return SES.download(url, fallbackName);
        },
        
        _fetch: async function(url, options) {
            options = options || {};
            // API/portal/PIIレスポンスをブラウザHTTPキャッシュへ残さない。
            options.cache = 'no-store';
            options.credentials = options.credentials || 'same-origin';
            // CSRF: 更新系リクエストで XSRF-TOKEN Cookie を X-XSRF-TOKEN ヘッダーへ複製
            const method = (options.method || 'GET').toUpperCase();
            if (!/^(GET|HEAD|OPTIONS|TRACE)$/.test(method)) {
                const token = SES.csrf && SES.csrf.token();
                if (token) {
                    options.headers = options.headers || {};
                    options.headers['X-XSRF-TOKEN'] = token;
                }
            }

            try {
                const response = await fetch(url, options);
                
                // Fetch API follows redirects by default. If redirected to login or returns HTML...
                const contentType = response.headers.get('content-type') || '';
                if (response.redirected && (response.url.indexOf('/login') !== -1 || contentType.indexOf('text/html') !== -1)) {
                    if (SES.pwa) SES.pwa.sessionExpired();
                    window.location.href = '/login?error=timeout';
                    throw new Error('Session timeout');
                }

                // HTTPステータスエラーハンドリング
                // freee tokenError等の業務401は /api/payroll・/api/my/payroll ではログインへ飛ばさない
                // （SESセッションは生きている。未知の401は従来どおりtimeout扱い）。
                if (response.status === 401) {
                    const payrollApi = typeof url === 'string'
                        && (url.indexOf('/api/payroll') === 0 || url.indexOf('/api/my/payroll') === 0);
                    if (payrollApi) {
                        let message = SES.i18n.t('error.payrollAuth');
                        try {
                            const errBody = await response.json();
                            if (errBody && errBody.message) {
                                message = errBody.message;
                            }
                        } catch (_) { /* JSONでない場合は固定文言 */ }
                        SES.toast.error(message);
                        throw new Error(message);
                    }
                    if (SES.pwa) SES.pwa.sessionExpired();
                    window.location.href = '/login?error=timeout';
                    throw new Error('Unauthorized');
                }
                if (response.status === 403) {
                    // 管理の変更の直前の確認（ENT-AUTH-F1 裁定7）: 認証アプリの6桁を確かめたら、同じ要求を1回だけやり直す
                    if (response.headers.get('X-SES-Error-Code') === 'STEP_UP_REQUIRED' && !options.stepUpRetried
                            && SES.stepUp && await SES.stepUp.confirm()) {
                        options.stepUpRetried = true;
                        return this._fetch(url, options);
                    }
                    let serverMessage = null;
                    try {
                        const errBody = await response.json();
                        if (errBody && errBody.message) serverMessage = errBody.message;
                    } catch (_) { /* JSONでない403は文言なしで扱う */ }
                    // 要員未紐付け（#1192）は「アクセス権限がありません」だけにせず、
                    // 全 /my 画面共通の案内を出して入力を止める。例外の文言も
                    // 英語の 'Forbidden' ではなく案内の題名にして、画面側が
                    // error.message をそのまま出しても意味が分かるようにする。
                    if (SES.myNotLinked.isMessage(serverMessage)) {
                        SES.myNotLinked.show();
                        const notLinked = new Error(SES.i18n.t('error.my.notLinked'));
                        notLinked.status = 403;
                        notLinked.serverMessage = serverMessage;
                        notLinked.notLinked = true;
                        throw notLinked;
                    }
                    if (options.suppressForbiddenToast) {
                        // 画面側が403の理由を表示する呼出し（#770）。サーバーの文言を
                        // 例外へ載せて渡し、共通トーストと二重に出さない。文言が読めない
                        // 場合も status は渡すので、画面は権限エラーとして表示できる。
                        const forbidden = new Error('Forbidden');
                        forbidden.status = 403;
                        forbidden.serverMessage = serverMessage;
                        throw forbidden;
                    }
                    SES.toast.error(SES.i18n.t('error.http.403'));
                    const forbiddenError = new Error('Forbidden');
                    forbiddenError.status = 403;
                    forbiddenError.serverMessage = serverMessage;
                    throw forbiddenError;
                }
                if (response.status >= 500) {
                    SES.toast.error(SES.i18n.t('error.server'));
                    throw new Error('Server Error');
                }
                
                // ApiResult形式のパース
                const result = await response.json();
                if (result.code !== 200) {
                    SES.toast.error(result.message || SES.i18n.t('error.processFailed'));
                    throw new Error(result.message);
                }
                
                return result.data;
                
            } catch (error) {
                console.error('API Error:', error);
                if (error instanceof TypeError) {
                    SES.toast.error(SES.i18n.t('error.networkCheck'));
                }
                throw error;
            }
        }
    },

    /** バイナリダウンロード。APIエラーはページ遷移せずトーストで通知する。 */
    download: async function(url, fallbackName) {
        try {
            const response = await fetch(url, { cache: 'no-store', credentials: 'same-origin', headers: { 'Accept': 'application/octet-stream, application/json' } });
            const contentType = response.headers.get('content-type') || '';
            if (response.redirected && response.url.indexOf('/login') !== -1) {
                window.location.href = '/login?error=timeout';
                return false;
            }
            if (!response.ok) {
                let message = SES.i18n.t('error.networkError');
                if (contentType.indexOf('application/json') !== -1) {
                    try {
                        const result = await response.json();
                        message = result.message || message;
                    } catch (e) {
                        // JSONでないエラーレスポンスは共通メッセージへフォールバックする。
                    }
                }
                SES.toast.error(message);
                return false;
            }

            const disposition = response.headers.get('Content-Disposition') || '';
            const encodedName = disposition.match(/filename\*=UTF-8''([^;]+)/i);
            const plainName = disposition.match(/filename="?([^";]+)"?/i);
            const filename = encodedName ? decodeURIComponent(encodedName[1]) : (plainName ? plainName[1] : fallbackName);
            const blobUrl = URL.createObjectURL(await response.blob());
            const anchor = document.createElement('a');
            anchor.href = blobUrl;
            anchor.download = filename;
            document.body.appendChild(anchor);
            anchor.click();
            anchor.remove();
            URL.revokeObjectURL(blobUrl);
            return true;
        } catch (error) {
            console.error('Download error:', error);
            SES.toast.error(SES.i18n.t('error.networkError'));
            return false;
        }
    },
    
    /**
     * トースト通知 (Bootstrap 5 Toast利用)
     */
    toast: {
        // options.delay（ms）で表示時間を延ばせる。全件列挙のような長い
        // 通知（#934 の未入力一覧）は既定の3秒では読み切れないため、
        // 呼び出し側が文量に応じた delay を渡す。数値だけでもよい。
        success: function(message, options) { this._show(message, 'success', 'bi-check-circle-fill', 'text-success', options); },
        error: function(message, options) { this._show(message, 'danger', 'bi-exclamation-triangle-fill', 'text-danger', options); },
        warning: function(message, options) { this._show(message, 'warning', 'bi-exclamation-circle-fill', 'text-warning', options); },
        info: function(message, options) { this._show(message, 'info', 'bi-info-circle-fill', 'text-info', options); },

        // 直近のエラートースト（画面側が通知済みか、同一文言の重複かの判定用。#177）
        _lastErrorMessage: null,
        _lastErrorAt: 0,
        _lastErrorDelay: 3000,

        _show: function(message, type, iconClass, textClass, options) {
            const delay = typeof options === 'number' ? options
                    : (options && options.delay) || 3000;
            if (type === 'danger') {
                const now = Date.now();
                // 同じ文言のエラーが表示中（そのトーストの delay の間）に重なったら
                // 2つ目を出さない。共通ハンドラと画面側、または呼び出し元の後段通知が
                // 同じ失敗を重ねて知らせるのを防ぐ。
                if (message === this._lastErrorMessage
                        && now - this._lastErrorAt < this._lastErrorDelay) return;
                this._lastErrorMessage = message;
                this._lastErrorAt = now;
                this._lastErrorDelay = delay;
            }
            const container = document.getElementById('toast-container');
            if (!container) return;

            const toastId = 'toast-' + Date.now();
            const bgClass = `bg-${type} bg-opacity-10`;
            const borderClass = `border-${type}`;
            
            const html = `
                <div id="${toastId}" class="toast align-items-center ${bgClass} ${borderClass} border" role="alert" aria-live="assertive" aria-atomic="true" style="pointer-events: auto;">
                    <div class="d-flex">
                        <div class="toast-body d-flex align-items-center">
                            <i class="bi ${iconClass} ${textClass} fs-5 me-2"></i>
                            <span>${SES.escapeHtml(message)}</span>
                        </div>
                        <button type="button" class="btn-close me-2 m-auto" data-bs-dismiss="toast" aria-label="Close"></button>
                    </div>
                </div>
            `;
            
            container.insertAdjacentHTML('beforeend', html);
            const toastElement = document.getElementById(toastId);
            const bsToast = new bootstrap.Toast(toastElement, { delay: delay });
            bsToast.show();
            
            // クリーンアップ
            toastElement.addEventListener('hidden.bs.toast', () => {
                toastElement.remove();
            });
        }
    },
    
    /**
     * 通知から開いた画面で、対象の件を示す共通の部品（#991）。
     * リンクの形は NotificationLinks.java が正本。画面側は id() で対象を受け取り、
     * 描画の後に row() で行を目立たせ、無ければ notice('notFound') で理由を出す。
     */
    focusTarget: {
        /** URLの引数から対象のIDを読む。数字でなければ null。 */
        id: function(name) {
            const value = new URLSearchParams(window.location.search).get(name);
            return value && /^\d+$/.test(value) ? value : null;
        },

        /** 対象の行（カード）を数秒だけ目立たせ、画面の中央へ送る。要素が無ければ見つからない旨を出す。 */
        row: function(element) {
            if (!element) {
                this.notice('notFound');
                return false;
            }
            element.classList.add('focus-target');
            element.scrollIntoView({ behavior: 'smooth', block: 'center' });
            setTimeout(function() { element.classList.remove('focus-target'); }, 8000);
            return true;
        },

        /** 対象1件を読む。見られない・消えた時は理由を出して null を返す。 */
        load: function(url) {
            const self = this;
            return fetch(url, { headers: { 'Accept': 'application/json' } })
                .then(function(res) { return res.json(); })
                .then(function(res) {
                    if (res && res.code === 200 && res.data) return res.data;
                    self.notice('notFound');
                    return null;
                })
                .catch(function(error) {
                    console.error(error);
                    self.notice('notFound');
                    return null;
                });
        },

        /**
         * 画面の先頭に案内を出す（消えるトーストだと読み逃すため）。
         * kind: notFound / processed / approvalProcessed / only（対象だけを表示中。全件へ戻るリンク付き）
         */
        notice: function(kind) {
            const texts = {
                notFound: ['notification.target.notFound', 'この通知の対象は見つかりません（削除済み・権限なし）'],
                processed: ['notification.target.processed', 'この通知の対象は処理済みです'],
                approvalProcessed: ['notification.target.approvalProcessed', 'この申請は処理済みです'],
                only: ['notification.target.only', '通知の対象だけを表示しています']
            };
            const text = texts[kind];
            const main = document.querySelector('main.content-area');
            if (!text || !main) return;
            const old = document.getElementById('focus-target-notice');
            if (old) old.remove();
            const box = document.createElement('div');
            box.id = 'focus-target-notice';
            box.className = 'alert ' + (kind === 'notFound' ? 'alert-warning' : 'alert-info');
            box.setAttribute('role', 'status');
            box.textContent = SES.i18n.t(text[0], text[1]);
            if (kind === 'only') {
                const link = document.createElement('a');
                link.href = window.location.pathname;
                link.className = 'alert-link ms-2';
                link.textContent = SES.i18n.t('notification.target.showAll', 'すべて表示');
                box.appendChild(link);
            }
            main.prepend(box);
        }
    },

    /**
     * 各種フォーマット/ユーティリティ
     */
    util: {
        formatCurrency: function(amount) {
            if (amount == null) return '¥0';
            return '¥' + parseInt(amount).toLocaleString('ja-JP');
        },
        
        formatDate: function(dateStr) {
            if (!dateStr) return '';
            const d = new Date(dateStr);
            return `${d.getFullYear()}/${String(d.getMonth()+1).padStart(2,'0')}/${String(d.getDate()).padStart(2,'0')}`;
        },

        formatDateTime: function(val) {
            if (!val) return '-';
            return String(val).replace('T', ' ').substring(0, 16);
        },
        
        getLocalDateString: function(d = new Date()) {
            return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
        },
        
        
        /**
         * ヘッダー「新規作成」導線の ?action=new を消費する（#320）。
         * 登録モーダルを開くべきときだけ true を返し、再読込で再び開かないよう
         * パラメータを取り除く（他のパラメータは保持する）。
         */
        consumeNewActionParam: function() {
            const params = new URLSearchParams(window.location.search);
            if (params.get('action') !== 'new') return false;
            params.delete('action');
            const query = params.toString();
            window.history.replaceState(null, '',
                window.location.pathname + (query ? '?' + query : '') + window.location.hash);
            return true;
        },

        // シンプルな確認ダイアログラッパー
        confirm: function(message, onConfirm) {
            if (window.confirm(message)) {
                if (typeof onConfirm === 'function') onConfirm();
            }
        }
    },
    
    /**
     * ページネーション (A7-22 / R7-04)
     */
    pagination: {
        /**
         * ページ番号配列を生成する（多い場合は '...' で省略表示）。
         */
        pageRange: function(current, pages) {
            if (pages <= 7) {
                const all = [];
                for (let i = 1; i <= pages; i++) all.push(i);
                return all;
            }
            const keep = new Set([1, 2, pages - 1, pages]);
            for (let i = Math.max(1, current - 1); i <= Math.min(pages, current + 1); i++) {
                keep.add(i);
            }
            const sorted = Array.from(keep).sort((a, b) => a - b);
            const result = [];
            for (let idx = 0; idx < sorted.length; idx++) {
                if (idx > 0 && sorted[idx] - sorted[idx - 1] > 1) {
                    result.push('...');
                }
                result.push(sorted[idx]);
            }
            return result;
        },
        render: function(elementId, current, pages, onClick) {
            const el = document.getElementById(elementId);
            if (!el) return;
            if (pages <= 1) {
                el.innerHTML = '';
                return;
            }
            let html = '<ul class="pagination pagination-sm m-0">';
            html += `<li class="page-item ${current <= 1 ? 'disabled' : ''}"><a class="page-link bg-dark text-secondary border-secondary hover-bg-secondary" href="#" data-page="${current - 1}"><i class="bi bi-chevron-left"></i></a></li>`;
            
            const start = Math.max(1, current - 2);
            const end = Math.min(pages, start + 4);
            
            for (let i = start; i <= end; i++) {
                html += `<li class="page-item ${i === current ? 'active' : ''}"><a class="page-link ${i === current ? 'bg-primary border-primary text-white' : 'bg-dark text-secondary border-secondary hover-bg-secondary'}" href="#" data-page="${i}">${i}</a></li>`;
            }
            
            html += `<li class="page-item ${current >= pages ? 'disabled' : ''}"><a class="page-link bg-dark text-secondary border-secondary hover-bg-secondary" href="#" data-page="${current + 1}"><i class="bi bi-chevron-right"></i></a></li>`;
            html += '</ul>';
            el.innerHTML = html;
            
            el.querySelectorAll('a.page-link').forEach(a => {
                a.addEventListener('click', function(e) {
                    e.preventDefault();
                    if (this.parentElement.classList.contains('disabled')) return;
                    const page = parseInt(this.getAttribute('data-page'));
                    if (typeof onClick === 'function') onClick(page);
                });
            });
        }
    },
    
    /**
     * サイドバー制御
     */
    sidebar: {
        init: function() {
            const toggleBtn = document.getElementById('sidebar-toggle-btn');
            const closeBtn = document.getElementById('sidebar-close-btn');
            const sidebar = document.getElementById('sidebar');
            const backdrop = document.getElementById('sidebar-backdrop');

            const openSidebar = () => {
                sidebar.classList.add('show');
                if (backdrop) backdrop.classList.add('show');
                if (toggleBtn) toggleBtn.setAttribute('aria-expanded', 'true');
            };
            const closeSidebar = () => {
                sidebar.classList.remove('show');
                if (backdrop) backdrop.classList.remove('show');
                if (toggleBtn) toggleBtn.setAttribute('aria-expanded', 'false');
            };

            if (toggleBtn && sidebar) {
                toggleBtn.addEventListener('click', openSidebar);
            }

            if (closeBtn && sidebar) {
                closeBtn.addEventListener('click', closeSidebar);
            }

            if (backdrop) {
                backdrop.addEventListener('click', closeSidebar);
            }

            // モバイル/タブレット時の画面外クリックで閉じる（サイドバーのドロワー化は992px未満 = Bootstrap lg）
            document.addEventListener('click', (e) => {
                if (window.innerWidth < 992 && sidebar && sidebar.classList.contains('show')) {
                    if (!sidebar.contains(e.target) && (!toggleBtn || !toggleBtn.contains(e.target))) {
                        closeSidebar();
                    }
                }
            });

            // デスクトップ幅に戻したときにドロワー状態(と背景オーバーレイ)を解除
            window.addEventListener('resize', () => {
                if (window.innerWidth >= 992) closeSidebar();
            });

            // ナビリンクをタップしたら自動で閉じる（モバイル/タブレット）
            if (sidebar) {
                const sidebarMenu = sidebar.querySelector('.sidebar-menu');
                const sidebarScrollKey = 'ses_sidebar_scroll';

                const saveDesktopScroll = () => {
                    if (sidebarMenu && window.innerWidth >= 992) {
                        sessionStorage.setItem(sidebarScrollKey, String(sidebarMenu.scrollTop));
                    }
                };

                sidebar.querySelectorAll('.nav-link').forEach(link => {
                    link.addEventListener('click', () => {
                        saveDesktopScroll();
                        if (window.innerWidth < 992) closeSidebar();
                    });
                });

                // デスクトップのスクロール位置はページ遷移をまたいで復元する。初期描画後の遅延スクロールは行わない。
                if (sidebarMenu && window.innerWidth >= 992) {
                    const savedScroll = sessionStorage.getItem(sidebarScrollKey);
                    if (savedScroll !== null && Number.isFinite(Number(savedScroll))) {
                        sidebarMenu.scrollTop = Number(savedScroll);
                    }
                    // 見出しの開閉で高さが変わり、今の項目が見えない位置に戻ることがあるため、
                    // 復元の後に現在項目が見えていなければ最小限スクロールして見せる
                    const activeLink = sidebarMenu.querySelector('.nav-link.active');
                    if (activeLink) {
                        const menuRect = sidebarMenu.getBoundingClientRect();
                        const linkRect = activeLink.getBoundingClientRect();
                        if (linkRect.top < menuRect.top || linkRect.bottom > menuRect.bottom) {
                            activeLink.scrollIntoView({ block: 'nearest' });
                        }
                    }
                    sidebarMenu.addEventListener('scroll', saveDesktopScroll, { passive: true });
                }
            }
        }
    },
    /**
     * サジェスト（オートコンプリート）
     *
     * ネイティブの {@code <datalist>} は使わず自前のドロップダウンに置き換えている。datalist には
     * 「入力した文字で始まらない候補が出る」2つの原因があり、最寄り駅の入力で実害が出たため。
     *  1) Chrome/Edge は option の value だけでなく表示テキスト（ラベル）にも一致させる。
     *     最寄り駅は value=駅名 / ラベル=「都道府県 路線」で出していたので、「東」と打つと
     *     駅名が「東」で始まらない候補（東京都の駅、JR東海道本線の駅…）が大量に並んでいた。
     *  2) 絞り込みが前方一致ではなく部分一致で、しかも元データ順に出るため、
     *     「田」で 神田 → 池田 … のように途中一致が先頭に来る。
     * ここでは「前方一致を必ず先に、部分一致はその後ろ」に固定し、照合対象も value（駅名・氏名など）
     * だけに限定する。ラベルは表示専用で照合には使わない。
     */
    autocomplete: {
        /** 候補として一度に表示する最大件数（駅は8千件超あるため必ず打ち切る） */
        LIMIT: 20,

        init: function() {
            this.bind('/api/autocomplete/engineers', 'engineers');
            this.bind('/api/autocomplete/customers', 'customers');
            this.bind('/api/autocomplete/projects', 'projects');
            this.bind('/api/autocomplete/users', 'users');
        },

        /**
         * data-suggest="<key>" が付いた入力欄へ、APIから取得した候補を割り当てる。
         * 対象の入力欄が無いページではAPIを呼ばない。
         */
        bind: async function(url, key) {
            const inputs = document.querySelectorAll('input[data-suggest="' + key + '"]');
            if (inputs.length === 0) return;
            try {
                const names = await SES.api.get(url);
                if (!names || names.length === 0) return;
                const items = names.map(function(name) { return { value: name }; });
                inputs.forEach(function(input) {
                    SES.autocomplete.attach(input, { items: items });
                });
            } catch (e) {
                console.error(`Failed to load autocomplete data for ${key}`, e);
            }
        },

        /**
         * 照合用の正規化。全角英数→半角、半角カナ→全角カナ（NFKC）、大文字小文字、
         * カタカナ/ひらがな、空白・中黒の有無を吸収する。
         * 例: 「ＪＲ河内永和」と「JR河内永和」、「トウキョウ」と「とうきょう」を同一視。
         */
        normalize: function(text) {
            if (text == null) return '';
            let s = String(text);
            if (typeof s.normalize === 'function') s = s.normalize('NFKC');
            s = s.toLowerCase();
            s = s.replace(/[ァ-ヶ]/g, function(c) {
                return String.fromCharCode(c.charCodeAt(0) - 0x60);
            });
            return s.replace(/[\s　・]/g, '');
        },

        /** 候補配列に正規化済み文字列を持たせる（入力のたびに正規化し直さないため） */
        prepare: function(items) {
            const self = this;
            return (items || [])
                .map(function(item) {
                    const obj = (typeof item === 'string') ? { value: item } : (item || {});
                    return { value: obj.value == null ? '' : String(obj.value), label: obj.label || '', id: obj.id, norm: self.normalize(obj.value) };
                })
                .filter(function(item) { return item.value !== ''; });
        },

        /**
         * 完全一致 → 前方一致 → 部分一致 の順に並べて返す。照合は value のみ（ラベルは対象外）。
         * 戻り値の先頭は必ず入力文字で始まる候補になる。
         *
         * 候補全件を走査するのは、完全一致（例:「東京」に対する 東京駅）が元データの後方にあっても
         * 先頭に出すため。1万件規模でも indexOf のみなので1キー入力あたりのコストは無視できる。
         */
        match: function(items, query, limit) {
            const max = limit || this.LIMIT;
            const q = this.normalize(query);
            if (!q) return [];
            const exactHits = [];
            const prefixHits = [];
            const partialHits = [];
            for (let i = 0; i < items.length; i++) {
                const item = items[i];
                const norm = (item.norm !== undefined) ? item.norm : this.normalize(item.value);
                const pos = norm.indexOf(q);
                if (pos !== 0) {
                    if (pos > 0 && partialHits.length < max) partialHits.push(item);
                } else if (norm.length === q.length) {
                    exactHits.push(item);
                } else if (prefixHits.length < max) {
                    prefixHits.push(item);
                }
            }
            return exactHits.concat(prefixHits, partialHits).slice(0, max);
        },

        /**
         * 入力欄にサジェストを取り付ける。同じ入力欄に再度呼ぶと候補の差し替えになる。
         * options: { items, limit, minChars, onSelect }
         */
        attach: function(input, options) {
            if (!input) return null;
            const opts = options || {};
            if (input._sesSuggest) {
                input._sesSuggest.setItems(opts.items);
                return input._sesSuggest;
            }

            const api = this;
            const limit = opts.limit || api.LIMIT;
            const minChars = (opts.minChars === undefined) ? 1 : opts.minChars;
            let items = api.prepare(opts.items);
            let results = [];
            let activeIndex = -1;
            let composing = false;
            let suppress = false;

            api._seq = (api._seq || 0) + 1;
            const menuId = 'ses-suggest-' + api._seq;
            const menu = document.createElement('div');
            menu.className = 'ses-suggest-menu';
            menu.id = menuId;
            menu.setAttribute('role', 'listbox');
            menu.hidden = true;
            // モーダル内の overflow に切られないよう body 直下 + position:fixed で描画する
            document.body.appendChild(menu);

            // ネイティブのサジェストと二重に出さない
            input.removeAttribute('list');
            input.setAttribute('autocomplete', 'off');
            input.setAttribute('role', 'combobox');
            input.setAttribute('aria-autocomplete', 'list');
            input.setAttribute('aria-controls', menuId);
            input.setAttribute('aria-expanded', 'false');

            function position() {
                const rect = input.getBoundingClientRect();
                // 入力欄が狭い画面(スマホの絞り込み欄など)でも最低幅を確保しつつ、
                // 右端がビューポートからはみ出さないように寄せる
                const width = Math.min(Math.max(rect.width, 200), window.innerWidth - 16);
                menu.style.width = width + 'px';
                menu.style.left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8)) + 'px';
                const below = window.innerHeight - rect.bottom;
                if (below < 200 && rect.top > below) {
                    menu.style.top = 'auto';
                    menu.style.bottom = (window.innerHeight - rect.top + 2) + 'px';
                } else {
                    menu.style.bottom = 'auto';
                    menu.style.top = (rect.bottom + 2) + 'px';
                }
            }

            // 入力文字そのものが値のどこに現れるかで太字にする（正規化前の素の文字列で判定）
            function highlight(value) {
                const raw = input.value.trim();
                const idx = raw ? value.toLowerCase().indexOf(raw.toLowerCase()) : -1;
                if (idx < 0) return SES.escapeHtml(value);
                return SES.escapeHtml(value.slice(0, idx))
                    + '<mark class="ses-suggest-hit">' + SES.escapeHtml(value.slice(idx, idx + raw.length)) + '</mark>'
                    + SES.escapeHtml(value.slice(idx + raw.length));
            }

            function close() {
                if (menu.hidden) return;
                menu.hidden = true;
                activeIndex = -1;
                input.setAttribute('aria-expanded', 'false');
            }

            function render() {
                if (results.length === 0) {
                    close();
                    return;
                }
                menu.innerHTML = results.map(function(item, idx) {
                    const label = item.label
                        ? '<span class="ses-suggest-label">' + SES.escapeHtml(item.label) + '</span>' : '';
                    return '<div class="ses-suggest-item' + (idx === activeIndex ? ' active' : '') + '"'
                        + ' role="option" aria-selected="' + (idx === activeIndex) + '" data-index="' + idx + '">'
                        + '<span class="ses-suggest-value">' + highlight(item.value) + '</span>' + label
                        + '</div>';
                }).join('');
                menu.hidden = false;
                input.setAttribute('aria-expanded', 'true');
                position();
            }

            function refresh() {
                const query = input.value.trim();
                if (query.length < minChars) {
                    results = [];
                    close();
                    return;
                }
                results = api.match(items, query, limit);
                activeIndex = -1;
                render();
            }

            function select(index) {
                const item = results[index];
                if (!item) return;
                suppress = true;
                input.value = item.value;
                close();
                // 既存の 'input'/'change' ハンドラ（路線の絞り込み等）へ選択を伝える
                input.dispatchEvent(new Event('input', { bubbles: true }));
                input.dispatchEvent(new Event('change', { bubbles: true }));
                suppress = false;
                if (typeof opts.onSelect === 'function') opts.onSelect(item);
            }

            function moveActive(delta) {
                if (menu.hidden) {
                    refresh();
                    if (menu.hidden) return;
                }
                activeIndex = (activeIndex + delta + results.length) % results.length;
                render();
                const activeEl = menu.querySelector('.ses-suggest-item.active');
                if (activeEl && activeEl.scrollIntoView) activeEl.scrollIntoView({ block: 'nearest' });
            }

            input.addEventListener('compositionstart', function() { composing = true; });
            input.addEventListener('compositionend', function() {
                composing = false;
                refresh();
            });
            input.addEventListener('input', function(e) {
                // IME変換中は確定前の読みで候補が乱れるため、確定(compositionend)まで待つ
                if (suppress || composing || (e && e.isComposing)) return;
                refresh();
            });
            input.addEventListener('focus', function() {
                if (input.value.trim().length >= minChars) refresh();
            });
            input.addEventListener('blur', function() { close(); });
            input.addEventListener('keydown', function(e) {
                if (e.key === 'ArrowDown') { e.preventDefault(); moveActive(1); }
                else if (e.key === 'ArrowUp') { e.preventDefault(); moveActive(-1); }
                else if (e.key === 'Enter') {
                    if (!menu.hidden && activeIndex >= 0) { e.preventDefault(); select(activeIndex); }
                    else { close(); }
                } else if (e.key === 'Escape') {
                    // 候補が開いている間のEscapeは候補を閉じるだけにする。
                    // 伝播させるとモーダル(入力中のフォーム)ごと閉じてしまう。
                    if (!menu.hidden) { e.stopPropagation(); close(); }
                } else if (e.key === 'Tab') { close(); }
            });

            // 候補の上での mousedown だけを止めて、blur より先に選択を確定させる。
            // メニュー全体で止めるとスクロールバーのドラッグまで巻き込む恐れがある。
            menu.addEventListener('mousedown', function(e) {
                if (e.target.closest && e.target.closest('.ses-suggest-item')) e.preventDefault();
            });
            menu.addEventListener('click', function(e) {
                const target = e.target.closest ? e.target.closest('.ses-suggest-item') : null;
                if (target) select(parseInt(target.getAttribute('data-index'), 10));
            });
            window.addEventListener('scroll', function() { if (!menu.hidden) position(); }, true);
            window.addEventListener('resize', function() { if (!menu.hidden) position(); });

            input._sesSuggest = {
                setItems: function(next) { items = api.prepare(next); },
                refresh: refresh,
                close: close
            };
            return input._sesSuggest;
        }
    },
    
    /**
     * HTMLエスケープ（XSS対策）。ユーザー入力由来の文字列をHTMLへ埋め込む際は必ず通すこと。
     */
    escapeHtml: function(s) {
        if (s == null) return '';
        return String(s).replace(/[&<>"']/g, function(c) {
            return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
        });
    },

    notification: {
        load: async function() {
            const container = document.getElementById('notification-list');
            if (!container) return;

            try {
                const list = await SES.api.get('/api/notifications');
                SES.notification.render(list || []);

                const count = await SES.api.get('/api/notifications/unread-count');
                SES.notification.updateBadge(count || 0);
            } catch (e) {
                SES.notification.renderError();
            }
        },

        updateBadge: function(count) {
            const badge = document.getElementById('notification-badge');
            if (!badge) return;
            if (count > 0) {
                const countLabel = count > 99 ? '99+' : String(count);
                const srText = SES.escapeHtml(SES.i18n.t('notification.unreadCount', '件の未読通知'));
                badge.innerHTML = countLabel + '<span class="visually-hidden">' + srText + '</span>';
                badge.style.display = 'inline-block';
            } else {
                badge.style.display = 'none';
            }
        },

        render: function(list) {
            const container = $('#notification-list');
            if (!list || list.length === 0) {
                container.html(`<span class="dropdown-item-text text-muted small py-2">${SES.i18n.t('notification.empty')}</span>`);
                return;
            }
            const iconColorMap = {
                'CONTRACT_END': 'text-accent-red',
                'PROPOSAL_STALE': 'text-accent-yellow',
                'BENCH_LONG': 'text-accent-blue',
                'PROJECT_URGENT': 'text-accent-red',
                'RETIRING_ENGINEER': 'text-accent-yellow',
                'AI_MATCHING': 'text-accent-blue',
                'INVOICE_OVERDUE': 'text-accent-red',
                'CONTRACT_DRAFT': 'text-accent-blue',
                'RENEWAL_ESCALATION': 'text-accent-red',
                'APPROVAL_CONFIG_GAP': 'text-accent-yellow',
                'ACCOUNT_SECURITY': 'text-accent-red',
                'INCIDENT': 'text-accent-red',
                'ASSET_INCIDENT': 'text-accent-red'
            };

            const resolveNotificationIcon = (n) => {
                if (n && typeof n.icon === 'string' && n.icon.trim()) return n.icon.trim();
                const type = String((n && n.type) || '');
                const msg = String((n && n.message) || '');
                if (type === 'APPROVAL_CONFIG_GAP') return 'bi-exclamation-triangle-fill';
                if (type === 'ACCOUNT_SECURITY' || type.includes('INCIDENT') || msg.includes('インシデント')) return 'bi-shield-exclamation';
                if (['CONTRACT_END', 'INVOICE_OVERDUE', 'PROJECT_URGENT', 'RENEWAL_ESCALATION'].includes(type)) return 'bi-exclamation-circle-fill';
                return 'bi-bell-fill';
            };
            
            let html = `<div class="notification-toolbar d-flex justify-content-end px-3 py-2"><a href="#" id="mark-all-read" class="small text-primary fw-medium text-decoration-none">${SES.escapeHtml(SES.i18n.t('notification.markAllRead'))}</a></div>`;
            html += '<div class="notification-items-scroll">';
            
            html += list.map(function(n) {
                const msg = String(n.message || '');
                const isIncident = String(n.type || '').includes('INCIDENT') || msg.includes('インシデント');
                const colorClass = isIncident ? 'text-accent-red' : (iconColorMap[n.type] || 'text-accent-blue');
                const iconClass = resolveNotificationIcon(n);
                const unreadClass = !n.isRead ? 'notification-item-unread' : '';
                // message には要員名等の利用者入力が含まれるため必ずエスケープする（XSS対策）
                const inner = `
                            <i class="bi ${SES.escapeHtml(iconClass)} ${colorClass} notification-item-icon"></i>
                            <span class="notification-item-body">
                                ${n.title ? `<span class="notification-item-title fw-semibold d-block">${SES.escapeHtml(n.title)}</span>` : ''}
                                <span class="notification-item-message">${SES.escapeHtml(n.message)}</span>
                                ${n.date ? `<span class="small text-muted d-block mt-1">${SES.escapeHtml(n.date)}</span>` : ''}
                            </span>
                            ${!n.isRead ? '<span class="notification-unread-dot" aria-hidden="true"></span>' : ''}`;
                // 遷移先が無い通知は押せる見た目にしない（#1006）。1件ずつの既読化は行内のボタンで行う。
                const markRead = n.isRead ? '' : `<button type="button" class="btn btn-link btn-sm p-0 notification-mark-read" data-id="${n.id}">${SES.escapeHtml(SES.i18n.t('todo.list.btn.mark_read'))}</button>`;
                return n.linkUrl
                    ? `<a class="dropdown-item notification-item ${unreadClass}" href="#" data-id="${n.id}" data-url="${SES.escapeHtml(n.linkUrl)}">${inner}</a>`
                    : `<span class="dropdown-item-text notification-item ${unreadClass}">${inner}${markRead}</span>`;
            }).join('');
            html += '</div>';
            
            container.html(html);

            container.find('.dropdown-item[data-id]').on('click', async function(e) {
                e.preventDefault();
                const id = $(this).data('id');
                const url = $(this).data('url');
                try {
                    await SES.api.put(`/api/notifications/${id}/read`, {});
                    if (url && url !== '#') {
                        window.location.href = url;
                    } else {
                        SES.notification.load();
                    }
                } catch (err) {
                    console.error(err);
                }
            });

            container.find('.notification-mark-read').on('click', async function(e) {
                e.preventDefault();
                try {
                    await SES.api.put(`/api/notifications/${$(this).data('id')}/read`, {});
                    SES.notification.load();
                } catch (err) {
                    console.error(err);
                }
            });

            container.find('#mark-all-read').on('click', async function(e) {
                e.preventDefault();
                try {
                    await SES.api.put('/api/notifications/read-all', {});
                    SES.notification.load();
                } catch (err) {
                    console.error(err);
                }
            });
        },

        renderError: function() {
            $('#notification-list').html(
                '<span class="dropdown-item-text text-danger small py-2">' + SES.escapeHtml(SES.i18n.t('notification.loadFailed')) + '</span>'
            );
        }
    },
    
    /**
     * 一覧画面の絞り込みパネルをスマホでは折りたたむ。
     *
     * 一覧画面の検索フォームは項目が最大7つあり、スマホでは全て縦積みになるため
     * データ本体が2画面近く下に押し出されていた。狭い画面のときだけカード見出しを
     * 差し込んで開閉できるようにする。
     *
     * 実装上の要点:
     * - 表示制御はCSS(common.cssの max-width:768px)に一本化し、JSは開閉状態を
     *   data-filter-collapsed 属性で示すだけにする。こうすると画面回転やリサイズで
     *   ブレークポイントを跨いでもJS側の再計算が要らず、広い画面では属性値に関わらず
     *   常に展開表示になる。
     * - 折りたたむと何で絞り込み中か見えなくなるため、適用中の条件数をバッジで出す。
     * - 全一覧画面が同じマークアップ(card > card-body > form#searchForm)なので、
     *   テンプレートは変更せずここで一括して組み立てる。ただし折りたたみ対象は
     *   form#searchForm のみとし、同じカード内の一覧テーブルは隠さない（#404）。
     */
    filterPanel: {
        init: function() {
            const form = document.getElementById('searchForm');
            if (!form) return;
            const body = form.closest('.card-body');
            const card = body ? body.closest('.card') : null;
            if (!card || card.classList.contains('filter-card')) return;

            card.classList.add('filter-card');
            // 初期状態は折りたたみ。広い画面ではCSS側でこの属性が無視される。
            card.setAttribute('data-filter-collapsed', 'true');

            // 畳んだ状態を見出し1行＋件数バッジだけにするための分類（#924）。
            // フォームより前の要素（「検索条件」見出し＋保存ビューの行）は
            // 開いたときだけ出す。本体がフォームとその前置きだけの画面では
            // 本体ごと隠して余白を残さないが、同じ本体に表・集計等のデータが
            // 同居する画面（月次締め・請求等）ではデータを隠さないよう本体を残す。
            const siblings = Array.from(body.children).filter(function(el) {
                return el.tagName !== 'SCRIPT' && el.tagName !== 'TEMPLATE';
            });
            const formIndex = siblings.indexOf(form);
            if (formIndex >= 0) {
                siblings.slice(0, formIndex).forEach(function(el) {
                    el.classList.add('filter-aux');
                });
                if (formIndex === siblings.length - 1) {
                    body.classList.add('filter-card-body-form-only');
                }
            } else {
                // フォームが本体の直接子でない画面（請求・支払のタブ内等）。
                // 本体直下だけ見ると前置きも余白も畳めず、畳んだときに
                // 空の帯が残る。フォームから本体までの各階層で、フォームを
                // 包む要素より前の兄弟を前置き（filter-aux）として扱い、
                // 祖先には畳んだとき余白を詰める印を付ける。同じ祖先内の
                // 表等のデータは隠さない。
                body.classList.add('filter-card-body-nested-form');
                let node = form;
                while (node && node !== body) {
                    const parent = node.parentElement;
                    if (!parent) break;
                    if (parent !== body) parent.classList.add('filter-form-ancestor');
                    Array.from(parent.children)
                        .filter(function(el) {
                            return el.tagName !== 'SCRIPT' && el.tagName !== 'TEMPLATE';
                        })
                        .forEach(function(el) {
                            if (el === node) return;
                            // 包む要素より前にあるものだけが前置き
                            if (node.compareDocumentPosition(el)
                                    & Node.DOCUMENT_POSITION_PRECEDING) {
                                el.classList.add('filter-aux');
                            }
                        });
                    node = parent;
                }
            }

            const toggle = document.createElement('button');
            toggle.type = 'button';
            toggle.className = 'filter-toggle';
            toggle.setAttribute('aria-expanded', 'false');
            toggle.setAttribute('aria-controls', form.id);
            toggle.innerHTML =
                '<span class="filter-toggle-label">'
                + '<i class="bi bi-funnel me-2"></i>'
                + '<span></span>'
                + '<span class="filter-toggle-count badge rounded-pill ms-2 d-none"></span>'
                + '</span>'
                + '<i class="bi bi-chevron-down filter-toggle-chevron"></i>';
            // ラベルはテキストとして入れる（翻訳文の取り違えでHTMLが混ざっても壊れないように）
            toggle.querySelector('.filter-toggle-label > span').textContent =
                SES.i18n.t('common.filter.panel');

            toggle.addEventListener('click', function() {
                const collapsed = card.getAttribute('data-filter-collapsed') === 'true';
                card.setAttribute('data-filter-collapsed', collapsed ? 'false' : 'true');
                toggle.setAttribute('aria-expanded', collapsed ? 'true' : 'false');
            });

            card.insertBefore(toggle, body);

            const self = this;
            const refresh = function() { self.updateCount(form, toggle); };
            form.addEventListener('change', refresh);
            form.addEventListener('submit', function() {
                refresh();
                // 検索したら結果を見たいので、狭い画面では自動でたたむ
                if (window.matchMedia('(max-width: 768px)').matches) {
                    card.setAttribute('data-filter-collapsed', 'true');
                    toggle.setAttribute('aria-expanded', 'false');
                }
            });
            refresh();
        },

        /** 値が入っている絞り込み項目の数をバッジに反映する */
        updateCount: function(form, toggle) {
            let count = 0;
            form.querySelectorAll('input, select').forEach(function(el) {
                if (el.disabled || !el.name) return;
                if (['submit', 'button', 'reset', 'file', 'hidden'].indexOf(el.type) !== -1) return;
                if (el.type === 'checkbox' || el.type === 'radio') {
                    if (el.checked) count++;
                    return;
                }
                if (el.value && el.value.trim() !== '') count++;
            });

            const badge = toggle.querySelector('.filter-toggle-count');
            badge.textContent = count;
            badge.title = SES.i18n.t('common.filter.activeCount', count);
            badge.classList.toggle('d-none', count === 0);
        }
    },

    /**
     * 一覧の下など、開くボタンから離れた位置に開く折りたたみ欄（#936）。
     *
     * 承認ルート登録のように一覧（30行）の下に開く欄は、押しても画面が
     * 動かず「何も起きない」ように見えた。data-collapse-scroll を付けた欄は
     * 開き終わったら欄の位置までスクロールして見せ、フォーカスも欄へ移す。
     * 閉じたときは、フォーカスが行き場を失っていたら開くボタンへ戻す。
     * 左ナビのセクション等の隣接する折りたたみには付けない。
     */
    collapsePanel: {
        init: function() {
            if (this.initialized) return;
            this.initialized = true;
            document.addEventListener('shown.bs.collapse', function(e) {
                const panel = e.target;
                if (!panel || !panel.matches || !panel.matches('[data-collapse-scroll]')) return;
                const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
                panel.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'start' });
                panel.focus({ preventScroll: true });
            });
            document.addEventListener('hidden.bs.collapse', function(e) {
                const panel = e.target;
                if (!panel || !panel.matches || !panel.matches('[data-collapse-scroll]') || !panel.id) return;
                // フォーカスが行き場を失った場合（body）だけでなく、閉じた
                // パネルの中（見えない要素）に残っている場合も開くボタンへ
                // 戻す。パネル外の要素に移っている場合は奪わない。
                const active = document.activeElement;
                if (active && active !== document.body && !panel.contains(active)) return;
                // id にセレクタの特殊文字が含まれても壊れないよう escape する
                const escapedId = window.CSS && CSS.escape
                        ? CSS.escape(panel.id)
                        : panel.id.replace(/["\\]/g, '\\$&');
                const trigger = Array.from(document.querySelectorAll(
                    '[data-bs-toggle="collapse"][data-bs-target="#' + escapedId + '"]'))
                    .find(function(el) { return !panel.contains(el); });
                if (trigger) trigger.focus({ preventScroll: true });
            });
        }
    },

    /**
     * 一覧の表の文字の整形（#947・#953）。行は各画面の JS が後から描くため、追加を監視する。
     * - 日付・番号・金額の一塊は途中で折り返さない（期間の「〜」の前後では折り返せる）
     * - 1つのセルだけの行（空・読み込み失敗の案内）は、見えている幅の中に出す
     */
    tableText: {
        // 32文字を超える区切りの無い文字列（URL や ID の連結）は、折り返せるように対象外にする（#918）。
        TOKEN: /\d{4}[-\/]\d{1,2}(?:[-\/]\d{1,2})?(?:[ T]\d{1,2}:\d{2}(?::\d{2})?)?|[A-Z]{1,8}(?:-[A-Z0-9]+)*-\d[A-Z0-9]*(?:-[A-Z0-9]+)*|-?[¥￥]-?[\d,]+/g,

        init: function() {
            if (!document.body || !window.MutationObserver) return;
            const self = this;
            this.apply(this.collect(document.body, new Set()));
            new MutationObserver(function(mutations) {
                self.apply(self.cellsOf(mutations));
            }).observe(document.body, { childList: true, subtree: true });
        },

        // 同じセルを1回の通知で何度も読み直さないよう、対象を Set に集める。
        // 文字だけの追加（行の間の改行を含む）では、それを含むセルだけを対象にする。
        cellsOf: function(mutations) {
            const self = this;
            const cells = new Set();
            mutations.forEach(function(mutation) {
                mutation.addedNodes.forEach(function(node) {
                    if (node.nodeType === 1) {
                        self.collect(node, cells);
                    } else if (node.nodeType === 3 && mutation.target.closest) {
                        const own = mutation.target.closest('.table-responsive td');
                        if (own) cells.add(own);
                    }
                });
            });
            return cells;
        },

        collect: function(root, cells) {
            const own = root.closest('.table-responsive td');
            if (own) cells.add(own);
            root.querySelectorAll('.table-responsive td').forEach(function(td) { cells.add(td); });
            return cells;
        },

        apply: function(cells) {
            const self = this;
            cells.forEach(function(td) {
                self.wrapMessage(td);
                self.keepTogether(td);
            });
        },

        wrapMessage: function(td) {
            const row = td.parentElement;
            if (!row || row.children.length !== 1 || td.colSpan < 2) return;
            if (td.querySelector('table, form, input, select, textarea, .ses-table-message')) return;
            const box = document.createElement('div');
            box.className = 'ses-table-message';
            while (td.firstChild) box.appendChild(td.firstChild);
            td.appendChild(box);
        },

        keepTogether: function(td) {
            const walker = document.createTreeWalker(td, NodeFilter.SHOW_TEXT);
            const targets = [];
            while (walker.nextNode()) {
                const node = walker.currentNode;
                const parent = node.parentElement;
                if (!parent || parent.closest('.ses-nowrap, script, style, option, select, textarea, button')) continue;
                this.TOKEN.lastIndex = 0;
                if (this.TOKEN.test(node.nodeValue)) targets.push(node);
            }
            const self = this;
            targets.forEach(function(node) { self.split(node); });
        },

        split: function(node) {
            const text = node.nodeValue;
            const fragment = document.createDocumentFragment();
            let last = 0;
            let match;
            this.TOKEN.lastIndex = 0;
            while ((match = this.TOKEN.exec(text)) !== null) {
                if (match[0].length > 32) continue;
                fragment.appendChild(document.createTextNode(text.slice(last, match.index)));
                const span = document.createElement('span');
                span.className = 'ses-nowrap';
                span.textContent = match[0];
                fragment.appendChild(span);
                last = match.index + match[0].length;
            }
            if (last === 0) return;
            fragment.appendChild(document.createTextNode(text.slice(last)));
            node.parentNode.replaceChild(fragment, node);
        }
    },

    /**
     * トーストを、操作に使うボタンの上へ持ち上げる。
     * - 要員画面の未送信パネルが出ている間は、パネルの上に積む（#903）
     * - モーダルを開いている間は、下端の「キャンセル」「保存」に重なるときだけ、その上に出す（#964）
     * どちらも無いときは CSS の位置（右下・スマホは下中央）のまま。
     */
    toastLift: {
        init: function() {
            const container = document.getElementById('toast-container');
            if (!container) return;
            const self = this;
            const update = function() { self.update(container); };
            if (window.ResizeObserver) {
                // パネルは hidden の切り替えと中身の増減、トーストは表示と積み重ねで発火する
                const observer = new ResizeObserver(update);
                observer.observe(container);
                const panel = document.getElementById('pwa-queue-panel');
                if (panel) observer.observe(panel, { box: 'border-box' });
            }
            ['shown.bs.modal', 'hidden.bs.modal'].forEach(function(name) {
                document.addEventListener(name, update);
            });
            window.addEventListener('resize', update);
            // モーダルの中のスクロールでボタンの位置が変わる
            document.addEventListener('scroll', function(e) {
                if (container.childElementCount && e.target.closest && e.target.closest('.modal')) update();
            }, { capture: true, passive: true });
            update();
        },

        update: function(container) {
            const panel = document.getElementById('pwa-queue-panel');
            const panelHeight = panel ? panel.offsetHeight : 0;
            let lift = panelHeight ? panelHeight + (parseFloat(getComputedStyle(panel).bottom) || 0) : 0;
            const box = container.getBoundingClientRect();
            const bottom = window.innerHeight - lift;
            const covered = box.height ? this.modalButtons().filter(function(r) {
                return r.top < bottom && r.bottom > bottom - box.height && r.left < box.right && r.right > box.left;
            }) : [];
            if (covered.length) {
                const top = Math.min.apply(null, covered.map(function(r) { return r.top; }));
                lift = window.innerHeight - top;
            }
            container.style.setProperty('--ses-toast-lift', lift + 'px');
        },

        /** いちばん手前のモーダルの操作ボタンの位置。フッターが無い形では送信・キャンセルを見る。 */
        modalButtons: function() {
            const modals = document.querySelectorAll('.modal.show');
            const modal = modals[modals.length - 1];
            if (!modal) return [];
            let buttons = modal.querySelectorAll('.modal-footer .btn');
            if (!buttons.length) {
                buttons = modal.querySelectorAll('.btn[type="submit"], .btn[data-bs-dismiss="modal"], .btn-primary');
            }
            return Array.from(buttons).map(function(b) { return b.getBoundingClientRect(); })
                .filter(function(r) { return r.width > 0 && r.height > 0; });
        }
    },

    /** 横断検索の結果の状態（DB の値）を、各一覧と同じ表示名にする（#954）。 */
    searchStatusLabel: function(typeKey, status) {
        const enumGroups = {
            ENGINEER: 'engineerStatus', CUSTOMER: 'customerCommercialFlow', PROJECT: 'projectStatus',
            CONTRACT: 'contractStatus', PROPOSAL: 'proposalStatus'
        };
        if (enumGroups[typeKey]) return SES.i18n.e(enumGroups[typeKey], status);
        if (typeKey === 'INVOICE') return SES.i18n.t('invoice.status.' + status, status);
        if (typeKey === 'QUOTATION') return SES.i18n.t('quotation.status.' + status, status);
        const availabilityKeys = {
            '未確認': 'unconfirmed', '提案可能': 'proposable', '失効': 'expired',
            '要員化済': 'promoted', '却下': 'rejected'
        };
        // 型のキーは BP_COMPANY だが、中身は要員の空き状況（BpAvailabilitySearchProvider）。
        if (typeKey === 'BP_COMPANY' && availabilityKeys[status]) {
            return SES.i18n.t('bpAvailability.status.' + availabilityKeys[status], status);
        }
        return status;
    },

    /**
     * 一覧表の横スクロールの手掛かり（#922）。
     *
     * D3（1024px）・T1（820px）では右端の「操作」列が .table-responsive の
     * 外に出る画面が21画面あるが、横にスクロールできる手掛かりが無く、
     * 編集・詳細ボタンの存在に気づけなかった。各 .table-responsive を
     * .table-scroll-wrap で包み、実際にスクロールできる方向にだけ
     * 端の影と矢印（CSSの疑似要素）を出す。スクロールし切った方向・
     * 収まっている表では影を出さないため、常時表示で誤解を招かない。
     * 操作列の sticky 固定は、最終列が操作列でない表や行の縞・hover の
     * 背景と競合するため採らない。
     *
     * 表は非同期描画・モーダル内生成が多いため、ResizeObserver で
     * コンテナと表の幅変化を、MutationObserver で後から追加された
     * .table-responsive を拾う。タブで隠れた表は表示時に RO が発火する。
     * スマホ幅で横スクロールする .nav-tabs も同型のため同じ手掛かりを付ける。
     */
    tableScrollHint: {
        // 表の枠・タブ列に加え、商機ボードとガントの横スクロール枠も対象にする（#959）
        selector: '.table-responsive, .content-area .nav-tabs, .crm-kanban, .gantt-container',

        init: function() {
            this.enhanceAll(document);
            if (!window.MutationObserver || !document.body) return;
            const self = this;
            new MutationObserver(function(mutations) {
                mutations.forEach(function(mutation) {
                    mutation.addedNodes.forEach(function(node) {
                        if (node.nodeType !== 1) return;
                        self.enhanceAll(node);
                        // 既存の枠の中で表だけ差し替わった場合は、差し替え後の
                        // 表を ResizeObserver で観測し直してから表示状態を更新する
                        // （古い表だけ見ていると幅変化に追随できない）。
                        const host = node.closest
                            ? node.closest(SES.tableScrollHint.selector) : null;
                        if (host && host._sesScrollHintObserve) {
                            host._sesScrollHintObserve();
                        } else if (host && host._sesScrollHintUpdate) {
                            host._sesScrollHintUpdate();
                        }
                    });
                });
            }).observe(document.body, { childList: true, subtree: true });
        },

        enhanceAll: function(root) {
            if (root.matches && root.matches(this.selector)) {
                this.enhance(root);
            }
            if (root.querySelectorAll) {
                const self = this;
                root.querySelectorAll(this.selector)
                        .forEach(function(el) {
                            self.enhance(el);
                        });
            }
        },

        enhance: function(el) {
            if (!el || el.dataset.sesScrollHint || !el.parentNode) return;
            el.dataset.sesScrollHint = 'true';
            const wrap = document.createElement('div');
            wrap.className = 'table-scroll-wrap';
            // DOM 上で移すと横位置が先頭へ戻るため、移した後に戻す（ガントの初期位置）
            const scrollLeft = el.scrollLeft;
            el.parentNode.insertBefore(wrap, el);
            wrap.appendChild(el);
            if (scrollLeft) el.scrollLeft = scrollLeft;

            const self = this;
            // スクロール中は毎イベントでクラスを付け外しせず、rAF で
            // 1フレームに1回へまとめる（レイアウト読み取りの連打を避ける）。
            let rafPending = false;
            const update = function() {
                if (!window.requestAnimationFrame) {
                    self.update(el, wrap);
                    return;
                }
                if (rafPending) return;
                rafPending = true;
                requestAnimationFrame(function() {
                    rafPending = false;
                    self.update(el, wrap);
                });
            };
            el._sesScrollHintUpdate = update;
            el.addEventListener('scroll', update, { passive: true });
            let observer = null;
            // コンテナと現在の表を観測する。表が差し替わったら
            // MutationObserver 側から呼ばれて新しい表を観測し直す。
            el._sesScrollHintObserve = function() {
                if (observer) {
                    observer.disconnect();
                    observer.observe(el);
                    const table = el.querySelector('table');
                    if (table) observer.observe(table);
                }
                update();
            };
            if (window.ResizeObserver) {
                observer = new ResizeObserver(update);
            }
            el._sesScrollHintObserve();
            update();
        },

        update: function(el, wrap) {
            const maxScroll = el.scrollWidth - el.clientWidth;
            wrap.classList.toggle('can-scroll-right', maxScroll > 1 && el.scrollLeft < maxScroll - 1);
            wrap.classList.toggle('can-scroll-left', el.scrollLeft > 1);
            // 空の表の案内を見えている幅に置くための値（#953）
            if (el.style && el.clientWidth > 0) {
                el.style.setProperty('--ses-table-view', el.clientWidth + 'px');
            }
        }
    },

    theme: {
        init: function() {
            const savedTheme = localStorage.getItem('ses_theme') || 'light';
            this.applyTheme(savedTheme);

            const toggleBtn = document.getElementById('theme-toggle-btn');
            if (toggleBtn) {
                toggleBtn.addEventListener('click', () => {
                    const currentTheme = document.documentElement.getAttribute('data-bs-theme');
                    const newTheme = currentTheme === 'dark' ? 'light' : 'dark';
                    this.applyTheme(newTheme);
                    localStorage.setItem('ses_theme', newTheme);
                });
            }
        },
        applyTheme: function(theme) {
            document.documentElement.setAttribute('data-bs-theme', theme);
            document.documentElement.style.colorScheme = theme;

            const iconLight = document.getElementById('theme-icon-light');
            const iconDark = document.getElementById('theme-icon-dark');

            if (iconLight && iconDark) {
                if (theme === 'light') {
                    iconLight.classList.remove('d-none');
                    iconDark.classList.add('d-none');
                } else {
                    iconLight.classList.add('d-none');
                    iconDark.classList.remove('d-none');
                }
            }

            // テーマ変更を各ページモジュールへ通知する（Chart.js の再配色等に利用）
            document.dispatchEvent(new CustomEvent('ses:theme-changed', { detail: { theme: theme } }));
        },

        /**
         * 現在のテーマに応じた Chart.js 用の配色を返す。
         * チャートを持つ各モジュールはこれを参照し、独自に色を定義しないこと。
         */
        chartColors: function() {
            const isLight = document.documentElement.getAttribute('data-bs-theme') === 'light';
            return {
                textColor: isLight ? '#475569' : '#e8eaed',
                gridColor: isLight ? 'rgba(0, 0, 0, 0.1)' : 'rgba(255, 255, 255, 0.1)'
            };
        },

        /**
         * 生成済みチャートへ現在テーマの配色を適用して再描画する。
         * options.scales を実際に存在する軸だけ走査するため、軸構成に依存しない。
         */
        applyChartTheme: function(chart) {
            if (!chart) return;
            const colors = this.chartColors();
            chart.options.color = colors.textColor;
            if (chart.options.plugins && chart.options.plugins.legend && chart.options.plugins.legend.labels) {
                chart.options.plugins.legend.labels.color = colors.textColor;
            }
            const scales = chart.options.scales || {};
            Object.keys(scales).forEach(function(key) {
                const scale = scales[key];
                if (scale.ticks) scale.ticks.color = colors.textColor;
                if (scale.grid) scale.grid.color = colors.gridColor;
                if (scale.title) scale.title.color = colors.textColor;
            });
            chart.update();
        }
    },

    /**
     * SweetAlert2 テーマ配色。
     * 使い方: Swal.fire({ ..., ...SES.swal.themeConfig() })
     * darkConfig は互換用ゲッター（呼び出し時点の themeConfig() を返す）。
     * 新規コードは themeConfig() を使うこと（Agent D がモジュール側の呼出を置換する）。
     */
    swal: {
        themeConfig: function() {
            const isLight = document.documentElement.getAttribute('data-bs-theme') === 'light';
            if (isLight) {
                return {
                    background: '#ffffff',
                    color: '#1e293b',
                    confirmButtonColor: '#3b82f6',
                    cancelButtonColor: '#6c757d'
                };
            }
            return {
                background: '#1a2332',
                color: '#e8eaed',
                confirmButtonColor: '#3b82f6',
                cancelButtonColor: '#6c757d'
            };
        },
        get darkConfig() {
            return this.themeConfig();
        }
    }
};

window.Toast = SES.toast;

// SweetAlert2 の既定ボタン文言（英語の OK / Cancel）を全画面で i18n する（#247）。
// ボタンの並びも O2（キャンセルが左、主ボタンが右）に全画面でそろえる（#921）。
// SweetAlert2 の既定は主ボタンが左・キャンセルが右のため reverseButtons を既定にする。
// 呼び出し側が confirmButtonText / cancelButtonText / reverseButtons を明示した場合はそちらを優先する。
// Swal 本体（close / showValidationMessage 等の静的メソッド）は差し替えず、fire だけを包む。
if (typeof window !== 'undefined' && window.Swal && typeof window.Swal.fire === 'function'
        && !window.Swal._sesI18nWrapped) {
    const originalSwalFire = window.Swal.fire;
    window.Swal.fire = function() {
        const defaults = {
            confirmButtonText: SES.i18n.t('common.ok', 'OK'),
            cancelButtonText: SES.i18n.t('common.btn.cancel', 'キャンセル'),
            reverseButtons: true
        };
        let options;
        if (arguments.length === 1 && arguments[0] && typeof arguments[0] === 'object') {
            options = Object.assign({}, defaults, arguments[0]);
        } else {
            // 位置引数形式 Swal.fire(title, text, icon) も既定ボタン文言を付けて渡す
            options = Object.assign({}, defaults, {
                title: arguments[0],
                text: arguments[1],
                icon: arguments[2]
            });
        }
        return originalSwalFire.call(window.Swal, options);
    };
    window.Swal._sesI18nWrapped = true;
}

// ================== PWA shell / user-scope cleanup ==================
SES.pwa = {
    databaseName: 'ses-pwa-self-service',
    registration: null,
    updatePrompted: false,
    hadController: false,

    init: function() {
        this.setStatus(navigator.onLine ? 'online' : 'offline');
        window.addEventListener('online', function() { SES.pwa.setStatus('online'); });
        window.addEventListener('offline', function() { SES.pwa.setStatus('offline'); });
        // 日次入力の同期queue（pwa-queue.js）はService Workerの有無・NF-04スイッチに関係なく動くため、
        // logout時の確認と端末内queueの削除はService Worker判定より前に必ず結び付ける（R1 P3-N4-1）。
        this.bindLogout();
        if (!('serviceWorker' in navigator)) return;
        if (this.shellDisabled()) {
            // NF-04機能スイッチOFF: 新規登録せず、過去に登録されたPWA shellとshell cacheだけを解除する。
            this.unregisterShell();
            return;
        }
        this.hadController = !!navigator.serviceWorker.controller;
        const self = this;
        navigator.serviceWorker.register('/service-worker.js', { scope: '/' }).then(function(registration) {
            self.registration = registration;
            if (registration.waiting) self.promptUpdate(registration.waiting);
            registration.addEventListener('updatefound', function() {
                const worker = registration.installing;
                if (!worker) return;
                worker.addEventListener('statechange', function() {
                    if (worker.state === 'installed' && navigator.serviceWorker.controller) {
                        self.promptUpdate(worker);
                    }
                });
            });
        }).catch(function(error) {
            console.warn('PWA service worker registration failed', error);
        });
        navigator.serviceWorker.addEventListener('controllerchange', function() {
            if (!self.hadController) {
                self.hadController = true;
                return;
            }
            if (self._reloadingForUpdate) return;
            self._reloadingForUpdate = true;
            window.location.reload();
        });
    },

    /** server側の機能スイッチ（base.htmlのmeta）でPWA shellが無効化されているか。 */
    shellDisabled: function() {
        const meta = document.querySelector('meta[name="ses-pwa-shell"]');
        return !!meta && meta.getAttribute('content') === 'off';
    },

    /** 本アプリの/service-worker.js登録と、そのshell cache（ses-pwa-shell-*）だけを解除する。 */
    unregisterShell: function() {
        try {
            navigator.serviceWorker.getRegistrations().then(function(registrations) {
                registrations.forEach(function(registration) {
                    const worker = registration.active || registration.waiting || registration.installing;
                    const scriptUrl = worker && worker.scriptURL ? worker.scriptURL : '';
                    if (scriptUrl && new URL(scriptUrl).pathname === '/service-worker.js') {
                        registration.unregister().catch(function() {});
                    }
                });
            }).catch(function() {});
        } catch (_) { /* 登録APIを使えない環境では何もしない */ }
        if (window.caches && typeof window.caches.keys === 'function') {
            window.caches.keys().then(function(keys) {
                return Promise.all(keys.filter(function(key) {
                    return key.indexOf('ses-pwa-shell-') === 0;
                }).map(function(key) {
                    return window.caches.delete(key);
                }));
            }).catch(function() {});
        }
    },

    setStatus: function(state, label) {
        const status = document.getElementById('pwa-status');
        const text = document.getElementById('pwa-status-label');
        if (!status || !text) return;
        const labels = { online: SES.i18n.t('pwa.status.online', 'オンライン'),
            offline: SES.i18n.t('pwa.status.offline', 'オフライン'),
            syncing: SES.i18n.t('pwa.status.syncing', '同期中'),
            pending: SES.i18n.t('pwa.status.pending', '未同期あり'),
            conflict: SES.i18n.t('pwa.status.conflict', '競合あり'),
            error: SES.i18n.t('pwa.status.error', '同期停止') };
        status.dataset.state = state;
        text.textContent = label || labels[state] || state;
    },

    promptUpdate: function(worker) {
        if (this.updatePrompted) return;
        this.updatePrompted = true;
        const self = this;
        const apply = function() { worker.postMessage({ type: 'SKIP_WAITING' }); };
        // 読み込み直すと未送信の下書きはロック中になり、シングルサインオンでは復元できない（W3-09 P1-W309-1 / P3-6）。
        if (window.Swal && typeof Swal.fire === 'function') {
            Swal.fire({
                title: SES.i18n.t('pwa.update.title', '更新があります'),
                text: SES.i18n.t('pwa.update.text',
                    '最新の画面を読み込みます。未送信の下書きは端末に残りますが、読み込み直すとロック中になり、シングルサインオンでログインしている場合は復元できません。送信が終わってから更新してください。'),
                icon: 'info',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('pwa.update.confirmButton', '更新する'),
                cancelButtonText: SES.i18n.t('pwa.update.laterButton', '後で')
            }).then(function(result) {
                if (result.isConfirmed) apply();
                else self.updatePrompted = false;
            });
        } else if (window.confirm(SES.i18n.t('pwa.update.confirmPlain',
                '最新の画面を読み込みますか？未送信の下書きがある場合は、送信が終わってから更新してください。'))) {
            apply();
        } else {
            self.updatePrompted = false;
        }
    },

    clearUserScope: function() {
        const self = this;
        const pwa = (window.SES && window.SES.pwaQueue) || (typeof SES !== 'undefined' && SES.pwaQueue);
        if (pwa && typeof pwa.reset === 'function') pwa.reset();
        try { localStorage.removeItem('ses_pwa_user_scope'); } catch (_) {}
        const clearQueuePromise = (pwa && typeof pwa.clear === 'function')
            ? pwa.clear().catch(function() {})
            : Promise.resolve();
        const deleteDatabase = clearQueuePromise.then(function() {
            return new Promise(function(resolve) {
                if (!window.indexedDB) { resolve(); return; }
                const request = indexedDB.deleteDatabase(self.databaseName);
                request.onsuccess = request.onerror = request.onblocked = function() { resolve(); };
            });
        });
        const timeout = new Promise(function(resolve) { setTimeout(resolve, 1000); });
        if ('serviceWorker' in navigator && navigator.serviceWorker.controller) {
            try { navigator.serviceWorker.controller.postMessage({ type: 'CLEAR_USER_SCOPE' }); } catch (_) {}
        }
        return Promise.race([deleteDatabase, timeout]);
    },

    sessionExpired: function() {
        window.dispatchEvent(new CustomEvent('ses:session-expired'));
        // session expiryではqueueを削除しない。再認証後に同一user scopeを検証してから再開する。
    },

    /**
     * logoutで端末内の未送信・ロック中の下書きが削除される場合だけ、先に利用者の確認を取る（NF04 P1-N4-1 方案A）。
     * 件数はIndexedDBから数える（他tabの入力やsession期限切れで隔離された画面の下書きも含む。W3-09 P3-4）。
     * IndexedDBが1秒以内に応答しない場合は、この画面が把握している件数で判断する。
     * 下書きが無ければ確認せずに進める。確認できない環境（SweetAlert2無し）はwindow.confirmを使う。
     */
    confirmDraftLoss: function() {
        const pwa = (window.SES && window.SES.pwaQueue) || (typeof SES !== 'undefined' && SES.pwaQueue);
        const knownCount = function() {
            try {
                const summary = pwa && typeof pwa.draftLossSummary === 'function' ? pwa.draftLossSummary() : null;
                return summary ? (Number(summary.unsent) || 0) + (Number(summary.locked) || 0) : 0;
            } catch (_) { return 0; }
        };
        let counting;
        try {
            counting = pwa && typeof pwa.draftLossCount === 'function'
                ? Promise.resolve(pwa.draftLossCount()) : Promise.resolve(knownCount());
        } catch (_) {
            counting = Promise.resolve(null);
        }
        const timeout = new Promise(function(resolve) { setTimeout(function() { resolve(null); }, 1000); });
        return Promise.race([counting.catch(function() { return null; }), timeout]).then(function(counted) {
            const countKnown = counted !== null && counted !== undefined && Number.isFinite(Number(counted));
            const count = countKnown ? Number(counted) : knownCount();
            // 件数を確かめられず（IndexedDBが応答しない等）、画面も件数を把握していないときは、件数なしで確認する（R2-P3-6）。
            const unknown = !countKnown && !count && !!pwa;
            if (!count && !unknown) return true;
            const message = unknown
                ? SES.i18n.t('pwa.logout.draftLossConfirmUnknown',
                    'この端末の下書きの件数を確認できませんでした。未送信またはロック中の下書きがある場合、ログアウトすると端末から削除され、復元できません。ログアウトしますか？')
                : SES.i18n.t('pwa.logout.draftLossConfirm', count,
                    'この端末に未送信またはロック中の下書きが {0} 件あります。ログアウトすると端末から削除され、復元できません。ログアウトしますか？');
            if (window.Swal && typeof Swal.fire === 'function') {
                try {
                    return Swal.fire({
                        title: SES.i18n.t('pwa.logout.draftLossTitle', '未送信の下書きがあります'),
                        text: message,
                        icon: 'warning',
                        showCancelButton: true,
                        confirmButtonText: SES.i18n.t('pwa.logout.confirmButton', 'ログアウトする'),
                        cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
                    }).then(function(result) { return !!(result && result.isConfirmed); },
                        function() { return window.confirm(message); });
                } catch (_) { /* 下のwindow.confirmで確認する */ }
            }
            return window.confirm(message);
        });
    },

    bindLogout: function() {
        const self = this;
        document.querySelectorAll('form[action="/logout"]').forEach(function(form) {
            if (form.dataset.sesPwaBound === 'true') return;
            form.dataset.sesPwaBound = 'true';
            form.addEventListener('submit', function(event) {
                event.preventDefault();
                // 取消した場合はlogoutせず、下書きも削除しない。
                self.confirmDraftLoss().then(function(proceed) {
                    if (!proceed) return;
                    self.clearUserScope().finally(function() {
                        HTMLFormElement.prototype.submit.call(form);
                    });
                });
            });
        });
    }
};

// ================== 初期化処理 ==================
document.addEventListener('DOMContentLoaded', function() {
    // 1. サイドバー初期化（モバイルトグル等）
    SES.sidebar.init();

    // 本人ポータル（/my 配下）の要員未紐付け案内（#1192）
    SES.myNotLinked.checkPage();
    
    // 3. 通知の初期化
    SES.notification.load();
    
    // テーマ設定の初期化
    SES.theme.init();
    
    // 4. サジェストの初期化
    SES.autocomplete.init();

    // 5. 絞り込みパネルの折りたたみ（スマホのみ有効。CSS側で制御）
    SES.filterPanel.init();

    // 6. 一覧表の横スクロールの手掛かり（影・矢印はスクロール可能時のみ）
    SES.tableScrollHint.init();
    SES.tableText.init();
    SES.toastLift.init();

    // 7. 離れた位置に開く折りたたみ欄を開いたら見える位置へスクロール（#936）
    SES.collapsePanel.init();

    
    // 5. ツールチップの初期化 (Bootstrap)
    const tooltipTriggerList = document.querySelectorAll('[data-bs-toggle="tooltip"]');
    [...tooltipTriggerList].map(tooltipTriggerEl => new bootstrap.Tooltip(tooltipTriggerEl));
    
    // 4. 動的ページタイトル設定 (Header Breadcrumb)
    const pageTitleHeader = document.querySelector('.page-title-header');
    if (pageTitleHeader) {
        const titleText = document.title.split(' | ')[0]
            .replace(/\s*-\s*(SES Manager Pro|SES管理プロ)\s*$/, '')
            .trim(); // <title>から重複アプリ名を除いて取得
        if (titleText) {
            pageTitleHeader.textContent = titleText;
        }
    }

    // モーダルを閉じた後に起点ボタンへ戻し、キーボード/スクリーンリーダーの位置を失わせない。
    document.addEventListener('show.bs.modal', function(event) {
        event.target._sesReturnFocus = document.activeElement;
    });
    document.addEventListener('hidden.bs.modal', function(event) {
        const target = event.target._sesReturnFocus;
        if (target && document.contains(target) && typeof target.focus === 'function') target.focus();
    });

    // ネイティブvalidationは最初のinvalid controlをスクロールして明示的にfocusする。
    document.addEventListener('invalid', function(event) {
        if (event.target && typeof event.target.focus === 'function') {
            event.target.scrollIntoView({ block: 'center', behavior: 'smooth' });
            event.target.focus({ preventScroll: true });
        }
    }, true);

    SES.pwa.init();
});



// ================== CSRF (Cookie → ヘッダー) ==================
// CookieCsrfTokenRepository が発行する XSRF-TOKEN Cookie を読み、
// 更新系リクエストで X-XSRF-TOKEN ヘッダーへ複製する。
SES.csrf = {
    token: function() {
        const m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
        return m ? decodeURIComponent(m[1]) : null;
    },
    header: function() {
        const t = this.token();
        return t ? { 'X-XSRF-TOKEN': t } : {};
    }
};

// ================== jQuery グローバルAjaxハンドラー ==================
// セッション切れ・未認証時に自動でログインページへリダイレクトする
$(function() {
    // 管理の変更の直前の確認（ENT-AUTH-F1 裁定7）: jQuery の要求が 403 STEP_UP_REQUIRED を受けたら、共通の modal で認証アプリの6桁を
    // 確かめ、もう一度操作するよう案内する（画面ごとの成功の処理を持つ要求は、ここで勝手にやり直さない）
    $(document).ajaxError(function(event, xhr) {
        if (xhr && xhr.status === 403 && xhr.getResponseHeader('X-SES-Error-Code') === 'STEP_UP_REQUIRED' && SES.stepUp) {
            SES.stepUp.confirm().then(function(confirmed) {
                var form = document.getElementById('step-up-form');
                if (confirmed && form && form.dataset.msgRetry) {
                    SES.toast.success(form.dataset.msgRetry);
                }
            });
        }
    });

    $.ajaxSetup({
        beforeSend: function(xhr, settings) {
            // GET/HEAD/OPTIONS 以外にCSRFヘッダーを付与
            const method = (settings.type || settings.method || 'GET').toUpperCase();
            if (!/^(GET|HEAD|OPTIONS|TRACE)$/.test(method)) {
                const token = SES.csrf.token();
                if (token) {
                    xhr.setRequestHeader('X-XSRF-TOKEN', token);
                }
            }
        },
        complete: function(xhr, status) {
            // レスポンスが JSON ではなく HTML (ログインページ) だった場合
            // → セッション切れの可能性が高い
            const contentType = xhr.getResponseHeader('Content-Type') || '';
            if (xhr.status === 200 && contentType.indexOf('text/html') !== -1) {
                // APIエンドポイントへのリクエストがHTMLを返した = ログインへリダイレクトされた
                // ※ /api/ を含むリクエストに限定してセッション切れを判定する
                //   (OR条件の第2項は「/loginを含まないURL全般」を誤判定するため削除)
                const url = this.url || '';
                if (url.indexOf('/api/') !== -1) {
                    Toast.error(SES.i18n.t('error.sessionExpiredRelogin'));
                    if (SES.pwa) SES.pwa.sessionExpired();
                    setTimeout(function() {
                        window.location.href = '/login';
                    }, 1500);
                }
            }
            // 401 Unauthorized
            if (xhr.status === 401) {
                Toast.error(SES.i18n.t('error.sessionExpiredRelogin'));
                if (SES.pwa) SES.pwa.sessionExpired();
                setTimeout(function() {
                    window.location.href = '/login';
                }, 1500);
                return;
            }
            // API errors use the same JSON envelope as successful responses.
            // Surface the server message even when a module did not provide an
            // error callback (for example, a failed modal submit).
            // ただし画面側の error/.fail が直前にエラートーストを出した場合は重ねない（#177）。
            // 画面が通知しなければここで出すので、エラーが0回になる画面は作らない。
            if (xhr.status >= 400 && xhr.status !== 401 && (this.url || '').indexOf('/api/') !== -1) {
                let message = null;
                try {
                    const payload = xhr.responseJSON || JSON.parse(xhr.responseText || '{}');
                    message = payload && payload.message;
                    const isScopeViolation = xhr.getResponseHeader('X-SES-Error-Code') === 'BREAK_GLASS_SCOPE_VIOLATION' ||
                        (payload && (payload.data === 'BREAK_GLASS_SCOPE_VIOLATION' || payload.message === 'error.breakGlass.scopeViolation' || payload.message === 'break-glass scope違反です'));
                    if (isScopeViolation) {
                        // break-glass scope違反の受動API要求は画面を描画継続するためToastを抑止する
                        return;
                    }
                    if (xhr.status === 409 && payload && payload.data && payload.data.confirmationRequired === true) {
                        // 確認を求める応答（LegalEntityConfirmation）。画面が確認の dialog を出すので、失敗のToastを重ねない
                        return;
                    }
                    if (this.sesErrorHandledByScreen === true) {
                        // 画面が dialog の中に理由を示す要求（#383）。入力を残したまま示すので、失敗のToastを重ねない
                        return;
                    }
                    const continuationCode = xhr.getResponseHeader('X-SES-Error-Code') ||
                        (payload && typeof payload.data === 'string' ? payload.data : null);
                    if (continuationCode === 'OPERATION_REASON_REQUIRED' || continuationCode === 'STEP_UP_REQUIRED') {
                        // 理由の入力・直前の確認を求める応答（#388）。正常な流れの続きを画面が dialog で求めるので、
                        // 先に失敗したように見えるToastを出さない（理由の必須の検査は server 側で維持される）
                        return;
                    }
                } catch (e) { /* non-JSON error pages are handled by CustomErrorController */ }
                const fallback = {
                    400: SES.i18n.t('error.httpFallback.400'),
                    403: SES.i18n.t('error.http.403'),
                    404: SES.i18n.t('error.httpFallback.404'),
                    409: SES.i18n.t('error.httpFallback.409'),
                    500: SES.i18n.t('error.server')
                }[xhr.status] || SES.i18n.t('error.processFailed');
                // 抑止は「直前に画面側が出した文言と一致する」ときだけにする。
                // 別要求のエラートースト直後でも、この要求のエラーは表示する（#247）。
                const errorMessage = message || fallback;
                if (Date.now() - (SES.toast._lastErrorAt || 0) < 500
                        && SES.toast._lastErrorMessage === errorMessage) return;
                Toast.error(errorMessage);
            }
        }
    });
});

// ================== 横断検索 (Global Search / Command Palette) ==================
SES.globalSearch = {
    timer: null,
    init: function() {
        const $input = $('#global-search-input');
        const $results = $('#global-search-results');
        if (!$input.length || !$('#global-search-btn').length) return;

        $(document).on('keydown', function(e) {
            if ((e.ctrlKey || e.metaKey) && e.key === 'k') {
                e.preventDefault();
                $('#globalSearchModal').modal('show');
            }
        });

        $('#globalSearchModal').on('shown.bs.modal', function() {
            $input.focus().select();
        });

        $input.on('input', function() {
            const query = $(this).val().trim();
            clearTimeout(SES.globalSearch.timer);
            SES.globalSearch.requestId = (SES.globalSearch.requestId || 0) + 1;
            if (query.length < 2) {
                $results.html('<div class="text-center text-muted py-5"><i class="bi bi-search fs-1 mb-2 d-block opacity-50"></i>' + SES.escapeHtml(SES.i18n.t('header.globalSearch.hint')) + '</div>');
                return;
            }
            SES.globalSearch.timer = setTimeout(function() {
                SES.globalSearch.execute(query, SES.globalSearch.requestId);
            }, 300);
        });
    },
    requestId: 0,
    execute: function(query, requestId) {
        const $results = $('#global-search-results');
        $results.html('<div class="text-center text-muted py-5"><div class="spinner-border spinner-border-sm me-2" role="status"></div>' + SES.escapeHtml(SES.i18n.t('header.globalSearch.searching')) + '</div>');
        $.ajax({
            url: '/api/search',
            type: 'GET',
            data: { q: query },
            success: function(res) {
                // 入力中に後続のリクエストが発行されていたら、古い応答は破棄して結果の逆転を防ぐ
                if (requestId !== SES.globalSearch.requestId) return;
                if (res.code === 200) {
                    SES.globalSearch.renderResults(res.data);
                } else {
                    $results.html('<div class="text-center text-danger py-4">' + SES.escapeHtml(res.message || SES.i18n.t('header.globalSearch.error')) + '</div>');
                }
            },
            error: function() {
                if (requestId !== SES.globalSearch.requestId) return;
                $results.html('<div class="text-center text-danger py-4">' + SES.escapeHtml(SES.i18n.t('header.globalSearch.error')) + '</div>');
            }
        });
    },
    renderResults: function(dataMap) {
        const $results = $('#global-search-results');
        let html = '';
        let totalCount = 0;

        const typeLabels = {
            'ENGINEER': { label: SES.i18n.t('search.type.engineer'), icon: 'bi-person', color: 'text-primary' },
            'CUSTOMER': { label: SES.i18n.t('search.type.customer'), icon: 'bi-building', color: 'text-info' },
            'PROJECT': { label: SES.i18n.t('search.type.project'), icon: 'bi-briefcase', color: 'text-success' },
            'CONTRACT': { label: SES.i18n.t('search.type.contract'), icon: 'bi-file-earmark-text', color: 'text-warning' },
            'INVOICE': { label: SES.i18n.t('search.type.invoice'), icon: 'bi-receipt', color: 'text-danger' },
            'PROPOSAL': { label: SES.i18n.t('search.type.proposal'), icon: 'bi-kanban', color: 'text-purple' },
            'QUOTATION': { label: SES.i18n.t('search.type.quotation'), icon: 'bi-calculator', color: 'text-cyan' },
            'BP_COMPANY': { label: SES.i18n.t('search.type.bpCompany'), icon: 'bi-people', color: 'text-secondary' }
        };

        for (const typeKey in dataMap) {
            const list = dataMap[typeKey];
            if (!list || list.length === 0) continue;
            totalCount += list.length;
            const meta = typeLabels[typeKey] || { label: typeKey, icon: 'bi-tag', color: 'text-light' };

            html += '<div class="mb-3"><h6 class="text-muted border-bottom border-dark pb-1 mb-2 small"><i class="bi ' + meta.icon + ' me-1 ' + meta.color + '"></i>' + SES.escapeHtml(meta.label) + ' (' + list.length + ')</h6>';
            html += '<div class="list-group list-group-flush bg-transparent">';
            list.forEach(function(item) {
                html += '<a href="' + SES.escapeHtml(item.url || '#') + '" class="list-group-item list-group-item-action bg-dark text-white border-secondary rounded mb-1 py-2 px-3 hover-bg-secondary">';
                html += '<div class="d-flex w-100 justify-content-between align-items-center">';
                html += '<div><span class="fw-bold me-2">' + SES.escapeHtml(item.title || '') + '</span>';
                if (item.subtitle) {
                    html += '<span class="text-muted small ms-1">' + SES.escapeHtml(item.subtitle) + '</span>';
                }
                html += '</div>';
                if (item.status) {
                    html += '<span class="badge bg-secondary text-light">' + SES.escapeHtml(SES.searchStatusLabel(typeKey, item.status)) + '</span>';
                }
                html += '</div></a>';
            });
            html += '</div></div>';
        }

        if (totalCount === 0) {
            html = '<div class="text-center text-muted py-5"><i class="bi bi-emoji-neutral fs-2 mb-2 d-block opacity-50"></i>' + SES.escapeHtml(SES.i18n.t('common.noMatchingData')) + '</div>';
        }
        $results.html(html);
    }
};

window.SES = SES;
window.Toast = SES.toast;

$(function() {
    SES.globalSearch.init();
});
