# Design — 企業認証・セキュリティ

> Test実行範囲は `test-execution-policy-s03-s17.md` のL0〜L5を正とし、通常Taskは対象限定・直接回帰、M taskで全量を行う。

## 1. DDL（予約V63）

- `m_identity_provider(tenant_id, type, issuer_uri/metadata_uri, client_id, encrypted_secret_ref, enabled)`。
- `t_user_external_identity(user_id, provider_id, subject, email_snapshot, linked_at)`。
- `t_user_mfa(user_id, encrypted_totp_secret, enabled_at, last_used_step)`。V206 で登録し直しの途中の `pending_totp_secret`・`pending_key_version`・`pending_created_at`（30分で無効）を足した。暗号文の新しい形式 `a1:<鍵の版>:<IV>:<暗号文>` は tenant・本人・用途・鍵の版を AAD に束縛する（旧い形式は読め、検証に成功した時に書き直す）。
- `t_mfa_recovery_code(user_id, code_hash, used_at)`。V206 で `hash_key_version` を足した（80 bit の code を、MFA の鍵から導出した別の鍵の HMAC で持つ）。
- `t_user_session(session_id_hash, user_id, issued_at, last_seen_at, expires_at, ip_hash, user_agent, revoked_at)`。
- `m_permission_group`, `t_user_permission_group`, `t_permission_group_action`。
- upload metadataへ`scan_status/scanned_at/scanner_version`。既存fileが表を持たない場合はarchive specのdocument versionへ集約。

## 2. SecurityConfig

- `oauth2Login` + custom `OidcUserService`でsubject紐付け。email auto-link禁止。
- local form loginは`app.security.local-login-enabled`、break-glass userは別flagとMFA必須。
- `SessionRegistry`または永続session metadataで失効を実現。Spring Session導入は複数instance要件がある場合だけ。
- OIDC logoutはRP initiated logout対応可否をproviderごとに設定。
- SAMLは別configuration class/feature flagで依存を隔離する。

### 2.1 覚えた端末（LOCAL の一般の利用者だけ。#1527）

- 端末の証拠は、署名付きの `SES_DEVICE` cookie（形式 `d2`: 本人・`t_user_mfa.device_generation`・発行時刻・6桁を確かめた時刻・乱数）。DB に端末の行は持たない。旧い形式 `d1` と、省略を選ばずに配った cookie は、回数制限の優遇にだけ使う。
- 対象と期限は `RememberedDevicePolicy` が決める（方式・role・6桁を確かめた時刻から30日）。1つでも確かめられなければ、今までどおり6桁を求める。
- 省略した login は、永続 session を登録する transaction の中で利用者と `t_user_mfa` の行を lock し、role と端末の版を確かめ直す。並んだ失効・role の変更に勝たない。
- 証拠は `MfaEvidenceMethod.REMEMBERED_DEVICE`（保証は `LOCAL_REMEMBERED_DEVICE`）。`StepUpService.requireRecentTotp` は必ず TOTP を求める。確かめても、端末の30日の起点は動かさない。
- パスワードの変更を求められている人・回復コードで入った人・回復コードから登録し直した後の制限の間は、省略しない。
- `SessionIdlePolicy` が、方式と role から idle lifetime（30分か2時間）を決める。

## 3. Permission

- action key例: `invoice.view`, `invoice.update`, `invoice.void`, `invoice.export`, `contract.cost.view`。
- 既存`role`→default groupをseedし、`MenuPermissionFilter`はgroup actionを参照。移行期間は両者の和ではなく、
  group未設定時だけlegacy role fallback。
- controller/serviceで`AuthorizationService.assertAllowed(action, resource)`を呼び、sidebarだけに依存しない。

## 4. File scan

- `FileScanner` interface（ClamAV adapter + test fake）。store後はquarantine、CLEAN後に公開領域へmove。
- scanner unavailable時はfail-closed、再scan job、管理画面で状態/理由を表示。
- `FileScopeValidationService`末尾の未知file許可を拒否へ変更し、既存参照種別を全登録する。

## 5. テスト

`spring-security-test`のOIDC principal、WireMock issuer、TOTP時刻固定、session invalidation、permission matrix、
scanner clean/infected/unavailable、secret非ログ出力capture。

