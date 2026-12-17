# NF04 撤回・復元境界の追加判断

> **読み方（2026-12-17。#699・#704）**: 本書は当時の記録であり、本文は変えていない。スマートフォン向け画面（PWA shell）の公開は 2026-12-17 に利用者が決定し、`NF04` は機能スイッチ`FEATURE_NF04_ENABLED`（既定 `true`）で開く。実機の受入れは利用者の結合試験で行い（手順 `mobile-pwa-self-service/integration-test-guide.md`、項目 S-01〜S-19、記録先 `review-ledger.md` §7）、本書の「production NO-GO」「実機受入れまで公開しない」等の記述は今の状態を表さない。

状態: **技術修復案 / 追加Plan Review待ち / production NO-GO**。総括は安全側の技術方式を選定するが、Ownerの受入条件変更承認やPrivacy/Legal署名を代行しない。従来のrequirementsは履歴として変更しない。

## 固定されたReview結果

Astraは2026-10-02、B0 `1443fb68943849a3260d7ebe005259f3eb609d60`上の凍結WIPを静的Reviewし、**CODE FAIL**とした。Chrome run 12は1/0/1/0であり、全NF04のPASSではない。

- P1: localStorage書込・削除、cookie書込、IDB clearがすべて失敗すると、旧epoch同士の一致が残る。現在tabのquarantineをdraft読取が無視し、cold startも撤回履歴を失って旧scopeを復元する。meta tombstoneの書込だけで読取検証がない。
- P1: offline画面が一度表示したdraft DOMを、別tabのlogout後も残す。非同期読取が撤回後に完了して再表示する経路も閉じる必要がある。
- P2: Date.now依存のTTL/leaseは時刻巻戻りで期間が延びる。撤回tokenの時刻非依存性だけではこの検証を代替しない。

対象source SHA-256:

| File | SHA-256 |
|---|---|
| common.js | 2386B52ED1832FD2CAA83543E6799839CB863C24DD6327F527B9BDDDF57D530F |
| pwa-queue.js | E7570E7B0246A601D2EEA2BA77961FA0563FDEF9C8B3A1FF1015B29A6015FCA3 |
| offline.html | C50C56AF93AFB775B93F3819EACC55B01D897310EB990DB349D628BE1AB3DC2B |
| service-worker.js | 04A567DE76234ED76139ABD9C0DC60CFC630B86029F8D488E7E1F647592E6FB9 |
| CdpBrowser.java | C2F43888987918CB219B2BD3C98D98C42BE128C78E0C12C89F423B58318EE3EE |
| PwaAssetContractTest.java | BC261E25F747277430B0D6CE6582238BEB60DEE4AEB676D0ECD37A3A4A2AE08D |
| PwaQueueChromeIsolationBrowserTest.java | 62982F69D675E567B5A30B59AC466E55F9009E0FBC64D67065884EE9748F6833 |

## 区別できない障害状態と選定方針

全永続化経路が書込を拒否した場合、「正常に残ったdraft」と「logoutしたが撤回を記録できなかったdraft」はcold startから区別できない。旧値二つの一致、未検証のmeta値、Date.now、通常session-context GETを追加するだけでは解決しない。offline logoutでserver revokeも未確認なら、旧session cookieを使うGETは同一userの復元を自動許可し得る。

総括の選定案は、新documentで過去draftを自動表示・自動送信せず、**オンラインでの対話的な再認証と、そのdocumentに結合した短命proofの検証後に、本人が明示的に復元する**方式である。現在documentの検証済み最小draft操作はofflineでも継続できるが、logout/quarantine/期限切れ/未知時刻は直ちに停止する。旧proof、他tab proof、永続storage値だけを復元許可にしない。

これはPW-R2受入条件のbrowser再起動復元に追加条件を課す。PW-R2.7のlogout時即時物理削除も、storage障害中には保証できない。**受入条件差分は未承認のまま残す**。処理不能時は削除済み表示をせず、隔離と未消去状態を明示する。正常系の成功削除と、障害時の読取・送信停止を別の証拠として提出する。

## 実装前に固定する契約

