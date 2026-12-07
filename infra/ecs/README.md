# ECS app image — offline AWS / local ECS-like simulation

本番 ECS/Fargate 向けアプリコンテナイメージの**ローカル**ビルド手順。
**AWS アカウントなし — ECR push / ECS deploy / AWS API は OUT-OF-SCOPE。**

## Digest の意味

| 項目 | 意味 |
|---|---|
| `localImageId` | ローカルの `docker build` で得た **LOCAL_IMAGE_ID**（`docker inspect` の Id） |
| `baseImageDigest` | ベース JRE イメージの digest（Dockerfile の `FROM @sha256:…`） |
| `jarSha256` | イメージに含めた JAR の SHA256 |
| `gitRevision` | ビルド時の git HEAD |
| `registryDigest` | **ABSENT** — `localImageId` を ECR digest や `IMAGE_DIGEST` として扱ってはならない |

`task-definition.prod.json` は `...@sha256:IMAGE_DIGEST` のプレースホルダーのままにする。

## prod 必須設定（環境変数・secret）

- prod が起動を拒否する設定の**正本は `.kiro/specs/production-launch/deploy-runbook.md` §1.0** である。常に必須なのは1〜26の26項目で、freee を使う場合はさらに27〜30の4項目が要る。各項目の用途・形式・secret かどうか・出処はそこに書く。
- `task-definition.prod.json` には、その名前を placeholder（`*_PLACEHOLDER`、`ACCOUNT_ID` の ARN）で載せるだけで、値は書かない。
- 配備では全ての placeholder を置き換える。置き換え忘れがあると、アプリの起動時検査か ECS の secret 取得で止まる。
- `validate-task-definition.ps1` は次を検査する。
  - §1.0 の1〜26の名前が environment か secrets に全てあること。`FREEE_ENABLED=true` のときは27〜30も。
  - 設定の名前が英数字と `_`・`.`・`-` だけであること。secret を environment に置いていないこと（property の正規名の綴り（`SPRING_DATASOURCE_PASSWORD` 等）と、secret らしい名前（`*_SECRET`・`*_PASSWORD`・`*_KEY`・`*_KEYS_*`・`*_PEPPER`・`MFA_KEYRING_*`。key version の `*_CURRENT_KEY_VERSION` を除く）を含む）。同じ設定を2回（environment と secrets の両方、または Spring が同じ property に結び付ける別の綴り）書いていないこと。
  - §1.0 の運用設定と 2026-11-18 の決定（runbook §1.6 の5〜7・11）: `FILE_SCANNER_HOST=127.0.0.1`・`FILE_SCANNER_PORT=3310`（ClamAV の sidecar）、`METRICS_SCRAPER_ENABLED=true` と `METRICS_SCRAPER_*`、`PRIVACY_TRUST_KMS_ANCHOR_FILE` の名前、`UPLOAD_BASE_PATH=/app/uploads/current`（upload root を相対 symlink `current` にする。runbook §1.6 の11 (f)。雛形の mode でも見る）、`INTEGRATION_HUB_BOUND_TENANT_ID` が environment に、形式（英数字で始まる `A-Z a-z 0-9 . _ : -` の 1〜100 文字、前後の空白なしの原文）に合う値であり、正規名や `SPRING_APPLICATION_JSON` で指定していないこと（両 mode・両 phase。`OIDC_TENANT_ID` との一致は見ない）。任意の `OIDC_ACCEPTED_MFA_AMR`・`OIDC_ACCEPTED_MFA_ACR` を置くなら、綴りのとおり environment に置き、両方を空にせず、多要素を意味しない値（`amr`: `pwd`・`pin`・`kba`・`user`・`rba`・`geo`・`wia`、`acr`: `0`）を入れないこと（runbook §1.0）。§1.0 で禁止した値が無いこと。
  - 設定の経路: 値で判定する設定を secrets に置いていないこと、`SPRING_PROFILES_ACTIVE` が大文字小文字まで `prod` で `SPRING_PROFILES_INCLUDE`・`SPRING_CONFIG_*` が無いこと、`environmentFiles`・`volumesFrom` が無く app の container が image の `command`・`entryPoint` を上書きしないこと、機能の開放は画面 `/feature-enablement` で行うため旧い機能スイッチ（`FEATURE_NF*_ENABLED`・`PRIVACY_RETENTION_ENABLED`・`PRIVACY_DSAR_ENABLED`・`INTEGRATION_HUB_PUBLIC_API_ENABLED`・`INTEGRATION_HUB_EXTERNAL_TRANSPORT_ENABLED` と property 名の綴り）と画面の設定へ移したか廃止した値（`FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF`・`IMPORT_ADMISSION_*`・`FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE`・`PRIVACY_APPROVAL_*`・`PRIVACY_DSAR_DUE_DAYS`・`PRIVACY_DSAR_PACKAGE_MAX_AGE`・`PRIVACY_DSAR_IDENTITY_RULE_REF`・`INTEGRATION_HUB_(INBOUND|OUTBOUND)_(DECISION_ID|APPROVAL_DIGEST)`）を両 phase・environment・secrets・`SPRING_APPLICATION_JSON` のいずれでも渡していないこと、配備の設定には緊急の総スイッチ `FEATURE_ENABLEMENT_ALLOWED`（原文の `true` か `false`）だけを置き `APP_FEATURE_ENABLEMENT_*` 等の運用値を上書きしていないこと（runbook §1.0 の42。app も prod では、この環境変数・process の環境変数・総スイッチの実効値・束縛済みの値の 4 つが 1 つでも食い違えば、出処を問わず起動しない）、security・scheduler・upload・management・`spring.main`・転送ヘッダーの設定を `application.yml` に宣言された短い名前以外（`APP_SECURITY_*`・`APP_UPLOAD_*`・`MANAGEMENT_*` 等の正規名）で渡さず、`spring.flyway.*` を設定していないこと（integration hub の許可一覧や provider mode など配備に残る基盤設定は短い名前が無いため対象外）、`JAVA_TOOL_OPTIONS`・`JDK_JAVA_OPTIONS`・`_JAVA_OPTIONS` に `-Duser.timezone` 以外の `-D`（引用符付きを含む）・`@argfile`・`-XX:VMOptionsFile`・`-XX:Flags` が無いこと、environment の `SPRING_APPLICATION_JSON` が検査対象の設定（scheduler・bootstrap・security・Flyway・profile・config・`app.features`・`app.import-center`・NF07・management・compliance・upload・`app.feature-enablement` 等）を上書きしないこと。`SPRING_APPLICATION_JSON` を secret store から、または別の綴り（`spring_application_json` 等）で渡すと中身を見られないため FAIL にする。正当な `-D` が要るようになったら validator の許可を変える（復審を経る）。
  - task の形: container は app（`ses-manager`）と ClamAV の sidecar（`clamav`）の2つだけ。task は雛形では 2048 CPU / 6144 MiB、app は 1024 / 2048 の hard limit（JVM の heap が task 全体を基準にしないため）。実値の mode では、Fargate の Linux の有効な組合せ（CPU units と MiB の数字で書く。1024: 2048〜8192、2048: 4096〜16384、4096: 8192〜30720 は 1024 刻み、8192: 16384〜61440 は 4096 刻み、16384: 32768〜122880 は 8192 刻み、32768: 61440・122880・249856）であればよく、app の cpu 256 以上・memory 2048 以上（雛形の値）、`clamav` の cpu 256 以上・memory 3072 以上（ClamAV の文書の下限。推奨は 4 GiB）、container の合計が task 以内であることを見る。小さくした時の性能は実測で確かめる（既定の値も未実測）。`clamav` は essential にせず（停止中の upload は quarantine に留まる）、自前の health check を持ち、root filesystem を読取り専用にして自分の bind volume（`clamav-*`）だけを mount し、secret・app の設定・port を持たない。volume は uploads（読書き）と NF07 の trust 文書（`privacy-trust`、読取り専用・uploads と別の access point・`/app` や `/app/config` 等の Spring の既定の設定読込先でない path）の EFS で、どちらも transit encryption と IAM 認可（`iam=ENABLED`）。app の container（`ses-manager`）の mount は、`privacy-trust` に限らずどれも、`/`・`/app` そのもの（完全一致）と、`/app/config` とその下に置けない（`/app` の下の他の path には置ける。uploads は `/app/uploads` に置く）。`privacy-trust` だけは `/app/uploads` とその下にも置けない。`containerPath` は絶対 path の正規の形で書き（`//`・`/./`・`/../` を含むと FAIL。container の runtime が mount の前に正規化するため）、`workingDirectory` は設定しない（作業 directory を変えると Spring の設定の読込先 `./`・`./config/` が mount した volume の上へ移る。`command`・`entryPoint` を拒否するのと同じ理由）。
  - ECS の API と Fargate の範囲（両 mode・両 container。2026-11-29 に AWS の文書で確認）: `healthCheck` の `startPeriod` 0〜300・`interval` 5〜300・`timeout` 2〜60・`retries` 1〜10（秒・回、整数）と、`command` が `CMD`／`CMD-SHELL` で始まること、`stopTimeout`・`startTimeout` 2〜120。`ephemeralStorage` 21〜200 GiB。Fargate が対応しない項目（`privileged`・`hostname`・`extraHosts`・`dnsServers`・`links`・GPU・`SYS_PTRACE` 以外の `capabilities.add`・`devices`・`sharedMemorySize`・`maxSwap`・`swappiness`（0 を含む）・volume の `host.sourcePath`・`dockerVolumeConfiguration`・task の `ipcMode`・`placementConstraints` 等）と `pidMode` が無いこと。`runtimePlatform` は無いか `LINUX`・`X86_64`（image は linux/amd64 だけ）。製品の方針として、`linuxParameters.tmpfs`（下の「書込み先」）と `dependsOn`（app は clamav を待たずに起動する。待つと、間に合わない時に task ごと止まる）も拒む。範囲の外の値は `RegisterTaskDefinition` が拒むため、登録の前に止める。`clamav` は署名を取り終えるまで健康にならず、`startPeriod`（上限 300）を越える分は `retries` × `interval` で吸収する。`clamav` は non-essential で、task の健康は essential の container だけで決まるため、その間も app は使える（upload は quarantine に留まる）。
  - 書込み先: EFS でない volume（Fargate の bind volume）は、`ses-manager` は `/tmp` だけ、`clamav` は `/var/lib/clamav`・`/run/clamav`・`/var/log/clamav`・`/tmp` だけを読書きで mount し、`user` を上書きしないこと。bind volume は既定で root 所有・0755 で、image の `Dockerfile` が同じ絶対 path を `VOLUME` で宣言し、その前に owner を付けている path だけに書ける（AWS の文書 bind-mounts）。`ContainerWritablePathTest` が `Dockerfile`・`infra/ecs/clamav/Dockerfile` と雛形の組を検査し、CI の `release-artifact-guard` が実 container で app の `/tmp` を、workflow `ClamAV image` が ClamAV の4つを確かめる。実 Fargate では未実施。
    - **後備**: 実 Fargate で bind volume の owner が効かなかった時は、`linuxParameters.tmpfs` に切り替える（Linux の Fargate は 2026-01-06 から対応。`containerPath`・`size`（MiB）・任意の `mountOptions`）。app の `/tmp` なら `{ "containerPath": "/tmp", "size": 256, "mountOptions": ["uid=10001", "gid=10001", "mode=1777"] }` で、offline compose が動かしている形と同じ（`uid`・`gid`・`mode` を Fargate で使うことは未確認）。`clamav` も同じ4つの path を、image の中の `id clamav` の uid・gid（公式の Alpine の image では uid 100。どちらも image で確かめる）で切り替える: `/var/lib/clamav`（1024 MiB 以上。更新の間は2組を持つ。`mode=0750`）・`/run/clamav`（16 MiB、`mode=0750`）・`/var/log/clamav`（64 MiB、`mode=0750`）・`/tmp`（256 MiB 以上、`mode=1777`）。tmpfs は空から始まるため、image に同梱の署名は使えず、起動のたびに署名の配布元への経路が要る。tmpfs は ephemeral storage ではなく memory を使う（ClamAV の署名だけで数百 MiB）ため、この製品の雛形は使わず、validator が拒む。切り替える時は雛形・memory の大きさ・validator を一緒に変える。
  - `clamav` の `restartPolicy`: `enabled=true` で、`ignoredExitCodes` を持たず、`restartAttemptPeriod` を必ず書き、60〜89 であること（Fargate の Linux で使える。ECS の範囲は 60〜1800、省略時は 300。派生 image の入口が保証する稼働は 90 秒なので、それより短くする）。app は `restartPolicy` を持たない（無いか `enabled=false`。起動を拒んだ時は task を止め、service に見せる）。ECS は non-essential の container を、`restartPolicy` があり、かつ container が終了した時だけ起こし直す（UNHEALTHY では起こし直さない。`restartAttemptPeriod` より早く終わったものも起こし直さない）。image は `infra/ecs/clamav` の派生 image を使う: 公式 image の入口は読取り専用の root filesystem では始まらず、最後が `tail -f /dev/null` で clamd が落ちても container が終わらない（2026-11-29 に clamav-docker の source で確認）。派生 image は自前の入口で、clamd の終了を container の終了にする。入口は設計の一部なので、`clamav` の `command`・`entryPoint`・`workingDirectory` の上書きも拒む。
  - `clamav` の署名の鮮度: 入口は起動のたびに freshclam を1回動かし、その後の鮮度だけで clamd を起こすかを決める。main と daily の署名があり、daily の作成時刻が `CLAMAV_MAX_SIGNATURE_AGE_HOURS`（既定 120。1〜168）時間以内なら、取得に失敗していても WARN を出して起動する。既定の 120 時間は、上流の daily の公開が数日止まることがあり（2025-11 に約 84 時間）、短くすると外向きの経路が正常でも upload が止まるため。daily が 48 時間（上限をそれより短くした時はその上限）より古ければ、起動の時と、その後は超えている間だけ1時間ごとに、固定の語 `[ses-clamav] WARN signature-age` を出す。署名が無い・古い時は、取得が成功と報告されても（配布元の 429・cool-down では何も更新せずに成功になる）起動せずに待つ。`clamav` の environment に置けるのはこの値と `CLAMAV_PRIVATE_MIRROR`（社内の mirror）・`CLAMAV_HTTP_PROXY_SERVER`／`CLAMAV_HTTP_PROXY_PORT`（認証の無い proxy。2つを揃える）だけで、validator が形も見る。`CLAMAV_PRIVATE_MIRROR` に公式の配布元（`*.clamav.net`）は指定できない（freshclam が拒む）。secret は渡せないため、認証の要る proxy には `freshclam.conf` を変えた image を build する。clamd を止めるのは起動の時の鮮度だけなので、動いている間の古さは `WARN signature-age` を監視する。
  - log: 両 container とも `awslogs` で、`awslogs-group`・`awslogs-region`・`awslogs-stream-prefix`（Fargate では必須）があり、`awslogs-create-group` が無いか `false` であること（両 mode）。log group は IaC か手順で、保存期間を付けて task より先に作る。管理 policy `AmazonECSTaskExecutionRolePolicy` は `logs:CreateLogGroup` を含まず（2026-11-29 に AWS の文書で確認）、task が作った log group は保存期間が無期限になる。offline の compose と `infra/local-aws` はこの雛形を使わない（local-aws は log group を自分で作る）ため、拒んでも影響しない。
  - backup の書込み静止（runbook §1.0 の31〜41。RB-QUIESCE）: `BACKUP_QUIESCE_ENABLED` が environment に1つあり、雛形の mode では `true` で ticket が無く、実値の mode では `true`（ticket 無し）か、`false` と形式 `^[A-Z][A-Z0-9]+-[0-9]+$` の `BACKUP_QUIESCE_DISABLED_TICKET` の組（停止口）であること。`BACKUP_QUIESCE_*` が文書の綴りで environment にあり（secrets・`APP_BACKUP_QUIESCE_*` 等の正規名・`SPRING_APPLICATION_JSON` の `app.backup-quiesce` は FAIL）、時間の値が `<整数><単位>` で範囲と相互の関係を満たすこと。app の `healthCheck.startPeriod` が `BACKUP_QUIESCE_STARTUP_WAIT_MAX`（既定 60 秒）＋120 秒以上、`stopTimeout` が `SHUTDOWN_TIMEOUT`（既定 30 秒、environment に置く）＋60 秒以上であること（`SPRING_LIFECYCLE_*` の正規名で停止の時間を変えるのも FAIL）。
  - 初回起動の設定（runbook §4・§4.2）: `APP_SCHEDULING_ENABLED=false`、`SECURITY_BOOTSTRAP_ENABLED=true`、`SECURITY_BOOTSTRAP_EXPIRES_AT`、空の `BREAK_GLASS_USERNAMES`、空の `PRIVACY_TRUST_KMS_ANCHOR_FILE` であること（旧い機能スイッチと、画面の設定へ移したか廃止した値は両 phase で拒否される）。
