# DB の作成・更新（移行用の image）

製品の DB を作り、更新し、正しく作られたことを確かめるための image です。source code・build の道具・DB の client は要りません。
app と同じ製品の JAR を使い、AWS では ECS の one-off task（1回だけ動く task）として実行します。**app は DB の表を作らず、変えません**。
app の起動の log に「[schema guard] DBのschemaがartifactと一致しないため起動を中止します」と出た時も、この image の `migrate` を実行します。

DB の利用者の作成（8 章）・file の保存先（9 章）・network の確認（10 章）・DB を過去の時点に戻した後の準備（11 章）も、同じ image の別の命令で
行います。

1回の実行は「条件の検査（読取りだけ）→ DB の変更 → 事後の確認」の順に進みます。検査に1つでも不合格があれば、DB を変えずに終わります。

> **schema を削除してよいのは、証拠の `recovery.recreateSchema` が `true` の時だけです**（失敗した初回の作成で、業務の data が無いと
> 分かった時だけ `true` になります）。それ以外では、失敗しても schema を削除しないでください。**`recovery.rerunAsIs` が `false` の時は、同じ命令を
> もう一度実行しないでください**（6 章）。証拠の最後の行が無い時・どうすればよいか分からない時は、**まず `verify` を実行して**状態を確かめます
> （合格した時に作業の印を消すほかは、DB を変えません）。

## 1. 命令

接続先を間違えないために、DB へ接続するどの命令にも `--expect-host=<接続するつもりの DB の host>` と `--expect-schema=<schema>` が必要です。task definition の
接続の設定と違えば、接続しません。**値は task definition から写さず、実行する人が AWS の画面などで確かめた値を書きます**（丸ごと貼り間違えた時に
気付けるように）。port が 3306 でなければ `host:port` と書きます。下の表では省きます。

| 命令 | すること |
|---|---|
| `help` | 使い方を表示する |
| `migrate --mode=fresh` | 空の schema に DB を作り、事後の確認を行う（初回だけ） |
| `migrate --mode=upgrade --from-version=<今の DB の版>` | 動いていた DB を、この製品の版へ更新し、事後の確認を行う |
| `verify --mode=fresh` | 事後の確認だけを行う（初回の作成の直後、app を起動する前） |
| `verify --mode=upgrade` | 事後の確認だけを行う（app を使い始めた後。app が動いていても実行できる） |
| `journal migrate --mode=fresh` ＋下の2つ | 保全の記録の DB を作り、事後の確認を行う |
| `journal migrate --mode=upgrade --from-version=<今の版>` ＋下の2つ | 保全の記録の DB を更新し、事後の確認を行う（7 章の準備が要る） |
| `journal verify --mode=fresh` ＋下の2つ | 保全の記録の DB の事後の確認だけを行う（記録を始める前。始めた後は `--mode=upgrade`） |
| `db accounts create` ＋ 8 章の引数 | schema と DB の利用者を作り、権限を決めた物とちょうど同じにする（master で実行する。何度実行しても同じ） |
| `db accounts check` ＋ 8 章の引数 | schema と利用者と権限、余分な利用者を確かめる（master で実行する。読むだけ） |
| `journal accounts create` ＋下の2つと 8 章の引数 | 保全の記録の DB の schema と利用者を作る（app 用の利用者は、`journal migrate --mode=fresh` の後に作る。8.6） |
| `journal accounts check` ＋下の2つと 8 章の引数 | 保全の記録の DB の schema と利用者を確かめる（読むだけ） |
| `uploads init` ＋ 9 章の引数 | 空の file の保存先（EFS）に、初回の形を作る（app を初めて起動する前に1度だけ） |
| `uploads status` ＋ 9 章の引数 | file の保存先の形・所有者・書込みの可否を確かめる（読むだけ） |
| `net preflight` ＋ 10 章の引数 | app が使う相手（DB・IdP・mail・ウイルスの検査・外の HTTPS）と file の保存先へ届くかを確かめる |
| `uploads verify` ＋ 9 章の引数 | DB が参照する全ての file と、保存先の実体を照合する（どちらも読むだけ） |
| `restore advance-ids` ＋ 11 章の引数 | DB を過去の時点に戻した後、app を起動する前に、全ての表の ID の続きを、戻す前の値より先へ進める（何度実行しても同じ） |
| `restore lost-records` ＋ 11 章の引数 | 戻す前の古い DB にだけある登録の ID と、請求書・契約・見積・受注・お問い合わせの番号を一覧にする（どちらの DB も読むだけ） |

- `journal` の命令には `--app-db-host=<業務の DB の host>` と `--app-server-uuid=<業務の DB の server_uuid>` も必要です。
- 引数は `--名前=値` の形だけです。知らない引数・重複・余分な語があれば何もしません。事後の確認を省く引数はありません。
- `--app-user=<app 用の DB の利用者>` を `migrate`・`verify` に足すと、その利用者で login できることと権限を、変更の前と後に確かめます
  （環境変数 `APP_DB_PASSWORD` が必要です）。
- `--from-version` と `server_uuid` は、前の実行の証拠（5 章）の `schema.latestVersion` と `server.serverUuid` の値です。**証拠と違う値を、
  通るように書き換えて続けないでください**。

## 2. 準備

### 2.1 DB（RDS for MySQL 8.4）

DB parameter group（family `mysql8.4`）に次を設定し、DB instance に関連付けて再起動します。検査で値を確かめます。

| parameter | 値 | 理由 |
|---|---|---|
| `time_zone` | `Asia/Tokyo` | 業務の時刻。snapshot から戻した直後は UTC に戻ることがある |
| `log_bin_trust_function_creators` | `1` | 専用の利用者で trigger を作る |
| `binlog_format` | `ROW` | 変更の記録を行の単位で残す |
| `sql_mode` | `ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE,ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES` | MySQL 8.4 の既定の全て。明示して設定する |
| `character_set_server` | `utf8mb4` | 文字集合 |
| `collation_server` | `utf8mb4_unicode_ci` | 照合順序（MySQL 8.4 の既定の `utf8mb4_0900_ai_ci` でもよい） |
| `require_secure_transport` | `1` | 暗号化していない接続を受け付けない |
| `innodb_print_all_deadlocks` | `1` | 行の待合いの行き詰まりを error log に残す（原因の調査に使う） |
| `wait_timeout` | `28800` 以上 | 変更の間や lock を待つ間に、使われていない接続が切られるのを防ぐ |
| `sql_require_primary_key` | `0` | 作業用の一時的な表に primary key が無い |
| `init_connect` | 空 | 接続のたびに設定を変えない |
| `general_log` | `0` | 有効にすると、初期管理者の password の hash が log に残る |
| `lower_case_table_names` | `0` | DB instance を作る時だけ決められる |

**初期管理者の password の hash が DB の log に残る経路は、`general_log` のほかにもあります。** 作業の間は、次を確かめてください（検査は
`slow_query_log` と `long_query_time` の値を記録するだけで、合否にしません）。

- slow query log: `long_query_time` を `0` にしない（全ての SQL が残る）。残す先の log group の閲覧を管理者に限る。
- 監査の plugin（`MARIADB_AUDIT_PLUGIN`）・Database Activity Streams: SQL の文を残す設定なら、作業の間だけ `QUERY` を外すか、残す先の閲覧を
  管理者に限る。

schema と利用者は、DB の管理者（master）で作ります。RDS の初期 database の機能では作りません（文字集合が違うため）。**通常は 8 章の
`db accounts create` で作ります**（login を許す接続元も絞ります）。下は、作られる物を SQL で書いたものです。