1. 全draft read/write/renderは共通の状態gateを通す。撤回通知で全draft DOMを同期的に空にして隠す。非同期読取にはdocument generation/epochを渡し、完了直前にも照合する。
2. 新document nonceは暗号学的乱数で生成し、memoryだけに保持する。復元は既存session/CSRF/現在DB user・role・engineer linkとpassword再確認を通る専用server経路で認可する。通常GETから復元proofを発行しない。
3. server proofはtenant/user/session/document nonce/対象scope/有効期限へ結合する。passwordやproofをqueue、CacheStorage、localStorage、ログへ保存しない。旧session・別tab・nonce差替・期限切れ・role/link失効は拒否する。失敗時のrate limit、監査の秘密情報除外、応答safe errorも設計する。
4. 復元は明示操作に限定し、serverが同一user bindingを認めた最小draftだけを扱う。既知の撤回tombstone/epoch不一致は再認証だけで無視しない。削除ACK不能時は自動再送しない。
5. 時刻はserver基準時刻とdocument内単調経過時間を組み合わせる案とし、未知/逆行/大きな乖離はquarantineと再検証へ倒す。30日expiryとlease timeoutを別々に検証し、reloadで時間疑義を解消したと推定しない。具体的skew許容値とAPI応答契約は追加Plan Reviewで固定する。
6. endpoint/service/DTO/testの追加範囲はPWA専用とする。既存NF10のreauth grantを目的外流用しない。全体SecurityConfigやmigrationの変更が必要なら別途差分を審査する。

## 必須回帰と残存harness修復

- 3 durable経路同時失敗・旧queue残存: 現在tab、他tab、同profile cold startで旧内容を表示/送信しない。通常GETでは解除されず、fresh reauthと明示復元の許可/拒否を別々に確認する。
- offline DOM表示後の別tab logout、読取promiseをbarrierで止めた状態でlogout、遅延完了で再表示しない。
- TTL満了後のwall clockの巻き戻り、lease保持中の巻き戻り、疑義状態からrestart。期限切れqueueの送信0をserver時計でも検証する。
- v1→v2実IndexedDB upgradeで過大conflictが残らないこと。
- CDP window.openはprimitiveを返す。queue全件空を仮定せず、対象request ID削除と既存conflict保持を別々に検査する。
- lease旧ownerの遅延結果はconflict/errorまたは後継record改変を試みさせ、guard拒否の可視差を作る。HTTP barrier timeoutをassertしfinallyで解放する。重要なCDP変更命令は結果を確認し、evaluateのnullを成功扱いしない。
- synthetic HTML stubは実Spring認証を証明しない。専用APIのMVC/session testsと、実Springを使うreal Chromeで再認証・A→B・失効・offline→onlineを確認する。

## Astra追加条件と具体化（実装前）

初稿`eeeb206d`への追加ReviewはPLAN CONDITIONAL。以下を技術契約へ追加する。

### StateとAPI

- document状態は`LOCKED → REAUTHENTICATED → RESTORE_CONFIRMED → ACTIVE`。新documentは必ずLOCKED。revoke、principal変更、未知状態はQUARANTINEDへ移り、reload/online/GETだけでは解除しない。
- `POST /api/my/pwa/restore/reauthenticate`はCSRF必須。入力はpassword、128-bit以上のdocument nonce、厳密なold scopeのみ。password DTOはtoString/検証error/logに秘密を出さない。通常のqueue operation allowlistへこのpathを追加しない。
- `POST /api/my/pwa/restore/confirm`は本人の明示操作からのみ呼び、proof、同nonce、同old scopeを提示する。reauth成功だけではdraftを読まない・DOMへ出さない・flushしない。confirm失敗はLOCKED/QUARANTINEDを維持し、通常GETへfallbackしない。
- proofは256-bit以上のopaque乱数、serverには摘要のみ保持。発行から120秒、expiry同時刻も拒否、原子的な単回消費、response loss時も自動再発行/再消費しない。本人の再操作からreauthをやり直す。
- proof bindingはtenant/user/current engineer link、session ID、Authentication instance/authority snapshot、document nonce、exact old scope hash。発行・消費双方で現在DB active/deleted/role/link/lock状態とscope署名を再検査する。password変更後も無効化できるよう認証credential revision相当のfingerprintをserver内比較する。raw passwordは保持しない。
- PWA専用session grant registryを使い、同じsession mutexの下で消費/revoke generationを直列化する。最大4個の未消費proof、同nonceは旧proofを失効。失効/expire時は削除する。session消失、複製先でinstance binding不成立、registry不在は拒否し、復元成功と推測しない。分散session topology/sticky sessionの実証はproduction gateに残す。
- 発行はDB検証transaction成功後だけ。sessionがその間に失効/認証変更した場合は発行しない。server logout/session invalidationと消費の交差では、そのinstanceのsession失効またはgeneration driftを拒否し、遅い応答はclient側generationも確認する。
- nonceはprotocol上のdocument bindingであり、同源悪意scriptによる完全credential複写に耐える物理tab identityとは呼ばない。proof/解錠許可はBroadcastChannel/opener/shared storageへ渡さない。

