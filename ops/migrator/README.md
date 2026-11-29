# DB の作成・更新（移行用の image）

製品の DB を作り、更新し、正しく作られたことを確かめるための image です。source code・build の道具・DB の client は要りません。
app と同じ製品の JAR を使い、AWS では ECS の one-off task（1回だけ動く task）として実行します。**app は DB の表を作らず、変えません**。
app の起動の時に「DB が製品の版と一致しない」と出た時も、この image の `migrate` を実行します。

1回の実行は「条件の検査（読取りだけ）→ DB の変更 → 事後の確認（読取りだけ）」の順に進みます。検査に1つでも不合格があれば、DB を変えずに終わります。

## 1. 命令

| 命令 | すること |
|---|---|
| `help` | 使い方を表示する |
| `migrate --mode=fresh` | 空の schema に DB を作り、事後の確認を行う（初回だけ） |
| `migrate --mode=upgrade --from-version=<今の DB の版>` | 動いていた DB を、この製品の版へ更新し、事後の確認を行う |
| `verify --mode=fresh` | 事後の確認だけを行う（初回の作成の直後、app を起動する前） |
| `verify --mode=upgrade` | 事後の確認だけを行う（app を使い始めた後） |
| `journal migrate --mode=fresh --app-server-uuid=<業務の DB の server_uuid>` | 保全の記録の DB を作り、事後の確認を行う |
| `journal migrate --mode=upgrade --from-version=<今の版> --app-server-uuid=<…>` | 保全の記録の DB を更新し、事後の確認を行う |
| `journal verify --mode=fresh --app-server-uuid=<…>` | 保全の記録の DB の事後の確認だけを行う（記録を始める前。始めた後は `--mode=upgrade`） |

- 引数は `--名前=値` の形だけです。知らない引数・重複・余分な語があれば何もしません。事後の確認を省く引数はありません。
- `--app-user=<app 用の DB の利用者>` を `migrate`・`verify` に足すと、その利用者の権限も確かめます（環境変数 `APP_DB_PASSWORD` が必要です）。
- `--from-version` と `server_uuid` は、前の実行の証拠（5 章）の `schema.latestVersion` と `server.serverUuid` の値です。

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
| `general_log` | `0` | 有効にすると、初期管理者の password の hash が log に残る |
| `lower_case_table_names` | `0` | DB instance を作る時だけ決められる |

schema と利用者は、DB の管理者（master）で作ります。RDS の初期 database の機能では作りません（文字集合が違うため）。

```sql
CREATE DATABASE ses_manager_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

-- DB の変更に使う利用者（この image だけが使う。削除しない。作った trigger の所有者になる）
CREATE USER 'ses_migrator'@'%' IDENTIFIED BY '<無作為に生成した値>' REQUIRE SSL;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE, CREATE TEMPORARY TABLES,
  CREATE ROUTINE, ALTER ROUTINE, EXECUTE, TRIGGER ON ses_manager_db.* TO 'ses_migrator'@'%';

-- app が使う利用者（DB を変更する権限を渡さない）
CREATE USER 'ses_app'@'%' IDENTIFIED BY '<無作為に生成した値>' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE ON ses_manager_db.* TO 'ses_app'@'%';
```

`ses_migrator` の権限が上の 14 とちょうど同じでなければ実行できません（多くても少なくても拒みます）。master の利用者・role の付いた利用者・
DB 全体への権限を持つ利用者も拒みます。

### 2.2 task definition

雛形は `infra/ecs/task-definition.migrator.json` です。app とは別の family・別の executionRole・別の secret にします。

- image は digest で指定します。entryPoint は変えません。command は `help` のままにし、実行の時に上書きします。
- `stopTimeout` は 120（上限）、書込みのできる path は `/tmp` だけ、port・health check・EFS は使いません。
- 登録の前に、値の誤りを確かめられます。
  `pwsh infra/ecs/offline/validate-migrator-task-definition.ps1 -Mode Actual -TaskDefinitionPath <登録する JSON>`
  （保全の記録の DB 用は `-Purpose Journal` を足します）