```sql
CREATE DATABASE ses_manager_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- 接続元（下の 10.0.0.0/16）は、8 章の --client-cidr と同じ範囲にする。違う接続元（% など）で作ると、8 章の命令は使えない
-- DB の変更に使う利用者（この image だけが使う）。作った trigger の所有者になるため、削除・作り直し・改名をしない
CREATE USER 'ses_migrator'@'10.0.0.0/16' IDENTIFIED WITH caching_sha2_password BY '<12 文字以上の、無作為に生成した値>' REQUIRE SSL;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE, CREATE TEMPORARY TABLES,
  CREATE ROUTINE, ALTER ROUTINE, EXECUTE, TRIGGER ON ses_manager_db.* TO 'ses_migrator'@'10.0.0.0/16';

-- app が使う利用者（DB を変更する権限を渡さない）
CREATE USER 'ses_app'@'10.0.0.0/16' IDENTIFIED WITH caching_sha2_password BY '<12 文字以上の、無作為に生成した値>' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE ON ses_manager_db.* TO 'ses_app'@'10.0.0.0/16';
```

`ses_migrator` の権限が上の 14 とちょうど同じでなければ実行できません（多くても少なくても拒みます）。直す時は `GRANT` と `REVOKE` を使い、
**利用者を削除・作り直し・改名しないでください**（trigger の所有者がいなくなり、業務の書込みが失敗します）。master の利用者・role の付いた
利用者・DB 全体への権限を持つ利用者も拒みます。

この権限では event（保全の記録の DB では trigger・routine・event）が見えません。検査は「確かめていない」と記録するので、DB の管理者の接続で
`information_schema` の `events`（`triggers`・`routines`）を見て、無いことを確かめてください。

### 2.2 task definition

雛形は `infra/ecs/task-definition.migrator.json` です。app とは別の family・別の executionRole・別の secret にします。

- image は digest で指定します。entryPoint は変えません。**command は `help` のまま登録し**、実行の時に上書きします（接続するつもりの DB を
  task definition に書くと、丸ごと貼り間違えた時に気付けません）。
- `stopTimeout` は 120（上限）、書込みのできる path は `/tmp` だけ、port・health check・EFS は使いません。
- log の `mode` は `non-blocking`、`max-buffer-size` は `25m` です（log の基盤が遅くても、DB の変更を待たせないため）。
- 登録の前に、値の誤りを確かめられます。
  `pwsh infra/ecs/offline/validate-migrator-task-definition.ps1 -Mode Actual -TaskDefinitionPath <登録する JSON> -AppExecutionRoleArn <app の executionRole の ARN> -AdminExecutionRoleArn <8 章の task の executionRole の ARN>`
  （保全の記録の DB 用は `-Purpose Journal` を足します。4 つの task の executionRole が全て別で、master の secret が 8 章の task だけにあることを確かめます）

### 2.3 環境変数

| 名前 | 置き場所 | 内容 |
|---|---|---|
| `FLYWAY_URL` | environment | `jdbc:mysql://<host>:3306/<schema>?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit&serverTimezone=Asia/Tokyo`（下の注意） |
| `FLYWAY_USER` | secrets | DB の変更に使う利用者（2.1 の `ses_migrator`） |
| `FLYWAY_PASSWORD` | secrets | 上の利用者の password（12 文字以上） |
| `ADMIN_INITIAL_PASSWORD` | secrets | 初期管理者 `admin` の最初の password の平文（下の注意） |
| `FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH` | secrets | 上の代わりに BCrypt の hash を渡す場合だけ。**両方は渡せません** |
| `APP_DB_PASSWORD` | secrets | `--app-user` を使う時と、8・9 章の命令。app 用の利用者の password（12 文字以上。`journal accounts` では、保全の記録の DB の app 用の利用者の password） |
| `APP_DB_USERNAME` | secrets | `uploads verify`・`net preflight`・`journal accounts`。app 用の利用者（app の secret と同じ物。`journal accounts` では保全の記録の DB の app 用の secret の `username` で、`--app-user` がこれと違えば止まる。8.6） |
| `DB_MASTER_USERNAME` | secrets | `db accounts`・`journal accounts` だけ。RDS の master の利用者（RDS が管理する secret の `username`） |
| `DB_MASTER_PASSWORD` | secrets | 同じ secret の `password` |
| `MIGRATOR_DB_PASSWORD` | secrets | `db accounts`・`journal accounts` だけ。DB の変更に使う利用者を作る時の password（`FLYWAY_PASSWORD` と同じ値の secret） |
| `SES_MIGRATOR_IMAGE_DIGEST` | environment | 任意。実行した image の digest（`sha256:` と 64 桁）。証拠に写すだけで、image の中からは確かめられません |

これ以外の `FLYWAY_` で始まる名前、`SPRING_`・`LOADER_`・`LOGGING_`・`LOGBACK_` で始まる名前、`JAVA_TOOL_OPTIONS`・`JDK_JAVA_OPTIONS`・
`_JAVA_OPTIONS`・`CLASSPATH`・`EXPECTED_DB_HOST`・`EXPECTED_SCHEMA` が1つでもあれば実行しません。`journal migrate`・`journal verify` には、
初期管理者と app の password も渡せません（`journal accounts` は、保全の記録の DB の app 用の利用者の password を受け取ります。8.6）。**master の secret を渡せるのは 8 章の命令だけ**です（別の task definition と executionRole にします）。

- **接続**: 通信の暗号化と接続先の証明書の検証（`sslMode=VERIFY_IDENTITY`）は必須で、弱くする設定はありません。RDS の証明書の認証局は
  image に入っています（`/app/rds-ca/rds-ca.p12`）。上の3つの `trustCertificateKeyStore…` をそのまま書いてください。`changeit` は公開されている
  証明書だけの file を読むための決まった値で、**この password は秘密として扱いません**（別の認証局を使う時も、認証局の証明書だけを入れた file にし、
  秘密鍵を入れない）。他に使えるのは `serverTimezone`・`connectionTimeZone`（`Asia/Tokyo` だけ）、`useUnicode`、
  `characterEncoding`、`connectTimeout`、`tcpKeepAlive` だけです。host は1つで、URL に利用者名・password・`#`・`%`・`+` は書けません。
- **初期管理者の password**: `--mode=fresh` では、平文か hash のどちらか一方が必要です。平文は Secrets Manager で無作為に生成し
  （12 文字以上・72 byte 以下・半角の英字と数字を含む・空白なし）、task の中で hash にします。広く知られた語を含む値は使えません。
  初期管理者は最初の login で password の変更を求められます。`--mode=upgrade` では渡さなくてかまいません（初期管理者の設定が済んで
  いることを DB で確かめ、済んでいなければ終了 code 4 で拒みます。更新の前後で初期管理者の password が変わっていないことも確かめます）。

## 3. 実行（one-off task）

### 3.1 初回の作成

1. network を確かめ（10 章の `net preflight`）、schema と DB の利用者を作る（8 章の `db accounts create`）。
2. DB の snapshot を取れること（自動 backup の保存期間が 1 日以上）と、app の ECS service の task 数が 0 であることを確かめる。
3. task を実行する。終わったら `db accounts check`（8.3）を実行し、app を起動する前に file の保存先を作る（9.1 の `uploads init`）。