### 認証失敗と復元准入

- 既存`AccountLockService`の5回失敗/30分lockを共用する。password照合前に現在DBのlockを検査し、失敗加算は外側例外でrollbackしない独立transactionで確定する。user名はclient入力でなく現在認証userから取る。成功によるlock解除を新入口で迂回させない。
- 未知user、inactive、role/link失効、password不一致、proof不正は安全な固定errorを返し、password/proof/raw scope/payloadを監査へ出さない。既存API監査経路も実測する。
- clientはconfirm成功後、serverが検証したexact old scopeだけを対象に、schema/version、request ID、一意性、canonical hash、allowlist、32KiB上限、recordの30日expiryを個別検査する。異なるscope、未知schema、既知tombstone/epoch不一致は復元しない。old scopeのcurrent principal署名一致だけで任意record内容をtrustedにしない。
- document generationをreauth開始時に捕捉し、reauth応答、confirm直前と応答、IDB読取完了、DOM反映、送信直前に再検査する。logoutは同期的generation増分・DOM/メモリgrant消去を最初に行い、その後に永続削除・broadcastを試す。

### 時刻と通知故障モデル

- server responseのserverTimeとdocument内performance.now経過を基準とし、wall clockの逆行または両者の差が5秒超でquarantineする。performance.nowの値を別tabの値と直接比較しない。永続lease期限は共通server時刻推定に変換し、時間未知時は取得/接管を禁止する。再検証後も旧lease claimを再利用しない。
- 休眠復帰、focus、visibility復帰、pageshow/BFCache復帰で旧許可を一旦無効化し、オンラインで現在認可/撤回を再検証する。BFCacheで保存されたACTIVEをそのまま復活させない。client基準時刻の更新でrecord.createdAt/expiresAtを延長しない。
- 正常なBroadcastChannel/storage伝達では受信tabを同期quarantineする。broadcast作成/送信失敗、storage書込不能、受信状態UNKNOWNでは「全tab撤回完了」と表示しない。
- **全durable書込と全tab通知が同時に失敗したとき、すでに表示済みの他tabを瞬時に消去する保証はない。** focus/visibility/送信前の再検証で再利用を止めるが、それを瞬時消去と呼ばない。この故障モデルの残余リスクもOwner/Security判断待ちであり、CODE修復だけでは承認しない。

追加回帰: proof再利用/並行消費、session/nonce/scope差替、発行後role/link/password変更、DB commit failure、logoutと遅延reauth/confirm、BFCache、通知不能tab、120秒境界、lock中の正しいpassword拒否、並行失敗加算。

## 追加Plan再Review結果とwave

`d9d5311287ccc50f336b48cb72234ff59ab62e20`をAstraが再審査し、本批安全基盤の**技術PLAN PASS**とした。G1 server proof/API/testの後にG2 client/UI/real Chromeへ進める。原ACの達成・人工承認・production PASSとは別である。

G2の具体化条件は次で固定する。

- focus等の現行状態確認は、同documentが既に明示復元済みで、撤回を受けず認可継続性が確認できる短い中断に限る。LOCKED/QUARANTINED、未知継続性、BFCache復帰はfresh reauth/confirmへ戻す。GETは初期解錠に使わない。
- confirmはnonce、確定scope、serverTime、`permitExpiresAt`を含む復元結果を返す。消費済みproofは消去し再利用しない。復元結果はdocument memoryだけに保持する。許可期間は最大15分かつ現在sessionのmaxInactiveInterval以下（無期限sessionでも15分上限）。期限ちょうどで停止し、延長はfresh reauth/confirmを要求する。recordの30日保持期限は別途短い方を適用し、送信時のserver現行認可を代替しない。
- 新draftは現行authenticated contextをonlineで確認したdocumentが新規に生成したrequest IDだけをmemory allow-listへ追加して扱う。旧scope不在に架空値を作らない。この新規入口で既存queueをread/display/flushしない。reloadでmemory allow-listを失ったrecordは旧draftとなり、上記復元gateを要求する。既存recordの再bindを新規生成として偽装しない。
- 新規と復元を混在させるaggregateのversion/順序はserver現行versionと未処理recordの衝突を検査し、不明なら新規queueを停止して明示復元/破棄を案内する。保存失敗を新規成功に見せない。