### 2.3 環境変数

| 名前 | 置き場所 | 内容 |
|---|---|---|
| `FLYWAY_URL` | environment | `jdbc:mysql://<host>:3306/<schema>?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo`（下の注意） |
| `EXPECTED_DB_HOST` | environment | 接続するつもりの DB の host 名。`FLYWAY_URL` の host と違えば接続しない |
| `EXPECTED_SCHEMA` | environment | 接続するつもりの schema。`FLYWAY_URL` の schema と違えば接続しない |
| `FLYWAY_USER` | secrets | DB の変更に使う利用者（2.1 の `ses_migrator`） |
| `FLYWAY_PASSWORD` | secrets | 上の利用者の password |
| `ADMIN_INITIAL_PASSWORD` | secrets | 初期管理者 `admin` の最初の password の平文（下の注意） |
| `FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH` | secrets | 上の代わりに BCrypt の hash を渡す場合だけ。**両方は渡せません** |
| `APP_DB_PASSWORD` | secrets | `--app-user` を使う時だけ。その利用者の password |
| `SES_MIGRATOR_IMAGE_DIGEST` | environment | 任意。実行した image の digest（`sha256:` と 64 桁）。証拠に写すだけで、image の中からは確かめられません |

これ以外の `FLYWAY_` で始まる名前、`SPRING_`・`LOADER_`・`LOGGING_`・`LOGBACK_` で始まる名前、`JAVA_TOOL_OPTIONS`・`JDK_JAVA_OPTIONS`・
`_JAVA_OPTIONS`・`CLASSPATH` が1つでもあれば実行しません。`journal` の命令では、初期管理者と app の password も渡せません。

- **接続**: 通信の暗号化と接続先の証明書の検証（`sslMode=VERIFY_IDENTITY`）は必須で、弱くする設定はありません。DB の証明書の認証局が
  image の既定の信頼の一覧に無い時は、`trustCertificateKeyStoreUrl=file:/…`・`trustCertificateKeyStoreType=PKCS12`・
  `trustCertificateKeyStorePassword=…` を `FLYWAY_URL` に足します。他に使えるのは `serverTimezone`・`connectionTimeZone`
  （`Asia/Tokyo` だけ）、`useUnicode`、`characterEncoding`、`connectTimeout`、`tcpKeepAlive` だけです。host は1つで、URL に利用者名・
  password・`#`・`%` は書けません。
- **初期管理者の password**: `--mode=fresh` では、平文か hash のどちらか一方が必要です。平文は Secrets Manager で無作為に生成し
  （12 文字以上・72 byte 以下・半角の英字と数字を含む・空白なし）、task の中で hash にします。広く知られた語を含む値は使えません。
  初期管理者は最初の login で password の変更を求められます。`--mode=upgrade` では渡さなくてかまいません（初期管理者の設定が済んで
  いることを DB で確かめ、済んでいなければ終了 code 4 で拒みます）。

## 3. 実行（one-off task）

### 3.1 初回の作成

1. DB の snapshot を取れること（自動 backup の保存期間が 1 日以上）を確かめる。
2. app の ECS service の task 数が 0 であることを確かめる。
3. task を実行する。

```bash
aws ecs run-task --cluster <cluster> --launch-type FARGATE --task-definition ses-manager-migrator-prod:<revision> \
  --network-configuration 'awsvpcConfiguration={subnets=[<private subnet>],securityGroups=[<DB へ出られる security group>],assignPublicIp=DISABLED}' \
  --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["migrate","--mode=fresh"]}]}'
aws ecs wait tasks-stopped --cluster <cluster> --tasks <task の ARN>
aws ecs describe-tasks --cluster <cluster> --tasks <task の ARN> --query 'tasks[0].containers[0].[exitCode,reason]'
```