- 検査の mode は2つある。証跡は既定で OS の一時 directory の下に新しく作り、repository には書かない（`-EvidenceRoot` で変えられる）。証跡には設定の名前と期待した状態を書き、設定の値（ID・host・ARN 等）は書き写さない。
  - `-Mode Template`（既定）: repository の雛形（placeholder のまま）を検査する。
  - `-Mode Actual -TaskDefinitionPath <file>`: 実値を入れた定義（登録する JSON、または `aws ecs describe-task-definition` の出力）を検査する。placeholder が残っていないこと、2つの image が registry digest（`@sha256:<64桁>`）で固定されていること、EFS の ID が実在の形式であること、scraper 口座が `admin`・break-glass 名でないこと、`_offlineAcceptanceNotes` を消してあること（ECS は未知の field を拒否する）も見る。
    - `-Phase Initial`（既定）: 初回起動。期限は offset 付きで、現在から24時間以内の未来（越えると FAIL。起動の直前に設定して照合する）。
    - `-Phase Steady -Scheduler Enabled|Disabled`: runbook §5.5 以後（bootstrap の設定を外し、`BREAK_GLASS_USERNAMES` がちょうど1名（`admin` と別の緊急の口座）、`PRIVACY_TRUST_KMS_ANCHOR_FILE` は空か読取り専用の mount の下の file）。`-Scheduler` は必須で、`APP_SCHEDULING_ENABLED` の期待値を指定する: scheduler の有効化（runbook §4 の「schedulerは」の条件。人の署名は条件ではない）の前と、release の drain 用 revision（runbook §2 の2）は `Disabled`（`false` だけを通す）、有効化の後の常態へ戻す revision は `Enabled`（`true` か未設定を通す）。§5.7 の bootstrap 再開は対象外。
  - PowerShell 7.5 以降か Windows PowerShell 5.1 で実行する（7.0〜7.4 の `ConvertFrom-Json` は ISO-8601 の文字列を日時に変えて offset を落とすため、`SECURITY_BOOTSTRAP_EXPIRES_AT` の検査で止まる）。内蔵の負例自己検査は、実行中と同じ PowerShell で子 process を起こすため、pwsh の無い 5.1 だけの環境でもそのまま動く（`-SkipInlineNegativeSelfTest` で省ける）。
  - validator を変えたときは `offline/test-validate-task-definition.ps1` で規則ごとの正例・負例を流す（雛形から作った定義を一時 directory に書いて validator を子 process で動かし、期待した PASS と FAIL の文言を照合する。pwsh と Windows PowerShell 5.1 の両方で `0 mismatched` になること。CI では動かない）。2つの script は、BOM の無い file を Windows PowerShell 5.1 が ANSI の code page で読むため、ASCII だけで書く（`ProductionTaskDefinitionTemplateTest` が検査する）。child process への引数は引用符で囲むため、空白を含む path でも動く。