```bash
aws ecs run-task --cluster <cluster> --launch-type FARGATE --task-definition ses-manager-migrator-prod:<revision> \
  --network-configuration 'awsvpcConfiguration={subnets=[<private subnet>],securityGroups=[<DB へ出られる security group>],assignPublicIp=DISABLED}' \
  --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["migrate","--mode=fresh","--expect-host=<DB の host>","--expect-schema=ses_manager_db"]}]}'
aws ecs wait tasks-stopped --cluster <cluster> --tasks <task の ARN>
aws ecs describe-tasks --cluster <cluster> --tasks <task の ARN> --query 'tasks[0].containers[0].[exitCode,reason]'
```

   上書きするのは `command` だけです。**`environment` を上書きしないでください**（接続先が、確かめた task definition と変わります）。
4. 終了 code が 0 であることと、log の証拠（5 章）を確かめ、保存する。
5. **成功したら、すぐに DB の snapshot を手で取る**（作業の間に一時的な表を使うため、ある時点への復元は次の snapshot から後だけを使います）。
6. app の ECS service を起動する。

### 3.2 更新

1. app の ECS service の task 数を 0 にし、全ての task が止まるのを待つ。
2. **DB の snapshot を手で取る**（失敗した時に戻す先。uploads も同じ時点のものを取る）。
3. `"command":["migrate","--mode=upgrade","--from-version=<今の DB の版>","--expect-host=…","--expect-schema=…"]` で実行する。
4. 終了 code が 0 であることと証拠を確かめ、もう一度 snapshot を取ってから、新しい版の app を起動する。

**作業の間、適用の記録の表（`flyway_schema_history`）を transaction の中で読まないでください**（進み具合は log で見ます。読んだままの接続があると、
作業の印を書けずに止まります。始める前なら終了 code 5 で何も変えず、終わりなら終了 code 7 で「全て適用済み・印だけ未更新」と出ます）。

app が止まっていることは、DB の中の instance の記録で確かめます（検査の時と、変更を始める直前の 2 回）。異常に止まった task の記録が残っている
時は、最後の生存の記録から 300 秒を待ってから実行し直してください。

### 3.3 実行中の task を止めない

DB の変更（表の追加など）は取り消せません。1つの変更の途中で process を切ると、途中までの変更が残ります。

- task の停止（SIGTERM）を受けたら、**実行中の1つの変更が終わるのを待ち、次の変更を始めずに止めます**（終了 code 6 と証拠）。変更を始める前なら
  変更せずに終わり、全ての変更が終わった後なら事後の確認まで行います。止めた後は 6 章に従います。**変更の境目で止まった更新も、続きから再開
  できず、snapshot から戻します**（境目で止まったことを後から確かめられないため。分かった上でそうしています）。
- ECS は停止の指示から `stopTimeout`（Fargate の上限は 120 秒）の後に強制終了します。1つの変更がそれより長ければ途中で切れます（終了 code 137、
  証拠の最後の行が出ない）。全ての変更が終わった後も、作業の印の更新・事後の確認・印を消すまでに 120 秒を越えることがあります（他の接続を待つ時。
  その時に強制終了しても、`verify` で続けられます）。**`migrate` の実行中に task を止めず、deploy や cluster の作業と重ねないでください**。
- 強制終了した時は、**まず `verify` を実行して状態を確かめ**、その `recovery.next` に従います（6 章）。変更の途中なら、DB に残った作業の印が、
  次の `migrate`・製品の app の起動・別の手段での DB の更新を止めます。
- 2 つの task を同時に実行しないでください。後の task は、検査か、lock を取った後の読み直しで拒まれ（終了 code 3 か 5）、先の task の続きを
  行うことはありません。その時に、動いている task の schema を削除しないでください。先の task の結果を確かめます。

## 4. 終了 code と対処

| code | 意味 | 対処 |
|---|---|---|
| 0 | 成功 | 証拠を保存し、snapshot を取る |
| 2 | 引数または環境変数の誤り | 表示された名前を直す。DB は変えていない |
| 3 | 対象の DB・DB の利用者・DB の設定が条件に合わない | DB は変えていない。**証拠の `recovery.next` に従う**。設定・権限・app の停止の不合格は「直し方」のとおりに直す。「作成済み」「前の更新が終わっていない」「確認が合格していない」と出た時は、その案内だけに従う |
| 4 | 初期管理者の password の指定が使えない | どちらか一方だけを渡しているか、長さ・文字・広く知られた語を確かめる。DB は変えていない |
| 5 | 別の作業が DB の変更を止めている | backup か別の DB の変更が終わるのを待ち、その結果を確かめる（「適用の記録の表を他の接続が使っている」と出た時は、その接続を終わらせる）。schema を削除しない |
| 6 | DB の変更が完了しなかった | 6 章。証拠の `recovery` に、次の行動が出る。そのまま再実行しない（8〜11 章の命令は、表の下） |
| 7 | 事後の確認が期待と違う | （8〜11 章の命令は、表の下）app を起動しない。証拠の `recovery.next` に従う。設定・権限の不合格は直して `verify` を実行し直し（`--mode` は下）、それ以外は証拠を製品の提供元へ送る |
| 8 | DB へ接続できない、または通信の暗号化の検証に失敗した | DB の起動・host・port・security group・利用者と password・証明書の認証局を確かめる。DB は変えていない |

**8〜11 章の命令（`db accounts`・`journal accounts`・`uploads`・`net`・`restore`）**も同じ code ですが、意味と対処はこちらです。どの場合も、**動いている app を
止めず、DB を snapshot から戻さず、schema と利用者を削除せず**、証拠の `recovery.next` だけに従います（6 章は使いません）。

| code | 8〜11 章の命令での意味 | 対処 |
|---|---|---|
| 3 | 対象（DB・利用者・file の保存先・比べる DB）が条件に合わない。何も変えていない | 直し方のとおりに直し、同じ命令を実行し直す |
| 5 | DB の変更か backup か、利用者を作る別の作業が動いている。何も変えていない | 終わってから、同じ命令を実行し直す |
| 6 | 利用者か保存先を作る途中、または ID の続きを進める途中で失敗した | 理由を直し、**同じ命令を同じ引数でもう一度実行する**（何度実行しても同じ結果になる） |
| 7 | 変更の後の確認か、確認・照合の命令の結果が期待と違う。届かない相手がある | 不合格の項目を直し、同じ命令を実行し直す |
| 1・137・143 など、または証拠の最後の行が無い | task が起動できなかったか、強制終了した | ECS の停止の理由を確かめ、**同じ命令を同じ引数でもう一度実行する**（何度実行しても同じ結果になる。6 章の「強制終了」は使わない） |

`verify` の `--mode`: 初回の作成の後で、app をまだ起動していなければ `fresh`、それ以外（更新の後・app を起動した後）は `upgrade` です。合わない形では
合格しません（どちらを使うかが `recovery.next` に出ます）。

これ以外の code（1・137・139・143 など）は、task が起動できなかったか強制終了しました。ECS の停止の理由と log を確かめ、証拠の最後の行が
無ければ 6 章の「強制終了」として扱います（8〜11 章の命令は、上の2つ目の表のとおり、同じ命令を実行し直します）。code が 0・3・7 なのに最後の行が無い時は、log の行だけが失われています。強制終了とは扱わず、`verify` で
状態を確かめます（合格すれば、そのまま進めます）。

log に `errorCode=BACKUP_DDL_FREEZE_LOST` の WARN が出た時は、作業の途中で DB の変更の lock が失われた可能性があります（作業の結果は終了 code の
とおりです）。**この作業の間に取られた backup・snapshot を復元に使わず、作業の後に取り直してください**。DB の接続を途中で切る中継が無いことも
確かめます。