4. 終了 code が 0 であることと、log の最後の行（5 章の証拠）を確かめ、保存する。
5. **成功したら、すぐに DB の snapshot を手で取る**（作業の間に一時的な表を使うため、ある時点への復元は次の snapshot から後だけを使います）。
6. app の ECS service を起動する。

### 3.2 更新

1. app の ECS service の task 数を 0 にし、全ての task が止まるのを待つ。
2. **DB の snapshot を手で取る**（失敗した時に戻す先。uploads も同じ時点のものを取る）。
3. `"command":["migrate","--mode=upgrade","--from-version=<今の DB の版>"]` で実行する。
4. 終了 code が 0 であることと証拠を確かめ、もう一度 snapshot を取ってから、新しい版の app を起動する。

app が止まっていることは、DB の中の instance の記録で確かめます。異常に止まった task の記録が残っている時は、最後の生存の記録から 300 秒を
待ってから実行し直してください。

### 3.3 実行中の task を止めない

DB の変更（表の追加など）は取り消せません。途中で process を切ると、途中までの変更が残ります。

- task の停止（SIGTERM）を受けても、**変更の途中なら終わるまで待ち**、その結果の終了 code で終わります。変更を始める前に受けた時は、
  変更せずに終了 code 6 で終わります。
- ECS は停止の指示から `stopTimeout`（Fargate の上限は 120 秒）の後に強制終了します。それまでに終わらなければ途中で切れます（終了 code 137、
  証拠の行が出ない）。**`migrate` の実行中に task を止めず、deploy や cluster の作業と重ねないでください**。
- 強制終了した時は、初回の作成なら schema を作り直し、更新なら snapshot から戻します（6 章）。
- 2 つの task を同時に実行しないでください（後の task は終了 code 5 で拒まれるか、変更の前の検査で拒まれます）。終了 code 5 の時に、動いている
  task の schema を削除しないでください。先の task の結果を確かめます。

## 4. 終了 code と対処

| code | 意味 | 対処 |
|---|---|---|
| 0 | 成功 | 証拠を保存し、snapshot を取る |
| 2 | 引数または環境変数の誤り | 表示された名前を直す。DB は変えていない |
| 3 | 対象の DB・DB の利用者・DB の設定が条件に合わない | 不合格の項目の「直し方」のとおりに直す（接続先、権限、parameter group、schema、app の停止）。DB は変えていない |
| 4 | 初期管理者の password の指定が使えない | どちらか一方だけを渡しているか、長さ・文字・広く知られた語を確かめる。DB は変えていない |
| 5 | 別の作業が DB の変更を止めている | backup か別の DB の変更が終わってから、同じ命令を実行する |
| 6 | DB の変更が完了しなかった | 6 章。証拠の `recovery` に、どこまで適用したかと次の行動が出る |
| 7 | 事後の確認が期待と違う | app を起動しない。不合格の項目を確かめる。設定・権限の不合格は直して `verify` を実行し直し、それ以外は証拠を製品の提供元へ送る |
| 8 | DB へ接続できない、または通信の暗号化の検証に失敗した | DB の起動・host・port・security group・利用者と password・証明書の認証局を確かめる。DB は変えていない |

これ以外の code（1・137・139・143 など）は、task が起動できなかったか強制終了しました。ECS の停止の理由と log を確かめ、証拠の行が
無ければ 6 章の「強制終了」として扱います。

## 5. 証拠（log の最後の1行）

成功でも失敗でも、最後の1行に `SES_MIGRATOR_RESULT ` と1行の JSON が出ます。この行を保存してください。password・hash・接続の
利用者名・URL は入っていません。log は INFO だけで、環境変数などで詳しくすることはできません。