- 次の点に注意する。
  - reviewer fingerprint の鍵（§1.0 の23〜25）を OS 環境変数で渡すときは、tenant一覧 `COMPLIANCE_GATE_FINGERPRINT_KEY_TENANTS` も要る。環境変数の名前からは tenant を列挙できないためである。
  - `BREAK_GLASS_USERNAMES` は、bootstrap の初回起動では空にする。runbook §5.5 でちょうど1名（`admin` と別の緊急の口座）にする。
  - ログインの方式（runbook §1.0 の43）: OIDC の方式は `task-definition.prod.json`（`LOGIN_MODE=OIDC`）、LOCAL の方式は `task-definition.prod.local-login.json`（`LOGIN_MODE=LOCAL`。IdP の設定を持たない）を雛形にする。LOCAL の雛形の照合は `-TaskDefinitionPath infra/ecs/task-definition.prod.local-login.json` を付ける。`OIDC_ENABLED`・`LOCAL_LOGIN_ENABLED` は置かない（方式から導く。照合も起動も拒否する）。
  - 配備の設定による緊急の入口（runbook §5.4）: `EMERGENCY_ACCESS_EXPIRES_AT`・`EMERGENCY_ACCESS_TICKET` は既定では置かず、開く時だけ2つをそろえて environment に置く（照合は `-Phase Steady` だけで通す）。
  - `INTEGRATION_HUB_BOUND_TENANT_ID` は雛形に入っており（値は `default`）、validator が無い・形式の外の値（前後の空白を含む）・secrets への配置・正規名や `SPRING_APPLICATION_JSON` での指定を FAIL にする。値は配備の tenant（単一 tenant では `OIDC_TENANT_ID` と同じ `default`）で、初回の起動から全ての起動で同じ値にする（SRE-10。runbook §1.0「起動は止めないが運用で設定するもの」。将来 `NF05_OUTBOUND` を開く時の OFF の記録の指紋に使う）。`OIDC_TENANT_ID` との一致は照合せず、app 自体は無くても起動する。
  - `OIDC_ACCEPTED_MFA_AMR`・`OIDC_ACCEPTED_MFA_ACR`（IdP が返す `amr`／`acr` の許可値）は任意の設定で、雛形には入れていない。既定（`mfa,otp,fido,fido2`／空）から変える時だけ environment に足す（指定すると既定を置き換える。多要素を意味しない値と、両方を空にすることは、app の起動時検査と validator が拒否する。それ以外の強さは人が確かめる。runbook §1.0 の「IdP が返す多要素の保証の値」）。
  - 雛形は `FREEE_ENABLED=false` で、freee の4項目を載せていない。freee を使うときは `true` にし、4項目（§1.0 の27〜30）を足す。足さないと起動しない。
  - `TZ=Asia/Tokyo` は必須である（runbook §1.0・§4）。image も `TZ` と `-Duser.timezone=Asia/Tokyo` を持つ。`JAVA_TOOL_OPTIONS` を上書きするときは `-Duser.timezone=Asia/Tokyo` を残す。validator はどちらが欠けても Fail する。
  - `RESUME_LEDGER_COPY_ALIGNMENT_ENABLED=false` は、副本の保存年数と処分の方針（V197）を企業が決めるまでの値である。決めた後に `true` にする（runbook §4.3）。
  - 雛形は初回起動の値である（`APP_SCHEDULING_ENABLED=false`、`SECURITY_BOOTSTRAP_ENABLED=true`、期限は placeholder）。`SchedulingConfig` は `APP_SCHEDULING_ENABLED` が無いと scheduler を動かすため、消さない。runbook §5.5 で bootstrap の2項目を外して break-glass 2名を入れ、scheduler は runbook §4 の「schedulerは」の条件を満たした後に `true` にする（人の署名は条件ではない）。
  - アプリ image は ECR の private repository から registry digest で配る（2026-11-18 決定。runbook §1.4・§1.6 の5）。docker save/load の決定 XB-10 は backup tool image だけの決定である。ClamAV の image も ECR へ写して digest で固定するのは RB-DEPLOY の初期設計で、SRE が確かめる。
  - ClamAV を同じ task の sidecar で動かし task の memory を増やすことは 2026-11-18 の決定である（runbook §1.6 の6）。task と container の大きさ、essential にしないこと、読取り専用の root filesystem と bind volume、ECR への写しは RB-DEPLOY の初期設計で、SRE が確かめ実測で見直す。signature の更新経路・health の command・`TCPAddr 127.0.0.1`・停止中の upload の再scan等は runbook §1.6 の6 にある。
  - NF07 の trust 文書は EFS に置き、app は読取り専用で mount する（2026-11-18 決定。runbook §1.6 の11。path `/app/privacy-trust` と別の access point は初期設計）。第1期は `PRIVACY_TRUST_KMS_ANCHOR_FILE` を空のままにする。読取り専用の mount は app の container だけの制約で IAM の境界ではない（task role の credential は clamav にも渡る）。EFS の file system policy（access point ごとの `ClientMount`・`ClientWrite`。backup・restore の主体を含む）、backup が uploads と staging を同じ mount で使う access point（POSIX user は app と同じで、backup の読取り専用は compose の `:ro` だけによる）、task role の最小権限は Security が確かめる（runbook §1.6 の11 の (a)〜(f)。validator は見ない）。
  - upload root は `UPLOAD_BASE_PATH=/app/uploads/current` にする（2026-11-18 決定 A。runbook §1.6 の11 (f)）。`current` は uploads の access point の root の下の相対・単段の symlink（初回は `current -> v0`）で、app の初回起動より前に `v0` と一緒に作る（無いまま起動すると app が実体の directory として作り、pointer が黙って失われる）。起動前の確認は runbook §4。validator は値を見るが、EFS の中身は見ない。
  - 登録する前に `_offlineAcceptanceNotes` を消す（ECS は未知の field を拒否し、実値の mode も FAIL にする）。