追加Plan Reviewと実装・独立CODE Reviewが済んでも、OwnerによるAC差分承認、stagingとproduction enablementは別gateである。

## G1 server実装メモ（未検証・独立CODE Review前）

2026-10-02時点のG1コード案は、専用`/api/my/pwa/restore/reauthenticate`と`/confirm`だけでproofを発行・消費する。proofは256-bit乱数のopaque値で、sessionにはSHA-256摘要のみを保存する。proofは120秒で失効し、同一nonceでの再発行は旧proofを失効させる。sessionごとの未消費proof上限は4件。confirmは同一session mutex上でproofを単回消費し、現在DBのuser状態・tenant・要員role・engineer link・lock状態・password fingerprintを再検査する。応答permitはdocument nonceとscopeを結び、15分以内かつsession inactivity以内とする。

scope v2署名はversion/purpose/domainを分離し、tenant、user、engineer、link ID、link作成時刻、発行時刻、nonceをlength-prefixしてHMACへ含める。linkの解除・再接続後は以前のscopeを使えない。従来scopeはtenantを署名していないため、restore proofでは常に拒否する。従来scopeを示すsession-context requestはqueueをpreserveせず、新scopeへ移行する。通常mutation側のlegacy scope解析は互換経路として残るが、restore認可証明とは扱わない。legacy queueの復元可否はこの変更で解決済みとは主張しない。

再認証失敗は既存`AccountLockService`へ委譲し、その呼出しを独立transactionで確定する。`sys_user.username`はV1でglobal UNIQUEだが、usernameはclientから取らず、current user IDとtenantで取得したDB rowから解決する。正しいpasswordによる既存lock解除処理を呼び出して失敗加算を消すことはしない。

session破棄listenerはPWA session registryを同一mutexで失効させる。logoutとconsume/revokeの実サーブレットrace、transaction境界、CSRF、AccountLock永続化、endpoint/session統合、real browser、分散session topologyはまだ実測されていない。このメモは実装状況の記録であり、CODE PASS、NF04完了、受入条件差分承認、production許可を意味しない。

### 2026-10-02 実装・証拠補記

限定selectorのrun-03は`mvn test -Dtest=PwaRestoreAuthorizationServiceTest,PwaUserContextServiceTest,PwaRestoreAuditFilterTest,MyPwaRestoreApiControllerTest`で実行し、18/0/0/0、終了コード0だった。raw log、実行時source SHA-256、4件の新規Surefire XMLと各SHA-256はignored evidenceの`verification-evidence/nf04-g1/run-03/`に保持する。rootの別worktree MySQL gateと時間が重なった限定実行であることも同directoryに記録した。run-03はDTO秘密値redactionを含むsourceを検証したが、後述の精度修正とH2 transaction testは含まない。

静的指摘によりscope v2の`linkedAt`と`issuedAt`はmillisecond値からISO-8601 `Instant`の完全精度値へ変更した。新しいnanosecond Clockとmicrosecond link時刻のroundtrip回帰を追加した。H2 transaction integration testは固有memory DBと`DirtiesContext`で共有DBから分離し、外側rollback後のREQUIRES_NEW failure count、同時加算後のlock/count、DB active/link/lock再読込、およびtest-only transaction-manager commit fault時にproofをsessionへ発行しないことを確認する設計である。これらの補記時点の変更は未コンパイル・未実行で、source SHA-256一覧を`verification-evidence/nf04-g1/run-04-unverified/source-sha256.txt`へ置く。commit fault injectionはSpring transaction境界の模擬であり、H2/JDBC engine自体のcommit故障証拠ではない。

次のruntime窓でH2 integration testと限定selectorを検証し、実Spring servlet containerでのlistener登録・logout順序raceは別途確認する。DB engine commit故障、実servlet listener/logout統合、Chrome/CSRF、分散session topologyは引き続き未検証である。run-03 PASSをこれらの証明として扱わず、G1またはNF04全体の完了とも扱わない。