## 5. 証拠（log の行）

- 検査は、1項目ごとに `SES_MIGRATOR_CHECK ` と1行の JSON が出ます。
- 最後の1行に、結果のまとめが `SES_MIGRATOR_RESULT ` と1行の JSON で出ます（成功でも失敗でも）。

どちらの行も保存してください。password・hash・接続の利用者名・URL は入っていません（`db accounts check` が見つけた、余分な利用者の名前だけは出ます）。log は INFO だけで、環境変数などで詳しくすることはできません。

検査の行（`SES_MIGRATOR_CHECK`）の項目:

| 項目 | 内容 |
|---|---|
| `phase` | before = 変更の前、after = 事後 |
| `group`・`title` | 何を確かめたか |
| `ok` | true = 合格、false = 不合格、null = 記録だけ（**合格ではない**。権限が無く確かめていない物を含む） |
| `observed` | 実測 |
| `fix` | 不合格の直し方 |

まとめの行（`SES_MIGRATOR_RESULT`）の項目:

| 項目 | 内容 |
|---|---|
| `command`・`mode`・`exitCode`・`result`・`meaning`・`message` | 命令と結果 |
| `product.version`・`product.commit`・`product.jarSha256` | 製品の版と、実行した JAR の SHA-256（納品の一覧の値と照合できる） |
| `product.releaseArtifact` | 納品された製品の JAR か |
| `image.digest` | 環境変数で渡した時だけ。`verified: false`（image の中からは確かめられない値） |
| `startedAt`・`finishedAt` | 開始と終了（日本時間） |
| `server.version`・`server.serverUuid`・`server.hostname`・`server.timeZone` | 接続した DB |
| `schema.latestVersion` | DB の最新の版。次の更新の `--from-version` に使う |
| `schema.appliedVersioned`・`schema.appliedRepeatable` | この実行で適用した変更の件数（版のある変更・繰返しの変更）。読めなければ空 |
| `schema.totalVersioned`・`schema.failedRecords` | 適用済みの変更の件数と、失敗の記録の件数 |
| `schema.tables`・`schema.views`・`schema.triggers`・`schema.routines` | 事後の確認の時の件数（見る権限の無い物は出さない） |
| `schema.uploads` | `uploads verify` の件数（9.3） |
| `schema.accountChanges` | `db accounts create` が行った変更の数（0 は、既に期待どおりだった） |
| `schema.journalBefore`・`schema.journalAfter` | 保全の記録の DB の更新の、前と失敗の後の記録の数（空は読めなかった） |
| `checks` | 検査の件数（`total`・`passed`・`failed`・`recorded`）と、不合格の題名 |
| `recovery` | 失敗した時だけ（下の表） |

`recovery` の項目（意味は終了 code によらず同じ）:

| 項目 | 内容 |
|---|---|
| `changedByThisRun` | この実行で DB を変えたか。`false` = 変えていない、`true` = 変えた、**空（null）= 確かめられない。`true` と同じに扱う** |
| `recreateSchema` | `true` の時だけ、schema を削除して空で作り直す |
| `rerunAsIs` | `true` の時だけ、理由を直した後に、作り直しも復元もせず、同じ命令を同じ引数で実行してよい |
| `next` | 次にすること（これだけに従う） |
| `startedMigrations`・`failedScript`・`failedLine` | この実行で始めた変更の数と、失敗した変更 |

## 6. 失敗した時の判断

> **この章は `migrate`・`verify`・`journal migrate`・`journal verify` だけのものです。** `db accounts`・`journal accounts`・`uploads`・`net` の失敗では、
> `changedByThisRun` が `true` や空でも、**snapshot から戻さず、schema を作り直さず**、4 章の2つ目の表と `recovery.next` に従います（`rerunAsIs` が `true`
> なので、直してから同じ命令を実行し直します）。

証拠の `recovery.next` に従います。記録の表（`flyway_schema_history`）とその comment を手で直さないでください。

- **`changedByThisRun` が `false` で `rerunAsIs` が `true`**: DB は変わっていません。理由を直して、同じ命令を実行し直します。
- **`changedByThisRun` が `false` で `rerunAsIs` が `false`**: DB は変わっていませんが、同じ命令を実行してはいけません。`next` に従います
  （作成済みの DB に `fresh` を実行した、前の更新が終わっていない、別の作業が動いている、など）。
- **`changedByThisRun` が `true` か空（null）**: 変わっています（空は、変わったかどうかを確かめられません）。**そのまま再実行しないでください**。
  - 初回の作成で `recreateSchema` が `true`: 業務の data はまだ無いので、schema を削除し、2.1 の `CREATE DATABASE` と同じ文字集合・照合順序で
    空で作り直します（利用者はそのまま）。原因を直してから `--mode=fresh` を実行します。
  - 更新: 作業の前に取った snapshot から戻し（uploads も同じ時点に揃える）、前の版の app を起動します。証拠の行を製品の提供元へ送ってください。
    **戻すまで、新しい版の app も前の版の app も起動しません**（起動して data が増えると、戻せなくなります）。
- **`migrate` の終了 code 7**: DB の変更は終わっています。snapshot から戻さず、schema も削除しません。不合格の項目を直して、変更に使った版の image で
  `verify` を合格させます。合格するまで app を起動しません。どうしても合格しない時は証拠を製品の提供元へ送り、直した変更を持つ新しい版の image を
  受け取って、**このまま `migrate --mode=upgrade` で更新します**（app を止め、先に snapshot を取ります。作り直しも復元も要りません。更新の後の確認が、
  全体を確かめます。初回の確認が合格していなければ、初回の確認も行います）。**同じ版の image の更新で、確認を飛ばすことはできません**（終了 code 3）。
- **強制終了（証拠の最後の行が無い）**: **まず、同じ image で `verify` を実行します**（`--mode` は 4 章）。
  - 合格: DB の変更は全て終わっていて、作業の印も消えました。作り直しも復元も要りません。
  - 終了 code 7: `recovery.next` に従います。変更の途中なら、初回の作成は作り直し、更新は snapshot から戻します。更新で、残りが繰返しの変更と確認だけ
    なら、**同じ image・同じ環境変数で、もう一度 `migrate --mode=upgrade` を実行して続けます**（戻すより安全な時だけ、そう案内します）。変更が始まって
    いなければ（途中で切れた跡が無ければ）、更新の手順（3.2。先に snapshot）で `migrate` を実行します。
  - 終了 code 5: まだ別の task が動いています。終わるのを待ちます。
- 変更の途中で終わった DB は、**`next` が案内した時だけ、案内された命令と `--from-version` の値で**続けます。自分で値を変えて続けることはできません。
  `migrate` の証拠と、後から実行した `verify` の案内が違う時は、**`verify` に従います**（`verify` は、その時の状態を読み直しています。**保全の記録の DB を
  戻す時は、7.1 の 4 も必ず確かめます**）。新しい版の app
  も、前の版の app も起動しません（起動の log に「[schema guard] DBの更新が途中で終わっているため起動を中止します」と出て止まります）。
- **「作業用の procedure が残っていない」が不合格の時**: 続きの実行で片付きます。片付かない時（続きの実行で、最後に記録された password の hash を
  渡した等）は、DB の管理者が、名前が `__ses_` で始まる procedure を `DROP PROCEDURE` で消し、`verify` を実行し直します。
- **`next` が「製品の提供元へ」と案内した時**: 作り直しも復元もせず、証拠の行を送ってください。