## 移行用の image（migrator）の task definition

DB の作成・更新・事後の確認を行う one-off task（`Dockerfile` の target `migrator`。企業の IT 向けの手順は `ops/migrator/README.md`）の雛形は `task-definition.migrator.json` で、app の task definition とは family・executionRole・secret を分ける（app の `command`・`entryPoint` の上書きは従来どおり禁じる。`command` を持てるのは移行用の image の雛形だけ）。同じ image の別の仕事は、秘密と role を分けた別の雛形にする。

| 雛形 | 仕事 | 秘密 | EFS・task role | 検査 |
|---|---|---|---|---|
| `task-definition.migrator.json` | DB の作成・更新・確認（`migrate`・`verify`・`journal …`） | 移行用の利用者 | 無し | `-Purpose Application`（既定）・`Journal` |
| `task-definition.migrator-admin.json` | schema と DB の利用者（`db accounts`・`journal accounts`） | **RDS の master**（この雛形だけ）と、作る利用者の password（替える時だけ `AWSPENDING` の版の revision。保全の記録の DB 用は、app 用の secret の `username`・`password` を今の値で両方渡し、`--app-user` はその `username` と照合する） | 無し | `-Purpose Admin`・`JournalAdmin` |
| `task-definition.migrator-ops.json` | file の保存先と network の確認（`uploads`・`net preflight`） | app の DB の利用者 | app と同じ EFS の access point。EFS の IAM の認可のための task role | `-Purpose Ops` |

