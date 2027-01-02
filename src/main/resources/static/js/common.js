/**
 * ========================================
 * SES Manager Pro - 共通JavaScriptユーティリティ
 * ========================================
 */

const SES = {
    
    /**
     * 保存などの送信を1回に絞る（二度押し対策。#1121）。
     * 同じkeyの送信が終わるまで次を送らない。成功後は画面が閉じるまでの間の
     * 押し直しも拾わないよう、少し置いてから受け付ける。失敗したらすぐ押し直せる。
     */
    once: function(key, send) {
        const running = SES._onceRunning || (SES._onceRunning = {});
        if (running[key]) return null;
        running[key] = true;
        const release = () => { delete running[key]; };
        let request;
        try {
            request = send();
        } catch (e) {
            release();
            throw e;
        }
        request.then(() => setTimeout(release, 600), release);
        return request;
    },

    /**
     * 例外を利用者向け文言にする（#1673）。fetchの失敗（TypeError: Failed to fetch）や
     * 非JSON応答の解析失敗（SyntaxError）の生の英語を画面に出さない。
     * サーバーの文言（文字列・Error.message）は画面の言語で返るためそのまま使う。
     * networkMessageを渡すと通信失敗時にその文言を使う（未送信の案内等）。
     */
    errorText: function(error, fallback, networkMessage) {
        if (typeof error === 'string' && error) return error;
        if (error && (error.networkError || error.name === 'TypeError'
                || error.name === 'SyntaxError')) {
            return networkMessage || SES.i18n.t('error.networkCheck');
        }
        if (error && error.message) return error.message;
        return fallback || SES.i18n.t('error.processFailed');
    },

    /**
     * 匿名のスキルシートを出す前に、自由文の確認を促す（#1273）。電話番号とメールアドレスは
     * サーバーで伏せるが、学校名などの手がかりは機械では判断できない。
     */
    confirmAnonymizedFreeText: function(anonymize, proceed) {
        if (!anonymize) {
            proceed();
            return;
        }
        Swal.fire({
            title: SES.i18n.t('skillsheet.anonymize.checkTitle'),
            text: SES.i18n.t('skillsheet.anonymize.checkText'),
            icon: 'warning',
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('skillsheet.anonymize.export'),
            cancelButtonText: SES.i18n.t('common.btn.cancel')
        }).then(result => {
            if (result.isConfirmed) proceed();
        });
    },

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
            // 社内の利用者（営業・HR・マネージャー）は画面側で用意する（#1757）
            if (document.querySelector && document.querySelector('[data-staff-self]')) return;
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
                    const sessionError = new Error(SES.i18n.t('error.sessionExpiredRelogin'));
                    sessionError.status = 401;
                    throw sessionError;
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
                    const unauthorized = new Error(SES.i18n.t('error.sessionExpiredRelogin'));
                    unauthorized.status = 401;
                    throw unauthorized;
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
                        const forbidden = new Error(serverMessage || SES.i18n.t('error.http.403'));
                        forbidden.status = 403;
                        forbidden.serverMessage = serverMessage;
                        throw forbidden;
                    }
                    SES.toast.error(SES.i18n.t('error.http.403'));
                    const forbiddenError = new Error(SES.i18n.t('error.http.403'));
                    forbiddenError.status = 403;
                    forbiddenError.serverMessage = serverMessage;
                    throw forbiddenError;
                }
                if (response.status >= 500) {
                    // 設定漏れなど、利用者が直せる理由をサーバーが返す 503 はその文言を出す（#1824）。
                    // サーバー側で伏せ字にした安全な文言だけが入る。本文がJSONでない時は共通の文言。
                    let reason = null;
                    if (response.status === 503) {
                        try {
                            const errBody = await response.json();
                            if (errBody && errBody.code === 503 && errBody.message) reason = errBody.message;
                        } catch (_) { /* gatewayのHTMLなどは共通の文言で扱う */ }
                    }
                    const serverText = reason || SES.i18n.t('error.server');
                    SES.toast.error(serverText);
                    const serverError = new Error(serverText);
                    serverError.status = response.status;
                    throw serverError;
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
                if (error && error.name === 'TypeError') {
                    SES.toast.error(SES.i18n.t('error.networkCheck'));
                    const networkError = new Error(SES.i18n.t('error.networkCheck'));
                    networkError.networkError = true;
                    networkError.cause = error;
                    throw networkError;
                }
                if (error && error.name === 'SyntaxError') {
                    SES.toast.error(SES.i18n.t('error.server'));
                    const parseError = new Error(SES.i18n.t('error.server'));
                    parseError.cause = error;
                    throw parseError;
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
        /** 退勤が出勤より前の時刻か（勤怠の計算では翌日の退勤として扱う）。 */
        isNextDayClockOut: function(clockIn, clockOut) {
            return !!clockIn && !!clockOut && String(clockOut).slice(0, 5) < String(clockIn).slice(0, 5);
        },

        /** 退勤時刻の表示。翌日の退勤なら「翌日 05:00」のように示す（#1275）。 */
        clockOutLabel: function(clockIn, clockOut) {
            if (!clockOut) return '';
            return SES.util.isNextDayClockOut(clockIn, clockOut)
                ? SES.i18n.t('attendance.nextDayTime', [clockOut], '翌日 {0}') : String(clockOut);
        },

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
            // 法人・所属の設定が足りない間は、登録の窓を開かずに理由を伝える（#1589）。
            const setupMessage = window.SES && window.SES.legalEntityNotice
                ? window.SES.legalEntityNotice.message() : null;
            if (setupMessage) {
                Toast.error(setupMessage);
                return false;
            }
            return true;
        },

        /**
         * 確認ダイアログ（#1745）。ブラウザ標準の window.confirm ではなく SweetAlert2 で
         * テーマ・ボタン文言を全画面でそろえる。SweetAlert2 が読めていない画面だけ
         * window.confirm に落とす（確認自体は省略しない）。
         * options: { title, confirmButtonText, confirmButtonColor, icon }
         */
        confirm: function(message, onConfirm, options) {
            const opts = options || {};
            if (window.Swal && typeof Swal.fire === 'function') {
                const theme = (SES.swal && typeof SES.swal.themeConfig === 'function')
                    ? SES.swal.themeConfig() : {};
                const config = Object.assign({}, theme, {
                    title: opts.title,
                    text: message,
                    icon: opts.icon || 'warning',
                    showCancelButton: true,
                    confirmButtonText: opts.confirmButtonText
                        || SES.i18n.t('common.btn.confirm', '確定する'),
                    confirmButtonColor: opts.confirmButtonColor || theme.confirmButtonColor,
                    cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル')
                });
                if (!config.title) delete config.title;
                if (!config.confirmButtonColor) delete config.confirmButtonColor;
                Swal.fire(config).then(function(result) {
                    if (result && result.isConfirmed && typeof onConfirm === 'function') onConfirm();
                });
            } else if (window.confirm(message)) {
                if (typeof onConfirm === 'function') onConfirm();
            }
        },

        /**
         * 1行入力の確認ダイアログ（#1745）。window.prompt の置き換えで、
         * 入力値（未入力・取消時は呼ばない）を onSubmit へ渡す。
         */
        prompt: function(message, onSubmit, options) {
            const opts = options || {};
            if (window.Swal && typeof Swal.fire === 'function') {
                const theme = (SES.swal && typeof SES.swal.themeConfig === 'function')
                    ? SES.swal.themeConfig() : {};
                Swal.fire(Object.assign({}, theme, {
                    title: opts.title || message,
                    text: opts.title ? message : undefined,
                    input: 'text',
                    inputPlaceholder: opts.inputPlaceholder,
                    showCancelButton: true,
                    confirmButtonText: opts.confirmButtonText
                        || SES.i18n.t('common.btn.confirm', '確定する'),
                    cancelButtonText: SES.i18n.t('common.cancel', 'キャンセル'),
                    inputValidator: function(value) {
                        return value && value.trim() ? null : message;
                    }
                })).then(function(result) {
                    if (result && result.isConfirmed && typeof onSubmit === 'function') {
                        onSubmit(result.value);
                    }
                });
            } else {
                const value = window.prompt(message);
                if (value && value.trim() && typeof onSubmit === 'function') onSubmit(value);
            }
        }
    },
    
    /**
     * アクセシビリティ補完 (#1233)
     *
     * テンプレート側で名前を付けた欄が正で、ここは JS が動的に生成する
     * 行・モーダル・SweetAlert2 の入力欄やアイコンだけのボタンへの安全網。
     * 近くのラベル・表の見出し・プレースホルダーから読み上げ名を補い、
     * 横スクロール領域はキーボードで辿れるようにする。見た目と挙動は変えない。
     */
    a11y: {
        // アイコンだけのボタンの名前。既存キーを優先し、無いものだけ a11y.* を使う
        ICON_LABELS: {
            'bi-trash': ['common.delete', '削除'],
            'bi-trash3': ['common.delete', '削除'],
            'bi-pencil': ['common.edit', '編集'],
            'bi-pencil-square': ['common.edit', '編集'],
            'bi-eye': ['common.detail', '詳細'],
            'bi-eye-slash': ['common.detail', '詳細'],
            'bi-x-lg': ['common.close', '閉じる'],
            'bi-x': ['common.close', '閉じる'],
            'bi-plus-lg': ['a11y.add', '追加'],
            'bi-plus-circle': ['a11y.add', '追加'],
            'bi-search': ['common.search', '検索'],
            'bi-arrow-left': ['common.back', '戻る'],
            'bi-three-dots': ['common.actions', '操作'],
            'bi-three-dots-vertical': ['common.actions', '操作'],
            'bi-download': ['common.download', 'ダウンロード'],
            'bi-upload': ['common.upload', 'アップロード'],
            'bi-send': ['a11y.send', '送信'],
            'bi-send-fill': ['a11y.send', '送信'],
            'bi-envelope': ['js.kanban.mail_send', '提案メール送信'],
            'bi-check-lg': ['common.save', '保存'],
            'bi-chevron-left': ['common.page.prev', '前へ'],
            'bi-chevron-right': ['common.page.next', '次へ']
        },
        init: function() {
            const run = () => this.enhance(document);
            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', run);
            } else {
                run();
            }
            // 動的生成（行・モーダル・Swal）を拾う。属性変更は監視しないので
            // 自分が付けた aria-label / tabindex で再帰しない
            let timer = null;
            const schedule = () => {
                clearTimeout(timer);
                timer = setTimeout(run, 150);
            };
            new MutationObserver(schedule)
                .observe(document.body, { childList: true, subtree: true });
            // 幅が変わるとスクロール要否も変わる
            window.addEventListener('resize', schedule);
        },
        text: function(el) {
            return el ? (el.textContent || '').replace(/\s+/g, ' ').trim() : '';
        },
        hasName: function(el) {
            return !!((el.getAttribute('aria-label') || '').trim()
                || (el.getAttribute('aria-labelledby') || '').trim()
                || (el.getAttribute('title') || '').trim());
        },
        enhance: function(root) {
            root.querySelectorAll('input, select, textarea').forEach(el => this.nameControl(el));
            root.querySelectorAll('button, a[href]').forEach(el => this.nameButton(el));
            root.querySelectorAll('[role="progressbar"]').forEach(el => this.nameProgress(el));
            root.querySelectorAll('.table-responsive, .table-scroll, .heatmap-scroll,'
                + ' .compare-scroll, .crm-kanban, [style*="overflow-x"], [style*="overflow: auto"],'
                + ' [style*="overflow:auto"]').forEach(el => this.focusableScroll(el));
        },
        nameControl: function(el) {
            if (el.dataset.a11yChecked) return;
            el.dataset.a11yChecked = '1';
            const type = (el.getAttribute('type') || '').toLowerCase();
            if (type === 'hidden') return;
            if (this.hasName(el)) return;
            if (el.labels && el.labels.length) return;
            if (['submit', 'reset', 'button', 'image'].includes(type)
                    && ((el.value || '').trim() || (el.getAttribute('alt') || '').trim())) return;
            const name = this.deriveControlName(el, type);
            if (name) el.setAttribute('aria-label', name);
        },
        deriveControlName: function(el, type) {
            // 表のセル内: 同じセルのラベル > 列見出し（+ 行の先頭セル）
            const cell = el.closest('td, th');
            if (cell) {
                const cellLabel = this.precedingLabel(el, cell);
                if (cellLabel) return cellLabel;
                const header = this.columnHeader(el, cell);
                if (header) {
                    const rowHead = this.rowHeadText(el, cell);
                    return rowHead && rowHead !== header ? header + '：' + rowHead : header;
                }
            }
            // 同じ欄ブロック内の直前ラベル（モーダル・絞り込み欄の通常形）
            const block = el.closest('.mb-3, .col, [class*="col-"], .form-group, fieldset, .input-group');
            if (block) {
                const label = this.precedingLabel(el, block);
                if (label) return label;
                const addon = block.querySelector('.input-group-text');
                if (addon && this.text(addon)) return this.text(addon);
            }
            // SweetAlert2 の入力欄はダイアログ題名が名前になる
            const swal = el.closest('.swal2-container');
            if (swal) {
                const title = this.text(swal.querySelector('.swal2-title'));
                if (title) return title;
            }
            const placeholder = (el.getAttribute('placeholder') || '').trim();
            if (placeholder && !/^[\d.,:：\-/ ]+$/.test(placeholder)
                    && !/^(yyyy|HH:mm)/.test(placeholder)) return placeholder;
            if (el.tagName === 'SELECT' && el.options && el.options.length
                    && el.options[0].value === '' && this.text(el.options[0])) {
                return this.text(el.options[0]);
            }
            // 最後の手段は種別名（英語の id を読み上げさせない）
            if (el.tagName === 'SELECT') return SES.i18n.t('a11y.select', '選択');
            if (el.tagName === 'TEXTAREA') return SES.i18n.t('a11y.textarea', 'テキスト入力');
            if (type === 'file') return SES.i18n.t('a11y.fileSelect', 'ファイルを選択');
            if (type === 'checkbox' || type === 'radio') return SES.i18n.t('a11y.select', '選択');
            return SES.i18n.t('a11y.input', '入力欄');
        },
        precedingLabel: function(el, scope) {
            let found = null;
            scope.querySelectorAll('label, .form-label, legend').forEach(label => {
                if (label.contains(el)) return;
                // el より前にあるものだけ（DOCUMENT_POSITION_FOLLOWING = el が後）
                if (label.compareDocumentPosition(el) & Node.DOCUMENT_POSITION_FOLLOWING) {
                    const t = this.text(label).replace(/[\s*＊]+$/, '');
                    if (t) found = t;
                }
            });
            return found;
        },
        columnHeader: function(el, cell) {
            const row = cell.parentElement;
            const table = el.closest('table');
            if (!row || !table) return null;
            const index = Array.prototype.indexOf.call(row.children, cell);
            const headRow = table.querySelector('thead tr');
            if (!headRow || !headRow.children[index]) return null;
            return this.text(headRow.children[index]) || null;
        },
        rowHeadText: function(el, cell) {
            const row = cell.parentElement;
            if (!row) return null;
            for (const c of row.children) {
                if (c === cell) continue;
                // 入力欄やボタンだけのセルは行の見出しではない（「単価：削除」のような読み上げになる）。
                if (c.querySelector('button, input, select, textarea')) continue;
                const t = this.text(c);
                if (t && t.length <= 40) return t;
            }
            return null;
        },
        nameButton: function(el) {
            if (el.dataset.a11yChecked) return;
            // 自身が d-none のものは後から文言が入る場合がある（原本ファイル名リンク等）。
            // 先に汎用名を付けるとその文言が読み上げられなくなるので、表示後に判定する
            if (el.classList.contains('d-none')) return;
            el.dataset.a11yChecked = '1';
            if ((el.getAttribute('aria-label') || '').trim()
                    || (el.getAttribute('aria-labelledby') || '').trim()) return;
            if (this.text(el)) return;
            const img = el.querySelector('img[alt]');
            if (img && (img.getAttribute('alt') || '').trim()) return;
            const title = (el.getAttribute('title') || '').trim();
            if (title) {
                el.setAttribute('aria-label', title);
                return;
            }
            let name = null;
            if (el.classList.contains('btn-close')) {
                name = SES.i18n.t('common.close', '閉じる');
            } else {
                const icon = el.querySelector('i, span');
                const classes = icon ? Array.from(icon.classList) : [];
                for (const cls of classes) {
                    const entry = this.ICON_LABELS[cls];
                    if (entry) {
                        name = SES.i18n.t(entry[0], entry[1]);
                        break;
                    }
                }
            }
            if (!name) name = SES.i18n.t('a11y.action', '操作');
            // 表の行ボタンは対象が分かるよう先頭セルの文言を添える
            const cell = el.closest('td, th');
            if (cell) {
                const rowHead = this.rowHeadText(el, cell);
                if (rowHead) name = name + '：' + rowHead;
            }
            el.setAttribute('aria-label', name);
        },
        nameProgress: function(el) {
            if (!el.hasAttribute('aria-valuenow')) {
                const m = /width:\s*([\d.]+)%/.exec(el.getAttribute('style') || '');
                if (m) {
                    el.setAttribute('aria-valuemin', '0');
                    el.setAttribute('aria-valuemax', '100');
                    el.setAttribute('aria-valuenow', String(Math.round(parseFloat(m[1]))));
                }
            }
            if (this.hasName(el)) return;
            const card = el.closest('.card, td, .mb-3');
            const heading = card ? this.text(card.querySelector('h5, h6, .card-header, .fw-bold')) : '';
            el.setAttribute('aria-label', heading || SES.i18n.t('a11y.progress', '進捗'));
        },
        focusableScroll: function(el) {
            if (el.hasAttribute('tabindex')) return;
            const scrollable = el.scrollWidth > el.clientWidth + 1
                || el.scrollHeight > el.clientHeight + 1;
            if (!scrollable) return;
            // 中に辿れる要素がある領域はそれでキーボード到達できる
            if (el.querySelector('a[href], button, input, select, textarea,'
                    + ' [tabindex]:not([tabindex="-1"])')) return;
            el.setAttribute('tabindex', '0');
            el.setAttribute('data-a11y-scrollable', '1');
        }
    },

    /**
     * ページネーション (A7-22 / R7-04)
     */
    pagination: {
        /** 件数表示。0件は全画面で「全 0 件」にそろえる。 */
        infoText: function(total, start, end) {
            return total > 0
                ? SES.i18n.t('common.page.info', [total, start, end])
                : SES.i18n.t('common.page.totalZero', '全 0 件');
        },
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
            html += `<li class="page-item ${current <= 1 ? 'disabled' : ''}"><a class="page-link bg-dark text-secondary border-secondary hover-bg-secondary" href="#" data-page="${current - 1}" aria-label="${SES.escapeHtml(SES.i18n.t('common.page.prev', '前へ'))}"><i class="bi bi-chevron-left" aria-hidden="true"></i></a></li>`;
            
            const start = Math.max(1, current - 2);
            const end = Math.min(pages, start + 4);
            
            for (let i = start; i <= end; i++) {
                html += `<li class="page-item ${i === current ? 'active' : ''}"><a class="page-link ${i === current ? 'bg-primary border-primary text-white' : 'bg-dark text-secondary border-secondary hover-bg-secondary'}" href="#" data-page="${i}"${i === current ? ' aria-current="page"' : ''}>${i}</a></li>`;
            }
            
            html += `<li class="page-item ${current >= pages ? 'disabled' : ''}"><a class="page-link bg-dark text-secondary border-secondary hover-bg-secondary" href="#" data-page="${current + 1}" aria-label="${SES.escapeHtml(SES.i18n.t('common.page.next', '次へ'))}"><i class="bi bi-chevron-right" aria-hidden="true"></i></a></li>`;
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
                    return { value: obj.value == null ? '' : String(obj.value), label: obj.label || '', id: obj.id,
                        norm: self.normalize(obj.value), labelNorm: self.normalize(obj.label) };
                })
                .filter(function(item) { return item.value !== ''; });
        },

        /**
         * 完全一致 → 前方一致 → 部分一致 の順に並べて返す。照合は value のみ（ラベルは対象外）。
         * 値が番号・コードだけの欄（勘定科目コード・要員IDなど）は matchLabel を渡すと、名称でも部分一致で探せる。
         * 戻り値の先頭は必ず入力文字で始まる候補になる。
         *
         * 候補全件を走査するのは、完全一致（例:「東京」に対する 東京駅）が元データの後方にあっても
         * 先頭に出すため。1万件規模でも indexOf のみなので1キー入力あたりのコストは無視できる。
         */
        match: function(items, query, limit, matchLabel) {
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
                    const labelHit = matchLabel && (item.labelNorm !== undefined
                        ? item.labelNorm : this.normalize(item.label)).indexOf(q) !== -1;
                    if ((pos > 0 || labelHit) && partialHits.length < max) partialHits.push(item);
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
         * options: { items, limit, minChars, onSelect, matchLabel, separator }
         *   matchLabel: true なら名称（label）でも探せる
         *   separator: ',' などを渡すと、最後の区切りより後ろだけを照合・置き換える（複数入力の欄向け）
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

            /** 照合に使う文字列。複数入力の欄では、いま入力している最後の1件だけを見る。 */
            function currentQuery() {
                if (!opts.separator) return input.value.trim();
                return input.value.slice(input.value.lastIndexOf(opts.separator) + 1).trim();
            }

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
                const raw = currentQuery();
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
                const query = currentQuery();
                if (query.length < minChars) {
                    results = [];
                    close();
                    return;
                }
                // minChars: 0 の欄は、空のままでも候補の先頭から見せる（固定の選択肢の欄向け。#1827）
                results = query ? api.match(items, query, limit, opts.matchLabel === true) : items.slice(0, limit);
                activeIndex = -1;
                render();
            }

            function select(index) {
                const item = results[index];
                if (!item) return;
                suppress = true;
                const head = opts.separator
                    ? input.value.slice(0, input.value.lastIndexOf(opts.separator) + 1) : '';
                input.value = head + item.value;
                close();
                // 合成イベントは未保存判定（isTrusted）に見えないため、利用者の選択として明示する。
                if (SES.unsavedGuard) SES.unsavedGuard.markTouched(input);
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
                if (currentQuery().length >= minChars) refresh();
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

            let list;
            try {
                list = await SES.api.get('/api/notifications') || [];
                SES.notification.render(list);
            } catch (e) {
                SES.notification.renderError();
                return;
            }
            // 未読数の取得失敗で表示済みの一覧を消さない（#1232）
            try {
                const count = await SES.api.get('/api/notifications/unread-count');
                SES.notification.updateBadge(count || 0);
                // 一覧と件数は別々に取るため、間に届いた通知で「未読N件」と「通知はありません」が
                // 並ぶことがある。食い違った時は一覧を取り直し、それでも空なら再試行を案内する（#1778）。
                if (count > 0 && list.length === 0) {
                    const latest = await SES.api.get('/api/notifications').catch(() => []) || [];
                    if (latest.length) SES.notification.render(latest); else SES.notification.renderError();
                }
            } catch (e) { /* バッジは前回表示のまま */ }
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
            // トーストが消えても失敗と再試行が残るようにする（#1232）
            const container = document.getElementById('notification-list');
            if (!container) return;
            container.innerHTML = '<span class="dropdown-item-text text-danger small py-2">'
                + SES.escapeHtml(SES.i18n.t('notification.loadFailed')) + '</span>'
                + SES.listLoadError.buttonHtml();
            const button = container.querySelector('[data-ses-list-retry]');
            if (button) button._sesRetry = function() { SES.notification.load(); };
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
     * 一覧の絞り込み条件とページをURLに残す（#1238）。
     *
     * 詳細へ遷移してブラウザの「戻る」で戻っても、条件とページが消えないよう
     * form#searchForm の値を `f.<name|id>`、ページを `page` として
     * history.replaceState でURLへ同期し、初期表示で復元する。
     * プレフィックスを付けるのは、既存の導線用パラメータ（請求の customerId は
     * 生成モーダルの初期値であり一覧の絞り込みではない等）と衝突させないため。
     * 既存パラメータ（openId・taskId 等）は保持する。パスワード・hidden・
     * file・無効化された項目は対象外（権限で触れない条件をURLから適用しない）。
     */
    listState: {
        PREFIX: 'f.',
        _initial: null,
        _pendingSelects: [],
        _userDirty: null,
        _programmatic: false,

        page: function(search) {
            const params = new URLSearchParams(
                search !== undefined ? search : window.location.search);
            const page = parseInt(params.get('page'), 10);
            return Number.isFinite(page) && page > 1 ? page : 1;
        },

        controls: function(form) {
            if (!form || !form.querySelectorAll) return [];
            return Array.from(form.querySelectorAll('input, select, textarea')).filter(function(el) {
                if (el.disabled || !(el.name || el.id)) return false;
                return ['submit', 'button', 'reset', 'file', 'password', 'hidden', 'image']
                    .indexOf((el.type || '').toLowerCase()) === -1;
            });
        },

        keyOf: function(el) { return el.name || el.id; },

        /** 初期値（テンプレート既定）。空へ戻した操作を「未指定」と区別するために使う。 */
        defaultValues: function(el) {
            const type = (el.type || '').toLowerCase();
            if (type === 'checkbox' || type === 'radio') {
                return el.defaultChecked ? [this.checkValue(el)] : [];
            }
            if (el.tagName === 'SELECT' && el.options) {
                const selected = Array.from(el.options).filter(function(o) { return o.defaultSelected; });
                if (selected.length) return selected.map(function(o) { return o.value; });
                return el.options.length ? [el.options[0].value] : [''];
            }
            return [el.defaultValue !== undefined ? el.defaultValue : (el.value || '')];
        },

        checkValue: function(el) {
            return el.value && el.value !== 'on' ? el.value : 'true';
        },

        currentValues: function(el) {
            const type = (el.type || '').toLowerCase();
            if (type === 'checkbox' || type === 'radio') {
                return el.checked ? [this.checkValue(el)] : [];
            }
            if (el.tagName === 'SELECT' && el.multiple && el.selectedOptions) {
                return Array.from(el.selectedOptions).map(function(o) { return o.value; });
            }
            return [el.value == null ? '' : String(el.value)];
        },

        /** フォームの現在値を [key, value] の組で返す（空は既定が空でないときだけ明示する）。 */
        collect: function(form) {
            const self = this;
            const pairs = [];
            this.controls(form).forEach(function(el) {
                const key = self.keyOf(el);
                const values = self.currentValues(el);
                const initial = (self._initial && self._initial[key] !== undefined)
                    ? self._initial[key] : self.defaultValues(el);
                if (values.length === 0) {
                    // チェックを外した状態が既定と違う場合だけ空を明示する
                    if (initial.length > 0) pairs.push([key, '']);
                    return;
                }
                values.forEach(function(value) {
                    if (value !== '' || initial.some(function(v) { return v !== ''; })) {
                        pairs.push([key, value]);
                    }
                });
            });
            return pairs;
        },

        /** URLの f.* をフォームへ適用する。選択肢が未読込の select は後で再適用する。 */
        apply: function(form, search) {
            const self = this;
            const params = new URLSearchParams(
                search !== undefined ? search : window.location.search);
            this._pendingSelects = [];
            this.controls(form).forEach(function(el) {
                const key = self.keyOf(el);
                if (!params.has(self.PREFIX + key)) return;
                const values = params.getAll(self.PREFIX + key);
                const type = (el.type || '').toLowerCase();
                if (type === 'checkbox' || type === 'radio') {
                    el.checked = values.indexOf(self.checkValue(el)) !== -1
                        || values.indexOf('true') !== -1 || values.indexOf('1') !== -1;
                    return;
                }
                if (el.tagName === 'SELECT' && el.multiple && el.options) {
                    Array.from(el.options).forEach(function(o) {
                        o.selected = values.indexOf(o.value) !== -1;
                    });
                    return;
                }
                el.value = values[0];
                if (el.tagName === 'SELECT' && el.value !== values[0]) {
                    // 選択肢APIの読込前は値を保持できないため、読込後に再適用する
                    self._pendingSelects.push({ el: el, value: values[0] });
                }
            });
            return this._pendingSelects.length;
        },

        /** 既存パラメータを保持したまま f.* と page を差し替えたURLを組み立てる。 */
        buildUrl: function(pathname, search, hash, pairs, page) {
            const params = new URLSearchParams(search || '');
            Array.from(params.keys()).forEach(function(key) {
                if (key.indexOf('f.') === 0 || key === 'page') params.delete(key);
            });
            (pairs || []).forEach(function(pair) {
                params.append('f.' + pair[0], pair[1]);
            });
            if (page && page > 1) params.set('page', String(page));
            const query = params.toString();
            return pathname + (query ? '?' + query : '') + (hash || '');
        },

        sync: function(page) {
            const form = document.getElementById('searchForm');
            const pairs = form ? this.collect(form) : [];
            const url = this.buildUrl(window.location.pathname, window.location.search,
                window.location.hash, pairs, page);
            window.history.replaceState(null, '', url);
        },

        /** ページネーションのリンクからページ番号を読む（実リンクでなければ null）。 */
        pageOfLink: function(link) {
            if (!link || !link.getAttribute) return null;
            const dataPage = link.getAttribute('data-page');
            if (dataPage && /^\d+$/.test(dataPage)) return parseInt(dataPage, 10);
            const onclick = link.getAttribute('onclick') || '';
            const match = onclick.match(/\((\d+)\)/);
            if (match) return parseInt(match[1], 10);
            return null;
        },

        init: function() {
            if (this.initialized) return;
            this.initialized = true;
            const self = this;
            const form = document.getElementById('searchForm');
            this._userDirty = new Set();

            if (form) {
                this._initial = {};
                this.controls(form).forEach(function(el) {
                    self._initial[self.keyOf(el)] = self.defaultValues(el);
                });
                // 画面側の初期読込（DOMContentLoaded）より先に復元する。
                // common.js は画面モジュールより先に読み込まれるため、
                // このリスナーが先に実行される。
                this.apply(form);
                this.watchPendingSelects(form);

                form.addEventListener('submit', function() {
                    if (!self._programmatic) self.sync(1);
                });
                form.addEventListener('change', function(event) {
                    if (event.target) self._userDirty.add(event.target);
                    if (!self._programmatic) self.sync(self.page());
                });
                form.addEventListener('input', function(event) {
                    if (event.target) self._userDirty.add(event.target);
                });
                form.addEventListener('reset', function() {
                    setTimeout(function() { self.sync(1); }, 0);
                });
            }

            // ページ切替をURLへ残す（モーダル内のページングは対象外）
            document.addEventListener('click', function(event) {
                const link = event.target && event.target.closest
                    ? event.target.closest('.pagination a, .pagination button, [data-page]') : null;
                if (!link || link.closest('.modal')) return;
                const page = self.pageOfLink(link);
                if (page) self.sync(page);
            }, true);

            this.restorePage();
        },

        /** 選択肢の非同期読込で select の復元値が入るようになったら適用し直す。 */
        watchPendingSelects: function(form) {
            if (!this._pendingSelects.length || !window.MutationObserver) return;
            const self = this;
            let submitted = false;
            const observer = new MutationObserver(function() {
                let restored = false;
                self._pendingSelects = self._pendingSelects.filter(function(pending) {
                    if (self._userDirty && self._userDirty.has(pending.el)) return false;
                    const exists = pending.el.options && Array.from(pending.el.options)
                        .some(function(o) { return o.value === pending.value; });
                    if (!exists) return true;
                    pending.el.value = pending.value;
                    restored = true;
                    return false;
                });
                if (restored && !submitted) {
                    submitted = true;
                    // 初期読込は復元前の条件で走っているため、検索し直す。
                    // ページはURLの page を保ち、restorePage が続きを担う。
                    self._programmatic = true;
                    try {
                        form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
                    } finally {
                        self._programmatic = false;
                    }
                }
                if (!self._pendingSelects.length) observer.disconnect();
            });
            observer.observe(form, { childList: true, subtree: true });
            setTimeout(function() { observer.disconnect(); }, 10000);
        },

        /**
         * URLの page が2以上で、画面側が1ページ目から読む場合は、
         * 一覧描画後にそのページのリンクを1回だけ押して復元する。
         * 主要画面は初期ページに SES.listState.page() を使うため、
         * ここでは既に対象ページが表示されていれば何もしない。
         */
        restorePage: function() {
            const target = this.page();
            if (target <= 1 || !window.MutationObserver) return;
            const self = this;
            let done = false;
            let userInteracted = false;
            const markInteracted = function() { userInteracted = true; };
            document.addEventListener('pointerdown', markInteracted, { once: true });
            document.addEventListener('keydown', markInteracted, { once: true });

            const tryRestore = function() {
                if (done || userInteracted) return true;
                const links = Array.from(document.querySelectorAll(
                    '.pagination a, .pagination button, [data-page]'))
                    .filter(function(link) { return !link.closest('.modal'); });
                const current = links.find(function(link) {
                    const item = link.closest('.page-item');
                    return (item && item.classList.contains('active'))
                        || link.getAttribute('aria-current') === 'page';
                });
                if (current && self.pageOfLink(current) === target) return true;
                // 対象ページのリンクが無い（窓表示で範囲外等）場合は
                // 描画が終わるまで待ち、最終的には1ページ目のままにする
                const link = links.find(function(candidate) {
                    const item = candidate.closest('.page-item');
                    return self.pageOfLink(candidate) === target
                        && !(item && (item.classList.contains('disabled')
                            || item.classList.contains('active')))
                        && !candidate.classList.contains('disabled');
                });
                if (!link) return false;
                done = true;
                link.click();
                return true;
            };

            if (tryRestore()) return;
            const observer = new MutationObserver(function() {
                if (tryRestore()) observer.disconnect();
            });
            if (document.body) {
                observer.observe(document.body, { childList: true, subtree: true });
                setTimeout(function() { observer.disconnect(); }, 8000);
            }
        }
    },

    /** 0件の表に出す1行。空の表のままだと、0件なのか読み込めていないのか分からない。 */
    emptyRowHtml: function(colspan, message) {
        return '<tr data-ses-list-empty><td colspan="' + (colspan || 1) + '" class="text-center text-muted py-4">'
            + SES.escapeHtml(message || SES.i18n.t('common.noData', 'データがありません')) + '</td></tr>';
    },

    /**
     * 一覧の読み込み失敗を表の所に残す（#1232）。
     *
     * 失敗時のトーストは数秒で消えるため、「読み込み中...」のまま・空のまま・
     * 0件表示のままでは失敗だと分からない。GET /api/** の失敗を共通で拾い、
     * 並行する取得が終わっても残っている読み込み表示を
     * 「読み込めませんでした＋もう一度」へ差し替える。画面側が自前で
     * エラー表示した場合は読み込み表示が残っていないため触らない。
     * 再試行は画面を再読み込みする（条件は listState がURLに残している）。
     * 画面側で再取得できる場合は show(target, colspan, retryFn) を使う。
     */
    listLoadError: {
        _inFlight: 0,
        _pending: false,
        _timer: null,
        _waitedMs: 0,
        // 予約中の失敗がすべて「法人が未割当」か。別の失敗が混ざれば汎用文言へ戻す
        _reasonCode: null,

        /** 失敗の理由。直し方が分かるもの（法人の未割当・所属の未登録）だけを返し、それ以外は null。 */
        reasonOf: function(errorCode) {
            const keys = {
                LEGAL_ENTITY_NOT_ASSIGNED: 'error.legalEntity.notAssigned',
                USER_ORGANIZATION_NOT_ASSIGNED: 'error.legalEntity.userNotAffiliated'
            };
            return Object.prototype.hasOwnProperty.call(keys, errorCode) ? SES.i18n.t(keys[errorCode]) : null;
        },

        /** fetch の応答から失敗の理由を読む。 */
        reasonOfResponse: function(response) {
            return this.reasonOf(response && response.headers && response.headers.get('X-SES-Error-Code'));
        },

        message: function() {
            return SES.i18n.t('common.listLoadFailed', '読み込めませんでした');
        },

        retryLabel: function() {
            return SES.i18n.t('common.listRetry', 'もう一度');
        },

        buttonHtml: function() {
            return '<button type="button" class="btn btn-sm btn-outline-danger ms-2"'
                + ' data-ses-list-retry>' + SES.escapeHtml(this.retryLabel()) + '</button>';
        },

        rowHtml: function(colspan, reason) {
            // td に role="alert" は付けられないため、メッセージを包む span へ移す
            return '<tr data-ses-list-error><td colspan="' + (colspan || 1) + '"'
                + ' class="text-center text-danger py-4">'
                + '<span role="alert">' + SES.escapeHtml(reason || this.message()) + '</span>'
                + this.buttonHtml() + '</td></tr>';
        },

        /** tbody または任意の要素へ失敗表示を出し、再試行の動作を結び付ける。 */
        show: function(target, colspan, retryFn, reason) {
            const el = typeof target === 'string' ? document.querySelector(target) : target;
            if (!el) return false;
            if (el.tagName === 'TBODY') {
                el.innerHTML = this.rowHtml(colspan, reason);
            } else {
                el.innerHTML = '<span class="text-danger" role="alert">'
                    + SES.escapeHtml(reason || this.message()) + '</span>' + this.buttonHtml();
                el.setAttribute('data-ses-list-error', '');
            }
            const button = el.querySelector('[data-ses-list-retry]');
            if (button && typeof retryFn === 'function') button._sesRetry = retryFn;
            return true;
        },

        init: function() {
            if (this.initialized) return;
            this.initialized = true;
            document.addEventListener('click', function(event) {
                const button = event.target && event.target.closest
                    ? event.target.closest('[data-ses-list-retry]') : null;
                if (!button) return;
                if (typeof button._sesRetry === 'function') button._sesRetry();
                else window.location.reload();
            });
        },

        /** GET /api/** の開始・終了を数え、失敗時は表示の差し替えを予約する。 */
        trackStart: function() { this._inFlight++; },

        trackEnd: function(failed, errorCode) {
            this._inFlight = Math.max(0, this._inFlight - 1);
            if (failed) {
                const code = errorCode || null;
                this._reasonCode = !this._pending || this._reasonCode === code ? code : null;
                this._pending = true;
                this._waitedMs = 0;
                this.schedule();
            }
        },

        schedule: function() {
            if (this._timer) return;
            const self = this;
            this._timer = setTimeout(function() {
                self._timer = null;
                if (!self._pending) return;
                if (self._inFlight > 0 && self._waitedMs < 30000) {
                    // 並行する取得（本体の一覧等）が終わるまで待つ。
                    // 成功すれば読み込み表示は消えているため誤って差し替えない。
                    self._waitedMs += 100;
                    self.schedule();
                    return;
                }
                self._pending = false;
                self.replaceLoadingPlaceholders(self.reasonOf(self._reasonCode));
            }, this._waitedMs === 0 ? 50 : 100);
        },

        loadingTexts: function() {
            const keys = ['common.loading', 'js.common.loading', 'common.msg.loading',
                'managementReport.loading', 'reconciliation.loading',
                'accounting.table.loading', 'accounting.table.loadingConn',
                'document.detail.loading',
                // 派遣コンプライアンス管理の権限バッジ（#1444）。この文言が
                // 一覧に無いと失敗しても「権限情報読み込み中...」が残る
                'compliance.gate.capabilityLoading'];
            const texts = new Set(['読み込み中...', '読み込み中…']);
            keys.forEach(function(key) {
                const text = SES.i18n.t(key);
                if (text && text !== key) texts.add(text.trim());
            });
            return texts;
        },

        replaceLoadingPlaceholders: function(reason) {
            const main = document.querySelector('main.content-area') || document.querySelector('main');
            if (!main) return 0;
            const texts = this.loadingTexts();
            const candidates = Array.from(main.querySelectorAll('td, div, p, span, li'))
                .filter(function(el) {
                    if (el.closest('.modal, header, nav, .dropdown-menu')) return false;
                    if (el.querySelector('input, select, textarea, button, a')) return false;
                    return texts.has((el.textContent || '').trim());
                });
            let replaced = 0;
            const self = this;
            candidates.forEach(function(el) {
                if (!el.isConnected) return;
                if (self.replacePlaceholder(el, reason)) replaced++;
            });
            return replaced;
        },

        replacePlaceholder: function(el, reason) {
            const card = el.closest('.card');
            const tbody = el.tagName === 'TD' ? el.closest('tbody')
                : (card ? card.querySelector('tbody') : null);

            if (tbody) {
                if (tbody.querySelector('[data-ses-list-error]')) {
                    // 既に失敗表示がある場合、残った読み込み文言だけ消す
                    if (el.tagName !== 'TD') el.textContent = '';
                    return false;
                }
                const rows = Array.from(tbody.querySelectorAll(':scope > tr'));
                const hasDataRows = rows.some(function(row) {
                    return row.querySelectorAll('td').length > 1;
                });
                if (el.tagName === 'TD' && hasDataRows) {
                    // 追加読込の行だけを失敗表示にし、表示済みの行は残す
                    el.innerHTML = '<span class="text-danger" role="alert">'
                        + SES.escapeHtml(reason || this.message()) + '</span>' + this.buttonHtml();
                    el.closest('tr').setAttribute('data-ses-list-error', '');
                    return true;
                }
                if (el.tagName !== 'TD' && rows.length > 0 && hasDataRows) {
                    // 表にデータがあるのにフッター等だけ読み込み文言が残る場合
                    el.textContent = '';
                    return false;
                }
                const table = tbody.closest('table');
                const colspan = el.getAttribute('colspan')
                    || (table ? table.querySelectorAll('thead th').length : 0) || 1;
                tbody.innerHTML = this.rowHtml(colspan, reason);
                if (el.tagName !== 'TD' && el.isConnected) el.textContent = '';
                return true;
            }

            el.innerHTML = '<span class="text-danger" role="alert">'
                + SES.escapeHtml(reason || this.message()) + '</span>' + this.buttonHtml();
            el.setAttribute('data-ses-list-error', '');
            return true;
        },

        /**
         * native fetch / SES.api 経由の GET /api/** 失敗を拾う。
         * 応答・例外はそのまま呼び出し側へ渡し、ここでは観測だけを行う。
         */
        installFetchWatcher: function() {
            if (this._fetchWatched || typeof window.fetch !== 'function') return;
            this._fetchWatched = true;
            const self = this;
            const originalFetch = window.fetch;
            window.fetch = function(input, init) {
                const url = typeof input === 'string' ? input
                    : (input && input.url) || String(input || '');
                const method = ((init && init.method)
                    || (input && input.method) || 'GET').toUpperCase();
                const tracked = method === 'GET' && url.indexOf('/api/') !== -1;
                if (tracked) self.trackStart();
                let result;
                try {
                    result = originalFetch.apply(this, arguments);
                } catch (error) {
                    if (tracked) self.trackEnd(true);
                    throw error;
                }
                if (!tracked || !result || typeof result.then !== 'function') return result;
                result.then(function(response) {
                    // 401はセッション切れの導線（ログインへ）に任せ、失敗行は出さない。
                    // body.code 判定へ進むと code!==200 で失敗扱いになるため、ここで確定する。
                    if (response && response.status === 401) {
                        self.trackEnd(false);
                        return;
                    }
                    if (response && response.status >= 400) {
                        self.trackEnd(true, response.headers && response.headers.get('X-SES-Error-Code'));
                        return;
                    }
                    const contentType = response && response.headers
                        && response.headers.get('content-type') || '';
                    if (response && response.status === 200 && response.clone
                            && contentType.indexOf('application/json') !== -1) {
                        response.clone().json().then(function(body) {
                            self.trackEnd(!!(body && body.code !== undefined && body.code !== 200));
                        }).catch(function() { self.trackEnd(false); });
                    } else {
                        self.trackEnd(false);
                    }
                }, function() {
                    self.trackEnd(true);
                });
                return result;
            };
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
            // 狭い画面のモーダルでは、ボタンを避けて持ち上げると入力欄に重なる。見出しの位置（上端）へ出す（#1789）
            container.classList.toggle('ses-toast-top',
                window.innerWidth <= 576 && !!document.querySelector('.modal.show'));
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
        // BP会社マスタ（#1562）は一覧と同じ取引状態の表示名にする。
        if (typeKey === 'BP_COMPANY_MASTER') {
            return SES.i18n.t('bpCompany.status.' + status, status);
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
        // Bootstrap のモーダルは、自分の外へフォーカスが出ると引き戻す。確認の窓を body に置くと
        // Tab でもクリックでも入力欄に入れないため、開いているモーダルの中へ置く（#1588 C）。
        // toast は操作を奪わないので従来どおり body に出す。
        if (!options.toast && options.target === undefined
                && typeof document !== 'undefined' && document.querySelectorAll) {
            const openModals = document.querySelectorAll('.modal.show');
            if (openModals.length) options.target = openModals[openModals.length - 1];
        }
        // 削除など赤い確定ボタンの確認では、Enterの押し間違いで実行しないよう「キャンセル」を初期選択にする（#1809）
        if (options.showCancelButton && options.focusCancel === undefined
                && /^#dc3545$/i.test(options.confirmButtonColor || '')) {
            options.focusCancel = true;
        }
        return originalSwalFire.call(window.Swal, options);
    };
    window.Swal._sesI18nWrapped = true;

    // モーダルの中に出した確認の窓で Esc を押した時は、手前の確認の窓だけを閉じる（#1588 C）。
    // Esc は窓を通ってモーダルにも届くため、その1回だけモーダルが閉じるのを止める。
    if (typeof document !== 'undefined' && document.addEventListener && window.addEventListener) {
        let escapeModal = null;
        window.addEventListener('keydown', function(e) {
            if (e.key !== 'Escape') return;
            const swal = document.querySelector('.modal.show > .swal2-container');
            if (!swal) return;
            escapeModal = swal.parentNode;
            setTimeout(function() { escapeModal = null; }, 0);
        }, true);
        document.addEventListener('hide.bs.modal', function(e) {
            if (escapeModal && e.target === escapeModal) {
                e.preventDefault();
                return;
            }
            // 確認の窓を残したままモーダルを閉じると、display:none で窓の閉じる動きが終わらず、
            // 窓と body の swal2-shown（スクロール不可）が残る。先に body へ移して最後まで閉じさせる。
            const swal = e.target && e.target.querySelector
                ? e.target.querySelector(':scope > .swal2-container') : null;
            if (swal) document.body.appendChild(swal);
        });
    }
}

// ================== 契約の状態変更の申請の状況（#1595） ==================
// 一覧と詳細で同じ文言を出す。承認が済んで反映されたものはサーバーが返さない。
SES.contractStatusRequest = {
    text: function(request) {
        if (!request) return null;
        const keys = {
            requested: 'contract.statusRequest.pending', in_review: 'contract.statusRequest.pending',
            returned: 'contract.statusRequest.returned', rejected: 'contract.statusRequest.rejected',
            withdrawn: 'contract.statusRequest.withdrawn', conflict: 'contract.statusRequest.conflict'
        };
        const key = keys[request.approvalStatus];
        if (!key) return null;
        const status = SES.i18n.e('contractStatus', request.requestedStatus)
            || SES.i18n.t('contract.statusRequest.unknownStatus');
        const text = SES.i18n.t(key, [status]);
        return request.comment ? text + ' ' + SES.i18n.t('contract.statusRequest.reason', [request.comment]) : text;
    }
};

// ================== 法人・所属の設定漏れの案内（#1589） ==================
// 設定が足りない間は、入力し終えてから保存で失敗しないよう、新規登録の窓を開く前に止めて理由を伝える。
// 案内の文はサーバーが layout/base の #legalEntityNotice に出す。設定が足りていれば要素自体が無い。
SES.legalEntityNotice = {
    message: function() {
        const notice = document.getElementById('legalEntityNotice');
        return notice ? notice.textContent.trim() : null;
    },
    init: function() {
        // Bootstrap は document の capture で窓を開くため、それより先の window で受ける。
        window.addEventListener('click', function(e) {
            const button = e.target && e.target.closest
                ? e.target.closest('[data-legal-entity-required]') : null;
            const message = button ? SES.legalEntityNotice.message() : null;
            if (!message) return;
            e.preventDefault();
            e.stopImmediatePropagation();
            Toast.error(message);
        }, true);
    }
};

// ================== Enter の扱い（#1588 D-3） ==================
// 送信先を持たないフォームで Enter を押すと、ブラウザの既定の送信で画面が読み直され入力が消える。
// data-enter-action に「押したことにするボタンの selector」か none（何もしない）を書いて止める。
// 請求書の作成や登録の解除のように取り消しにくい操作は none にする。
SES.enterAction = {
    init: function() {
        document.addEventListener('submit', function(e) {
            const form = e.target;
            const action = form && form.getAttribute ? form.getAttribute('data-enter-action') : null;
            if (!action) return;
            e.preventDefault();
            if (action === 'none') return;
            const button = document.querySelector(action);
            if (button && !button.disabled) button.click();
        });
    }
};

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

    // 一覧の条件・ページをURLから復元する（#1238。絞り込み件数バッジより先に）
    // ／読み込み失敗を表に残す（#1232）
    SES.listState.init();
    SES.listLoadError.init();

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
            // 本文の見出しと全く同じ文言なら、ヘッダー側を出さない（#1746。二重表示の解消）。
            // 見出しが無い画面・文言が違う画面では従来どおりヘッダーに画面名を出す。
            const normalize = function (text) { return String(text || '').replace(/\s+/g, ' ').trim(); };
            const firstHeading = document.querySelector('main h1, main h2, main h3, main h4');
            const duplicated = firstHeading
                && normalize(firstHeading.textContent) === normalize(titleText);
            if (duplicated) {
                pageTitleHeader.textContent = '';
                pageTitleHeader.setAttribute('aria-hidden', 'true');
            } else {
                pageTitleHeader.textContent = titleText;
            }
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

// ================== 画面を開けるか（#1508） ==================
// layout/base.html の <body data-allowed-menus> に、サーバーが左ナビと同じ判定で求めたメニューが入る。
// リンクや画面移動の前に確かめ、開けない画面へは案内しない。表示のための判定で、403の検査はサーバーが行う。
SES.menu = {
    can: function(menuKey) {
        const allowed = document.body && document.body.dataset ? document.body.dataset.allowedMenus : null;
        return !!menuKey && !!allowed && allowed.split(',').includes(menuKey);
    }
};

// GET /api/** の失敗で読み込み表示が残らないよう観測する（#1232）
SES.listLoadError.installFetchWatcher();

// ================== 二重送信の防止（#1800） ==================
// 「登録する」を素早く2回押すと同じ内容が2件できていた。画面ごとにボタンを止める方式では
// 付け忘れた画面で再発するため、共通部品で全画面を守る。
//  1) 1回目のクリックで更新の要求が出た後は、同じボタンのダブルクリックの2回目を止める。
//  2) 全く同じ更新の要求が通信中なら、2回目は送らず、1回目の結果を両方へ返す（Enterの連打など）。
// 1回目が終わった後に改めて押した操作は止めない（同じ内容をもう1件作る操作はできる）。
SES.doubleSubmit = {
    _click: null,
    _inflight: {},

    isWrite: function(method) {
        return !/^(GET|HEAD|OPTIONS|TRACE)$/.test(String(method || 'GET').toUpperCase());
    },

    /** 比べられる本文（文字列か空）だけを対象にする。ファイルを含む送信は 1) で守る。 */
    key: function(method, url, body) {
        if (!this.isWrite(method)) return null;
        if (body !== undefined && body !== null && typeof body !== 'string') return null;
        return String(method).toUpperCase() + ' ' + url + '\n' + (body || '');
    },

    markWrite: function() {
        if (this._click) this._click.wrote = true;
    },

    onClick: function(event) {
        const target = event.target;
        const button = target && target.closest
            ? target.closest('button, input[type="submit"], input[type="button"], a.btn') : null;
        const previous = this._click;
        if (button && event.detail > 1 && previous && previous.button === button && previous.wrote) {
            event.preventDefault();
            event.stopImmediatePropagation();
            return;
        }
        this._click = button ? { button: button, wrote: false } : null;
    },

    /** fetch を1回だけ実行し、通信中の同じ要求には応答の写しを返す。 */
    shareFetch: function(method, url, body, run) {
        if (this.isWrite(method)) this.markWrite();
        const key = this.key(method, url, body);
        if (!key) return run();
        const self = this;
        let pending = this._inflight[key];
        if (!pending) {
            pending = Promise.resolve(run());
            this._inflight[key] = pending;
            const clear = function() { if (self._inflight[key] === pending) delete self._inflight[key]; };
            pending.then(clear, clear);
        }
        return pending.then(function(response) {
            return response && typeof response.clone === 'function' ? response.clone() : response;
        });
    },

    /** jQuery の要求。通信中の同じ要求があれば、その応答を待って同じ結果を渡す transport を返す。 */
    ajaxTransport: function(options, originalOptions, jqXHR) {
        const method = options.type || options.method || 'GET';
        if (this.isWrite(method)) this.markWrite();
        const key = options.async === false || (options.xhrFields && options.xhrFields.responseType)
            ? null : this.key(method, options.url, options.data);
        if (!key) return undefined;
        const ajaxKey = 'ajax ' + key;
        const existing = this._inflight[ajaxKey];
        if (existing) {
            let aborted = false;
            return {
                send: function(headers, complete) {
                    existing.push(function(first) {
                        if (!aborted) {
                            complete(first.status, first.statusText,
                                { text: first.responseText }, first.getAllResponseHeaders());
                        }
                    });
                },
                abort: function() { aborted = true; }
            };
        }
        const self = this;
        const waiters = [];
        this._inflight[ajaxKey] = waiters;
        jqXHR.always(function() {
            delete self._inflight[ajaxKey];
            waiters.forEach(function(deliver) { deliver(jqXHR); });
        });
        return undefined;
    },

    init: function() {
        const self = this;
        document.addEventListener('click', function(event) { self.onClick(event); }, true);
        if (window.jQuery && typeof window.jQuery.ajaxTransport === 'function') {
            window.jQuery.ajaxTransport('+*', function(options, originalOptions, jqXHR) {
                return self.ajaxTransport(options, originalOptions, jqXHR);
            });
        }
        if (typeof window.fetch === 'function') {
            const originalFetch = window.fetch;
            window.fetch = function(input, init) {
                const context = this;
                const args = arguments;
                // Request オブジェクトは本文を比べられないので、そのまま送る。
                if (typeof input !== 'string') return originalFetch.apply(context, args);
                return self.shareFetch((init && init.method) || 'GET', input, init && init.body,
                    function() { return originalFetch.apply(context, args); });
            };
        }
    }
};
SES.doubleSubmit.init();

// ================== 開く途中のモーダルを閉じる（#1816） ==================
// Bootstrap は、開くアニメーションの間に呼ばれた hide() を黙って捨てる。保存の応答がその間に届くと、
// 「保存しました」と出たのに窓だけが残る。開き終わってから閉じる。
SES.modalHide = {
    install: function(Modal) {
        if (!Modal || !Modal.prototype || Modal.prototype._sesHide) return;
        const hide = Modal.prototype.hide;
        Modal.prototype._sesHide = hide;
        Modal.prototype.hide = function() {
            if (!this._isShown || !this._isTransitioning) return hide.call(this);
            if (this._sesHidePending) return undefined;
            this._sesHidePending = true;
            const self = this;
            this._element.addEventListener('shown.bs.modal', function() {
                self._sesHidePending = false;
                hide.call(self);
            }, { once: true });
            return undefined;
        };
    },
    init: function() {
        if (window.bootstrap) this.install(window.bootstrap.Modal);
    }
};
SES.modalHide.init();

// ================== 過去の日付の確認（#1820） ==================
// 期限・次回対応日などは過去でも記録として残せるが、入力の間違いと区別するため保存の前に確かめる。
// 前から入っていた過去の日付は、ほかの項目を直すたびに聞かない。
SES.pastDate = {
    today: function() {
        return new Date().toLocaleDateString('sv-SE');
    },

    /** entries: [{ label, value, before }]。確かめる日付が無ければすぐに proceed を呼ぶ。 */
    confirm: function(entries, proceed, cancelled) {
        const today = this.today();
        const past = entries.filter(function(e) {
            return e.value && e.value < today && e.value !== (e.before || '');
        });
        if (!past.length) { proceed(); return; }
        Swal.fire({
            icon: 'warning',
            title: SES.i18n.t('common.pastDate.title'),
            text: past.map(function(e) { return SES.i18n.t('common.pastDate.text', [e.label, e.value]); }).join('\n'),
            showCancelButton: true,
            confirmButtonText: SES.i18n.t('common.pastDate.continue'),
            cancelButtonText: SES.i18n.t('common.cancel')
        }).then(function(result) {
            if (result.isConfirmed) proceed();
            else if (cancelled) cancelled();
        });
    },

    init: function() {}
};
SES.pastDate.init();

// ================== 文字数の上限の案内（#1804） ==================
// maxlength を超えた分はブラウザーが黙って捨てるため、全文が保存されたと誤解される。
// 超えた分が入らなかったとき、または長い欄（50文字以上）が上限に達したときに、欄の下へ理由を出す。
SES.maxLengthNote = {
    LONG_FIELD: 50,

    _eligible: function(el) {
        return el && (el.tagName === 'TEXTAREA'
                || (el.tagName === 'INPUT' && /^(text|search|email|url|tel)$/.test(el.type)))
            && el.maxLength > 0 && !el.readOnly;
    },

    beforeInput: function(event) {
        const el = event.target;
        if (!this._eligible(el)) return;
        const transfer = event.dataTransfer && event.dataTransfer.getData
            ? event.dataTransfer.getData('text/plain') : '';
        const inserted = event.data || transfer || '';
        const selected = Math.max(0, (el.selectionEnd || 0) - (el.selectionStart || 0));
        el._sesOverflow = inserted.length > 0 && el.value.length - selected + inserted.length > el.maxLength;
        // 既に上限の欄では input が起きないので、ここで出す
        if (el._sesOverflow) this.show(el);
    },

    input: function(event) {
        const el = event.target;
        if (!this._eligible(el)) return;
        const full = el.value.length >= el.maxLength;
        if (full && (el._sesOverflow || el.maxLength >= this.LONG_FIELD)) this.show(el);
        else if (!full) this.count(el);
        el._sesOverflow = false;
    },

    // 長い欄は、上限に近づいた時（8割）から「今の文字数 / 上限」を出す（#1832）
    count: function(el) {
        if (el.maxLength < this.LONG_FIELD || el.value.length < el.maxLength * 0.8) { this.hide(el); return; }
        this.write(el, SES.i18n.t('common.maxLength.count', [el.value.length, el.maxLength]));
    },

    show: function(el) {
        this.write(el, SES.i18n.t('common.maxLength.reached', [el.maxLength]));
    },

    write: function(el, text) {
        if (el._sesMaxNote && el._sesMaxNote.isConnected) {
            if (el._sesMaxNote.textContent !== text) el._sesMaxNote.textContent = text;
            return;
        }
        const note = document.createElement('div');
        note.className = 'form-text text-warning ses-maxlength-note';
        note.setAttribute('role', 'status');
        note.textContent = text;
        const group = el.closest('.input-group');
        (group || el).insertAdjacentElement('afterend', note);
        el._sesMaxNote = note;
    },

    hide: function(el) {
        if (el._sesMaxNote) { el._sesMaxNote.remove(); el._sesMaxNote = null; }
    },

    init: function() {
        const self = this;
        document.addEventListener('beforeinput', function(event) { self.beforeInput(event); }, true);
        document.addEventListener('input', function(event) { self.input(event); }, true);
        document.addEventListener('reset', function(event) {
            event.target.querySelectorAll('input, textarea').forEach(function(el) { self.hide(el); });
        }, true);
        document.addEventListener('hidden.bs.modal', function(event) {
            event.target.querySelectorAll('input, textarea').forEach(function(el) { self.hide(el); });
        });
    }
};
SES.maxLengthNote.init();

// ================== jQuery グローバルAjaxハンドラー ==================
// セッション切れ・未認証時に自動でログインページへリダイレクトする
$(function() {
    // GET /api/** の失敗で「読み込み中...」が残らないよう、並行取得の完了を待って
    // 失敗表示へ差し替える（#1232）。判定は complete 側で行う。
    $(document).ajaxSend(function(event, xhr, settings) {
        const method = ((settings && (settings.type || settings.method)) || 'GET').toUpperCase();
        if (method === 'GET' && ((settings && settings.url) || '').indexOf('/api/') !== -1) {
            xhr._sesListTracked = true;
            SES.listLoadError.trackStart();
        }
    });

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
            if (xhr && xhr._sesListTracked) {
                if (xhr.status === 401) {
                    // 401はセッション切れの導線に任せ、失敗行は出さない（code判定もしない）
                    SES.listLoadError.trackEnd(false);
                } else {
                    const code = xhr.responseJSON && xhr.responseJSON.code;
                    SES.listLoadError.trackEnd(
                        xhr.status >= 400
                        || xhr.status === 0
                        || (xhr.status === 200 && code !== undefined && code !== 200),
                        xhr.getResponseHeader('X-SES-Error-Code'));
                }
            }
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
            'BP_COMPANY_MASTER': { label: SES.i18n.t('search.type.bpCompany'), icon: 'bi-building', color: 'text-secondary' },
            'BP_COMPANY': { label: SES.i18n.t('search.type.bpAvailability'), icon: 'bi-people', color: 'text-secondary' }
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

// ================== 先の面談予定の取消確認 (#1457) ==================
// 提案・候補者の段階を終わりにした時、残っている先の面談予定を一緒に取り消すか聞く。
SES.interview = {
    /** 窓を閉じ終えたら解決する（失敗しても後続の案内を止めない）。 */
    confirmCancelFuture: function(subjectType, subjectId) {
        const id = Number(subjectId);
        // 面談を見られない人には、段階の変更とは関係のない権限エラーを出さない。
        return SES.api.get('/api/interviews/future-count', { subjectType: subjectType, subjectId: id },
            { suppressForbiddenToast: true })
            .then(function(data) {
                if (!data || !(data.count > 0)) return null;
                return Swal.fire({
                    icon: 'warning',
                    text: SES.i18n.t('interview.cancelFuturePrompt', '先の面談予定が残っています。一緒に取り消しますか？'),
                    showCancelButton: true,
                    confirmButtonText: SES.i18n.t('interview.cancelFuture.confirm', '取り消す'),
                    cancelButtonText: SES.i18n.t('interview.cancelFuture.keep', '残す')
                }).then(function(result) {
                    if (!result || !result.isConfirmed) return null;
                    return SES.api.post('/api/interviews/cancel-future', { subjectType: subjectType, subjectId: id });
                });
            })
            .catch(function(error) { console.error(error); });
    }
};

// ================== 入力途中破棄の注意 (#1234) ==================
// 登録・編集モーダルに入力したまま Esc・外側クリック・閉じるボタンで閉じたり、
// ページを読み直したりすると、注意なしに入力が消えていた。共通部品で一括して守る。
// 判定は「開いた時点の値の写しと今の値が違う」かつ「利用者が実際に触った」ときだけ。
// 保存成功後のプログラムからの hide() は横取りしない（閉じる操作だけを横取りする）。
// 除外したいモーダルは data-no-unsaved-guard を付ける（横断検索は既定で除外）。
SES.unsavedGuard = {
    _state: new WeakMap(),

    _excluded: function(modal) {
        return !modal || modal.id === 'globalSearchModal'
            || modal.hasAttribute('data-no-unsaved-guard');
    },

    _snapshot: function(modal) {
        const parts = [];
        modal.querySelectorAll('input, select, textarea').forEach(function(el) {
            if (el.type === 'hidden' || el.disabled || el.readOnly) return;
            if (el.type === 'checkbox' || el.type === 'radio') {
                parts.push(el.checked ? '1' : '0');
            } else if (el.type === 'file') {
                parts.push(el.files && el.files.length ? String(el.files.length) : '');
            } else if (el.tagName === 'SELECT' && el.multiple) {
                parts.push(Array.from(el.selectedOptions).map(function(o) { return o.value; }).join(','));
            } else {
                parts.push(el.value == null ? '' : String(el.value));
            }
        });
        return parts.join('\u0001');
    },

    _captureBaseline: function(modal) {
        if (this._excluded(modal)) return;
        this._state.set(modal, { baseline: this._snapshot(modal), touched: false });
    },

    _arm: function(modal) {
        if (this._excluded(modal)) return;
        const self = this;
        // 開く側の初期値投入（shown ハンドラ含む）が終わってから写しを取り直す。
        // ただし表示直後に触られた場合は、show時点で取った写しを基準に残す
        // （基準が無いまま touched だけ立つと、値を戻しても常時dirtyになる）。
        setTimeout(function() {
            if (!modal.classList.contains('show')) return;
            const prev = self._state.get(modal);
            if (prev && prev.touched) return;
            self._captureBaseline(modal);
        }, 0);
    },

    /**
     * 日付ピッカーや候補選択のように、利用者の操作なのに合成イベントで値を確定する
     * 部品から呼ぶ。合成イベントは isTrusted でないため通常の判定では見逃される。
     * モーダルの外・除外モーダルでは何もしない。
     */
    markTouched: function(el) {
        if (!el || !el.closest) return;
        const modal = el.closest('.modal.show');
        if (!modal || this._excluded(modal)) return;
        const state = this._state.get(modal);
        if (state) state.touched = true;
        else this._state.set(modal, { baseline: null, touched: true });
    },

    isDirty: function(modal) {
        if (this._excluded(modal)) return false;
        const state = this._state.get(modal);
        if (!state || !state.touched) return false;
        return this._snapshot(modal) !== state.baseline;
    },

    /**
     * 保存が済んで窓を開いたままにするときに呼ぶ（#1561）。
     * 今の値を新しい控えにし、触った印を消す。clear() だけだと次の入力で
     * 基準が無いまま touched が立ち、値を戻しても常時dirtyになる。
     */
    markSaved: function(modal) {
        if (!modal || this._excluded(modal)) return;
        this._state.set(modal, { baseline: this._snapshot(modal), touched: false });
    },

    /** 保存が済んだ等、注意を出さずに閉じてよいときに呼ぶ。 */
    clear: function(modal) {
        if (modal) this._state.delete(modal);
    },

    _confirmDiscard: function(modal) {
        const self = this;
        const discard = function() {
            self.clear(modal);
            if (window.bootstrap && bootstrap.Modal) {
                const instance = bootstrap.Modal.getInstance(modal)
                    || bootstrap.Modal.getOrCreateInstance(modal);
                instance.hide();
            } else if (window.jQuery) {
                $(modal).modal('hide');
            }
        };
        if (window.Swal && typeof Swal.fire === 'function') {
            Swal.fire({
                title: SES.i18n.t('common.unsaved.title', '保存していない入力があります'),
                text: SES.i18n.t('common.unsaved.text', '入力した内容は保存されません。このまま閉じますか。'),
                icon: 'warning',
                showCancelButton: true,
                confirmButtonText: SES.i18n.t('common.unsaved.discard', '保存せずに閉じる'),
                cancelButtonText: SES.i18n.t('common.unsaved.stay', '入力に戻る')
            }).then(function(result) {
                if (result && result.isConfirmed) discard();
            });
        } else if (window.confirm(SES.i18n.t('common.unsaved.text',
                '入力した内容は保存されません。このまま閉じますか。'))) {
            discard();
        }
    },

    init: function() {
        const self = this;
        // 表示開始時点でまず写しを取る。shown後の取り直し前に触られても基準が残る。
        document.addEventListener('show.bs.modal', function(e) {
            if (e.target && e.target.classList && e.target.classList.contains('modal')) {
                self._captureBaseline(e.target);
            }
        });
        document.addEventListener('shown.bs.modal', function(e) {
            if (e.target && e.target.classList && e.target.classList.contains('modal')) {
                self._arm(e.target);
            }
        });
        document.addEventListener('hidden.bs.modal', function(e) {
            if (e.target) self.clear(e.target);
        });
        // 利用者の実操作だけを「触った」と数える（プログラムからの値投入・change 発火は数えない）。
        ['input', 'change'].forEach(function(name) {
            document.addEventListener(name, function(e) {
                if (!e.isTrusted || !e.target || !e.target.closest) return;
                const modal = e.target.closest('.modal.show');
                if (!modal || self._excluded(modal)) return;
                const state = self._state.get(modal);
                if (state) state.touched = true;
                else self._state.set(modal, { baseline: null, touched: true });
            }, true);
        });
        // Esc: Bootstrap が閉じる前に横取りする。
        document.addEventListener('keydown', function(e) {
            if (e.key !== 'Escape') return;
            // 確認ダイアログ自体への Esc はダイアログ側に任せる（二重に開かない）。
            if (document.querySelector('.swal2-container')) return;
            // 日付のカレンダーが開いている間は、カレンダーだけを閉じる（#1588 C）。
            if (document.querySelector('.ses-date-picker')) return;
            const open = document.querySelectorAll('.modal.show');
            const modal = open[open.length - 1];
            if (!modal || !self.isDirty(modal)) return;
            e.preventDefault();
            e.stopPropagation();
            self._confirmDiscard(modal);
        }, true);
        // 閉じるボタン（data-bs-dismiss）と外側（モーダル自身）クリック。
        document.addEventListener('click', function(e) {
            if (!e.target || !e.target.closest) return;
            const dismiss = e.target.closest('[data-bs-dismiss="modal"]');
            const modal = dismiss ? dismiss.closest('.modal.show')
                : (e.target.classList && e.target.classList.contains('modal')
                    && e.target.classList.contains('show') ? e.target : null);
            if (!modal || !self.isDirty(modal)) return;
            e.preventDefault();
            e.stopPropagation();
            self._confirmDiscard(modal);
        }, true);
        // 読み直し・戻る・タブを閉じる: 入力途中のモーダルが開いている間だけ注意する
        // （常時登録すると bfcache の対象外になるブラウザがあるため、判定はその場で行う）。
        window.addEventListener('beforeunload', function(e) {
            const open = document.querySelectorAll('.modal.show');
            for (let i = 0; i < open.length; i++) {
                if (self.isDirty(open[i])) {
                    e.preventDefault();
                    e.returnValue = '';
                    return;
                }
            }
        });
    }
};

window.SES = SES;
window.Toast = SES.toast;

$(function() {
    SES.globalSearch.init();
    SES.a11y.init();
    SES.unsavedGuard.init();
    SES.enterAction.init();
    SES.legalEntityNotice.init();
});