適用するものが無い更新は 0 件で成功します。`--mode=fresh` は空の schema にだけ動き、作成済みの DB では終了 code 3 で「削除しないでください」と出ます。

## 7. 保全の記録の DB（journal）

個人情報の保全（削除を止める記録）を使う時だけ要ります。**業務の DB とは別の DB instance** に作ります。

```sql
CREATE DATABASE privacy_journal CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
CREATE USER 'ses_journal_migrator'@'10.0.0.0/16' IDENTIFIED WITH caching_sha2_password BY '<12 文字以上の、無作為に生成した値>' REQUIRE SSL;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE ON privacy_journal.* TO 'ses_journal_migrator'@'10.0.0.0/16';
```

- DB parameter group: `innodb_flush_log_at_trx_commit` = 1、`sync_binlog` = 1、`default_storage_engine` = InnoDB。`sql_mode`・
  `character_set_server`・`collation_server`・`require_secure_transport`・`wait_timeout`・`sql_require_primary_key`・`init_connect`・
  `general_log`・`lower_case_table_names` は 2.1 と同じ。自動 backup の保存期間を 1 日以上にします（binlog が有効になります）。
- task definition は別の family にし、`FLYWAY_URL`・`FLYWAY_USER`・`FLYWAY_PASSWORD` をこの DB のものにします。初期管理者と app の password は
  渡しません。
- app が使う利用者は、表ごとの権限だけを持ちます。表を作った後に `journal accounts create --app-user=…` で作ります（8.6）。
- `--app-db-host` に業務の DB の host、`--app-server-uuid` に業務の DB の証拠の `server.serverUuid` を渡します。同じ host・同じ instance なら
  拒みます（`server_uuid` は snapshot から戻すと変わるため、両方を比べます。業務の DB を戻した後は、`verify` の新しい証拠の値を使います）。

### 7.1 保全の記録の DB の更新

この DB は保全の記録の**正本**です。app が動いたまま更新して失敗し、snapshot から戻すと、snapshot の後に始めた保全の記録が消えます（削除を止める
べき data が、止められなくなります）。

1. **app の全ての task を止める**（業務の DB の更新と同じ。この DB には app の稼働の記録が無いため、人が ECS で確かめます）。
2. **全ての task が止まった後に**、この DB の snapshot を手で取る。
3. `journal migrate --mode=upgrade …` を実行する。検査の後・変更の直前に記録が増えていれば、app が動いているとして止まります。
4. 失敗した時は、`schema.journalBefore` と `schema.journalAfter` が同じこと（作業の間に記録が増えていないこと）を確かめてから、snapshot から戻します。
   **増えていれば戻さず**、証拠の行を製品の提供元へ送ってください。**`journalAfter` が空（読めなかった）の時も戻さず**、製品の提供元へ送ります。
5. 保全の記録を1件でも始めた後は、この DB を作り直しません。

## 8. schema と DB の利用者（db accounts）

DB を作った後に1度だけ、RDS の master で実行します。以後の `migrate` と app は、ここで作った専用の利用者だけを使い、master を使いません。

### 8.1 準備