- `offline/validate-migrator-task-definition.ps1`（`-Mode Template`／`-Mode Actual -TaskDefinitionPath <file>`。保全の記録の DB 用は `-Purpose Journal`）が、container が1つ・読取り専用の root・書込みは `/tmp` だけ・EFS と port と health check が無い・`stopTimeout` 120・`entryPoint` の上書きが無い・`command` が `help` だけ（接続するつもりの DB は run-task の command で渡し、task definition に書かない。雛形の `_commandExamples` は既知の命令と引数だけ）・環境変数と secret の名前が移行用のものだけ・`FLYWAY_URL` が `sslMode=VERIFY_IDENTITY` で許す属性だけ・task role が無く executionRole が app（`-Mode Actual` では `-AppExecutionRoleArn` で渡す ARN）と別・log が `non-blocking` で `max-buffer-size` 25m、を確かめる。
- 変えた時は `offline/test-validate-migrator-task-definition.ps1` を pwsh と Windows PowerShell 5.1 の両方で流す（CI の `release-artifact-guard` も pwsh で流す）。

## Probe 規約

- ECS container healthCheck → `/actuator/health/liveness`
- ALB Target Group → `/actuator/health/readiness`（**DEFERRED** until real AWS）

## 納品する JAR と image

- image に入れるのは release の JAR（`mvn -B clean package -Prelease -DskipTests -Drevision=<版> -Drelease.commit=<12桁の hash>`。名前は `ses-manager-pro-<版>-release.jar` で、既定の package の JAR とは別の名前になる）。`build-image.ps1` は `-Prelease` で作り（worktree が dirty なら止まる。`-AllowDirtyWorktree` で試す時は commit を `unknown` とし、`image-lock.json` に記録する）、`assert-release-jar.ps1` が MANIFEST の印・commit と開発用の資産の無いことを確かめてから image を作る（`target` に release の JAR が2つ以上あれば止まる）。JAR の中の時刻は固定（2000-01-01）なので、静的な資産の `Last-Modified` は全ての版で同じになる。今は Spring Security が `no-store` を付けるため影響しないが、静的な資産の cache を有効にする時は、版を URL に含める等にする（そのままでは古い JS が使われ続ける）。開発の seed の SQL（`db/migration-dev`）・`application-dev.yml`・`pom.xml`・H2 を持たず、MANIFEST に `SES-Release-Artifact: true`・`SES-Product-Version`・`SES-Product-Commit` を持つ。この印を持つ JAR は、有効な profile がちょうど `prod` だけの時にしか起動しない（設定し忘れ・`prod,staging` 等の併用・`SPRING_PROFILES_DEFAULT` だけの指定も、context を作る前に拒む。`ReleaseArtifactProfileGuard`）。版の既定は `1.0.0-SNAPSHOT` のまま。
- `.dockerignore` は既定で全て除き、context に入るのは `target/ses-manager-pro-*-release.jar` と `infra/rds-ca/global-bundle.pem` だけである（既定の package の JAR は COPY できない）。
- 両方の image は、RDS の証明書の束（`infra/rds-ca/global-bundle.pem`。更新の手順は `infra/rds-ca/README.md`）から作った truststore `/app/rds-ca/rds-ca.p12`（0444・root 所有）を持つ。app の `DB_URL` と移行用の image の `FLYWAY_URL` は、これを使って RDS の証明書を検証する。
- CI の `release-artifact-guard` が JAR を開いて確かめ（`scripts/release/release-artifact-guard.sh`。自己検査は `release-artifact-guard-test.sh`）、image を build して、読取り専用の root filesystem・uid 10001・`/tmp` だけの volume で書けることと、`prod` 以外で起動しないことを実 container で確かめる（`verify-release-image.sh`）。実 Fargate の証拠ではない。JAR に残る内部の文字列（`.kiro/`・`C:\Users`・`dev-only-change-this`）は `release-artifact-allowlist.txt` の「種類・件数・path」と一致しなければ失敗する（増えても減っても）。
- ClamAV の派生 image は `infra/ecs/clamav` を context に build する（`docker build infra/ecs/clamav`。base は `CLAMAV_BASE` の既定で digest に固定し、digest の無い値では build が失敗する）。workflow `ClamAV image`（`.github/workflows/clamav-image.yml`）の `clamav-image-guard` が build し、雛形と同じ条件で動かして、起動・3310 を 127.0.0.1 だけで受けること・EICAR の検出・停止・clamd の終了・network の無い起動を確かめる（`verify-clamav-image.sh`。入口の判定は `clamav-entrypoint-test.sh` が stub で確かめる）。署名の配布元と Docker Hub に届くことが要るため、関係する file を変えた時と手動（`workflow_dispatch`）だけで動く別の workflow にしており、必須の check にはしない。配備する commit では手動で動かして成功を記録する。同じ digest の同梱の署名は日が経つと古くなり、鮮度の上限を越えるとネットワーク無しでは起動しない。release のたびに digest を更新し、base も自前の registry へ写す（tag が別の digest へ移ると、古い digest は tag を失う）。