## 2026-11-14 追記: OIDC sessionでは復元しない（NF04 P1-N4-1 = 方案A）

W3-R1静的再レビュー（1be03bea）は、本番がOIDC必須（要員のローカルパスワードloginは無効）であるため、契約2の「password再確認」による復元が本番では事実上使えないと指摘した（P1-N4-1）。利用者は2026-11-14に方案Aを決定した。上記の契約はローカルパスワードsessionについてそのまま維持し、次を追加する。従来の記述は履歴として変更しない。

- 復元可否はserver側sessionの認証主体の型だけで判定する（`PwaRestoreAuthorizationService.supportsPasswordReauthentication`）。`UsernamePasswordAuthenticationToken` + `LoginUser` だけを対応とし、`OAuth2AuthenticationToken` + `OidcLoginUser` とその他の型は非対応（fail-closed）。client申告は使わない。
- `reauthenticate`・`confirm` は非対応sessionを、パスワード照合・DB読取・`AccountLockService` の失敗加算より前に拒否する（HTTP 403、`PWA_RESTORE_REAUTH_UNSUPPORTED`、`error.pwa.restore.reauthUnsupported`）。IdPのパスワードを入力しても失敗回数に数えず、lockしない。
- `session-context` は `restoreAvailable` を返し、画面は非対応・未確認のとき復元入口とパスワード欄を出さず、パスワードを送らない。
- 非対応sessionでは、現在documentに未送信の下書きがある間だけ `beforeunload` の確認を出し、`visibilitychange`・`pagehide` で送信を試みる。logoutは未送信・ロック中の下書きがあれば確認する。
- 契約5に関連して、撤回epoch cookie は online bootstrap のたびに照合済みの同じ値で期限だけを延ばす（Safari ITPの7日上限対策。localStorageは書き直さない）。
- OIDC sessionで復元を可能にする方案B（IdP step-up再認証と document nonce の結合）は、Plan Review と Security 設計審査を経る別batchとする。本追記は CODE PASS・production 許可・B-NF04-4 の承認を意味しない。

## 2026-11-14 追記2: OIDC sessionの期限切れと離脱確認の制限（W3-09 独立レビュー `071fb7be`）

- **P1-W309-1 = (a) 受け入れ（利用者決定、2026-11-14）**: OIDC sessionでは、ログインsessionの期限切れ（サーバーへの要求が無い状態で30分。オフライン中・端末のスリープ中も時間は進み、画面での入力だけでは延長されない。通信があっても最長12時間。server再起動・instance入れ替えを含む）を検知すると画面は下書きを隔離し、再ログイン後の新しい画面ではロック中として扱うため、未送信の下書きは復元できない。この経路は画面を離れないため離脱確認では止められない。B-NF04-2 の「30日保存」はローカルパスワードsessionについての記述とし、OIDC sessionではこの制限を画面文言（`pwa.queue.unsentLeaveWarning`・`pwa.queue.offlineLeaveWarning`、SW更新確認）と利用者・運用説明で告知する。コードによる緩和（期限切れ後も同じdocumentで同一user・engineer・linkを再確認して送信を再開する案 (b)）は、OIDC再ログインを再認証として扱う設計になるため、方案B・B-NF04-4 と合わせてSecurity設計審査を経る別batchとする。
- **P2-W309-2（プラットフォームの制限）**: `beforeunload` の確認は iOS Safari では表示されず、Android Chrome でもタブを閉じる・アプリ切替では表示されない。方案Aの「離脱前の確認」はこれらの端末では働かず、同期パネルの文言が唯一の手掛かりになる。実機受入の S-02 で記録する。
- **P2-W309-1（修正）**: 送信中（fetch未完了）の新規recordも未送信として数え、離脱確認・logout確認の対象にした。応答が1秒以上返らないときは同期パネルに「送信中」と表示し（iOSでは離脱確認が出ないため。R2-P2-1）、flushは送信中のaggregateを待たずに飛ばす（R2-P3-5）。logoutで件数を確かめられないときは件数なしで確認する（R2-P3-6）。logout確認の件数はIndexedDB上の現在epochの下書き（他tab・隔離後の画面の分を含む）から数える。
- 本追記も CODE PASS・production 許可・B-NF04-4 の承認を意味しない。