| 項目 | 内容 |
|---|---|
| `command`・`mode`・`exitCode`・`result`・`meaning`・`message` | 命令と結果 |
| `product.version`・`product.commit`・`product.jarSha256` | 製品の版と、実行した JAR の SHA-256（納品の一覧の値と照合できる） |
| `product.releaseArtifact` | 納品された製品の JAR か |
| `image.digest` | 環境変数で渡した時だけ。`verified: false`（image の中からは確かめられない値） |
| `startedAt`・`finishedAt` | 開始と終了（日本時間） |
| `server.version`・`server.serverUuid`・`server.hostname`・`server.timeZone` | 接続した DB |
| `schema.latestVersion` | DB の最新の版。次の更新の `--from-version` に使う |
| `schema.appliedVersioned`・`schema.appliedRepeatable` | この実行で適用した変更の件数（版のある変更・繰返しの変更） |
| `schema.totalVersioned`・`schema.failedRecords` | 適用済みの変更の件数と、失敗の記録の件数 |
| `schema.tables`・`schema.views`・`schema.triggers`・`schema.routines` | 事後の確認の時の件数 |
| `checks[]` | 確かめた項目ごとの `phase`（before = 変更の前、after = 事後）・`group`・`title`・`ok`・`observed`（実測）・`fix`（不合格の直し方）。`ok` が無い項目は記録だけ |
| `recovery` | 失敗した時だけ。`changedByThisRun`（この実行で変えたか。確かめられない時は空）・`recreateSchema`（schema を作り直すか）・`rerunAsIs`（同じ命令をそのまま実行してよいか）・`failedScript`・`failedLine`・`next`（次にすること） |

## 6. 失敗した時の判断

証拠の `recovery` に従います。記録の表（`flyway_schema_history`）を手で直さないでください。

- **`changedByThisRun` が `false`**: DB は変わっていません。理由を直して、同じ命令を実行し直します。
- **初回の作成で `recreateSchema` が `true`**: 業務の data はまだ無いので、schema を削除し、2.1 の `CREATE DATABASE` と同じ文字集合・照合順序で
  空で作り直します（利用者はそのまま）。原因を直してから `--mode=fresh` を実行し直します。
- **更新で `changedByThisRun` が `true`**: 途中まで変わっています。そのまま再実行せず、作業の前に取った snapshot から戻し（uploads も同じ
  時点に揃える）、前の版の app を起動します。証拠の行を製品の提供元へ送ってください。
- **終了 code 7**: DB の変更は終わっています。やり直しではなく、不合格の項目を確かめます。app は起動しません。
- **強制終了（証拠の行が無い）**: どこまで変わったか分かりません。初回の作成なら schema を作り直し、更新なら snapshot から戻します。

同じ命令の再実行で、適用するものが無ければ 0 件で成功します（`--mode=upgrade`）。`--mode=fresh` は空の schema にだけ動くので、2 回目は終了 code 3 で
拒まれます。

## 7. 保全の記録の DB（journal）

個人情報の保全（削除を止める記録）を使う時だけ要ります。**業務の DB とは別の DB instance** に作ります。

```sql
CREATE DATABASE privacy_journal CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
CREATE USER 'ses_journal_migrator'@'%' IDENTIFIED BY '<無作為に生成した値>' REQUIRE SSL;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE ON privacy_journal.* TO 'ses_journal_migrator'@'%';
```

- DB parameter group: `innodb_flush_log_at_trx_commit` = 1、`sync_binlog` = 1、`default_storage_engine` = InnoDB、`sql_mode`・
  `character_set_server`・`general_log`・`lower_case_table_names` は 2.1 と同じ。自動 backup の保存期間を 1 日以上にします（binlog が有効になります）。
- task definition は別の family にし、`FLYWAY_URL`・`EXPECTED_DB_HOST`・`EXPECTED_SCHEMA`（`privacy_journal`）・`FLYWAY_USER`・`FLYWAY_PASSWORD` を
  この DB のものにします。初期管理者と app の password は渡しません。
- `--app-server-uuid` には、業務の DB の証拠の `server.serverUuid` を渡します。同じ instance なら拒みます。
- 保全の記録を1件でも始めた後は、この DB は正本です。作り直さず、失敗した時は snapshot から戻します。
