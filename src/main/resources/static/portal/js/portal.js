/**
 * 外部顧客/BPポータル共通JS。
 * portal専用CSRF（XSRF-TOKEN-PORTAL → X-XSRF-TOKEN-PORTAL）と
 * 認証フロー（login / MFA設定 / 招待受諾 / 規約同意 / logout）を管理する。
 * 内部common.js（SES）とは別物であり、内部のsession expiry処理に依存しない。
 */
(function (window, $) {
    'use strict';

    const PORTAL_CSRF_COOKIE = 'XSRF-TOKEN-PORTAL';
    const PORTAL_CSRF_HEADER = 'X-XSRF-TOKEN-PORTAL';
    const TERMS_REQUIRED_CODE = 'TERMS_REQUIRED';

    function readCookie(name) {
        const match = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'));
        return match ? decodeURIComponent(match[1]) : null;
    }

    function csrfHeader() {
        const token = readCookie(PORTAL_CSRF_COOKIE);
        const headers = {};
        if (token) {
            headers[PORTAL_CSRF_HEADER] = token;
        }
        return headers;
    }

    /** 画面がserver側localeで解決して渡す文言（window.PORTAL_MESSAGES）を引く。未登録keyはkey名を返す。 */
    function portalT(key, ...args) {
        const messages = window.PORTAL_MESSAGES || {};
        const template = typeof messages[key] === 'string' && messages[key] ? messages[key] : key;
        return template.replace(/\{(\d+)\}/g, function (match, index) {
            return args[index] === undefined ? match : String(args[index]);
        });
    }

    // DBに日本語で保存された業務ステータスの表示名。未知の値はそのまま出す（黙って消さない）。
    const PORTAL_STATUS_KEYS = {
        '提出済': 'portal.status.submitted', '受注': 'portal.status.won', '失注': 'portal.status.lost',
        '注文請提出': 'portal.status.ackSubmitted', '契約化': 'portal.status.contracted',
        '完了': 'portal.status.completed', '準備中': 'portal.status.preparing',
        '稼動中': 'portal.status.active', '終了': 'portal.status.ended', '解約': 'portal.status.cancelled',
        '検収済': 'portal.status.accepted', '差戻し': 'portal.status.rejected',
        '未提出': 'portal.status.notSubmitted', '送付済': 'portal.status.sent',
        '一部入金': 'portal.status.partiallyPaid', '一部返還': 'portal.status.partiallyReturned',
        '入金済': 'portal.status.paid',
        '未送付': 'portal.status.notSent', '未払': 'portal.status.unpaid',
        '支払済': 'portal.status.paidOut', '未確認': 'portal.status.unconfirmed',
        '提案可能': 'portal.status.available', '却下': 'portal.status.declined',
        '失効': 'portal.status.expired', '要員化済': 'portal.status.promoted',
        '下書き': 'portal.status.draft', '先方確認中': 'portal.status.counterpartyReview',
        '締結済': 'portal.status.executed', '取消・却下': 'portal.status.cancelledOrDeclined',
        '要確認': 'portal.status.needsReview'
    };

    function portalStatusLabel(value) {
        if (value == null || value === '') return '';
        const key = PORTAL_STATUS_KEYS[value];
        return key ? portalT(key) : String(value);
    }

    function portalMoney(value) {
        if (value == null) return '-';
        return portalT('portal.currency.format', Number(value).toLocaleString());
    }

    /** 口座承認状態コード（PENDING/APPROVED/REJECTED）の表示名。未知の値はそのまま出す。 */
    function portalApprovalLabel(value) {
        const keys = {
            PENDING: 'portal.bp.bank.approval.pending',
            APPROVED: 'portal.bp.bank.approval.approved',
            REJECTED: 'portal.bp.bank.approval.rejected'
        };
        return keys[value] ? portalT(keys[value]) : String(value || '');
    }

    /**
     * タブ列の横スクロールの手掛かり（#922）。
     * M1（390px）ではタブが右で途中で切れ、残りのタブがあることが分からなかった。
     * .portal-tabs をラッパーで包み、実際にスクロールできる方向にだけ
     * 端の影と矢印（portal.css の疑似要素）を出す。内部画面の
     * SES.tableScrollHint（common.js）と同じ方式。
     */
    function initPortalTabScrollHint() {
        document.querySelectorAll('.portal-tabs').forEach(function (tabs) {
            if (tabs.dataset.portalScrollHint || !tabs.parentNode) return;
            tabs.dataset.portalScrollHint = 'true';
            const wrap = document.createElement('div');
            wrap.className = 'portal-tabs-wrap';
            tabs.parentNode.insertBefore(wrap, tabs);
            wrap.appendChild(tabs);
            const update = function () {
                const maxScroll = tabs.scrollWidth - tabs.clientWidth;
                wrap.classList.toggle('can-scroll-right', maxScroll > 1 && tabs.scrollLeft < maxScroll - 1);
                wrap.classList.toggle('can-scroll-left', tabs.scrollLeft > 1);
            };
            tabs.addEventListener('scroll', update, { passive: true });
            if (window.ResizeObserver) new ResizeObserver(update).observe(tabs);
            window.addEventListener('resize', update);
            update();
            if (window.requestAnimationFrame) requestAnimationFrame(update);
        });
    }

    /** スキルJSON配列文字列を表示用に整形する。JSONでない自由記述はそのまま出す（#472）。 */
    function formatPortalSkills(skillsJson) {
        if (!skillsJson) return '';
        try {
            const parsed = JSON.parse(skillsJson);
            if (Array.isArray(parsed)) {
                return parsed.map(function (item) {
                    if (item == null) return '';
                    if (typeof item === 'object') return item.name || item.skill || item.label || '';
                    return String(item);
                }).filter(Boolean).join(', ');
            }
        } catch (e) { /* 自由記述はそのまま表示する */ }
        return String(skillsJson);
    }

    function postJson(url, data) {
        return $.ajax({
            url: url,
            method: 'POST',
            contentType: 'application/json',
            headers: csrfHeader(),
            data: data == null ? undefined : JSON.stringify(data)
        });
    }

    function portalMsg(key, fallback) {
        return (window.PORTAL_MESSAGES && window.PORTAL_MESSAGES[key]) || fallback;
    }

    function showError(elementId, message) {
        const el = $('#' + elementId);
        el.text(message).removeClass('d-none');
    }

    function hideError(elementId) {
        $('#' + elementId).addClass('d-none').text('');
    }

    function handleApiFailure(xhr, elementId) {
        let message = portalMsg('portal.error.network', '通信に失敗しました。しばらくしてから再度お試しください。');
        if (xhr && xhr.responseJSON) {
            if (xhr.responseJSON.message) {
                message = xhr.responseJSON.message;
            } else if (xhr.responseJSON.code === 429) {
                message = portalMsg('portal.error.tooManyRequests', 'リクエストが多すぎます。しばらくしてから再度お試しください。');
            }
        }
        showError(elementId, message);
    }

    /** ログイン完了後の遷移先（サーバー検証済みのreturn URL。規約同意待ちは同意画面へ） */
    function redirectAfterLogin(result) {
        let target = '/portal';
        const params = new URLSearchParams(window.location.search);
        const rawReturn = params.get('return') || window.__PORTAL_RETURN_URL || '';
        // クライアント側でも相対パスのみ許可（サーバー側検証済み値を優先）
        if (rawReturn && rawReturn.startsWith('/') && !rawReturn.startsWith('//')
            && !rawReturn.startsWith('/\\') && rawReturn.indexOf('://') < 0) {
            target = rawReturn;
        }
        if (result && result.termsPending) {
            window.location.href = '/portal/terms';
        } else {
            window.location.href = target;
        }
    }

    const PortalAuth = {

        /** ログイン画面: password → MFAコード → MFA初期設定 → 遷移 */
        initLoginPage: function (options) {
            const returnUrl = (options && options.returnUrl) || '/portal';
            window.__PORTAL_RETURN_URL = returnUrl;
            const $form = $('#loginForm');
            const $mfaGroup = $('#mfaCodeGroup');
            const $mfaSetupSection = $('#mfaSetupSection');
            const $loginSection = $('#loginSection');
            let pendingSecret = null;
            let pendingEmail = null;

            $form.on('submit', function (event) {
                event.preventDefault();
                hideError('loginError');
                const email = $('#loginEmail').val().trim();
                const password = $('#loginPassword').val();
                const mfaCode = normalizeCode($('#loginMfaCode').val());
                if (!email || !password) {
                    showError('loginError', portalMsg('portal.login.required', 'メールアドレスとパスワードを入力してください'));
                    return;
                }
                // MFAコード欄が表示済みなら空欄送信をここで止める（再送してもMFA_REQUIREDが返るだけで
                // 無反応に見えるため。#579）。
                const mfaCodeVisible = !$mfaGroup.hasClass('d-none');
                if (mfaCodeVisible && !mfaCode) {
                    showError('loginError', portalMsg('portal.mfa.codeRequired', '6桁コードを入力してください'));
                    $('#loginMfaCode').focus();
                    return;
                }
                $('#loginButton').prop('disabled', true);
                postJson('/api/portal/auth/login', {email: email, password: password, mfaCode: mfaCode})
                    .done(function (res) {
                        if (!res || res.code !== 200) {
                            showError('loginError', res ? res.message : portalMsg('portal.login.failed', 'ログインに失敗しました'));
                            return;
                        }
                        const result = res.data;
                        if (result.status === 'MFA_SETUP') {
                            pendingSecret = result.mfaSetup;
                            pendingEmail = email;
                            showMfaSetup(result.mfaSetup);
                        } else if (result.status === 'MFA_REQUIRED') {
                            $mfaGroup.removeClass('d-none');
                            if (mfaCodeVisible) {
                                showError('loginError', portalMsg('portal.mfa.codeRequired', '6桁コードを入力してください'));
                            }
                            $('#loginMfaCode').focus();
                        } else if (result.status === 'OK') {
                            redirectAfterLogin(result);
                        }
                    })
                    .fail(function (xhr) {
                        handleApiFailure(xhr, 'loginError');
                    })
                    .always(function () {
                        $('#loginButton').prop('disabled', false);
                    });
            });

            // 全角で入力した確認コードを半角にそろえる（#1588 B）。
            function normalizeCode(value) {
                return String(value || '').normalize('NFKC').replace(/\s/g, '');
            }

            function showMfaSetup(setup) {
                $loginSection.addClass('d-none');
                $mfaSetupSection.removeClass('d-none');
                $('#mfaSecretLabel').text('Secret: ' + setup.secret);
                renderQr(setup.qrSvg);
                hideError('mfaSetupError');
                $('#mfaSetupCode').val('').focus();
            }

            function renderQr(qrSvg) {
                // serverが作ったSVG（図形だけ）を文書として解析してから置く（社内mfa.jsと同じ方式。#655）。
                // otpauthのURI文字列は画面に出さない。QRが読めない場合は秘密鍵で登録できる。
                const qr = document.getElementById('mfaQr');
                qr.textContent = '';
                const parsed = new DOMParser().parseFromString(qrSvg || '', 'image/svg+xml');
                if (parsed.documentElement && parsed.documentElement.nodeName === 'svg') {
                    qr.appendChild(document.importNode(parsed.documentElement, true));
                }
            }

            // 入力欄の Enter でもボタンでも同じ1回の送信にする（#1588 B）。
            $('#mfaSetupForm').on('submit', function (event) {
                event.preventDefault();
                if ($('#mfaSetupButton').prop('disabled')) {
                    return;
                }
                hideError('mfaSetupError');
                const code = normalizeCode($('#mfaSetupCode').val());
                if (!code) {
                    showError('mfaSetupError', portalMsg('portal.mfa.codeRequired', '6桁コードを入力してください'));
                    $('#mfaSetupCode').focus();
                    return;
                }
                if (!pendingEmail) {
                    return;
                }
                $('#mfaSetupButton').prop('disabled', true);
                // コードはURLクエリではなくbodyで送る（proxy/access logに残さない: S13-R1-P2-07）
                postJson('/api/portal/auth/mfa/complete',
                    {email: pendingEmail, code: code})
                    .done(function (res) {
                        if (!res || res.code !== 200) {
                            showError('mfaSetupError', res ? res.message : portalMsg('portal.mfa.enableFailed', 'MFAの有効化に失敗しました'));
                            return;
                        }
                        $('#mfaRecoveryCode').text(res.data.recoveryCode);
                        $('#mfaRecovery').removeClass('d-none');
                        // 復旧コードは1回しか表示されない。自動遷移せず、控えたことの確認を待つ（#654）。
                        // 有効化ボタンは完了文言（#578）のまま無効にし、戻る入口だけ隠す。
                        $('#mfaSetupButton').text(portalMsg('portal.mfa.setupComplete', '設定完了'));
                        $('#mfaSetupBack').addClass('d-none');
                        $('#mfaSetupCode').prop('disabled', true);
                        $('#mfaRecoverySaved').prop('checked', false).focus();
                    })
                    .fail(function (xhr) {
                        handleApiFailure(xhr, 'mfaSetupError');
                    })
                    .always(function () {
                        // 設定完了後（復旧コード表示中）は再送信できないよう無効のままにする（#654）
                        $('#mfaSetupButton').prop('disabled', !$('#mfaRecovery').hasClass('d-none'));
                    });
            });

            $('#mfaRecoverySaved').on('change', function () {
                $('#mfaRecoveryContinue').prop('disabled', !$(this).is(':checked'));
            });

            $('#mfaRecoveryContinue').on('click', function () {
                if (!$('#mfaRecoverySaved').is(':checked')) {
                    return;
                }
                window.location.href = '/portal';
            });

            $('#mfaSetupBack').on('click', function () {
                $mfaSetupSection.addClass('d-none');
                $loginSection.removeClass('d-none');
            });
        },

        /** 招待受諾画面 */
        initAcceptPage: function () {
            $('#acceptForm').on('submit', function (event) {
                event.preventDefault();
                hideError('acceptError');
                const email = $('#acceptEmail').val().trim();
                const displayName = $('#acceptDisplayName').val().trim();
                const password = $('#acceptPassword').val();
                const confirm = $('#acceptPasswordConfirm').val();
                if (!email || !displayName || !password || !confirm) {
                    showError('acceptError', portalMsg('portal.accept.allRequired', 'すべての項目を入力してください'));
                    return;
                }
                if (password !== confirm) {
                    showError('acceptError', portalMsg('portal.accept.passwordMismatch', 'パスワード（確認）が一致しません'));
                    return;
                }
                if (password.length < 8 || !/[A-Za-z]/.test(password) || !/[0-9]/.test(password)) {
                    showError('acceptError', portalMsg('portal.accept.passwordPolicy',
                        'パスワードは8文字以上で英字と数字を含めてください'));
                    return;
                }
                if (new TextEncoder().encode(password).length > 72) {
                    showError('acceptError', portalMsg('portal.accept.passwordTooLong',
                        'パスワードが長すぎます。72バイト以内で入力してください'));
                    return;
                }
                const params = new URLSearchParams(window.location.search);
                const token = params.get('token') || '';
                if (!token) {
                    showError('acceptError', portalMsg('portal.accept.invalidInviteUrl', '招待URLが正しくありません。招待メールのリンクから開いてください。'));
                    return;
                }
                $('#acceptButton').prop('disabled', true);
                postJson('/api/portal/auth/accept-invitation', {
                    token: token,
                    email: email,
                    displayName: displayName,
                    password: password
                }).done(function (res) {
                    if (!res || res.code !== 200) {
                        showError('acceptError', res ? res.message : portalMsg('portal.accept.failed', '受諾に失敗しました'));
                        return;
                    }
                    window.location.href = '/portal/login?accepted=1';
                }).fail(function (xhr) {
                    handleApiFailure(xhr, 'acceptError');
                }).always(function () {
                    $('#acceptButton').prop('disabled', false);
                });
            });
        },


        /** パスワード再設定の申請画面（#1202。登録有無によらず同じ案内を出す） */
        initForgotPasswordPage: function () {
            $('#forgotForm').on('submit', function (event) {
                event.preventDefault();
                hideError('forgotError');
                const email = $('#forgotEmail').val().trim();
                if (!email) {
                    showError('forgotError', portalMsg('portal.login.required', 'メールアドレスを入力してください'));
                    return;
                }
                $('#forgotButton').prop('disabled', true);
                postJson('/api/portal/auth/password-reset/request', {email: email})
                    .done(function () {
                        $('#forgotSent').removeClass('d-none');
                    })
                    .fail(function (xhr) {
                        handleApiFailure(xhr, 'forgotError');
                    })
                    .always(function () {
                        $('#forgotButton').prop('disabled', false);
                    });
            });
        },

        /** パスワード再設定の確定画面（#1202。tokenはメールリンクのクエリから読む） */
        initResetPasswordPage: function () {
            $('#resetForm').on('submit', function (event) {
                event.preventDefault();
                hideError('resetError');
                const email = $('#resetEmail').val().trim();
                const password = $('#resetPassword').val();
                const confirm = $('#resetPasswordConfirm').val();
                if (!email || !password || !confirm) {
                    showError('resetError', portalMsg('portal.accept.allRequired', 'すべての項目を入力してください'));
                    return;
                }
                if (password !== confirm) {
                    showError('resetError', portalMsg('portal.accept.passwordMismatch', 'パスワード（確認）が一致しません'));
                    return;
                }
                if (password.length < 8 || !/[A-Za-z]/.test(password) || !/[0-9]/.test(password)) {
                    showError('resetError', portalMsg('portal.accept.passwordPolicy',
                        'パスワードは8文字以上で英字と数字を含めてください'));
                    return;
                }
                if (new TextEncoder().encode(password).length > 72) {
                    showError('resetError', portalMsg('portal.accept.passwordTooLong',
                        'パスワードが長すぎます。72バイト以内で入力してください'));
                    return;
                }
                const params = new URLSearchParams(window.location.search);
                const token = params.get('token') || '';
                if (!token) {
                    showError('resetError', portalMsg('portal.passwordReset.invalidUrl',
                        '再設定URLが正しくありません。再設定メールのリンクから開いてください。'));
                    return;
                }
                $('#resetButton').prop('disabled', true);
                postJson('/api/portal/auth/password-reset/confirm', {
                    token: token,
                    email: email,
                    password: password
                }).done(function (res) {
                    if (!res || res.code !== 200) {
                        showError('resetError', res ? res.message : portalMsg('portal.passwordReset.failed', 'パスワードの設定に失敗しました'));
                        return;
                    }
                    window.location.href = '/portal/login?passwordReset=1';
                }).fail(function (xhr) {
                    handleApiFailure(xhr, 'resetError');
                }).always(function () {
                    $('#resetButton').prop('disabled', false);
                });
            });
        },

        /** ログイン中のパスワード変更画面（#1202。変更後は全session失効のためログインへ戻す） */
        initChangePasswordPage: function () {
            $('#changePasswordForm').on('submit', function (event) {
                event.preventDefault();
                hideError('changeError');
                const currentPassword = $('#currentPassword').val();
                const password = $('#newPassword').val();
                const confirm = $('#newPasswordConfirm').val();
                if (!currentPassword || !password || !confirm) {
                    showError('changeError', portalMsg('portal.accept.allRequired', 'すべての項目を入力してください'));
                    return;
                }
                if (password !== confirm) {
                    showError('changeError', portalMsg('portal.accept.passwordMismatch', 'パスワード（確認）が一致しません'));
                    return;
                }
                if (password.length < 8 || !/[A-Za-z]/.test(password) || !/[0-9]/.test(password)) {
                    showError('changeError', portalMsg('portal.accept.passwordPolicy',
                        'パスワードは8文字以上で英字と数字を含めてください'));
                    return;
                }
                if (new TextEncoder().encode(password).length > 72) {
                    showError('changeError', portalMsg('portal.accept.passwordTooLong',
                        'パスワードが長すぎます。72バイト以内で入力してください'));
                    return;
                }
                $('#changePasswordButton').prop('disabled', true);
                $.ajax({
                    url: '/api/portal/auth/password',
                    method: 'PUT',
                    contentType: 'application/json',
                    headers: csrfHeader(),
                    data: JSON.stringify({currentPassword: currentPassword, newPassword: password})
                }).done(function (res) {
                    if (!res || res.code !== 200) {
                        showError('changeError', res ? res.message : portalMsg('portal.changePassword.failed', 'パスワードの変更に失敗しました'));
                        return;
                    }
                    window.location.href = '/portal/login?passwordReset=1';
                }).fail(function (xhr) {
                    handleApiFailure(xhr, 'changeError');
                }).always(function () {
                    $('#changePasswordButton').prop('disabled', false);
                });
            });
        },

        /** 規約同意画面 */
        initTermsPage: function (options) {
            $('#termsAgreeButton').on('click', function () {
                hideError('termsError');
                $(this).prop('disabled', true);
                postJson('/api/portal/auth/consent', {termsVersion: options.termsVersion})
                    .done(function (res) {
                        if (!res || res.code !== 200) {
                            showError('termsError', res ? res.message : portalMsg('portal.terms.consentFailed', '同意の記録に失敗しました'));
                            return;
                        }
                        window.location.href = '/portal';
                    })
                    .fail(function (xhr) {
                        handleApiFailure(xhr, 'termsError');
                    })
                    .always(function () {
                        $('#termsAgreeButton').prop('disabled', false);
                    });
            });
            $('#termsDeclineButton').on('click', function () {
                postJson('/api/portal/auth/logout', null).always(function () {
                    window.location.href = '/portal/login';
                });
            });
        },

        /** ログイン後のindex画面 */
        initIndexPage: function () {
            $.get('/api/portal/auth/me').done(function (res) {
                if (!res || res.code !== 200) {
                    window.location.href = '/portal/login';
                    return;
                }
                const me = res.data;
                $('#portalHeaderUser').text(me.displayName + portalT(me.orgType === 'BP' ? 'portal.orgType.bp' : 'portal.orgType.customer'));
                $('#portalIndexOrg').text(me.email);
                if (me.termsPending) {
                    $('#termsPendingAlert').removeClass('d-none');
                }
            }).fail(function () {
                window.location.href = '/portal/login';
            });

            $('#logoutButton').on('click', function () {
                postJson('/api/portal/auth/logout', null).always(function () {
                    window.location.href = '/portal/login';
                });
            });
        },

        /** 規約未同意時にAPIから403 TERMS_REQUIREDを受けた場合の共通処理（AJAX失敗時） */
        handleTermsRequired: function (xhr) {
            if (xhr && xhr.responseJSON && xhr.responseJSON.message === TERMS_REQUIRED_CODE) {
                window.location.href = '/portal/terms';
                return true;
            }
            return false;
        },

        /** portal API呼出し共通ヘルパー（将来の画面で使用） */
        request: function (options) {
            options.headers = Object.assign({}, csrfHeader(), options.headers || {});
            return $.ajax(options);
        },

        /** 顧客ポータル画面（契約/検収/請求/見積/注文請） */
        initCustomerPage: function () {
            initPortalTabScrollHint();
            const self = this;
            let currentTab = 'acceptances';

            function escapeHtml(value) {
                return String(value == null ? '' : value)
                    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
                    .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
            }

            function money(value) {
                if (value == null) {
                    return '-';
                }
                return portalMoney(value);
            }

            function showError(message) {
                $('#portalError').text(message).removeClass('d-none');
            }

            function hideError() {
                $('#portalError').addClass('d-none').text('');
            }

            function loadHeader() {
                $.get('/api/portal/auth/me').done(function (res) {
                    if (!res || res.code !== 200) {
                        window.location.href = '/portal/login';
                        return;
                    }
                    $('#portalHeaderUser').text(res.data.displayName + portalT('portal.orgType.customer'));
                    if (res.data.termsPending) {
                        window.location.href = '/portal/terms';
                    }
                    $('#notifyEmailToggle').prop('checked', res.data.notifyEmail !== false);
                }).fail(function () {
                    window.location.href = '/portal/login';
                });
            }

            $('#notifyEmailToggle').on('change', function () {
                const notifyEmail = $(this).is(':checked');
                self.request({url: '/api/portal/auth/preferences', method: 'PUT',
                        contentType: 'application/json', data: JSON.stringify({notifyEmail: notifyEmail})})
                    .done(function (res) {
                        if (res.code !== 200) {
                            $('#notifyEmailToggle').prop('checked', !notifyEmail);
                        }
                    });
            });

            $('#logoutButton').on('click', function () {
                self.request({url: '/api/portal/auth/logout', method: 'POST'}).always(function () {
                    window.location.href = '/portal/login';
                });
            });

            $('.portal-tab').on('click', function () {
                currentTab = $(this).data('tab');
                $('.portal-tab').removeClass('active');
                $(this).addClass('active');
                $('.portal-tab-panel').addClass('d-none');
                $('#tab-' + currentTab).removeClass('d-none');
                hideError();
                loadTab(currentTab);
            });

            function loadTab(tab) {
                const loaders = {
                    quotations: loadQuotations,
                    'sales-orders': loadSalesOrders,
                    contracts: loadContracts,
                    acceptances: loadAcceptances,
                    invoices: loadInvoices
                };
                (loaders[tab] || function () {} )();
            }

            // ===== 見積 =====
            function loadQuotations() {
                $.get('/api/portal/customer/quotations?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data.records || []).map(function (q) {
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(q.title)
                            + ' <span class="portal-badge">' + escapeHtml(portalStatusLabel(q.status)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(q.quotationNo || '')
                            + ' / ' + money(q.unitPrice) + '</div>'
                            + '<div class="portal-row-actions">'
                            + '<a class="btn btn-sm btn-outline-primary" href="/api/portal/customer/quotations/'
                            + q.id + '/download" target="_blank" rel="noopener">PDF</a>'
                            + '</div></div>';
                    }).join('');
                    $('#quotationList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.customer.empty.quotations')) + '</p>');
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            // ===== 注文請 =====
            function loadSalesOrders() {
                $.get('/api/portal/customer/sales-orders?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data.records || []).map(function (o) {
                        const pdf = o.acknowledgementAvailable
                            ? '<a class="btn btn-sm btn-outline-primary" href="/api/portal/customer/sales-orders/'
                                + o.id + '/acknowledgement/download" target="_blank" rel="noopener">' + escapeHtml(portalT('portal.customer.salesOrderPdf')) + '</a>' : '';
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(o.orderNo || '')
                            + ' <span class="portal-badge">' + escapeHtml(portalStatusLabel(o.status)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(o.customerPoNo || '') + ' / '
                            + money(o.totalAmountSnapshot) + '</div>'
                            + '<div class="portal-row-actions">' + pdf + '</div></div>';
                    }).join('');
                    $('#salesOrderList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.customer.empty.salesOrders')) + '</p>');
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            // ===== 契約 =====
            function loadContracts() {
                $.get('/api/portal/customer/contracts?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data.records || []).map(function (c) {
                        const doc = c.contractDocumentAvailable
                            ? '<a class="btn btn-sm btn-outline-primary" href="/api/portal/customer/contracts/'
                                + c.id + '/document/download" target="_blank" rel="noopener">' + escapeHtml(portalT('portal.customer.contractPdf')) + '</a>' : '';
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(c.contractNo || '')
                            + ' <span class="portal-badge">' + escapeHtml(portalStatusLabel(c.status)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(c.engineerName || '') + ' / '
                            + escapeHtml(c.projectName || '') + '</div>'
                            + '<div class="portal-muted">' + escapeHtml(c.jobDescription || '') + '</div>'
                            + '<div class="portal-muted">' + escapeHtml(portalT('portal.customer.esign',
                                c.esignStatus ? portalStatusLabel(c.esignStatus) : portalT('portal.customer.esign.notDone'))) + '</div>'
                            + '<div class="portal-row-actions">' + doc + '</div></div>';
                    }).join('');
                    $('#contractList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.customer.empty.contracts')) + '</p>');
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            // ===== 検収 =====
            function loadAcceptances() {
                $.get('/api/portal/customer/acceptances?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const records = res.data.records || [];
                    const rows = records.map(function (a) {
                        const doc = a.documentAvailable
                            ? '<a class="btn btn-sm btn-outline-primary" href="/api/portal/customer/acceptances/'
                                + a.id + '/document/download" target="_blank" rel="noopener">' + escapeHtml(portalT('portal.customer.acceptancePdf')) + '</a>' : '';
                        const operate = a.status === '提出済'
                            ? '<button type="button" class="btn btn-sm btn-success" data-acceptance-id="' + a.id
                                + '" data-month="' + escapeHtml(a.workMonth) + '">' + escapeHtml(portalT('portal.customer.acceptAction')) + '</button>'
                                + '<button type="button" class="btn btn-sm btn-warning" data-reject-id="' + a.id
                                + '" data-month="' + escapeHtml(a.workMonth) + '">' + escapeHtml(portalT('portal.customer.rejectAction')) + '</button>' : '';
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(a.workMonth) + ' '
                            + escapeHtml(a.contractNo || '')
                            + ' <span class="portal-badge">' + escapeHtml(portalStatusLabel(a.status)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(a.engineerName || '') + ' / '
                            + money(a.amountSnapshot) + '</div>'
                            + (a.status === '差戻し' && a.rejectComment ? '<div class="portal-reject-comment">'
                                + escapeHtml(portalT('portal.customer.rejectReason', a.rejectComment)) + '</div>' : '')
                            + '<div class="portal-row-actions">' + operate + doc + '</div></div>';
                    }).join('');
                    $('#acceptanceList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.customer.empty.acceptances')) + '</p>');
                    $('[data-acceptance-id]').on('click', function () {
                        const id = $(this).data('acceptance-id');
                        openAcceptanceModal(records.find(function (a) { return a.id === id; }), 'accept');
                    });
                    $('[data-reject-id]').on('click', function () {
                        const id = $(this).data('reject-id');
                        openAcceptanceModal(records.find(function (a) { return a.id === id; }), 'reject');
                    });
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            function openAcceptanceModal(acceptance, mode) {
                if (!acceptance) return;
                const id = acceptance.id;
                $('#acceptanceModalError').addClass('d-none');
                $('#rejectCommentGroup').toggleClass('d-none', mode !== 'reject');
                // Title shows the month and contract number, not the internal acceptance id.
                // Body shows engineer, hours and amount so the target is clear in the modal.
                $('#acceptanceModalTitle').text(portalT('portal.customer.acceptanceModalTitle',
                    acceptance.workMonth, acceptance.contractNo || '-'));
                $('#acceptanceModalBody').html(
                    '<dt>' + escapeHtml(portalT('portal.customer.acceptance.contract')) + '</dt><dd>'
                    + escapeHtml(acceptance.contractNo || '-') + '</dd>'
                    + '<dt>' + escapeHtml(portalT('portal.customer.acceptance.engineer')) + '</dt><dd>'
                    + escapeHtml(acceptance.engineerName || '-') + '</dd>'
                    + '<dt>' + escapeHtml(portalT('portal.customer.acceptance.hours')) + '</dt><dd>'
                    + escapeHtml(acceptance.hoursSnapshot == null ? '-' : String(acceptance.hoursSnapshot)) + '</dd>'
                    + '<dt>' + escapeHtml(portalT('portal.customer.acceptance.amount')) + '</dt><dd>'
                    + money(acceptance.amountSnapshot) + '</dd>');
                $('#acceptButton').prop('disabled', mode !== 'accept');
                $('#rejectButton').prop('disabled', mode !== 'reject');
                bootstrap.Modal.getOrCreateInstance('#acceptanceModal').show();
                $('#acceptButton').off('click').on('click', function () {
                    submitAcceptance(id, 'accept', null);
                });
                $('#rejectButton').off('click').on('click', function () {
                    const comment = $('#rejectComment').val().trim();
                    if (!comment) {
                        $('#acceptanceModalError').text(portalT('portal.customer.rejectCommentRequired')).removeClass('d-none');
                        return;
                    }
                    submitAcceptance(id, 'reject', comment);
                });
            }

            function submitAcceptance(id, mode, comment) {
                const url = '/api/portal/customer/acceptances/' + id + '/' + mode;
                const data = mode === 'reject' ? {comment: comment} : {};
                self.request({url: url, method: 'POST', contentType: 'application/json', data: JSON.stringify(data)})
                    .done(function (res) {
                        if (res.code !== 200) {
                            $('#acceptanceModalError').text(res.message).removeClass('d-none');
                            return;
                        }
                        bootstrap.Modal.getInstance('#acceptanceModal').hide();
                        loadAcceptances();
                    })
                    .fail(function (xhr) {
                        let message = portalT('portal.customer.operationFailed');
                        if (xhr.responseJSON && xhr.responseJSON.message) {
                            message = xhr.responseJSON.message;
                        }
                        $('#acceptanceModalError').text(message).removeClass('d-none');
                    });
            }

            // ===== 請求 =====
            function loadInvoices() {
                $.get('/api/portal/customer/invoices?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data.records || []).map(function (inv) {
                        const received = portalT(inv.receivedConfirmedAt ? 'portal.customer.invoice.receivedConfirmed' : 'portal.customer.invoice.receivedUnconfirmed');
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(inv.invoiceNo || '')
                            + ' <span class="portal-badge">' + escapeHtml(portalStatusLabel(inv.status)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(inv.billingMonth || '') + ' / '
                            + money(inv.total) + ' / ' + received + '</div>'
                            + '<div class="portal-row-actions">'
                            + '<a class="btn btn-sm btn-outline-primary" href="/api/portal/customer/invoices/'
                            + inv.id + '/download" target="_blank" rel="noopener">' + escapeHtml(portalT('portal.customer.invoicePdf')) + '</a>'
                            + '<button type="button" class="btn btn-sm btn-outline-secondary" data-invoice-id="'
                            + inv.id + '">' + escapeHtml(portalT('portal.customer.invoice.registerAction')) + '</button></div></div>';
                    }).join('');
                    $('#invoiceList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.customer.empty.invoices')) + '</p>');
                    $('[data-invoice-id]').on('click', function () {
                        openInvoiceModal($(this).data('invoice-id'));
                    });
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            function openInvoiceModal(id) {
                $('#invoiceModalError').addClass('d-none');
                $.get('/api/portal/customer/invoices/' + id).done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const inv = res.data;
                    $('#invoiceModalTitle').text(portalT('portal.customer.invoice.modalTitle', inv.invoiceNo || id));
                    $('#invoiceModalBody').html(
                        '<dt>' + escapeHtml(portalT('portal.customer.invoice.billingMonth')) + '</dt><dd>' + escapeHtml(inv.billingMonth || '-') + '</dd>'
                        + '<dt>' + escapeHtml(portalT('portal.customer.invoice.total')) + '</dt><dd>' + money(inv.total) + '</dd>'
                        + '<dt>' + escapeHtml(portalT('portal.customer.invoice.status')) + '</dt><dd>' + escapeHtml(portalStatusLabel(inv.status)) + '</dd>'
                        + '<dt>' + escapeHtml(portalT('portal.customer.invoice.dueDate')) + '</dt><dd>' + escapeHtml(inv.dueDate || '-') + '</dd>');
                    $('#invoiceReceived').prop('checked', !!inv.receivedConfirmedAt);
                    $('#invoicePaymentDate').val(inv.paymentExpectedDate || '');
                    $('#invoiceInquiry').val(inv.portalInquiry || '');
                    bootstrap.Modal.getOrCreateInstance('#invoiceModal').show();
                });
                $('#invoiceSaveButton').off('click').on('click', function () {
                    saveInvoice(id);
                });
            }

            function saveInvoice(id) {
                const payload = {
                    receivedConfirmed: $('#invoiceReceived').is(':checked'),
                    paymentExpectedDate: $('#invoicePaymentDate').val() || null,
                    inquiry: $('#invoiceInquiry').val().trim() || null
                };
                self.request({url: '/api/portal/customer/invoices/' + id + '/register', method: 'POST',
                        contentType: 'application/json', data: JSON.stringify(payload)})
                    .done(function (res) {
                        if (res.code !== 200) {
                            $('#invoiceModalError').text(res.message).removeClass('d-none');
                            return;
                        }
                        bootstrap.Modal.getInstance('#invoiceModal').hide();
                        loadInvoices();
                    })
                    .fail(function (xhr) {
                        let message = portalT('portal.customer.invoice.registerFailed');
                        if (xhr.responseJSON && xhr.responseJSON.message) {
                            message = xhr.responseJSON.message;
                        }
                        $('#invoiceModalError').text(message).removeClass('d-none');
                    });
            }

            loadHeader();
            loadTab(currentTab);
        },

        /** BPポータル画面（発注・実績/空き要員/口座変更） */
        initBpPage: function () {
            initPortalTabScrollHint();
            const self = this;
            let currentTab = 'payments';

            function escapeHtml(value) {
                return String(value == null ? '' : value)
                    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
                    .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
            }

            function money(value) {
                if (value == null) {
                    return '-';
                }
                return portalMoney(value);
            }

            function showError(message) {
                $('#portalError').text(message).removeClass('d-none');
                $('#portalSuccess').addClass('d-none');
            }

            function showSuccess(message) {
                $('#portalSuccess').text(message).removeClass('d-none');
                $('#portalError').addClass('d-none');
            }

            function hideAlerts() {
                $('#portalError').addClass('d-none').text('');
                $('#portalSuccess').addClass('d-none').text('');
            }

            function loadHeader() {
                $.get('/api/portal/auth/me').done(function (res) {
                    if (!res || res.code !== 200) {
                        window.location.href = '/portal/login';
                        return;
                    }
                    $('#portalHeaderUser').text(res.data.displayName + portalT('portal.orgType.bp'));
                    if (res.data.termsPending) {
                        window.location.href = '/portal/terms';
                    }
                    $('#notifyEmailToggle').prop('checked', res.data.notifyEmail !== false);
                }).fail(function () {
                    window.location.href = '/portal/login';
                });
            }

            $('#notifyEmailToggle').on('change', function () {
                const notifyEmail = $(this).is(':checked');
                self.request({url: '/api/portal/auth/preferences', method: 'PUT',
                        contentType: 'application/json', data: JSON.stringify({notifyEmail: notifyEmail})})
                    .done(function (res) {
                        if (res.code !== 200) {
                            $('#notifyEmailToggle').prop('checked', !notifyEmail);
                        }
                    });
            });

            $('#logoutButton').on('click', function () {
                self.request({url: '/api/portal/auth/logout', method: 'POST'}).always(function () {
                    window.location.href = '/portal/login';
                });
            });

            $('.portal-tab').on('click', function () {
                currentTab = $(this).data('tab');
                $('.portal-tab').removeClass('active');
                $(this).addClass('active');
                $('.portal-tab-panel').addClass('d-none');
                $('#tab-' + currentTab).removeClass('d-none');
                hideAlerts();
                if (currentTab === 'payments') { loadPayments(); }
                if (currentTab === 'orders') { loadBpOrders(); }
                if (currentTab === 'availabilities') { loadAvailabilities(); }
                if (currentTab === 'bank') { loadBankAccounts(); }
            });

            // ===== 発注・実績 =====
            function loadPayments() {
                $.get('/api/portal/bp/payments?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data.records || []).map(function (p) {
                        const confirmBtn = (!p.receivedConfirmedAt && p.status === '未払')
                            ? '<button type="button" class="btn btn-sm btn-outline-success" data-confirm-id="'
                                + p.id + '">' + escapeHtml(portalT('portal.bp.payment.confirmReceipt')) + '</button>' : '';
                        const submitBtn = '<button type="button" class="btn btn-sm btn-outline-primary" data-submit-id="'
                            + p.id + '" data-title="' + escapeHtml(p.workMonth || '') + '">' + escapeHtml(portalT('portal.bp.payment.submit')) + '</button>';
                        // 支払日は日付だけ出す（#1198。旧APIの時刻付き文字列でも T 以降を落とす）
                        const paidDateOnly = p.paidDate ? String(p.paidDate).slice(0, 10) : '';
                        const paid = p.status === '支払済'
                            ? '<span class="portal-badge">' + escapeHtml(portalT('portal.bp.payment.paidOn', paidDateOnly)) + '</span>'
                            : '<span class="portal-badge">' + escapeHtml(portalStatusLabel(p.status)) + '</span>';
                        // 支払済に支払予定は出さない（#1198）
                        const schedule = p.status === '支払済' ? ''
                            : escapeHtml(portalT('portal.bp.payment.schedule',
                                p.paymentScheduleDate || portalT('portal.bp.payment.scheduleUndecided'))) + ' / ';
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(p.workMonth || '-') + ' ' + paid + '</div>'
                            + '<div class="portal-muted">' + escapeHtml(portalT('portal.bp.payment.hours', p.actualHours == null ? '-' : p.actualHours))
                            + ' / ' + escapeHtml(portalT('portal.bp.payment.amount', money(p.amount))) + '</div>'
                            + '<div class="portal-muted">' + schedule
                            + escapeHtml(portalT('portal.bp.payment.submissions', p.submissionCount)) + '</div>'
                            + '<div class="portal-row-actions">' + confirmBtn + submitBtn + '</div></div>';
                    }).join('');
                    $('#paymentList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.bp.payment.empty')) + '</p>');
                    $('[data-confirm-id]').on('click', function () {
                        confirmReceipt($(this).data('confirm-id'));
                    });
                    $('[data-submit-id]').on('click', function () {
                        openSubmissionModal($(this).data('submit-id'), $(this).data('title'));
                    });
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            function confirmReceipt(id) {
                self.request({url: '/api/portal/bp/payments/' + id + '/confirm-receipt', method: 'POST'})
                    .done(function (res) {
                        if (res.code !== 200) { showError(res.message); return; }
                        showSuccess(portalT('portal.bp.payment.confirmed'));
                        loadPayments();
                    })
                    .fail(function (xhr) {
                        showError(xhr.responseJSON && xhr.responseJSON.message
                            ? xhr.responseJSON.message : portalT('portal.bp.payment.confirmFailed'));
                    });
            }

            function openSubmissionModal(id, title) {
                $('#submissionModalError').addClass('d-none');
                $('#submissionModalTitle').text(portalT('portal.bp.submission.title', title));
                $('#submissionFile').val('');
                loadSubmissions(id);
                bootstrap.Modal.getOrCreateInstance('#submissionModal').show();
                $('#submissionUploadButton').off('click').on('click', function () {
                    uploadSubmission(id);
                });
            }

            function loadSubmissions(id) {
                $.get('/api/portal/bp/payments/' + id + '/submissions').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data || []).map(function (s) {
                        const dl = s.downloadable
                            ? '<a class="btn btn-sm btn-outline-primary" href="/api/portal/bp/payments/' + id
                                + '/submissions/' + s.documentId + '/download" target="_blank" rel="noopener">DL</a>' : '';
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(s.originalName || s.title || '') + '</div>'
                            + '<div class="portal-row-actions">' + dl + '</div></div>';
                    }).join('');
                    $('#submissionList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.bp.submission.empty')) + '</p>');
                }).fail(function () { showError(portalT('portal.bp.submission.loadFailed')); });
            }

            function uploadSubmission(id) {
                const fileInput = $('#submissionFile')[0];
                if (!fileInput.files || !fileInput.files[0]) {
                    $('#submissionModalError').text(portalT('portal.bp.submission.selectFile')).removeClass('d-none');
                    return;
                }
                // 前回のエラー（未選択等）を送信開始時に消す（#691。顧客側 #584 と同じ扱い）
                $('#submissionModalError').addClass('d-none').text('');
                const formData = new FormData();
                formData.append('file', fileInput.files[0]);
                const csrf = readCookie('XSRF-TOKEN-PORTAL');
                $.ajax({
                    url: '/api/portal/bp/payments/' + id + '/submissions',
                    method: 'POST',
                    headers: csrf ? {'X-XSRF-TOKEN-PORTAL': csrf} : {},
                    data: formData,
                    processData: false,
                    contentType: false
                }).done(function (res) {
                    if (res.code !== 200) {
                        $('#submissionModalError').text(res.message).removeClass('d-none');
                        return;
                    }
                    $('#submissionModalError').addClass('d-none').text('');
                    loadSubmissions(id);
                    loadPayments();
                }).fail(function (xhr) {
                    let message = portalT('portal.bp.submission.failed');
                    if (xhr.responseJSON && xhr.responseJSON.message) {
                        message = xhr.responseJSON.message;
                    }
                    $('#submissionModalError').text(message).removeClass('d-none');
                });
            }

            // ===== 注文書 =====
            function bpOrderDateTime(value) {
                return value ? String(value).replace('T', ' ').substring(0, 16) : '';
            }

            function loadBpOrders() {
                $.get('/api/portal/bp/orders').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const orders = Array.isArray(res.data) ? res.data : ((res.data && res.data.records) || []);
                    const rows = orders.map(function (o) {
                        const version = portalT('bpOrder.versionLabel', o.versionNo);
                        const ackState = o.acknowledgedAt
                            ? '<span class="portal-badge">' + escapeHtml(portalT('bpOrder.acknowledged',
                                bpOrderDateTime(o.acknowledgedAt))) + '</span>'
                            : '<span class="portal-badge">' + escapeHtml(portalT('bpOrder.notAcknowledged')) + '</span>';
                        const delivered = o.deliveredAt
                            ? portalT('bpOrder.deliveredAt') + ': ' + bpOrderDateTime(o.deliveredAt)
                            : portalT('bpOrder.notDelivered');
                        const ackMethod = o.ackMethod
                            ? ' / ' + portalT('bpOrder.ack.' + o.ackMethod) : '';
                        const undecided = (o.undecidedItems || []).map(function (u) {
                            return '<div class="portal-muted">' + escapeHtml(portalT('bpOrder.undecided.display',
                                portalT('bpOrder.undecided.field.' + u.field), u.reason || '', u.decideBy || ''))
                                + '</div>';
                        }).join('');
                        // #1205: 受領確認（クリック）の後も注文請書を提出できる。提出済み（UPLOAD）の時だけ出さない。
                        const ackBtn = (!o.acknowledgedAt
                            ? '<button type="button" class="btn btn-sm btn-outline-success" data-bp-order-ack-id="'
                                + o.id + '">' + escapeHtml(portalT('bpOrder.acknowledge')) + '</button>' : '')
                            + (o.ackMethod !== 'UPLOAD'
                                ? '<button type="button" class="btn btn-sm btn-outline-primary" data-bp-order-upload-id="'
                                    + o.id + '" data-title="' + escapeHtml((o.orderNo || '') + ' ' + version) + '">'
                                    + escapeHtml(portalT('bpOrder.ackUpload')) + '</button>' : '');
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(o.orderNo || '')
                            + ' ' + escapeHtml(version) + ' ' + ackState + '</div>'
                            + '<div class="portal-muted">' + escapeHtml(portalT('bpOrder.orderDate'))
                            + ': ' + escapeHtml(o.orderDate || '-')
                            + ' / ' + escapeHtml(portalT('bpOrder.monthlyAmount')) + ': ' + money(o.monthlyAmount)
                            + '</div>'
                            + '<div class="portal-muted">' + escapeHtml(delivered + ackMethod) + '</div>'
                            + undecided
                            + '<div class="portal-row-actions">'
                            + '<a class="btn btn-sm btn-outline-primary" href="/api/portal/bp/orders/'
                            + o.id + '/pdf" target="_blank" rel="noopener">'
                            + escapeHtml(portalT('bpOrder.downloadPdf')) + '</a>'
                            + ackBtn + '</div></div>';
                    }).join('');
                    $('#bpOrderList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('bpOrder.empty')) + '</p>');
                    $('[data-bp-order-ack-id]').on('click', function () {
                        acknowledgeBpOrder($(this).data('bp-order-ack-id'));
                    });
                    $('[data-bp-order-upload-id]').on('click', function () {
                        openBpOrderAckModal($(this).data('bp-order-upload-id'), $(this).data('title'));
                    });
                }).fail(function (xhr) {
                    if (!self.handleTermsRequired(xhr)) {
                        showError(xhr.responseJSON && xhr.responseJSON.message
                            ? xhr.responseJSON.message : portalT('bpOrder.loadFailed'));
                    }
                });
            }

            function acknowledgeBpOrder(id) {
                self.request({url: '/api/portal/bp/orders/' + id + '/acknowledge', method: 'POST'})
                    .done(function (res) {
                        if (res.code !== 200) { showError(res.message); return; }
                        showSuccess(portalT('bpOrder.ackDone'));
                        loadBpOrders();
                    })
                    .fail(function (xhr) {
                        if (!self.handleTermsRequired(xhr)) {
                            showError(xhr.responseJSON && xhr.responseJSON.message
                                ? xhr.responseJSON.message : portalT('bpOrder.ackFailed'));
                        }
                    });
            }

            function openBpOrderAckModal(id, title) {
                $('#bpOrderAckModalError').addClass('d-none').text('');
                $('#bpOrderAckModalTitle').text(portalT('bpOrder.ackUploadTitle', title || ''));
                $('#bpOrderAckFile').val('');
                bootstrap.Modal.getOrCreateInstance('#bpOrderAckModal').show();
                $('#bpOrderAckUploadButton').off('click').on('click', function () {
                    uploadBpOrderAck(id);
                });
            }

            function uploadBpOrderAck(id) {
                const fileInput = $('#bpOrderAckFile')[0];
                if (!fileInput.files || !fileInput.files[0]) {
                    $('#bpOrderAckModalError').text(portalT('bpOrder.selectFile')).removeClass('d-none');
                    return;
                }
                $('#bpOrderAckModalError').addClass('d-none').text('');
                const formData = new FormData();
                formData.append('file', fileInput.files[0]);
                const csrf = readCookie('XSRF-TOKEN-PORTAL');
                $('#bpOrderAckUploadButton').prop('disabled', true);
                $.ajax({
                    url: '/api/portal/bp/orders/' + id + '/acknowledge-upload',
                    method: 'POST',
                    headers: csrf ? {'X-XSRF-TOKEN-PORTAL': csrf} : {},
                    data: formData,
                    processData: false,
                    contentType: false
                }).done(function (res) {
                    if (res.code !== 200) {
                        $('#bpOrderAckModalError').text(res.message).removeClass('d-none');
                        return;
                    }
                    bootstrap.Modal.getInstance('#bpOrderAckModal').hide();
                    showSuccess(portalT('bpOrder.ackUploadDone'));
                    loadBpOrders();
                }).fail(function (xhr) {
                    if (self.handleTermsRequired(xhr)) { return; }
                    let message = portalT('bpOrder.ackUploadFailed');
                    if (xhr.responseJSON && xhr.responseJSON.message) {
                        message = xhr.responseJSON.message;
                    }
                    $('#bpOrderAckModalError').text(message).removeClass('d-none');
                }).always(function () {
                    $('#bpOrderAckUploadButton').prop('disabled', false);
                });
            }

            // ===== 空き要員 =====
            function loadAvailabilities() {
                $.get('/api/portal/bp/availabilities?current=1&size=100').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data.records || []).map(function (a) {
                        const edit = (a.status === '未確認' || a.status === '却下')
                            ? '<button type="button" class="btn btn-sm btn-outline-secondary" data-edit-id="' + a.id
                                + '">' + escapeHtml(portalT('portal.bp.availability.edit')) + '</button>' : '';
                        const stop = a.status === '提案可能'
                            ? '<button type="button" class="btn btn-sm btn-outline-danger" data-stop-id="' + a.id
                                + '">' + escapeHtml(portalT('portal.bp.availability.stop')) + '</button>' : '';
                        return '<div class="portal-card portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(a.initialName)
                            + ' <span class="portal-badge">' + escapeHtml(portalStatusLabel(a.status)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(formatPortalSkills(a.skillsJson))
                            + ' / ' + money(a.unitPrice) + '</div>'
                            + '<div class="portal-row-actions">' + edit + stop + '</div></div>';
                    }).join('');
                    $('#availabilityList').html(rows || '<p class="portal-muted">' + escapeHtml(portalT('portal.bp.availability.empty')) + '</p>');
                    $('[data-edit-id]').on('click', function () {
                        openAvailabilityModal($(this).data('edit-id'));
                    });
                    $('[data-stop-id]').on('click', function () {
                        stopAvailability($(this).data('stop-id'));
                    });
                }).fail(function (xhr) { if (!self.handleTermsRequired(xhr)) showError(portalT('portal.common.loadFailed')); });
            }

            $('#availabilityAddButton').on('click', function () {
                openAvailabilityModal(null);
            });

            // #1690: 編集画面を開いた時の版。保存時に送り返し、社内で先に編集された行を
            // 古い画面から上書きしない（サーバーは古い版を409で断る）。
            let availabilityEditVersion = null;
            function openAvailabilityModal(id) {
                availabilityEditVersion = null;
                $('#availabilityModalError').addClass('d-none');
                $('#availabilityModalTitle').text(portalT(id ? 'portal.bp.availability.editTitle' : 'portal.bp.availability.add'));
                $('#avName').val('');
                $('#avSkills').val('');
                $('#avUnitPrice').val('');
                $('#avAvailableFrom').val('');
                $('#avExperience').val('');
                $('#avRemarks').val('');
                if (id) {
                    // 版と現在値が届く前に保存させない（版なし保存は409になる）。
                    $('#availabilitySaveButton').prop('disabled', true);
                    $.get('/api/portal/bp/availabilities?current=1&size=100').done(function (res) {
                        const item = (res.data.records || []).find(function (a) { return a.id === id; });
                        if (item) {
                            availabilityEditVersion = item.version;
                            $('#avName').val(item.initialName || '');
                            $('#avSkills').val(item.skillsJson || '');
                            $('#avUnitPrice').val(item.unitPrice == null ? '' : item.unitPrice);
                            $('#avAvailableFrom').val(item.availableFrom || '');
                            $('#avExperience').val(item.experienceYears == null ? '' : item.experienceYears);
                            $('#avRemarks').val(item.remarks || '');
                            $('#availabilitySaveButton').prop('disabled', false);
                        } else {
                            $('#availabilityModalError').text(portalT('portal.bp.availability.saveFailed')).removeClass('d-none');
                        }
                    }).fail(function (xhr) {
                        if (!self.handleTermsRequired(xhr)) {
                            $('#availabilityModalError').text(portalT('portal.common.loadFailed')).removeClass('d-none');
                        }
                    });
                } else {
                    $('#availabilitySaveButton').prop('disabled', false);
                }
                bootstrap.Modal.getOrCreateInstance('#availabilityModal').show();
                $('#availabilitySaveButton').off('click').on('click', function () {
                    saveAvailability(id);
                });
            }

            let availabilitySaving = false;
            function saveAvailability(id) {
                // #1206: 送っている間は保存を押せなくし、二重押しで同じ要員を2件作らない。
                if (availabilitySaving) {
                    return;
                }
                const payload = {
                    initialName: $('#avName').val().trim(),
                    skillsJson: $('#avSkills').val().trim() || null,
                    unitPrice: $('#avUnitPrice').val() ? Number($('#avUnitPrice').val()) : null,
                    availableFrom: $('#avAvailableFrom').val() || null,
                    experienceYears: $('#avExperience').val() ? Number($('#avExperience').val()) : null,
                    remarks: $('#avRemarks').val().trim() || null,
                    // #1690: 編集時のみ、画面を開いた時の版を送る（登録時はnullで送らない扱い）。
                    version: id ? availabilityEditVersion : null
                };
                if ((payload.unitPrice != null && (!Number.isInteger(payload.unitPrice) || payload.unitPrice < 0))
                        || (payload.experienceYears != null
                            && (!Number.isInteger(payload.experienceYears) || payload.experienceYears < 0))) {
                    $('#availabilityModalError').text(portalT('portal.bp.availability.negativeNotAllowed')).removeClass('d-none');
                    return;
                }
                const url = id ? '/api/portal/bp/availabilities/' + id : '/api/portal/bp/availabilities';
                const method = id ? 'PUT' : 'POST';
                availabilitySaving = true;
                $('#availabilitySaveButton').prop('disabled', true);
                self.request({url: url, method: method, contentType: 'application/json', data: JSON.stringify(payload)})
                    .done(function (res) {
                        if (res.code !== 200) {
                            $('#availabilityModalError').text(res.message).removeClass('d-none');
                            return;
                        }
                        bootstrap.Modal.getInstance('#availabilityModal').hide();
                        loadAvailabilities();
                    })
                    .fail(function (xhr) {
                        $('#availabilityModalError').text(
                            xhr.responseJSON && xhr.responseJSON.message ? xhr.responseJSON.message : portalT('portal.bp.availability.saveFailed')
                        ).removeClass('d-none');
                    })
                    .always(function () {
                        availabilitySaving = false;
                        $('#availabilitySaveButton').prop('disabled', false);
                    });
            }

            function stopAvailability(id) {
                self.request({url: '/api/portal/bp/availabilities/' + id + '/stop', method: 'POST'})
                    .done(function (res) {
                        if (res.code !== 200) { showError(res.message); return; }
                        showSuccess(portalT('portal.bp.availability.stopped'));
                        loadAvailabilities();
                    })
                    .fail(function (xhr) {
                        showError(xhr.responseJSON && xhr.responseJSON.message
                            ? xhr.responseJSON.message : portalT('portal.bp.availability.stopFailed'));
                    });
            }

            // ===== 口座変更 =====
            function loadBankAccounts() {
                $.get('/api/portal/bp/bank-accounts').done(function (res) {
                    if (res.code !== 200) { showError(res.message); return; }
                    const rows = (res.data || []).map(function (b) {
                        return '<div class="portal-row">'
                            + '<div class="portal-row-title">' + escapeHtml(b.maskedLabel || '')
                            + ' <span class="portal-badge">' + escapeHtml(portalApprovalLabel(b.approvalStatus)) + '</span></div>'
                            + '<div class="portal-muted">' + escapeHtml(b.bankName || '') + ' '
                            + escapeHtml(b.branchName || '') + ' / ' + escapeHtml(b.accountHolder || '') + '</div>'
                            + '</div>';
                    }).join('');
                    $('#bankAccountList').html(rows
                        ? '<h3 class="portal-list-heading">' + escapeHtml(portalT('portal.bp.bank.registered')) + '</h3>' + rows
                        : '<p class="portal-muted">' + escapeHtml(portalT('portal.bp.bank.empty')) + '</p>');
                }).fail(function () { showError(portalT('portal.bp.bank.loadFailed')); });
            }

            $('#bankAccountForm').on('submit', function (event) {
                event.preventDefault();
                const payload = {
                    bankName: $('#bankName').val().trim(),
                    branchName: $('#branchName').val().trim(),
                    accountType: $('#accountType').val(),
                    accountNumber: $('#accountNumber').val().trim(),
                    accountHolder: $('#accountHolder').val().trim()
                };
                if (!payload.bankName || !payload.branchName || !payload.accountNumber || !payload.accountHolder) {
                    showError(portalT('portal.bp.bank.allRequired'));
                    return;
                }
                self.request({url: '/api/portal/bp/bank-accounts', method: 'POST',
                        contentType: 'application/json', data: JSON.stringify(payload)})
                    .done(function (res) {
                        if (res.code !== 200) { showError(res.message); return; }
                        showSuccess(portalT('portal.bp.bank.applied'));
                        $('#bankAccountForm')[0].reset();
                        loadBankAccounts();
                    })
                    .fail(function (xhr) {
                        showError(xhr.responseJSON && xhr.responseJSON.message
                            ? xhr.responseJSON.message : portalT('portal.bp.bank.applyFailed'));
                    });
            });

            loadHeader();
            loadPayments();
        }
    };

    window.PortalAuth = PortalAuth;
})(window, jQuery);