## ビルド & 検証

```powershell
pwsh infra/ecs/build-image.ps1
pwsh infra/ecs/offline/verify-offline-sim.ps1
pwsh infra/ecs/offline/validate-task-definition.ps1
# 実値を入れた定義（runbook §4・§5.5）
pwsh infra/ecs/offline/validate-task-definition.ps1 -Mode Actual -Phase Initial -TaskDefinitionPath <file> -EvidenceRoot <repository外のdirectory>
pwsh infra/ecs/offline/validate-task-definition.ps1 -Mode Actual -Phase Steady -Scheduler Disabled -TaskDefinitionPath <file> -EvidenceRoot <repository外のdirectory>   # scheduler の有効化の前・drain 用
pwsh infra/ecs/offline/validate-task-definition.ps1 -Mode Actual -Phase Steady -Scheduler Enabled -TaskDefinitionPath <file> -EvidenceRoot <repository外のdirectory>    # 有効化の後の常態
# pwsh の無い Windows PowerShell 5.1 だけの環境
powershell -NoProfile -ExecutionPolicy Bypass -File infra/ecs/offline/validate-task-definition.ps1 -Mode Actual -Phase Initial -TaskDefinitionPath <file> -EvidenceRoot <repository外のdirectory>
```

## OUT-OF-SCOPE / DEFERRED

ECS-ACTUAL, ECR, IAM actual, ALB actual, CloudWatch actual, EFS actual, SBOM/vuln scan (BLOCKED-TOOLING)

## P3 OPEN

apt パッケージ版は再ビルド日で drift し得る。ベースイメージ再設計は本バッチ対象外。