- password を2つ、Secrets Manager で無作為に生成します（12 文字以上 128 文字以下。`'`・`"`・`` ` ``・`\` と空白を除く半角の英数字と記号。
  master を含めて、全て別の値）。DB の変更に使う利用者の secret は `FLYWAY_PASSWORD`（2.3）、app の secret は app の task definition でも使います。
- master の password は RDS に管理させます（`ManageMasterUserPassword`）。secret の `username`・`password` を、task definition の secrets で
  `DB_MASTER_USERNAME`・`DB_MASTER_PASSWORD` に渡します。
- task definition の雛形は `infra/ecs/task-definition.migrator-admin.json` です。**master の secret を読めるのは、この task の executionRole だけ**にします。
  作業が終わったら、この role から master の secret を読む許可を外して構いません。

### 8.2 実行

| 引数 | 内容 |
|---|---|
| `--migrator-user=<名前>` | DB の変更に使う利用者（例 `ses_migrator`） |
| `--app-user=<名前>` | app 用の利用者（例 `ses_app`。保全の記録の DB では任意で、表を作った後に付ける。8.6） |
| `--client-cidr=<範囲>` | login を許す接続元。**app と移行用の task を動かす全ての subnet を含む** private な範囲。**最初から VPC の CIDR 全体**（例 `10.0.0.0/16`）を書く（下の注意） |
| `--rotate-password=migrator` か `app` | その利用者の password を、渡した値に替える（`create` だけ。8.4） |
| `--discard-old-password=migrator` か `app` | 渡した password だけを残し、他の password を使えなくする（`create` だけ。8.4） |

```
db accounts create --expect-host=<DB の host> --expect-schema=ses_manager_db --migrator-user=ses_migrator --app-user=ses_app --client-cidr=10.0.0.0/16
db accounts check  --expect-host=<DB の host> --expect-schema=ses_manager_db --migrator-user=ses_migrator --app-user=ses_app --client-cidr=10.0.0.0/16
```

**`--client-cidr` は、後から変えられません。**利用者は「名前と接続元」の組で、別の接続元の同じ名前が在ると命令は拒み、作った利用者を削除・改名すると
trigger が壊れます。1つの連続した範囲しか書けないので、task を動かす subnet は VPC の1つの CIDR の中に置き、その CIDR 全体を書いてください（後から足した
別の CIDR の subnet では、app も移行用の task も login できません）。範囲を広げる必要が出た時は、利用者を変えずに、製品の提供元へ問い合わせてください。

`create` は、検査（読取りだけ）が全て合格した時だけ変更を始め、最後に、それぞれの利用者で実際に接続して権限を確かめます。

- schema が無ければ、決めた文字集合と照合順序で作ります。在れば、違っていても変えません（終了 code 3）。
- 利用者がいなければ作ります（接続の暗号化を必須にし、決めた権限だけを付ける）。在れば、**この schema への権限の過不足と、暗号化の必須だけ**を直します。
  password は変えません。
- **利用者を削除・改名しません**。DB 全体への権限・他の schema への権限・role・渡せる権限・別の接続元の同じ名前が在れば、何も変えずに拒みます
  （終了 code 3。名前を間違えて、他の利用者の権限を剥がさないため）。正しい名前だと確かめたら、DB の管理者が直します。この schema への
  `ALL PRIVILEGES` も直しません（外すと、要る権限まで一緒に外れて app が止まるため。**要らない権限だけを外す REVOKE の文が、検査の行に出ます**。
  検査の行は JSON なので、`\` が `\\` と書かれています。実行する時は `\\` を `\` 1つに直してください。例 `ses\\_manager\\_db` → `ses\_manager\_db`）。
  この利用者だけの制限（password の期限・接続の数の上限・login の失敗での lock・password の再利用の制限）も、後から app が止まるので拒みます。
  拒む利用者には、渡された password での接続も試しません（login の失敗で lock される利用者を、動いている app ごと止めないため）。
- 変更を始める時は、DB の変更・backup の lock を取り、取った後でもう一度状態を読みます。検査の時と違えば、何も変えずに拒みます。
- 途中で失敗しても、**同じ命令をもう一度実行できます**（既に在る物は変えません）。期待どおりなら何も変えません（`schema.accountChanges` が 0）。

### 8.3 確認（check）

`check` は読取り専用の接続で、次を確かめます。`migrate` の後にも実行してください（DB の変更に使う利用者からは見えない物を、ここで確かめます）。

- schema の文字集合、利用者の形（接続元・暗号化・login の方式・lock）、権限が決めた物とちょうど同じこと。
- 匿名の利用者、誰でも使える（名前の無い利用者への）schema の権限、master の外の DB 全体を管理できる利用者がいないこと。DB 全体を管理できる権限は、
  強い権限（`SUPER`・`CREATE USER`・`GRANT OPTION` など）、`REPLICATION_APPLIER`・`CLONE_ADMIN` などの動的な権限、他の利用者として振る舞う権限
  （`PROXY`）、`mysql` の schema を書き換える権限です。利用者は**名前と接続元の組**で見ます（master と同じ名前でも、接続元が違えば別の利用者として数えます）。
- 決めた利用者と master を、**role として受け取った利用者**がいないこと（MySQL は利用者を role として渡せ、受け取った利用者は `SET ROLE` で同じ権限を
  使えます。何段に渡しても、最初の段で見つかります）。
- 決めた利用者の外に、この schema を書き換えられる利用者がいないこと。**DB 全体・schema・表・列・routine の単位の権限を全て見ます**。正当な物として
  除くのは次だけで、名前を記録します: backup の静止の要求の表（`sys_backup_quiesce_request`）への `INSERT`・`UPDATE`、保全の記録の DB の追記用の表の権限
  （`pj_head` の `INSERT`・`UPDATE`、`pj_event`・`pj_command`・`pj_action`・`pj_lease` の `INSERT`）。dump に要る schema の単位の `TRIGGER`・`EVENT` も除きます
  （作った本人の権限でしか動かないため）。権限を渡す権限（`GRANT OPTION`）は、schema の単位でも表の単位でも数えます。
- それ以外の利用者（読むだけの物など）は、名前を記録します。
- event・procedure・function が無いこと、trigger の所有者が DB の変更に使う利用者だけであること（保全の記録の DB では trigger も無いこと）。

### 8.4 password を替える

app を止めずに替えられます。1つの利用者ずつ行います（下は app。移行用の利用者は `migrator` と読み替えます）。secret は app と共用なので、**新しい値を
いきなり今の値（AWSCURRENT）にしないでください**（その後に起動した app の task が、まだ DB に無い password で接続して失敗します）。新しい値は、まず
`AWSPENDING` の版として置きます。

1. **新しい値を `AWSPENDING` の版で置く**。secret の JSON の全ての項目（URL・利用者名・新しい password）を書いた file から読ませ、終わったら file を消します
   （password を命令の行に書かない）。

   ```bash
   aws secretsmanager put-secret-value --secret-id ses/prod/db --version-stages AWSPENDING --secret-string file://<新しい値の JSON>
   ```
2. **`db accounts` の task definition の、別の revision を登録する**。`APP_DB_PASSWORD` の `valueFrom` だけを `AWSPENDING` の版にします（検査
   `-Purpose Admin` は、この形を `db accounts` の task の `APP_DB_PASSWORD`・`MIGRATOR_DB_PASSWORD` だけに許します）。

   ```
   "valueFrom": "arn:aws:secretsmanager:<region>:<account>:secret:ses/prod/db-<末尾の6文字>:password:AWSPENDING:"
   ```
3. その revision で `db accounts create … --rotate-password=app` を実行する。**前の password も使えるまま残り**、app は止まりません。拒まれた時（終了 code 3 など）は
   DB も app も変わっていないので、直してから実行し直します。**3 の後は、6 か、下の「やめる時」を終えるまで、`AWSPENDING` に別の値を置かないでください**
   （置くと、3 で DB に入れた password の版が `AWSPENDING` の印を失い、探せなくなります）。
4. **`AWSPENDING` の版を今の値にする**（`aws secretsmanager update-secret-version-stage --secret-id ses/prod/db --version-stage AWSCURRENT
   --move-to-version-id <新しい版> --remove-from-version-id <今の版>`）。
5. app の service を入れ替え（`aws ecs update-service --force-new-deployment`）、**全ての task が入れ替わったことを確かめる**。
6. 元の（今の値 `AWSCURRENT` を読む）revision で `db accounts create … --discard-old-password=app` を実行する。**渡された password（今の値）だけが
   残り**、前の password が使えなくなります。

`--discard-old-password` は、渡された password を今の password にしてから、他の password を使えなくします（2つの文）。**渡した password だけが残る**ので、
今の値（`AWSCURRENT`）を読む revision で実行すれば、動いている app が使う password を捨てません。2つの文の間で止まった時は、渡された password が既に今の
password になっていて、他の password もまだ使える場合があります。同じ命令を同じ引数で実行し直すと終わります。password の再利用の制限（DB parameter group の
`password_history`・`password_reuse_interval`、利用者の `PASSWORD HISTORY`・`PASSWORD REUSE INTERVAL`）があると、始めません（渡された password を付け直す文が
拒まれるため）。

**途中でやめる時**: 4 の前なら、元の（今の値 `AWSCURRENT` を読む。替える前の値）revision で `db accounts create … --discard-old-password=app` を実行します。
替える前の password だけが残り、3 で入れた新しい password が使えなくなります（app は替える前の password で動き続けています）。その後、初めから替え直せます。
4 の後なら、やめずに 5・6 を終えます。前の password が残っている間は、もう一度は替えられません（今の app が接続できなくなるため）。同じ命令を2つ同時に
実行しても、後の方は何も変えずに終わります。

### 8.5 password が残る場所

password を含む SQL は、この命令の log・証拠・引数・例外に出しません。DB の側には次が残り得ます。

| 場所 | 残る物 | この命令がすること |
|---|---|---|
| binlog | password の hash（server が SQL を書き換える） | 記録だけ。binlog（と、それを含む backup）の閲覧を管理者に限ってください |
| general log・`log_raw` | 有効なら SQL の文 | 有効なら始めない |
| slow query log | `long_query_time` が 1 秒より短いと、hash を含む SQL の文 | その設定なら始めない |
| 監査の plugin（`MARIADB_AUDIT_PLUGIN`） | `QUERY`・`QUERY_DCL`・`QUERY_DDL` を残す設定なら SQL の文 | その設定なら始めない |
| Database Activity Streams | SQL の文 | **見つけられません**。作業の間だけ止めるか、残す先の閲覧を管理者に限ってください |
| `performance_schema` | 実行した SQL の文（server が password を書き換えた後の物） | 無し（DB の memory の中だけ） |

### 8.6 保全の記録の DB

`journal accounts create`・`journal accounts check` に、業務の DB と同じ `--app-db-host`・`--app-server-uuid`（1 章）を足します。`create` は、表を
作る前と後の2回に分けて実行します。

1. `--app-user` を付けずに `journal accounts create` を実行し、schema と、DB の変更に使う利用者（9 の権限）を作ります。
2. `journal migrate --mode=fresh` で、保全の記録の DB の表を作ります（7 章）。
3. `--app-user=<名前>`（例 `ses_journal_appender`）を付けて `journal accounts create` を実行し、app が使う利用者を作ります。password は
   `APP_DB_PASSWORD`（保全の記録の DB の app 用の secret の今の値。`AWSPENDING` の版は検査が拒みます）から読みます。表がまだ無ければ、何も変えずに
   止まります（終了 code 3。MySQL は無い表に権限を付けられないため）。
   **`--app-user` は、`APP_DB_USERNAME`（同じ secret の `username`。app はこの名前で接続します）と同じ名前にします**。違えば、`create`・`check` の
   どちらも何も変えずに止まります（終了 code 2。別の名前で作ると、app が接続できず、余分な利用者も残るため）。AWS の配備では `ses_journal_appender`
   です。task definition には、`APP_DB_USERNAME`・`APP_DB_PASSWORD` を同じ secret の `username`・`password` から、両方とも渡します（検査
   `-Purpose JournalAdmin` が確かめます）。
4. 同じ引数で `journal accounts check` を実行して確かめます（表がまだ無い時は 7）。

```
journal accounts create --expect-host=<保全の記録の DB の host> --expect-schema=privacy_journal --migrator-user=ses_journal_migrator --client-cidr=10.0.0.0/16 --app-db-host=<業務の DB の host> --app-server-uuid=<業務の DB の server_uuid> --app-user=ses_journal_appender
journal accounts check  --expect-host=<保全の記録の DB の host> --expect-schema=privacy_journal --migrator-user=ses_journal_migrator --client-cidr=10.0.0.0/16 --app-db-host=<業務の DB の host> --app-server-uuid=<業務の DB の server_uuid> --app-user=ses_journal_appender
```

app が使う利用者には、schema の単位の権限を付けず、次の表の権限だけを付けます（app が起動の時に確かめる権限と同じです）。記録を消す権限（`DELETE`）は
どの表にもなく、直せるのは先頭の記録の表（`pj_head`）だけです。

| 表 | 権限 |
|---|---|
| `flyway_schema_history_privacy_journal` | `SELECT` |
| `pj_action` | `SELECT`・`INSERT` |
| `pj_command` | `SELECT`・`INSERT` |
| `pj_event` | `SELECT`・`INSERT` |
| `pj_head` | `SELECT`・`INSERT`・`UPDATE` |
| `pj_lease` | `SELECT`・`INSERT` |

- 何度実行しても同じです。足りない権限だけを付けます（期待どおりなら `schema.accountChanges` が 0）。
- **この表の外の権限（`DELETE`・schema の単位の権限・列の単位の権限・他の表への権限など）が付いていれば、外さずに止まります**（終了 code 3。`check` は 7）。
  要らない物か確かめ、DB の管理者が `REVOKE` で外してから実行し直します。記録を守る権限の過不足を、この命令は黙って直しません。
- password は作る時にだけ使い、在る利用者の password は変えません。secret の値が今の利用者の物と違えば、最後の接続の確認で止まります（終了 code 7。8.4 と
  同じ手順で、正しい値を secret に入れるか、`--rotate-password=app` で替えます）。

## 9. file の保存先（uploads）

app が upload を受けた file は、EFS に置きます。app は、保存先の root の中の `current` だけを使います。`current` は版の directory（初回は `v0`）を指す
symlink で、復元の時は、新しい版の directory を作ってから `current` を切り替えます（この image では切り替えません）。

task definition の雛形は `infra/ecs/task-definition.migrator-ops.json` です。app と同じ EFS の access point を `/app/uploads` に mount します。

| 引数 | 内容 |
|---|---|
| `--uploads-root=<path>` | 保存先を mount した path（`/app/uploads`。`current` を付けない） |
| `--names=show` | `uploads verify` の一覧に、保存名（server が作った乱数の名前）を出す。付けなければ hash だけを出す |

### 9.1 初回（init）

**app を初めて起動する前に**、1度だけ `uploads init` を実行します（app が先に動くと、`current` が symlink ではなく directory として作られ、復元の時に
切り替えられなくなります）。

- 保存先の root が空の時だけ、`v0`（mode 0750）と `current -> v0` を作ります。**空でなければ、何もせずに拒みます**（終了 code 3）。
- 途中で切れた時（空の `v0` だけが在る時）は、もう一度実行すると続きだけを作ります。network の確認（10 章）が強制終了した時に残る一時 file
  （`.ses-preflight-…`）は、在っても空と見なします。
- 所有者は image の利用者（uid・gid 10001）です。access point の POSIX user と CreationInfo を 10001 にしてください。

### 9.2 形の確認（status）

`current` が相対で1段の名前を指す symlink であること、指す先が実体の directory であること、所有者と書込みの可否を確かめます（読むだけ）。

### 9.3 照合（verify）

DB が参照する全ての file（隔離・公開の記録、文書の版、契約書の PDF、写真・skill sheet・取込の原本、開示の package、待遇の台帳の file）と、保存先の実体を
照合します。**何も変えません**。app が動いていても実行できます（途中で変わった物は、読み直してから数えます）。DB へは app 用の利用者で、読取り専用で
接続します。復元の後と、配備の後に実行してください。

不合格（終了 code 7）になる物。1つでもあれば、**file を足したり消したりせずに**、証拠の行を製品の提供元へ送ってください。
例外は、DB を過去の時点に戻す手順書が、戻した時点より後に消えた file（`missing`）を backup の写しから補うよう案内する時だけです（DB が参照する
保存名の file を、上書きせずに補うだけです。他の file と、他の不合格には触りません）。

| `schema.uploads` | 内容 |
|---|---|
| `missing` | 参照のある file が無い |
| `size`・`hash` | 文書の版・契約書・開示の package の、大きさ・内容（SHA-256）が記録と違う（切り詰め・置き換えを含む） |
| `area` | 隔離・公開の置き場所が記録と違う（安全を確かめていない file が公開の場所に在る、など） |
| `name` | 保存名が、版の directory の外を指す（開かずに数える） |
| `irregular` | symlink など、通常の file ではない物がある |

記録だけの物（合否にしない。消さないでください）。

| `schema.uploads` | 内容 |
|---|---|
| `old`・`recent` | 参照の無い file（24 時間より古い・24 時間以内。保存の途中を含む）。app が定期に片付ける |
| `deleted` | 論理削除された行だけが参照する file（保全や、保存期間の経過を待つ物を含む） |
| `quarantined_missing` | 隔離の記録だけがあり、実体が無い（保存に失敗した跡） |
| `references`・`files`・`hashedBytes` | 照合した参照の数・見た file の数・内容を読んだ byte 数 |

途中の directory が symlink になっている時は、外を読まずに「無い」と数え、`irregular` にも数えます。

元の file 名と個人情報は、どの出力にも出しません。一覧は種類ごとに 100 件までです（件数は全て数えます）。

## 10. network の確認（net preflight）

app を起動する前に、app が使う相手へ、その subnet と security group から届くかを確かめます。**app の task と同じ subnet・security group** で実行して
ください（`infra/ecs/task-definition.migrator-ops.json`）。**利用者名・password・token を1つも送りません**。引数で指定した相手だけを確かめ、指定して
いない相手は「確かめていない」と記録します（合格ではありません）。

| 引数 | 確かめること |
|---|---|
| `--expect-host=<DB の host>` と `--expect-schema=<schema>` | `FLYWAY_URL` の DB へ届き、通信の暗号化と、証明書の認証局・名前の検証に成功する（login の前に切る） |
| `--oidc-issuer=<https の URL>` | IdP の設定（discovery）を取れ、発行者（issuer）がちょうど同じで、署名の鍵（JWKS）を取れる。IdP で login する時だけ |
| `--smtp=<host:port>` | mail の server へ届き、通信の暗号化に成功する（login も送信もしない） |
| `--smtp-tls=starttls` か `implicit` | mail の暗号化の方式。省くと `starttls`（app と同じ。port 587）。`implicit` は接続の始めから暗号化（port 465） |
| `--clamd=<host:port>` | ウイルスの検査が応答する。app と同じ task の中で動かす構成では、外からは確かめられないので指定しない |
| `--https=<https の URL>` | 外の HTTPS へ届き、証明書を検証できる（応答の中身と status は問わない。転送先を辿らない） |
| `--uploads-root=<path>` | file の保存先の root に一時 file を書き、読み、消せる（app が使う `current` の中には書かない） |

- 1つの待ちは 10 秒、1つの確認は 60 秒で打ち切ります。1つでも届かなければ終了 code 7 です（直し方が検査の行に出ます）。
- URL に利用者名・query・fragment は書けません。proxy の環境変数（`HTTPS_PROXY` など）は、app と移行用の image では使われません。
- DB の確認は login の前に切るので、DB の側では「中断された接続」として数えられます。

## 11. DB を過去の時点に戻した後（restore）

DB を過去の時点に戻すと（AWS では、AWS の環境の手順書 `infra/aws/README.md` と同じ場所の `restore.md` で戻します）、表ごとの ID の続き（次に振る番号）と、請求書・契約・見積・受注・お問い合わせの番号の続きも、戻した時点の値に戻ります。
そのまま app を起動すると、戻した時点より後に作られて失われた登録の ID と番号が、別の登録にもう一度振られます。この製品では、保全の対象・外部
システムへの公開の ID・契約書の PDF の保存先・請求書などの番号が、ID か番号で外と結び付いているので、取り違えが起きます。この章の 2 つの命令は、
これを防ぐために、**戻した DB に対して、app を起動する前に**実行します。どちらも移行用の task（`FLYWAY_URL` の DB と、移行用の利用者）で実行し、
新しい権限は要りません。

| 引数 | 内容 |
|---|---|
| `--compare-host=<古い DB の host>` | 戻す前の DB（名前を変えて残した古い instance）の host 名（3306 でなければ `host:port`）。同じ利用者・同じ接続の条件で、読取り専用で接続する。`--expect-host` と同じ値は拒む |
| `--margin=<余裕>` | `restore advance-ids` だけ。進める先に足す数（1000〜1000000000 の整数。省くと 100000000） |

### 11.1 ID の続きを進める（advance-ids）

接続した schema の、ID の続きを持つ全ての表について、続きを次の値（進める先）まで進めます。

- 進める先は、次のうち最も大きい値に、余裕を足した値です。
  - 戻した DB の、その表の最大の ID ＋1
  - 古い DB の、その表の続き（`--compare-host` を付けた時）
  - 古い DB の、その表の最大の ID ＋1（同じ）
- 戻した DB の今の続きは、進める先に使いません。app を起動する前なら、何度実行しても同じ先になり、既に進める先以上の表は変えません。途中で
  切れた時は、同じ命令を同じ引数で実行すれば、残りの表だけを進めます。app を起動した後に実行し直すと、その時の最大の ID から、もう一度余裕の分
  だけ進みます（害はありませんが、ID が飛びます）。
- 古い DB が止まっている・壊れていて接続できない時は、`--compare-host` を外して実行します。進める先は、戻した DB の最大の ID ＋1 に余裕を足した
  値です。
- **余裕の既定（1 億）の理由**: `--compare-host` を外した時は、余裕だけで、戻した時点から app を止めた時刻までに 1 つの表に作られた行の数を越え
  なければなりません。戻せる範囲は最大で 35 日で、最も多く行を足す表（操作の記録・通知の送信待ちなど）に 1 日 100 万行を見込んでも 3,500 万行です。
  1 億は、その 3 倍ほどです。古い DB と比べた時は、古い DB の値より先へ進むので、余裕は二重の備えです。
- **列の型の上限**: 製品の ID の列は全て符号付きの bigint（上限 約 922 京）です。戻す度に 1 億ずつ進めても上限には近づかず、画面や外部の
  システムが扱える数の上限（約 9,007 兆）にも十分に収まります。進める前に全ての表を確かめ、1 つでも列の型の上限を越える表があれば、どの表も変えずに
  終わります（終了 code 3）。
- **app が動いている間は拒みます**（終了 code 3。検査の「app の全ての instance が止まっている」）。app の instance の生存の記録（backup の静止と
  同じ）を見て、最後の記録から 300 秒以内の instance があれば、何も変えません。DB を戻した直後は、戻した時点の記録が残っていますが、時刻が古いので
  数えません。変える直前にも、もう一度確かめます。backup か別の DB の変更が動いている時も拒みます（終了 code 5）。
- **権限**: ID の続きを変える文（`ALTER TABLE … AUTO_INCREMENT = …`）には、その表への `ALTER`・`CREATE`・`INSERT` が要ります。どれも移行用の
  利用者（`ses_migrator`）の 14 の権限に含まれます（2 章）。app 用の利用者の権限は変えません。古い DB は読むだけです。
- `--compare-host` の DB が、戻した DB と同じ server（`server_uuid` と `hostname` の両方が同じ）なら拒みます（名前の入替えが DNS にまだ反映されて
  いない時に起きます）。schema の名前と DB の版（`schema.latestVersion`）が違う時も拒みます。
- 証拠: 表ごとに、事後の確認の行（`phase` が `after`、題は表の名前）に「前 → 後（進める先。戻した DB の最大の ID、古い DB の続き・最大の ID）」が
  出ます。まとめの `schema` に、表の数（`tables`）・進めた表の数（`changes`）・余裕（`margin`）・比べたか（`compared`）・比べた DB の `server_uuid`
  など（`compare`）と、最後の操作の記録の時刻（`lastOperationAt`。日本時間）が出ます。

### 11.2 失われた登録の一覧（lost-records）

古い DB にだけある（戻した時点より後に作られ、戻した DB では失われた）登録を、表ごとに一覧にします。**どちらの DB も読むだけです**。
`--compare-host` が必要です。

- 見る表は、ID か番号が外へ出る物だけです。要員・候補者・login の account・BP 要員の空き情報（保全の対象）、顧客・案件・契約・請求書（外部
  システムへの公開の ID）、契約（契約書の PDF の保存先 `contracts/<契約の ID>/`）、請求書・契約・見積・受注・お問い合わせ（番号）。
- 出すのは、ID・番号・状態・作成の時刻だけです。氏名・件名などの個人情報は読みません。
- 検査の行（`group` が「戻す時点より後の登録」）に、表ごとの件数と作成の時刻の範囲、ID の範囲（例 `5012〜5100`）が出ます。
- 番号は、app と同じく、番号の中の年月（`INV-202612-0042` なら 2026-12）ごとにまとめます。請求書・契約・見積・受注は、状態ごと（論理削除した
  物は、請求書は「・取消」、他は「・削除」）の番号、お問い合わせは月ごとの番号です。どれも、戻した DB の、その月の最後の番号（app が次に振るのは、
  その次の番号）が出ます。最後の番号は、論理削除した物を含めて数えます。契約の番号は画面と API から手で入れられるので、app と同じく、頭の後が
  4 桁の数字の番号（`C-202612-0042` の形）だけを数えます。お問い合わせは、月ごとの採番の表の最後の番号です。
- お問い合わせの番号は tenant ごとに振られるので、採番の表か、どちらかの DB のお問い合わせの表に tenant が 2 つ以上ある時は、番号を出さずに
  検査の「お問い合わせの番号を振る tenant が 1 つ」を不合格にします（終了 code 7。ID の一覧と他の表の行は出ます）。
- まとめの `schema.lostRecords` に表ごとの件数が出ます。
- 戻した DB の最大の ID より 1,000 前から比べます（戻した時点の直前に始まり、後で確定した登録を含めるため）。1 つの表で 10 万件を越える時は、
  一覧にせずに不合格にします（戻した時点か、比べる DB が違います）。

どちらの命令も、終了 code と対処は 4 章の 2 つ目の表のとおりです。
