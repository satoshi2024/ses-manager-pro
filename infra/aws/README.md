# AWS に置く（CloudFormation）

業務システムを、自社の AWS に置くための template と手順です。AWS の画面（マネジメントコンソール）と CloudShell だけで作業できます。
source code・build の道具・Terraform 等は要りません。template は自社の審査のために全て読める形にしてあり、Lambda・macro・入れ子の stack は
使っていません。

**この版ではまだ行えない作業** があります（読み進める前に確かめてください）。準備ができた版で、この手順書に足します。

| 作業 | 章 | 理由 |
|---|---|---|
| image を自社の置き場所へ写す命令 | 3.4 | 納品の一式の手順書に書きます |
| 二段階認証の鍵の入替え（輪番） | 5 | 次の鍵を渡す枠が、まだ template にありません |
| 保全の記録の DB の利用者の password の入替え | 7.7 | DB の管理者の task に新しい版（`AWSPENDING`）を渡す枠が、保全の記録の DB には、まだ template にありません |

## 目次

1. 全体の形
2. 始める前に決めること・用意する物
3. 作る順番
4. parameter の意味
5. 秘密の値
6. 変えると作り直しになる物
7. 更新と設定の変更
8. 警報の一覧
9. backup と、DB・file を戻す
10. 消す時の注意
11. 費用の注意
12. 付録A 検証用の account での確認の手順
13. 付録B 実際の AWS で確かめる点

## 1. 全体の形

| stack | file | 作る物 | 作り直し |
|---|---|---|---|
| 00-network | `cloudformation/00-network.yaml` | VPC・subnet・NAT。**既にある VPC を使うなら作らない** | できる（中に何も無ければ） |
| 10-data | `cloudformation/10-data.yaml` | 鍵・DB・file・backup・秘密の値・log の置き場所 | **できない**（業務の data を持つ） |
| 15-hold-journal | `cloudformation/15-hold-journal.yaml` | **使う時だけ**。保全の記録の DB（業務の DB と別の鍵・backup の置き場所） | **できない**（保全の記録の正本を持つ） |
| 20-registry | `cloudformation/20-registry.yaml` | image の置き場所 3 つ | 通常はしない |
| 30-app | `cloudformation/30-app.yaml` | app・入口（ALB・WAF）・警報・移行用の task | できる（data を持たない） |

- app は ECS Fargate の task 1 つで動きます（同時に 2 つは動かせません。入替えの間は短く止まります）。同じ task の中で、受け取った file を検査する
  ClamAV が動きます。ClamAV は起動のたびに、署名（ウイルスの定義）の全てを外から取ります（4.5 の終わりの「ClamAV の署名（ウイルスの定義）について」）。
- **1 つの 10-data に作れる 30-app は 1 つだけです**（2 つの app が同じ DB と file を使うと、業務の data を壊すことがあるためです）。2 つ目は、
  最初に作る鍵（Systems Manager の Parameter Store の `/<10-data の名前>/app-stack`）の名前が重なって、app や入口を作る前に失敗します。
- DB は RDS for MySQL 8.4.13（2 つの AZ）、file は EFS です。DB の表は app ではなく、移行用の image（1 回だけ動く task）が作り、更新します。
  その手順は `ops/migrator/README.md` にあります（**以下「DB の手順書」**）。命令・終了 code・証拠・失敗した時の判断は、DB の手順書だけに従います。
  この手順書には、stack の出力から取る値と、stack の操作との順番だけを書きます。保全の記録の DB（DB の手順書の 7 章）は、「個人情報の保存期間と
  保全」を使う時だけ、15-hold-journal で作ります（7.6）。
- 追加の機能（データの一括取込・外部システムとの連携・保全の記録）の設定と、準備・点検の task は、**使う時だけ** parameter で作ります。既定では
  1 つも作らず、費用も危険も増えません（7.6）。
- RDS の 8.4.13 の標準のサポートは **2027-11-17 まで** です（AWS の公表。2026-11-30 に確認）。その前に、製品の新しい版で DB の版を上げます。
  期限を過ぎると、AWS が版を上げることがあります。
- 30-app は 10-data と 20-registry（使う時は 15-hold-journal も）の出力を読みます。30-app がある間、読まれている出力は変えられず、10-data と 20-registry は削除できません。

## 2. 始める前に決めること・用意する物

| 物 | 内容 |
|---|---|
| AWS account と region | 1 つの account・region に 1 組。検証用は別の account を推奨します |
| 作業する人の権限 | CloudFormation と、上の表の物を作る権限（下の一覧を含む）。作成の画面で「IAM リソースを作成する場合があることを承認」に印を付けます |
| host 名と証明書 | 利用者が開く host 名（例 `ses.example.com`）と、同じ region の ACM の証明書（DNS での検証なら自動で更新されます） |
| login の方式 | `OIDC`（企業の IdP の single sign-on）か `LOCAL`（全員がパスワードと認証アプリ）の 1 つ。**作った後は変えません**。`OIDC` なら、IdP に登録した client の id と secret、5 つの URL（issuer・authorization・token・jwks・userinfo）と、IdP が二段階認証を必須にしていること。`LOCAL` なら IdP の物は要りません |
| 納品された image | app・移行用・ClamAV の 3 つと、その digest の一覧 |
| 警報を受ける mail address | 運用の担当者に届く address（group の address を推奨） |
| network | 新しい VPC を作るか、既にある VPC を使うか（下） |

作業する人の権限のうち、忘れやすい物:

- IAM role の作成と、**作った role を ECS に渡す権限（`iam:PassRole`）**。移行用の task を実行する人にも、30-app の出力の `MigratorExecutionRoleArn` への
  `iam:PassRole` が要ります。**`ecs:RunTask` とこの `iam:PassRole` を持つ人は、接続先や命令を変えて移行用の task を動かせます。
  DB の管理者と同じ重さの権限** なので、渡す人を限ります。準備と点検の task（3.6）と保全の記録の DB の task（7.6）も同じで、出力の
  `*TaskDefinitionArn` の task の role への `iam:PassRole` が要ります。**DB の管理者の task の role は、DB の管理者（master）の secret を読めます**。
- WAF の log を CloudWatch Logs へ出す権限: `wafv2:PutLoggingConfiguration`・`logs:CreateLogDelivery`・`logs:DeleteLogDelivery`・
  `logs:PutResourcePolicy`・`logs:DescribeResourcePolicies`・`logs:DescribeLogGroups`。
- AWS が service のために使う role（service-linked role）の作成: `iam:CreateServiceLinkedRole`（その account で初めて使う時）。
- 鍵（KMS）の作成と、その鍵での許可（grant）の作成。
- 秘密の値の版に label を付ける権限（3.3 の 4 と 5 章）: `secretsmanager:ListSecretVersionIds`・`secretsmanager:UpdateSecretVersionStage`。
  DB の利用者の password を替える時（7.7）は、`secretsmanager:GetRandomPassword`・`secretsmanager:PutSecretValue` も要ります。
- 2 つ目の 30-app を作らせないための鍵（Parameter Store）: `ssm:PutParameter`・`ssm:GetParameters`・`ssm:DeleteParameter`・
  `ssm:AddTagsToResource`・`ssm:RemoveTagsFromResource`。
- DB と file を過去の時点に戻す時の権限は、戻す手順書（9 章）の 3.1 にまとめてあります。演習で足りない物を確かめます。
- 製品を新しい版にする時（前の版へ戻す時を含む）の権限は、版上げの手順書（7.4）の 3.1 にまとめてあります。演習で足りない物を確かめます。

既にある VPC を使う時の条件:

- VPC と ALB の subnet の範囲が、10.0.0.0/8・172.16.0.0/12・192.168.0.0/16・100.64.0.0/10 の中にある。
- **ALB 専用の subnet が 2 つ**（別々の AZ。/27 以上。他の物を置かない）。app が「経路のヘッダーを信頼する範囲」になるためです。
  「外部システムからの参照・受信」（7.6）を使うなら、**/24〜/27** にします（subnet は後から替えにくいので、初めから
  決めます）。
- app 用の subnet が 2 つ（別々の AZ で、**ALB の 2 つの subnet と同じ AZ**。NAT 等で外の 443 番へ出られる）。出る先は IdP（`OIDC` の時）・AWS の API（ECR・
  Secrets Manager・CloudWatch Logs）・ClamAV の署名の配布元・freee（使う時）・mail の server（使う時）です。
- DB 用の subnet が 2 つ（別々の AZ。外へ出る経路が無い）。
- VPC の DNS の 2 つの設定（DNS 解決・DNS ホスト名）が有効。

自社の基準で足す物（この template は作りません）: ALB の access log、VPC の flow log、CloudTrail、AWS Backup の vault lock（消せなくする設定）、
AWS の管理する WAF の規則、AWS Config 等。

## 3. 作る順番

### 3.1 どの stack にも共通の注意

- 画面の「テンプレートファイルのアップロード」で作ります（30-app は大きいので、CLI で直接渡すことはできません）。
- **stack の名前は後から変えられません**。英小文字で始め、英小文字・数字・hyphen だけで、**40 文字まで** で付けます。hyphen を続けて書かず、
  最後を hyphen にせず、10-data の名前を `aws`・`ssm` で始めません（DB・backup の置き場所・Parameter Store の名前の決まりのため。合わないと、
  作成の途中で失敗します）。例 `ses-prod-network`・
  `ses-prod-data`・`ses-prod-registry`・`ses-prod-app`。DB・log・image の置き場所・秘密の値の名前は、stack の名前から作られます。
- 00-network・10-data・20-registry の **初回の作成の時だけ**、「スタックの失敗オプション」で「正常にプロビジョニングされたリソースを保持する」を
  選びます。失敗した時に、時間の掛かる DB などを取り消させず、原因を直して続けるためです。失敗したら、stack の画面の「イベント」で最初の失敗の
  理由を読み、parameter や template の外の原因（権限・上限・証明書など）を直して「再試行」、parameter の誤りなら「更新」（直した値で）を押します。
  **30-app では選びません**（data を持たないので、既定のまま取り消させます。誤って 2 つ目を作った時に、動き出した app を残さないためです）。
  **作った後の更新でも選びません**（7 章。task definition を変える更新は、この指定では必ず失敗します）。
- 10-data と 20-registry は、作成の画面の「スタックポリシー」に `stack-policy-10-data.json`・`stack-policy-20-registry.json` の中身を貼ります。
  作り直しと削除になる変更を、CloudFormation が拒むようになります。自動で作る秘密の値と鍵は、**全ての変更** を拒みます。貼り忘れた時・入れ替える時は
  7.5 のとおりにします。
- 10-data の stack のタグは、作る時に決めて後から変えません（タグの変更も秘密の値と鍵の変更になり、拒まれて更新が失敗します）。
- 作成の後に「削除保護」を有効にします（00-network・10-data・20-registry・30-app の全て）。

### 3.2 00-network（既にある VPC を使うなら飛ばす）

1. VPC の範囲を社内の network と重ならないように決めて作ります。
2. 出力の `AlbSubnetCidrs`・`NatPublicIps` を控えます（前者は 30-app に写し、後者は取引先や IdP の許可の一覧に使います）。

### 3.3 10-data

1. VPC と subnet を選び、DB の大きさを決めて作ります（20〜30 分ほど掛かります）。
2. 出力の `DbHost`・`DbMasterSecretArn` を控えます。
3. 5 章のとおりに、人が入れる秘密の値を入れます。
4. 自動で作られた 14 個の値に、**元の値だと分かる label を付けます**（label の付いた版は消されません。5 章の「前の値に戻す」で使います）。
   更新を 1 回もしないうちに、CloudShell で行います。

   ```bash
   DATA=<10-data の名前>
   for s in app/BATCH_TOKEN_SECRET app/SESSION_HASH_KEY app/MFA_ENCRYPTION_KEY app/PWA_CONTEXT_SECRET \
     app/BP_BANK_ACCOUNT_ENCRYPTION_KEY app/CERTIFICATION_NUMBER_CRYPTO_KEYS_V1 app/COMPLIANCE_GATE_CREDENTIAL_CRYPTO_KEYS_V1 \
     app/COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_KEYS_V1 app/METRICS_SCRAPER_PASSWORD app/FREEE_TOKEN_ENCRYPTION_KEY \
     app/CALENDAR_TOKEN_ENCRYPTION_KEY \
     db-app db-migrator initial-admin; do
     v=$(aws secretsmanager list-secret-version-ids --secret-id "$DATA/$s" \
       --query "Versions[?contains(VersionStages,'AWSCURRENT')].VersionId" --output text)
     aws secretsmanager update-secret-version-stage --secret-id "$DATA/$s" --version-stage SES_ORIGINAL --move-to-version-id "$v" \
       --query Name --output text
   done
   ```

   14 個の名前が出れば終わりです。この label は外しません（既に別の版に付いている時は、命令が失敗して付け替わりません）。
   使う時だけ作る値（7.6）は、作った時に同じ label を付けます（7.6 の命令）。

### 3.4 20-registry

1. 作ります（parameter はありません）。
2. 納品された 3 つの image を、**digest を変えずに** 出力の 3 つの置き場所へ写します（命令は、納品の一式の手順書）。写した後、置き場所の digest が
   納品の一覧と同じことを確かめます（tag を付け直して push すると digest が変わることがあります）。

   ```bash
   for r in app migrator clamav; do
     aws ecr describe-images --repository-name <20-registry の名前>/$r --query 'imageDetails[].[imageDigest,imageTags]' --output text
   done
   ```

### 3.5 30-app（止めたまま作る）

「スタックの失敗オプション」は、既定の「すべてのスタックリソースをロールバックする」のままにします。失敗したら、理由を読んで stack を削除し、
**1 分ほど置いて** 作り直します（鍵の名前は、消した直後の 30 秒ほどは使えません）。`AppStackLockParameter` の名前が既にあるという理由なら、
**同じ 10-data を使う 30-app が既にあります**。2 つ目の 30-app は作れません。

1. `DataStackName`・`RegistryStackName` に、3.3 と 3.4 の stack の名前を書きます。
2. `LoginMode` に、2 章で決めた login の方式（`OIDC` か `LOCAL`）を選びます（既定はありません）。`OIDC` なら `Oidc` で始まる 5 つの URL
   （`OidcIssuerUri`〜`OidcUserInfoUri`）を書きます。`LOCAL` なら `Oidc` で始まる項目を全て空のままにします（書くと作成が拒まれます）。
   **作った後は変えません**（日常の管理者の login の仕方が全て変わるためです。変える必要が出た時は、製品の提供元へ相談します）。
3. `Phase` を `Bootstrap`、`DesiredCount` を `0`、`BootstrapExpiresAt` をとりあえず明日の時刻、`BootstrapClientCidr` を作業する端末の address
   （`/32`）にします。Bootstrap の間は、`ClientCidr` に何を書いても、ここからだけ開けます。
4. 作った後、警報の mail address に **AWS からの確認の mail** が届きます。mail の中の link を開くまで、警報は届きません。
5. 出力の `AlbDnsName` を、社内の DNS に host 名（`PublicHostName`）の CNAME として登録します。

### 3.6 DB を作る

network の確認、DB の schema と利用者、DB の表、file の置き場所の順に、移行用の image の task で作ります。命令・終了 code・証拠は、DB の手順書に
従います（network は 10 章、利用者は 8 章、表は 3.1、file の置き場所は 9 章）。

1. 準備と点検の task を作ります。10-data を `EnableOperationsTask` を `true` にして更新し、続けて 30-app を `EnableDatabaseAdminTask` と
   `EnableOperationsTask` を `true` にして更新します（app は変わらないので、そのまま更新できます）。DB の管理者の task の role は **DB の管理者
   （master）の secret を読める** ので、作業が終わったら 9 で外します。
2. network を確かめます（DB の手順書の 10 章）。点検の task を、出力の `MigratorOpsTaskDefinitionArn` と `OpsNetworkConfiguration` で、4 と同じ形で
   実行します（app と同じ subnet・security group なので、app と同じ経路で届くかを確かめられます）。命令は次のとおりです。mail を使う時は `--smtp=<SmtpHost>:<SmtpPort>` を足し、
   port が 465 なら `--smtp-tls=implicit` も足します。`LoginMode` が `LOCAL` の時は `--oidc-issuer=<OidcIssuerUri>` を外します（IdP へは
   繋ぎません）。

   ```json
   "command":["net","preflight","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--oidc-issuer=<OidcIssuerUri>","--uploads-root=/app/uploads"]
   ```

3. DB の schema と 2 つの利用者（`ses_migrator`・`ses_app`）を作ります（DB の手順書の 8 章）。DB の管理者の task を、出力の
   `MigratorAdminTaskDefinitionArn` と `MigratorNetworkConfiguration` で実行します（移行用の task と同じ security group `JobSecurityGroupId` で、
   届くのは DB だけです）。2 つの利用者の password は、Secrets Manager の
   `<10-data の名前>/db-migrator`・`<10-data の名前>/db-app` の値が使われます。`--client-cidr` には **VPC の CIDR 全体** を書きます（00-network の
   parameter `VpcCidr`。既にある VPC を使う時は VPC の画面の値。例 `10.80.0.0/16`）。security group は書けず、**後から変えられません**
   （DB の手順書の 8.2）。

   ```json
   "command":["db","accounts","create","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--migrator-user=ses_migrator","--app-user=ses_app","--client-cidr=<VPC の CIDR>"]
   ```

   DB parameter group と task definition（DB の手順書の 2.1 の表・2.2・2.3）は、この template が作り済みです。**表の外の確認** は人が行います
   （2.1 の、log に password の hash が残らないことと、DB の管理者の接続で event などが無いこと）。
4. DB の手順書の 3.1 のとおりに、移行用の task で DB を作ります。命令は次のとおりです（`<RDS の画面の host 名>` は、出力や task definition から
   写さず、人が RDS の画面で確かめて書きます）。

   ```bash
   TASK=$(aws ecs run-task --cluster <ClusterName> --launch-type FARGATE --task-definition <MigratorTaskDefinitionArn> \
     --network-configuration '<MigratorNetworkConfiguration>' \
     --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["migrate","--mode=fresh","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]}]}' \
     --query 'tasks[0].taskArn' --output text)
   # 終わるのを待つ（10 分で待つのをやめるので、終わっていなければもう一度実行する。task は止めない）
   aws ecs wait tasks-stopped --cluster <ClusterName> --tasks "$TASK"
   # 終了 code と、止まった理由
   aws ecs describe-tasks --cluster <ClusterName> --tasks "$TASK" --query 'tasks[0].[stoppedReason,containers[0].exitCode,containers[0].reason]'
   # 証拠（最後の行）
   aws logs tail <MigratorLogGroupName> --since 1h --format short | tail -n 20
   ```

   **上書きするのは `command` だけです**（`environment` を上書きすると、接続先が確かめた物と変わります）。task が終わるまで、どの stack も
   更新しません（DB の手順書の 3.3）。この移行用の task には app 用の利用者の password を渡していないので、
   `--app-user` は使えません。2・3・7・8 の task も、`--task-definition`・`--network-configuration`・`command` だけを替えて同じ形で実行し、同じ形で
   確かめます（log の置き場所も同じです）。
5. 終了 code を DB の手順書の 4 章で、証拠を DB の手順書の 5 章で確かめます。成功したら、DB の手順書の 3.1 のとおりに、すぐ snapshot を取ります
   （RDS の画面の「スナップショットの取得」）。**失敗した時・証拠の最後の行が無い時は、DB の手順書の 6 章に従います。** その案内が「schema を
   作り直す」「snapshot から戻す」の時は、自分では行わず（戻す手順書（9 章）は、業務を始めた後に過去の時点へ戻すための物です）、何もせずに
   製品の提供元へ連絡します。
6. DB の手順書が `verify` を案内した時は、4 と同じ形で、命令だけを次に替えて実行します（`--mode` の選び方は DB の手順書の 4 章）。

   ```json
   "command":["verify","--mode=<fresh か upgrade>","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]
   ```

7. DB の利用者と権限を確かめます（DB の手順書の 8.3）。3 と同じ task で、命令の `create` を `check` に替えます。

   ```json
   "command":["db","accounts","check","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--migrator-user=ses_migrator","--app-user=ses_app","--client-cidr=<VPC の CIDR>"]
   ```

8. file の置き場所（EFS）の最初の形を作ります（DB の手順書の 9.1）。2 と同じ点検の task で実行します。**作らずに app を起動しないでください**
   （app が先に動くと、後で file を戻す時に切り替えられなくなります）。

   ```json
   "command":["uploads","init","--uploads-root=/app/uploads"]
   ```

9. 30-app を、`EnableDatabaseAdminTask` と `EnableOperationsTask` を `false` に戻して更新し、その後で 10-data の `EnableOperationsTask` も `false` に
   戻します（DB の管理者の secret を読める role と、file を書ける点検の role が消えます）。file の照合（DB の手順書の 9.3）・network の確認・
   password の入替え（7.7）の時に、同じ順でまた `true` にします。

### 3.7 初回の起動

1. `BootstrapExpiresAt` を、これから 24 時間以内の時刻に書き直して更新します（`DesiredCount` は `0` のまま）。
2. `DesiredCount` だけを `1` にして更新します。
3. 作業する端末から `https://<PublicHostName>/login` を開き、初期管理者で login します。password は Secrets Manager の
   `<10-data の名前>/initial-admin` の値です。最初の login で変更を求められます。
4. 管理者の手順書（`docs/delivery/admin-guide.md`）の 2 章に従って、管理者の登録・二段階認証・（`OIDC` の時は）IdP の登録と結び付けを行います。
5. 期限までに終わらなければ、7.1 の 3 段で、新しい期限に変えます。

### 3.8 初回の準備を終える

1. 7.1 の 3 段で更新します。2 段目で、`Phase` を `Steady`、`BootstrapExpiresAt` を空、`BreakGlassUsernames` を緊急の口座 1 つ（初期管理者 `admin` と別）、`ClientCidr` を
   利用者の範囲にします。
2. 日常の管理者が login できることを確かめます（`OIDC` は single sign-on、`LOCAL` はパスワードと認証アプリ）。
3. 定期の処理を始める前に、DB の「最新の復元可能時刻」が 10 分以内であることと、AWS Backup の画面に file の復旧ポイントが 1 つ以上あることを
   確かめ、7.1 の 3 段で `SchedulerEnabled` を `true` にします（既定は `true` ですが、Bootstrap の間は `false` を明示しているため、ここで `true` へ戻します）。
4. 初期管理者の password を変えた後は、`IncludeInitialAdminPassword` を `false` にできます（app は変わらないので、そのまま更新できます）。

`Steady` から `Bootstrap` へは戻しません（戻しても app は起動しません）。

### 3.9 入口の確認

作業する端末から次を確かめます（`<host>` は `PublicHostName`）。

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/login                       # 200（login の画面）
curl -s -o /dev/null -w '%{http_code}\n' http://<host>/login                        # 301（https への転送）
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/external-api/v1/ping        # 403 か 404
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/actuator/health             # 403 か 404
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/actuator/prometheus         # 403 か 404
curl -s -o /dev/null -w '%{redirect_url}\n' -H 'X-Forwarded-Proto: http' https://<host>/   # https:// の転送先（偽りの値が使われない）
```

数日の間、WAF の log（10-data の出力の `WafLogGroupName`）で、正規の利用者の要求が 4 つのヘッダーの規則（`header-…`）に当たっていないことを
確かめてから、`ForwardedHeaderRuleAction` を `BLOCK` にします（app は変わらないので、そのまま更新できます）。その後は、次の 4 つが 403 になります。

```bash
curl -s -o /dev/null -w '%{http_code}\n' -H 'X-Forwarded-Prefix: /x' https://<host>/login
curl -s -o /dev/null -w '%{http_code}\n' -H 'X-Forwarded-Host: other.example.com' https://<host>/login
curl -s -o /dev/null -w '%{http_code}\n' -H 'Forwarded: for=192.0.2.1' https://<host>/login
curl -s -o /dev/null -w '%{http_code}\n' -H 'X-Forwarded-Ssl: on' https://<host>/login
```

## 4. parameter の意味

「既定」の「必須」は、値を書かないと作れない物です。組合せの誤り（`Bootstrap` なのに期限が無い、等）は、作成・更新の前に template が拒みます。

### 4.1 00-network

| parameter | 既定 | 意味 |
|---|---|---|
| `VpcCidr` | `10.80.0.0/16` | VPC の範囲（/16〜/21）。**作った後に変えない** |
| `NatGatewayMode` | `PerAz` | NAT gateway を AZ ごとに置く（`PerAz`）か 1 つにする（`Single`）か |

### 4.2 10-data

| parameter | 既定 | 意味 |
|---|---|---|
| `VpcId` | 必須 | DB と file を置く VPC。**作った後に変えない** |
| `AppSubnetA` | 必須 | app を動かす subnet（EFS の口もここに作る）。30-app も同じ物でなければ作れない。**作った後に変えない**（30-app がある間は失敗する） |
| `AppSubnetB` | 必須 | 同じ。別の AZ。**作った後に変えない** |
| `DbSubnetA` | 必須 | DB を置く subnet |
| `DbSubnetB` | 必須 | 同じ。別の AZ |
| `DbInstanceClass` | `db.m7g.large` | DB の大きさ。後から変えられる（短く止まる） |
| `DbAllocatedStorageGiB` | `100` | DB の容量。後から増やせる（減らせない） |
| `DbMaxAllocatedStorageGiB` | `500` | 容量を自動で増やす上限 |
| `DbMultiAz` | `true` | 2 つの AZ に置く。本番は `true` のまま |
| `TrustDocumentWriterRoleArn` | 空 | 個人情報の保全の解除を使う時だけ、信頼文書を書く担当者の IAM role。その role には、出力の access point への mount と書込みの許可を自社で付ける |
| `TrustDocumentWriterSecurityGroupId` | 空 | 上の担当者の端末（EC2 等）の security group。role と一緒に書く |
| `LogRetentionDays` | `400` | app・移行用の task・WAF・DB の log を残す日数。DB を戻した後の照合に使うため、戻せる範囲（35 日）より長くする |
| `EnableDataImport` | `false` | 「データの一括取込」を使う時だけ `true`（7.6）。秘密の値が 1 個増える |
| `EnablePartnerIntegration` | `false` | 外部システムとの連携（参照・受信・送信）を使う時だけ `true`（7.6）。秘密の値と、証明書の file の置き場所が増える |
| `IntegrationTrustWriterRoleArn` | 空 | 外部システムへの送信を使う時だけ、送信先の証明書の file を書く担当者の IAM role。その role には、出力の access point への mount と書込みの許可を自社で付ける |
| `IntegrationTrustWriterSecurityGroupId` | 空 | 上の担当者の端末の security group。role と一緒に書く |
| `EnableOperationsTask` | `false` | 点検の task（3.6）を使う間だけ `true`。30-app の同じ名前の parameter より先に `true` にし、後で `false` に戻す |
| `DbRestoreMark` | 空 | DB を過去の時点に戻した時（戻す手順書の 5.6）と、版上げの失敗から前の版へ戻した時（版上げの手順書の 11.7）だけ、その作業の印。DB にタグとして付き、名前を入れ替えた DB の値（DB の管理者の secret など）を CloudFormation が読み直す。次に戻すまで、そのまま残す |
| `FileRestoreRoleArn` | 空 | DB を戻した後に、無くなった file を backup の写しから補う間だけ、補う端末の IAM role（戻す手順書の 7 章）。補い終わったら空に戻す |
| `FileRestoreSecurityGroupId` | 空 | 上の端末の security group。role と一緒に書き、一緒に空に戻す |

### 4.3 15-hold-journal

使う時だけ作ります（7.6）。

| parameter | 既定 | 意味 |
|---|---|---|
| `VpcId` | 必須 | 10-data と同じ VPC。**作った後に変えない** |
| `DbSubnetA` | 必須 | DB を置く subnet（10-data の DB と同じ subnet でよい） |
| `DbSubnetB` | 必須 | 同じ。別の AZ |
| `DbInstanceClass` | `db.t4g.medium` | DB の大きさ。記録は少ないので小さい物で足りる。後から変えられる（短く止まる） |
| `DbAllocatedStorageGiB` | `20` | DB の容量。後から増やせる（減らせない） |
| `DbMaxAllocatedStorageGiB` | `100` | 容量を自動で増やす上限 |
| `DbMultiAz` | `true` | 2 つの AZ に置く。止まっている間は、保全の対象かを確かめられず削除の処理が止まるため、本番は `true` のまま |
| `DbRestoreMark` | 空 | この DB の表を変えた版上げが失敗し、この DB を版上げの前の snapshot から戻した時だけ、その作業の印（版上げの手順書の 13.2）。DB にタグとして付き、名前を入れ替えた DB の値（DB の管理者の secret など）を CloudFormation が読み直す。次に戻すまで、そのまま残す |
| `LogRetentionDays` | `400` | DB と移行用の task の log を残す日数 |

### 4.4 20-registry

parameter はありません。

### 4.5 30-app

| parameter | 既定 | 意味 |
|---|---|---|
| `DataStackName` | 必須 | 10-data の stack の名前。**取り違えると別の業務の data に繋がる** ため、既定はない。作った後は変えない |
| `RegistryStackName` | 必須 | 20-registry の stack の名前 |
| `VpcId` | 必須 | 10-data と同じ VPC |
| `AlbSubnetA` | 必須 | ALB 専用の subnet（/27 以上） |
| `AlbSubnetB` | 必須 | 同じ。別の AZ |
| `AlbSubnetCidrs` | 必須 | 上の 2 つの subnet の範囲（例 `10.80.0.0/24,10.80.1.0/24`）。00-network の出力を写す。**間違えると login の画面が表示されない**。subnet の範囲をそのまま書く（途中の address を書くと app が起動しない） |
| `AppSubnetA` | 必須 | 10-data と同じ物（違う物では作れない）。ALB の subnet と同じ AZ |
| `AppSubnetB` | 必須 | 同じ。別の AZ |
| `PublicHostName` | 必須 | 利用者が開く host 名。他の host 名の要求は 404 になる |
| `CertificateArn` | 必須 | 上の host 名の証明書（ACM、同じ region） |
| `AlbScheme` | `internet-facing` | `internal` は社内の network からだけ使う時。**作った後は変えられない**（変えるには 30-app を削除して作り直す） |
| `BootstrapClientCidr` | 空 | Bootstrap の時だけ。作業する端末の範囲（/24〜/32。/32 を推奨）。Bootstrap の間はここからだけ開けられる |
| `ClientCidr` | 空 | Steady の時に必須。利用者が画面を開ける送信元の範囲（先頭の address で書く） |
| `ClientCidr2` | 空 | 同じ（2 つ目。別の範囲を書く） |
| `ClientCidr3` | 空 | 同じ（3 つ目。別の範囲を書く） |
| `ForwardedHeaderRuleAction` | `COUNT` | 経路を偽る 4 種類のヘッダーの扱い（3.9） |
| `RateLimitPerFiveMinutes` | `20000` | 同じ送信元からの 5 分間の要求の上限。超えた送信元は 403 になる |
| `MetricsScraperCidr` | 空 | 監視の server から計測値を読む時だけ、その送信元。空なら外から誰も読めない。Steady の時だけ効く |
| `MetricsScraperUsername` | `metrics-scraper` | 計測値を読む機械用の利用者名（password は自動で作られる） |
| `AppImageDigest` | 必須 | app の image の digest（`sha256:` と 64 桁） |
| `MigratorImageDigest` | 必須 | 移行用の image の digest |
| `ClamavImageDigest` | 必須 | ClamAV の image の digest |
| `Phase` | 必須 | `Bootstrap`（初回の準備）か `Steady`（その後） |
| `DesiredCount` | `0` | app の数。`0`（停止）か `1`（稼働） |
| `BootstrapExpiresAt` | 空 | Bootstrap の時だけ。準備の期限（app を起動する時から 24 時間以内。例 `2026-01-31T18:00:00+09:00`） |
| `BreakGlassUsernames` | 空 | Steady の時だけ。日常の管理者が login できない時の緊急の口座 1 つ（`admin` と別。日常の管理者 2 名と緊急の口座 1 つ。7.8） |
| `SchedulerEnabled` | `true` | 定期の処理（file の清掃・契約の更新・通知など）。通常の運用（Steady）では既定の `true` のまま。初回の準備（Bootstrap）の間は `false` を明示する（既定のままでは作成・更新を拒む）。DB を戻した直後の確認の間も `false` |
| `IncludeInitialAdminPassword` | `true` | 移行用の task に初期管理者の password を渡すか |
| `LoginMode` | 必須 | login の方式。`OIDC`（企業の IdP の single sign-on）か `LOCAL`（全員がパスワードと認証アプリ）。**作った後は変えない** |
| `RememberedDeviceEnabled` | `true` | `LOCAL` の時だけ働く。管理者以外の利用者が、本人の選んだ端末で確認コードの入力を 30 日の間省略することを認めるか。`false` にすると、既に省略を選んだ端末も含めて、全員が login のたびに確認コードを入れる。後から変えられる（変え方は 7.1） |
| `OidcIssuerUri` | 空 | `OIDC` の時は必須（`LOCAL` の時は空のまま。下の 6 つも同じ）。IdP の issuer。末尾の `/` の有無まで同じに書く |
| `OidcAuthorizationUri` | 空 | `OIDC` の時は必須。IdP の authorization_endpoint |
| `OidcTokenUri` | 空 | `OIDC` の時は必須。IdP の token_endpoint |
| `OidcJwkSetUri` | 空 | `OIDC` の時は必須。IdP の jwks_uri |
| `OidcUserInfoUri` | 空 | `OIDC` の時は必須。IdP の userinfo_endpoint |
| `OidcAcceptedMfaAmr` | 空 | `OIDC` の時だけ。IdP が二段階認証の時だけ返す `amr` の値。空なら既定（`mfa,otp,fido,fido2`） |
| `OidcAcceptedMfaAcr` | 空 | `OIDC` の時だけ。IdP が二段階認証の時だけ返す `acr` の値 |
| `MailEnabled` | `false` | mail を送るか |
| `SmtpHost` | 空 | mail の server |
| `SmtpPort` | `587` | mail の server の port（STARTTLS） |
| `MailFrom` | 空 | 送信元の mail address |
| `FreeeEnabled` | `false` | freee と連携するか |
| `FreeeClientId` | 空 | freee の client id |
| `FreeeRedirectUri` | 空 | freee に登録した redirect URI |
| `CalendarGoogleEnabled` | `false` | Google カレンダーと連携するか（`true` の時は下の 2 つも必須。client secret は `calendar-google` の secret に入れる） |
| `CalendarGoogleClientId` | 空 | Google カレンダーの client id |
| `CalendarGoogleRedirectUri` | 空 | Google に登録した redirect URI |
| `CalendarMicrosoftEnabled` | `false` | Microsoft カレンダーと連携するか（`true` の時は下の 2 つも必須。client secret は `calendar-microsoft` の secret に入れる） |
| `CalendarMicrosoftClientId` | 空 | Microsoft カレンダーの client id |
| `CalendarMicrosoftRedirectUri` | 空 | Microsoft に登録した redirect URI |
| `CalendarMicrosoftTenant` | `common` | Microsoft カレンダーの Entra ID tenant 指定（単一tenantだけ許可する場合は tenant ID か domain） |
| `AppBaseUrl` | 空 | 購読URLの組み立てに使う公開 origin。購読URLを発行する前に必ず設定する（空では相対pathになり外部から開けない） |
| `ClamavPrivateMirror` | 空 | 社内の署名の mirror（443 番） |
| `ClamavProxyServer` | 空 | 署名の取得に使う、認証の無い proxy |
| `ClamavProxyPort` | 空 | 上の proxy の port |
| `ClamavMaxSignatureAgeHours` | 空 | 署名の古さの上限（時間）。空なら 120 |
| `TaskSize` | `Standard` | `Standard`（2 vCPU・6 GiB）か `Large`（4 vCPU・14 GiB） |
| `AlarmEmail` | 空 | 警報を送る mail address |
| `DbFreeStorageAlarmGiB` | `20` | DB の空きがこれを下回ったら警報（GiB）。容量の自動の拡張は空きが 1 割ほどになってから始まるため、先に鳴ることがある |
| `DbConnectionsAlarm` | `60` | DB の接続の数がこれを超えたら警報 |
| `ResumeLedgerCopyAlignmentEnabled` | `false` | 経歴書の取込みの控えを、文書の保存の規則に合わせて処分の対象にするか。規則を決めるまで `false` |
| `PrivacyTrustAnchorFile` | 空 | 個人情報の保全の解除を使う時だけ。信頼文書の file |
| `PrivacyTrustMaxDocumentAge` | 空 | 信頼文書の有効な期間（5 分〜31 日。例 `7d`） |
| `QuiesceDisabledTicket` | 空 | 更新の一時停止の仕組みの不具合の時だけ、承認された変更の番号（`CHG-1234` の形） |
| `EmergencyAccessExpiresAt` | 空 | 通常は空。緊急の入口を開く時だけ、その期限（日本時間。app を起動する時から 4 時間以内。7.8） |
| `EmergencyAccessTicket` | 空 | 通常は空。緊急の入口を開く時だけ、承認された変更の番号（英数字と `. _ : # / -` の 3〜54 文字。同じ番号は 1 回だけ。7.8） |
| `EnableDataImport` | `false` | 「データの一括取込」を使う時だけ `true`（7.6）。先に 10-data の同じ名前の parameter を `true` にする |
| `EnablePartnerInbound` | `false` | 「外部システムからの参照・受信」を使う時だけ `true`（7.6）。Steady の時だけ |
| `PartnerCidr` | 空 | 外部システムの送信元の範囲（/16〜/32）。`EnablePartnerInbound` が `true` の時は必須。ここから届くのは `/external-api/` の下だけ |
| `PartnerCidr2` | 空 | 同じ（2 つ目。別の範囲を書く） |
| `PartnerCidr3` | 空 | 同じ（3 つ目。別の範囲を書く） |
| `PartnerInboundProviders` | 空 | 連絡（webhook）を受け取る相手の名前（comma で区切る）。空なら連絡は全て拒む |
| `EnablePartnerOutbound` | `false` | 「外部システムへの送信」を使う時だけ `true`（7.6） |
| `PartnerDestinations` | 空 | 送信先（英小文字の host 名と `:443`。comma で区切る）。`EnablePartnerOutbound` が `true` の時は必須 |
| `PartnerTruststoreFile` | 空 | 送信先の証明書を確かめる file（PKCS12。`/app/integration-trust/` の下）。`EnablePartnerOutbound` が `true` の時は必須 |
| `HoldJournalStackName` | 空 | 「個人情報の保存期間と保全」を使う時だけ、15-hold-journal の stack の名前。**一度書いたら変えず、空にもしない** |
| `EnableDatabaseAdminTask` | `false` | DB の schema と利用者を作る task を使う間だけ `true`（3.6・7.7）。DB の管理者の secret を読める role ができる |
| `DatabaseAdminRotate` | `none` | DB の利用者の password を替える間だけ、替える利用者（`app` か `migrator`）。DB の管理者の task が新しい値の版を読む（7.7） |
| `EnableOperationsTask` | `false` | 点検の task（3.6）を使う間だけ `true`。先に 10-data の同じ名前の parameter を `true` にする |

社内の proxy について: app 自身（IdP・freee・mail への通信）は proxy を使えません。app 用の subnet から直接外へ出られるようにしてください。
proxy を使えるのは ClamAV の署名の取得だけです。

ClamAV の署名（ウイルスの定義）について: 署名は納品物に含まれていません。ClamAV は task が起動するたびに（作り直し・入替えの後も）、署名の
全て（数百 MiB）を ClamAV の配布元か、`ClamavPrivateMirror` の mirror・`ClamavProxyServer` の proxy から取ってから、検査を始めます。取り
終わるまでの数分（経路が遅いと、それより長く）は file を検査できないため、その間は、検査してから file を保存する操作が拒まれます。利用者が
file を上げる操作（取込みの元の file を含む）のほか、提案の「スキルシート出力」（出力したスキルシートを提案に保存します）と、本人からの開示の
請求に応える資料（開示する資料）を作る操作も拒まれます。画面には「ファイルの安全性を確認できないため保存を拒否しました」などと出て、上げた
file は隔離されます。file を保存しない画面と操作は、その間も使えます。
ただし、請求書・見積書・作業報告書・契約書の PDF は、その間も作れて、画面は成功を示します。この 4 つは、作った PDF を画面「法定文書台帳」にも
登録しますが、その登録には検査が要るため、その間に作った PDF は台帳に登録されないことがあります（画面には何も出ません）。
検査が始まった後に、管理者が画面「隔離中のファイル」で再検査し、上げた人にもう一度上げるよう伝えます（管理者の手順書の 9 章）。拒まれたスキルシートの
出力と開示する資料は、検査が始まった後に作り直します。その間に作った請求書・見積書・作業報告書・契約書の PDF は、画面「法定文書台帳」に載って
いるかを確かめます。載っていない請求書・見積書・作業報告書は、PDF をもう一度出してから、もう一度確かめます。載っていない契約書は、もう一度
出しても台帳に載りません（台帳に載せるのは、契約書を作った時だけです）。まだ「送信」していなければ、画面「契約書・電子署名」の「新規作成」で
作り直し、作り直した物（新しい下書きで、台帳に載ります）を送ります。その間に作った物は「下書き」のまま一覧に残るので、送りません。既に
「送信」していれば、二つ目は作らず、署名を終えた契約書が台帳に載ることを確かめます。
配布元・mirror・proxy に届かない間は、署名を取れないため検査が始まりません（A12）。task を起動するたびに署名の全てを取るため、配布元が短い間の繰返しの取得を拒むことがあります。task を
何度も作り直す時は、社内の mirror を使うことを勧めます。

## 5. 秘密の値

秘密の値は Secrets Manager に置き、parameter・画面・log には出ません。名前は `<10-data の名前>/…` です。

| secret | 作り方 | JSON の key |
|---|---|---|
| `app/BATCH_TOKEN_SECRET` | 自動 | `BATCH_TOKEN_SECRET` |
| `app/SESSION_HASH_KEY` | 自動 | `SESSION_HASH_KEY` |
| `app/MFA_ENCRYPTION_KEY` | 自動。**失うと、登録済みの二段階認証が全て使えなくなる** | `MFA_ENCRYPTION_KEY` |
| `app/PWA_CONTEXT_SECRET` | 自動 | `PWA_CONTEXT_SECRET` |
| `app/BP_BANK_ACCOUNT_ENCRYPTION_KEY` | 自動。**失うと、口座番号が読めなくなる** | `BP_BANK_ACCOUNT_ENCRYPTION_KEY` |
| `app/CERTIFICATION_NUMBER_CRYPTO_KEYS_V1` | 自動。**失うと、資格の番号が読めなくなる** | `CERTIFICATION_NUMBER_CRYPTO_KEYS_V1` |
| `app/COMPLIANCE_GATE_CREDENTIAL_CRYPTO_KEYS_V1` | 自動。**失うと、確認者の資格の情報が読めなくなる** | `COMPLIANCE_GATE_CREDENTIAL_CRYPTO_KEYS_V1` |
| `app/COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_KEYS_V1` | 自動 | `COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_KEYS_V1` |
| `app/METRICS_SCRAPER_PASSWORD` | 自動 | `METRICS_SCRAPER_PASSWORD` |
| `app/FREEE_TOKEN_ENCRYPTION_KEY` | 自動 | `FREEE_TOKEN_ENCRYPTION_KEY` |
| `app/CALENDAR_TOKEN_ENCRYPTION_KEY` | 自動。**失うと、カレンダー連携の token が読めなくなる** | `CALENDAR_TOKEN_ENCRYPTION_KEY` |
| `app/IMPORT_ROW_REFERENCE_HMAC_KEY` | 自動（データの一括取込を使う時だけ作る） | `IMPORT_ROW_REFERENCE_HMAC_KEY` |
| `app/INTEGRATION_HUB_PUBLIC_ID_KEY` | 自動（外部システムを使う時だけ作る） | `INTEGRATION_HUB_PUBLIC_ID_KEY` |
| `app/INTEGRATION_HUB_CRYPTO_KEYS_V1` | 自動（外部システムを使う時だけ作る）。**失うと、外部システムの接続の情報が読めなくなる** | `INTEGRATION_HUB_CRYPTO_KEYS_V1` |
| `app/INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER` | 自動（外部システムを使う時だけ作る）。**失うと、外部システムの認証の情報が全て使えなくなる** | `INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER` |
| `db-app` | 自動 | `username`・`password` |
| `db-app-url` | 自動（秘密ではない。app の接続先） | `url` |
| `db-migrator` | 自動 | `username`・`password` |
| `initial-admin` | 自動 | `password` |
| `oidc` | **人が入れる（`LoginMode` が `OIDC` の時。`LOCAL` なら空のまま）** | `client_id`・`client_secret` |
| `smtp` | **人が入れる（mail を使う時）** | `username`・`password` |
| `freee` | **人が入れる（freee を使う時）** | `client_secret` |
| `calendar-google` | **人が入れる（Google カレンダーを使う時）** | `client_secret` |
| `calendar-microsoft` | **人が入れる（Microsoft カレンダーを使う時）** | `client_secret` |
| `integration-truststore` | **人が入れる（外部システムへ送信する時だけ作る）** | `password`（`PartnerTruststoreFile` の file の password） |

15-hold-journal（使う時だけ）の秘密の値は、名前が `<15-hold-journal の名前>/…` で、その stack の鍵で暗号化します。

| secret | 作り方 | JSON の key |
|---|---|---|
| `journal-migrator` | 自動 | `username`・`password` |
| `journal-app` | 自動 | `username`・`password` |

人が入れる物は、最初は値がありません。入れずに起動すると、task が「秘密の値を取れない」で止まります。

1. Secrets Manager の画面で secret を開き、「シークレットの値を取得する」→「シークレットの値を設定」を選びます。
2. 「プレーンテキスト」に JSON を貼ります（例: `{"client_id":"…","client_secret":"…"}`）。前後に空白や改行を入れません。
3. 値を変えた後は、ECS の画面で service の「新しいデプロイの強制」を行うと、app が新しい値で起動します。

注意:

- **自動で作られた値を、画面で書き換えたり「ローテーション」を有効にしたりしないでください**（暗号化した data が読めなくなります）。
- CloudShell で値を入れる時は、命令の履歴に値を残さないよう、画面から入れることを勧めます。
- DB の管理者（master）の password は、RDS が別の secret（出力の `DbMasterSecretArn`）で自動で管理し、定期に変わります。

### 自動で作られた値が変わってしまった時（前の値に戻す）

自動で作る規則（長さなど）を変えて更新すると、値が作り直されます。3.1 の stack policy を貼ってあれば拒まれますが、貼り忘れや画面の操作で
変わることがあります。**最初の値を確かめられるまで、どの更新も（取消しも）しないでください**。値が変わるたびに、前の値が 1 つずつ奥へ押しやられます。

値が変わった後に app が起動し直すと、その間に登録された二段階認証・口座番号・資格の番号・freee の接続は、**誤った値で暗号化されます**。元の値だけで
なく、**誤った値も消えないようにする** ことが大切です。

1. app を止めます（7.3 の「緊急に止める」）。
2. 全ての版を、作られた日時の順に見ます。label（AWSCURRENT・AWSPREVIOUS）の付いていない版も出るように、`--include-deprecated` を必ず付けます。
   `<表の名前>` は、この章の表の左の名前です（例 `app/MFA_ENCRYPTION_KEY`・`db-app`・`initial-admin`）。

   ```bash
   aws secretsmanager list-secret-version-ids --include-deprecated --secret-id <10-data の名前>/<表の名前> \
     --query 'sort_by(Versions,&CreatedDate)[].[CreatedDate,VersionId,VersionStages]' --output text
   ```

   **元の値は、`SES_ORIGINAL` の付いた版です**（3.3 の 4。付けていない時は、10-data を作った日時の版）。**AWSPREVIOUS とは限りません**（更新が
   失敗して取り消された時は、取消しでもう一度値が作られ、元の値の AWSPREVIOUS は外れています）。label の無い版は、作られて 24 時間の間と、版が
   100 個を超えない間は残ります。見つからなければ、何も変えずに製品の提供元へ連絡します。
3. 値を戻す前に、**元の値の版と、誤った値の版の全てに label を付けます**（label の付いた版は消されません）。元の値に `SES_ORIGINAL` が付いていれば、
   1 つ目の命令は要りません。誤った値の版が 2 つ以上ある時は、作られた順に `SES_WRONG_1`・`SES_WRONG_2`・… とします。前に使った番号は
   使い回しません。

   ```bash
   aws secretsmanager update-secret-version-stage --secret-id <10-data の名前>/<表の名前> --version-stage SES_ORIGINAL \
     --move-to-version-id <元の値の版の ID>
   aws secretsmanager update-secret-version-stage --secret-id <10-data の名前>/<表の名前> --version-stage SES_WRONG_1 \
     --move-to-version-id <誤った値の版の ID>
   ```

4. 元の値の版を、今の値に戻します。

   ```bash
   aws secretsmanager update-secret-version-stage --secret-id <10-data の名前>/<表の名前> --version-stage AWSCURRENT \
     --move-to-version-id <元の値の版の ID> --remove-from-version-id <今 AWSCURRENT の版の ID>
   ```

5. もう一度 2 を実行して、元の値の版に AWSCURRENT が、誤った値の版に `SES_WRONG_1` などが付いたことを確かめます。変わった物が他にもあれば、
   全てに 2〜5 を行います（DB の利用者の password の `db-app`・`db-migrator` も同じです）。
6. 値が変わった後に、task が起動し直していないかを、ECS の event で確かめます。

   ```bash
   aws ecs describe-services --cluster <ClusterName> --services <ServiceName> --query 'services[0].events[].[createdAt,message]' --output text
   ```

   - 誤った値の版が作られた日時より後に `has started` の行が **あれば**、その間に登録された物は誤った値で暗号化されています。
     **app を起動せずに、製品の提供元へ連絡します**。event は新しい 100 件だけなので、その日時まで遡れない時も「あった」と見なします。
   - **無ければ**、app を起動してかまいません（30-app だけを更新します。10-data は更新しません）。ただし、7 の「取消しも失敗していた時」は除きます。
7. **まだ終わりではありません。** 値が変わった原因によって、次のとおりにします（10-data の stack の「イベント」で確かめます）。
   - **更新が成功していた時**（`UPDATE_COMPLETE`）: stack が覚えている規則は誤ったままなので、
     **template を正しい物へ戻す更新でも、もう一度値が変わります**。製品の提供元に連絡し、**app を止めてから** 正しい template へ更新し、**直後に**
     同じ手順（2〜5）で元の値へ戻します。app を起動するのは、その後です。stack policy を既に貼っている時は、この更新も拒まれるので、提供元の
     指示で、7.5 の一時の policy（`--stack-policy-during-update-body`）をその 1 回だけ指定します。
   - **更新が取り消されていた時**（`UPDATE_ROLLBACK_COMPLETE`）と、画面の操作で変わった時: stack が覚えている規則は元のままなので、正しい template への
     更新では値は変わりません。変更セットに秘密の値が出ないことを確かめてから更新します。
   - **取消しも失敗していた時**（`UPDATE_ROLLBACK_FAILED`）: stack では何もせず（「更新ロールバックを続行」も押さない）、製品の提供元へ連絡します。
     6 で `has started` の行が無くても、app は起動しません。
8. 3.1 の stack policy を貼り直します（7.5）。

## 6. 変えると作り直しになる物

次の物は、変えると AWS が **別の物を作り直します**。parameter にせず、template の中で固定するか、stack の名前から作っています。template の値を
書き換えないでください。

3.1 の stack policy は、次の物の **作り直しと削除** を拒みます。自動で作る秘密の値と鍵は、**変更も** 拒みます（長さなどを変えるだけで値が作り直され、
それは AWS では「置換」ではなく「変更」になるためです）。それ以外の変更（DB の大きさなど）は拒みません。**10-data を更新する時は、必ず変更セットを
見てください**（7.2）。

| 物 | 変えてはいけない値 | 作り直すとどうなるか |
|---|---|---|
| DB（`Db`） | 名前・種類・暗号化・鍵・port・subnet group・管理者の名前 | 空の DB になる（古い DB は snapshot が残る） |
| file（`FileSystem`） | 暗号化・鍵・性能の方式 | 空の file system になる（古い物は残る） |
| access point（`UploadsAccessPoint`・`PrivacyTrustAccessPoint`・`IntegrationTrustAccessPoint`） | 置き場所・uid・gid | 別の directory を指す |
| 鍵（`DataKey`・`SecretsKey`） | 消さない・無効にしない | その鍵で暗号化した物が全て読めなくなる |
| 保全の記録の DB（15-hold-journal の `Db`・`JournalKey`・`BackupVault`） | 10-data の DB と同じ。stack の名前（記録の識別子になる） | **保全の記録を失い**、止めるべき削除を止められなくなる |
| backup の置き場所（`BackupVault`） | 名前・鍵 | 以前の backup が別の所に残る |
| 秘密の値 | 名前・自動で作る規則（`GenerateSecretString`） | 値が変わり、暗号化した data が読めなくなる。DB に接続できなくなる（5 章の「前の値に戻す」） |
| log（`AppLogGroup` 等） | 名前 | 以後の log が別の所に出る |
| image の置き場所 | 名前・暗号化の方式 | 空になる |
| VPC | `VpcCidr` | 中の物が全て作り直しになる（使われている間は失敗する） |

DB の版（8.4.13）は、製品の新しい版で確かめた後に、製品の提供元が template ごと替えます。自動の版上げは無効にしてあります。DB の版は下げられない
ので、DB の版を上げる版は、製品の他の変更と分けた別の版として渡します（版上げの手順書の 2 章）。

## 7. 更新と設定の変更

設定を変える時は、stack の「更新」で parameter を変えます。ECS や RDS の画面で直接変えないでください（次の更新で戻ります。7.3 の緊急の停止を除く）。

### 7.1 app の設定の変更（30-app）は 3 段で行う

更新が失敗すると、CloudFormation は stack 全体を **1 つ前の値** へ戻します。app を動かしたまま設定を変えて起動に失敗すると、旧い設定の app が
もう一度起動します。それを避けるため、**app の task definition（`AppTaskDefinition`）を変える更新は、どれも次の 3 段で行います**（例外は
ありません）。

1. `DesiredCount` だけを `0` にして更新する（app が止まる）。
2. `DesiredCount` が `0` のまま、設定を変えて更新する（必要なら、この後で DB を更新する）。
3. `DesiredCount` だけを `1` にして更新する。

template の `DesiredCount` が既に `0` の時（3.7 など）は、2 から始めます。「緊急に止める」（7.3）で止めた時は、template の値が `1` のままなので、
1 から始めます。
1 が済んだ後は、どこで失敗しても戻る先は `0` なので、旧い設定の app は起動しません。1 の失敗だけは旧い設定のまま動き続ける（止めてあった時は
動き出す）ので、もう一度 1 から行います。

「スタックの失敗オプション」は、既定の「すべてのスタックリソースをロールバックする」を選びます。

- 3 の起動の失敗は、app がすぐ終わる誤り（設定の誤り・DB の版の不一致など）なら数分、起動したのに状態の判定が通らない誤りなら **30 分ほど** で
  ECS が判定し、更新が失敗して `0` へ戻ります（警報 A09・A16・A27）。log を見て原因を直し、2 からやり直します。
- 3 がいつまでも終わらない時は、stack の画面の「更新のキャンセル」を押します（`DesiredCount` が `0` に戻ります）。1 の途中では押しません（`1` に戻り、
  app が動きます）。
- app の task definition を変えない変更（警報・WAF の規則・送信元の範囲・証明書・`IncludeInitialAdminPassword`・準備と点検の task の
  `EnableDatabaseAdminTask`・`DatabaseAdminRotate`・`EnableOperationsTask`）は、app を止めずに 1 回で更新できます（最後の 4 つは、移行用の image の
  task definition だけを変えます）。変更セットで確かめます（7.2）。追加の機能（7.6）を使い始める・その範囲や送信先を変える更新は、app の
  task definition を変えるので 3 段です。

### 7.2 変更セットを見る

更新は必ず「変更セットの作成」で中身を見てから実行します。

- 30-app で app を止めずに更新してよいのは、次の 2 つが両方とも成り立つ時だけです。
  - `AppTaskDefinition` が「変更」にも「置換」にも出ない。
  - `Service` の「変更の詳細」に `TaskDefinition`・`DesiredCount`・`ForceNewDeployment` が無い。
- 30-app の「置換」が True になってよいのは、task definition（`AppTaskDefinition`・`MigratorTaskDefinition`・`MigratorAdminTaskDefinition`・
  `MigratorOpsTaskDefinition`・`JournalMigratorTaskDefinition`・`JournalAdminTaskDefinition`）だけです。「条件付き」は、他の resource の値に依存している
  ために出るもので、実際には変わらないことが多いので、続けてかまいません（送信元の範囲を変えると、security group に依存する `Service`・
  `LoadBalancer`・`AppSecurityGroup` が「条件付き」や「動的」として出ることがあります）。
- **10-data**: 「置換」が True の物が 1 つでもあれば中止します。**「変更」（Modify）だけでも、秘密の値（名前の最後が `Secret` の物。
  `AppDatabaseUrlSecret` を除く）や鍵（`DataKey`・`SecretsKey`）が出たら中止** し、製品の提供元へ問い合わせます。
- DB の容量が自動で増えた後に 10-data を更新する時は、先に `DbAllocatedStorageGiB` を RDS の画面の今の大きさに合わせます（小さい値のままだと、
  容量を減らす変更と見なされて失敗することがあります）。

### 7.3 緊急に止める・機能を閉じる

**緊急に止める**（最も速い）: CloudShell で次を実行するか、ECS の画面で service の「必要なタスク」を 0 にします。

```bash
aws ecs update-service --cluster <ClusterName> --service <ServiceName> --desired-count 0
```

落ち着いたら、30-app を `DesiredCount` だけを `0` にして更新し、template の値とそろえます（そろえる前に他の更新をすると、app が起動することが
あります）。

**追加の機能を閉じる**: app の追加の機能（「資格・学習・不足スキルの管理」など 7 つ）は、app の設定の値で開閉します（既定は全て ON。
管理者の手順書（`docs/delivery/admin-guide.md`）の 6 章）。この template には、機能を 1 つずつ閉じる parameter はありません。閉じる必要がある時は、
まず上の「緊急に止める」で app を止め、製品の提供元へ問い合わせます。

### 7.4 製品を新しい版にする

**同じ場所の `upgrade.md`（以下「版上げの手順書」）に従います。** 版を上げる作業と、失敗した時に前の版へ戻す作業と、その演習の手順です。
**本番で初めて行わないでください。** 新しい版を受け取る度に、本番の前に版上げの手順書の 16 章の演習を行い、各段の所要時間を記録しておきます
（利用者に知らせる作業の時間枠は、その値で決めます）。

版上げの手順書の要点です。手順を自分の判断で変えると、次の所で前の版へ戻れなくなることがあります。

1. 新しい image を 20-registry の置き場所へ写し、digest を確かめます（3.4）。置き場所は上書きできない設定なので、旧い版の image も残ります。
2. 30-app を、`DesiredCount` だけを `0` にして止め、`SchedulerEnabled` を `false`、送信元を作業する端末だけにします。利用者を入れず、定期の処理を
   止めたまま確かめるので、前の版へ戻しても、失う業務の data も、外へ出た物もありません。
3. DB の手順書の 3.2 の 1 と 2（app が止まったことの確かめと、失敗した時に戻す snapshot）を行います。旧い template・parameter・stack policy・
   image の digest を記録し、file は、AWS Backup で EFS の「オンデマンドバックアップ」を取ります。**この記録が無いと、前の版へ戻せません。**
4. 10-data・15-hold-journal・20-registry の template も新しくなる時は、**stack policy も新しい file に入れ替えてから**（7.5）、変更セットを見て
   更新します。30-app を新しい template と digest で更新します（`DesiredCount` は `0` のまま）。
5. DB の手順書の 3.2 の 3 と 4 を行います。命令は、3.6 の 4 と同じ形で、次に替えます（`--from-version` に書く値は DB の手順書の 1 章）。

   ```json
   "command":["migrate","--mode=upgrade","--from-version=<今の DB の版>","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]
   ```

   **終了 code が 0 になるまで、`DesiredCount` を `0` のままにします**。失敗した時は DB の手順書の 6 章に従い、その案内が終わるまで 30-app を更新
   しません（続きの実行は、同じ image と同じ設定で行うためです）。変更の途中の DB では、どの版の app も起動を拒みます。
6. app を、定期の処理を止め、送信元を作業する端末だけにしたまま起動し、業務を確かめます。新しい版を使うと決めてから、定期の処理と送信元を元に
   戻し、利用者を入れます。**利用者を入れた後は、前の版へ戻せません**（利用者の入力が失われるため。版上げの手順書の 14.3）。

5 が成功した後に、旧い版の app は起動できません（DB と版が合わないため、起動を拒みます）。そこで、利用者を入れる前に失敗した時は、DB と app を
一緒に前の版へ戻します（版上げの手順書の 11 章）。

- 3 の snapshot から DB を作り、9 章の戻す手順書と同じく **名前を入れ替えて** 使い、10-data の `DbRestoreMark` で CloudFormation に読み直させます。
  snapshot から作る命令では指定できない設定（容量の上限など）は、作った後に DB の変更で合わせます。
- 30-app を、3 で記録した旧い template と旧い digest で更新し直し、**旧い版の移行用の image で DB を確かめて** から、旧い版の app を起動します。
- 秘密の値と鍵は、新しい版で増えても、前の版へ戻す時に消しません（stack policy が消させません）。DB の版（`EngineVersion`）は下げられないので、
  DB の版を上げる版は別の版として渡されます（6 章）。file の置き場所の形は、版上げでは変わりません。
- 保全の記録の DB は、DB の手順書の 7.1 のとおりに更新します。この DB の表を変えた版が失敗した時だけ、条件を確かめてから、版上げの前の snapshot
  から戻します（版上げの手順書の 13 章。15-hold-journal の `DbRestoreMark`）。
- 業務を始めた後に DB と file を過去の時点に戻す時（9 章の戻す手順書）とは別の手順です。版上げの失敗から戻す時は、戻す手順書ではなく、版上げの
  手順書に従います。

### 7.5 stack policy の確かめ・貼り直し・入れ替え

stack policy は、作った後は画面から貼れません。CloudShell で行います（file は CloudShell に上げておきます）。

```bash
# 今の policy を見る（`None` と出たら貼られていない）
aws cloudformation get-stack-policy --stack-name <10-data の名前> --query StackPolicyBody --output text
# 貼る・入れ替える
aws cloudformation set-stack-policy --stack-name <10-data の名前> --stack-policy-body file://stack-policy-10-data.json
aws cloudformation set-stack-policy --stack-name <20-registry の名前> --stack-policy-body file://stack-policy-20-registry.json
aws cloudformation set-stack-policy --stack-name <15-hold-journal の名前> --stack-policy-body file://stack-policy-15-hold-journal.json   # 使う時だけ
```

- **作る時に貼り忘れたら、すぐに貼ります**（貼るまで、10-data を更新しません）。貼った後に 1 つ目の命令で確かめます。
- **template と一緒に policy も入れ替えます**。新しい版で自動で作る秘密の値が増えた時、旧い policy のままでは、その値が守られません。順番は、
  policy → 変更セット → 更新です。
- 拒まれる変更がどうしても要る時（鍵の policy の変更など）は、**製品の提供元の指示がある時だけ**、その更新 1 回に限って一時の policy を指定します
  （`aws cloudformation update-stack` の `--stack-policy-during-update-body`）。`set-stack-policy` で緩めた policy に入れ替えて、戻し忘れることが
  ないようにするためです。

### 7.6 追加の機能を使う時

追加の機能のうち、次の 4 つは、使う前に AWS の側の設定が要ります。他の機能（「資格・学習・不足スキルの管理」など）は、
AWS の側の設定は要りません。**使わない機能の parameter は既定のままにしてください。秘密の値・role・security group・入口の規則・DB のどれも
作られず、費用も増えません。**

| 機能 | 使う前に有効にする parameter | 増える物 | 費用 |
|---|---|---|---|
| データの一括取込 | 10-data と 30-app の `EnableDataImport` | 秘密の値 1 個 | 増える（秘密の値 1 個分） |
| 外部システムからの参照・受信 | 10-data の `EnablePartnerIntegration`。30-app の `EnablePartnerInbound`・`PartnerCidr`（〜`PartnerCidr3`）・`PartnerInboundProviders` | 10-data に秘密の値 4 個と証明書の file の置き場所（受信だけでも、送信と共用で作る）、入口の規則（決めた送信元からの `/external-api/` の下だけ） | 増える（秘密の値 4 個分と WAF の address の一覧 1 つ） |
| 外部システムへの送信 | 10-data の `EnablePartnerIntegration`。30-app の `EnablePartnerOutbound`・`PartnerDestinations`・`PartnerTruststoreFile` | 10-data に秘密の値 4 個と証明書の file の置き場所（受信と共用） | 増える（秘密の値 4 個分。受信で作り済みなら増えない） |
| 個人情報の保存期間と保全 | 15-hold-journal を作り、30-app の `HoldJournalStackName` | **DB がもう 1 台**（2 つの AZ）、鍵、backup の置き場所、秘密の値 2 個と DB の管理者の 1 個、警報 1 個（A32） | **大きく増える**（DB 1 台分） |

30-app の parameter を変える更新は、どれも 7.1 の 3 段で行い、2 段目で変えます。10-data は、30-app より先に（やめる時は後に）更新します。10-data を
更新する前に変更セットを見て、増えるのが表の物だけであることを確かめます（7.2）。作られた秘密の値には、3.3 の 4 と同じ label を付けます。

```bash
DATA=<10-data の名前>
for s in app/IMPORT_ROW_REFERENCE_HMAC_KEY app/INTEGRATION_HUB_PUBLIC_ID_KEY app/INTEGRATION_HUB_CRYPTO_KEYS_V1 \
  app/INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER; do
  v=$(aws secretsmanager list-secret-version-ids --secret-id "$DATA/$s" \
    --query "Versions[?contains(VersionStages,'AWSCURRENT')].VersionId" --output text) || continue
  aws secretsmanager update-secret-version-stage --secret-id "$DATA/$s" --version-stage SES_ORIGINAL --move-to-version-id "$v" \
    --query Name --output text
done
```

使っていない機能の secret は無いので、その行は失敗します（かまいません）。使い始めた機能の名前が出れば終わりです。

**データの一括取込**: 10-data、30-app の順に `EnableDataImport` を `true` にします。

**外部システムからの参照・受信**:

1. 10-data の `EnablePartnerIntegration` を `true` にします。
2. 30-app の `EnablePartnerInbound` を `true` にし、`PartnerCidr`（〜`PartnerCidr3`）に外部システムの送信元の範囲（/16〜/32）を書きます。範囲が空の
   ままでは有効にできません（Steady の時だけ）。連絡（webhook）を受ける時は、`PartnerInboundProviders` に相手の名前を書きます。ALB の subnet
   （`AlbSubnetCidrs`）は、どちらも /24〜/27 でなければなりません（2 章）。
3. 入口は、決めた送信元からの `https://<PublicHostName>/external-api/` の下だけが開きます（ALB の規則と WAF）。他の送信元からは今までどおり
   403 か 404 です。外部システムの送信元が利用者の範囲（`ClientCidr`）と重ならない限り、外部システムから利用者の画面は開けません。
4. 7.1 の 1 と 3 で起動し直します（`DesiredCount` だけを `0` にして更新し、続けて `DesiredCount` だけを `1` にして更新します。設定は
   変えないので 2 は要りません）。起動し直すまで、入口は開きません。

**外部システムへの送信**:

1. 10-data の `EnablePartnerIntegration` を `true` にします（受信で済んでいれば要りません）。`IntegrationTrustWriterRoleArn` と
   `IntegrationTrustWriterSecurityGroupId` に、送信先の証明書の file を置く担当者の role と端末の security group を書くと、書込み用の access point
   （出力の `IntegrationTrustWriterAccessPointId`）ができます。
2. 送信先の証明書の file（PKCS12）を、その access point へ置きます。file の password を、秘密の値 `integration-truststore` の `password` に入れます
   （5 章）。
3. 30-app の `EnablePartnerOutbound` を `true` にし、`PartnerDestinations`（英小文字の host 名と `:443`）と `PartnerTruststoreFile`
   （`/app/integration-trust/<file の名前>`）を書きます。app から外への通信は 443 番が既に開いているので、security group は変わりません。
4. 受信と同じく 7.1 の 1 と 3 で起動し直します。

**個人情報の保存期間と保全**（保全の記録の DB）:

1. 15-hold-journal を作ります（10-data と同じ VPC・DB 用の subnet。20〜30 分ほど掛かります）。3.1 の注意（スタックの失敗オプション・名前の
   決まり）は 10-data と同じです。「スタックポリシー」に `stack-policy-15-hold-journal.json` の中身を貼り、作成の後に削除保護を有効にします。
   **stack の名前は、4 文字以上で、`aws`・`ssm` で始めません**（3.1 の決まりと合わせて 4〜40 文字。保全の記録の識別子と、Parameter Store の鍵の
   名前になります。30-app の `HoldJournalStackName` は 4〜64 文字の形だけを確かめます）。**stack の名前は保全の記録の識別子にもなり、後から変えられません**。
2. 自動で作られた 2 つの値に、3.3 の 4 と同じ label を付けます。

   ```bash
   J=<15-hold-journal の名前>
   for s in journal-migrator journal-app; do
     v=$(aws secretsmanager list-secret-version-ids --secret-id "$J/$s" \
       --query "Versions[?contains(VersionStages,'AWSCURRENT')].VersionId" --output text)
     aws secretsmanager update-secret-version-stage --secret-id "$J/$s" --version-stage SES_ORIGINAL --move-to-version-id "$v" \
       --query Name --output text
   done
   ```

3. 30-app の `HoldJournalStackName` に 15-hold-journal の名前を書き、`EnableDatabaseAdminTask` も `true` にします。一度書いた名前は、変えず、空にも
   しません（2 つの 30-app が 1 つの記録を使わないよう、Parameter Store の `/<15-hold-journal の名前>/hold-journal-user` が作られます）。
4. 保全の記録の DB の schema と、DB の変更に使う利用者を作ります（DB の手順書の 8.6）。出力の `JournalAdminTaskDefinitionArn` と
   `JournalNetworkConfiguration` で、3.6 の 4 と同じ形で実行します（log は 15-hold-journal の出力の `MigratorLogGroupName`）。
   `<業務の DB の server_uuid>` は、業務の DB に移行用の task で `verify` を実行した時の証拠の `server.serverUuid` の値です（DB の手順書の 1 章）。

   ```json
   "command":["journal","accounts","create","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--migrator-user=ses_journal_migrator","--client-cidr=<VPC の CIDR>","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>"]
   ```

5. 保全の記録の DB を作ります（DB の手順書の 7 章）。出力の `JournalMigratorTaskDefinitionArn` と `JournalNetworkConfiguration` で実行します。

   ```json
   "command":["journal","migrate","--mode=fresh","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>"]
   ```

6. app が使う利用者（`ses_journal_appender`。password は自動で作られた `<15-hold-journal の名前>/journal-app`）を作ります。**5 の後に行います**
   （表ごとの権限だけを付けるため、表が無いと作れません。5 の前に実行すると、何も変えずに止まります）。4 と同じ task で、4 の命令に
   `--app-user=ses_journal_appender` を足して実行し、続けて同じ引数の `check` で確かめます（DB の手順書の 8.6）。何度実行しても同じです。
   名前は `ses_journal_appender` だけを使います。task は同じ secret の `username` を受け取り、`--app-user` がそれと違えば何も変えずに止まります
   （終了 code 2。app はその `username` で接続するため）。
   決めた表の外の権限（記録を消す権限など）が付いていれば、外さずに止まります。その時は、要らない物か確かめ、DB の管理者が外してから実行し直します。

   ```json
   "command":["journal","accounts","create","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--migrator-user=ses_journal_migrator","--client-cidr=<VPC の CIDR>","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>","--app-user=ses_journal_appender"]
   ```

   ```json
   "command":["journal","accounts","check","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--migrator-user=ses_journal_migrator","--client-cidr=<VPC の CIDR>","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>","--app-user=ses_journal_appender"]
   ```

7. app を入れ替えます（ECS の画面で service の「新しいデプロイの強制」。7.7 の 5 と同じ）。app は起動の時に、この利用者の権限と保全の記録の DB を
   確かめます。app の log に `[privacy-journal] Journal の起動時検査に適合しました` が出ることを確かめます。
8. 30-app の `EnableDatabaseAdminTask` を `false` に戻します。

保全の記録の DB の更新が失敗した時の判断は、DB の手順書の 7.1 です。この DB は、業務の DB と一緒に戻しません（9 章）。版上げを取りやめて
前の版へ戻す時だけは、版上げの手順書の 13 章で、戻すかを決めます。

### 7.7 DB の利用者の password を替える

app を止めずに、1 つの利用者ずつ替えます（DB の手順書の 8.4。下は app の利用者。移行用の利用者は、`app` を `migrator`、`db-app` を `db-migrator`、
`ses_app` を `ses_migrator` と読み替えます）。secret は app と移行用の task が読むので、**新しい値をいきなり今の値（AWSCURRENT）にしないでください**
（その後に起動した task が、まだ DB に無い password で接続して失敗します）。

1. 新しい値を、新しい版（`AWSPENDING`）で置きます。password を命令の行や履歴に残さないよう、file に書いて読ませ、終わったら file を消します。

   ```bash
   P=$(aws secretsmanager get-random-password --password-length 48 --exclude-punctuation --query RandomPassword --output text)
   printf '{"username":"ses_app","password":"%s"}' "$P" > new-db-app.json; unset P
   aws secretsmanager put-secret-value --secret-id <10-data の名前>/db-app --version-stages AWSPENDING --secret-string file://new-db-app.json
   rm new-db-app.json
   ```

2. 30-app を、`EnableDatabaseAdminTask` を `true`、`DatabaseAdminRotate` を `app` にして更新します（app は変わりません）。DB の管理者の task の
   `APP_DB_PASSWORD` だけが、新しい版を読むようになります。
3. DB の管理者の task で、3.6 の 3 の命令に `--rotate-password=app` を足して実行します。前の password も使えるまま残り、app は止まりません。拒まれた時は、
   DB も app も変わっていないので、直してから実行し直します。**3 の後は、6 か下の「途中でやめる時」を終えるまで、`AWSPENDING` に別の値を置かないで
   ください**（置くと、3 で DB に入れた password の版が探せなくなります）。
4. 新しい版を今の値にします。

   ```bash
   aws secretsmanager update-secret-version-stage --secret-id <10-data の名前>/db-app --version-stage AWSCURRENT \
     --move-to-version-id <新しい版の ID> --remove-from-version-id <今の版の ID>
   ```

5. app を入れ替え（ECS の画面で service の「新しいデプロイの強制」）、**全ての task が入れ替わったことを確かめます**。移行用の利用者の時は要りません
   （移行用の task は、実行の時に今の値を読みます）。
6. 30-app を `DatabaseAdminRotate` を `none` に戻して更新し、DB の管理者の task で、3.6 の 3 の命令に `--discard-old-password=app` を足して実行します。
   今の値の password だけが残り、前の password が使えなくなります。
7. 元の値の label（`SES_ORIGINAL`、3.3 の 4）を、新しい版へ付け替えます（5 章の「前の値に戻す」で、替える前の値へ戻さないため）。その後、30-app の
   `EnableDatabaseAdminTask` を `false` に戻します。

   ```bash
   aws secretsmanager update-secret-version-stage --secret-id <10-data の名前>/db-app --version-stage SES_ORIGINAL \
     --move-to-version-id <新しい版の ID> --remove-from-version-id <前の版の ID>
   ```

**途中でやめる時**: 4 の前なら、30-app の `DatabaseAdminRotate` を `none` に戻して更新し、DB の管理者の task で `--discard-old-password=app` を実行します
（替える前の password だけが残ります）。その後、初めから替え直せます。4 の後なら、やめずに 5・6 を終えます。

### 7.8 緊急の入口を開ける・閉じる

日常の管理者が誰も login できない時（`OIDC` なら IdP の障害。どちらの方式でも、日常の管理者全員の認証アプリの紛失や、口座の誤った停止）に、
緊急の口座（`BreakGlassUsernames`）だけが、期限まで login の画面からパスワードと認証アプリで入れるようにします。入った後にできるのは、
利用者・権限・IdP の登録・認証アプリの登録の解除だけです（業務の data・個人情報・設定と、利用者の削除は扱えません）。
緊急の口座で入った画面の「ユーザー管理」では、認証アプリの登録の解除の盾の印が出て、削除のごみ箱の印は出ません。`OIDC` で日常の管理者が
2 名とも入れる時は、これを使わず、製品の手順書の 5.4 の「緊急の手続」（ユーザー管理の画面の tab。起票 1 名と、起票者と別の管理者 1 名の
承認）を使います。

**障害の時も `LoginMode` は変えません**（`OIDC` を `LOCAL` にするなど）。変えると日常の管理者全員の login の仕方が変わり、方式ごとに要る値も
変わるため、更新が拒まれるか、app が起動しないことがあります。日常の管理者が入れない時に使うのは、この緊急の入口だけです。

開く前に確かめること:

- 社内の変更の手続で、変更の番号を取ってあること。番号は英数字と `. _ : # / -` の 3〜54 文字です。**同じ番号で開けるのは 1 回だけです**
  （閉じた後に同じ番号のまま起動すると、app は起動しません）。
- 緊急の口座が認証アプリを登録してあること（登録が無いと app は起動しません）。障害の時は日常の管理者が入れないため、**平時に**、
  日常の管理者が管理者の画面で確かめておきます。画面の上の帯に「緊急のアカウント 0/1 件」が出ていれば、緊急の口座が有効な管理者でないか、
  認証アプリを登録していません（帯は 5 分ごとに数え直します）。帯が出ていないか、帯の緊急の口座が `1/1` 件なら登録済みです。
  ただし、数え直しに失敗している間も帯は出ません。帯が出ていない時は、app の log（CloudWatch Logs）に
  `[管理者] 管理者の人数を数え直せません` が出ていないことも確かめます。出ている時は、登録済みとは言えません。
  登録の仕方は、製品の手順書の「緊急の口座の準備」（準備の期間は `OIDC` なら 2.5 の 4、`LOCAL` なら 2.6 の 5。準備の期間の後の確かめ方は
  5.4 の「その他」の「緊急の口座の準備（準備の期間の後）」）です。準備の期間の後に登録し直す時（認証アプリの紛失・保持者の交代）は、
  `OIDC` でも `LOCAL` でも、日常の管理者 2 名が、製品の手順書の 5.4 の「緊急のアカウントの登録し直し」で、画面から行います
  （`BreakGlassUsernames` は変えず、app も起動し直しません）。
- `Phase` が `Steady` であること（初回の準備の間は開けません）。

**開ける**: 7.1 の 3 段で行います。

1. `DesiredCount` だけを `0` にして更新します。
2. `DesiredCount` が `0` のまま、`EmergencyAccessTicket` に変更の番号を、`EmergencyAccessExpiresAt` に期限を書いて更新します。期限は日本時間で
   `2026-01-31T18:00:00+09:00` の形で書き、**3 の更新を始める時から 4 時間以内** にします（作業に要る時間だけにします）。過ぎた時刻・4 時間より
   先の時刻・無い日付（2 月 30 日など）では、app は起動しません。`+09:00` 以外・形の誤り（13 月・24 時など）・片方だけは、更新が拒まれます。
   書く前に、CloudShell で値を確かめます。日付として読めない値は `date` が `invalid date` で止まり、読めれば日本時間の時刻と残りの分を出します
   （残りは 240 分以下で、作業に要る時間より長くします）。

   ```bash
   V='2026-01-31T18:00:00+09:00'; TZ=JST-9 date -d "$V" && echo "残り $(( ($(date -d "$V" +%s) - $(date +%s)) / 60 )) 分"
   ```

3. `DesiredCount` だけを `1` にして更新します。起動すると、有効な管理者全員に通知が届き（mail を使う時は mail も）、app の log に
   `[緊急の入口] 緊急の口座を期限 ... まで開きました` が出ます。

**閉じる**: 作業が終わったら、期限を待たずに、7.1 の 3 段で閉じます。

1. `DesiredCount` だけを `0` にして更新します。
2. `DesiredCount` が `0` のまま、`EmergencyAccessTicket` と `EmergencyAccessExpiresAt` を両方とも空にして更新します。
3. `DesiredCount` だけを `1` にして更新します。この起動で緊急の入口が閉じ、緊急の口座の login が全て切れ、有効な管理者全員に通知が届きます。

期限が過ぎると、緊急の口座は自動で入れなくなります。ただし、**期限の過ぎた 2 つの値を残したままにすると、次に app が起動し直す時（ECS が
task を入れ替える時を含む）に、app は起動しません**。期限が過ぎたら、すぐに「閉じる」を行います。時間が足りない時は、新しい変更の番号と新しい
期限で「開ける」を 1 から行います（新しい番号で開けると、前の番号の入口は閉じます）。

## 8. 警報の一覧

警報の名前は `<30-app の名前>-A01-…` の形です。`DesiredCount` が 0 の間、A13〜A18 は通知しません。0 から 1 にする更新で起動に失敗した時に
届くのは A09・A16・A27 です（A17・A18 は、起動が成功した後に有効になります）。

| 番号 | 意味 | まず見る所 |
|---|---|---|
| A01 | 同じ行の同時の更新がぶつかった（5 分に 5 回以上） | app の log の `errorCode=LOCK_CONFLICT`。続くなら製品の提供元へ |
| A02 | 更新が止まった、または仕組みが止められている | app の log の `errorCode=BACKUP_QUIESCE_…`。`FENCED` は DB への接続（停止・切替え・接続の数）を確かめる。DB が戻れば自動で戻る。`STARTUP_ABORT` は起動の中止 |
| A03 | 更新の一時停止の要求を拒んだ（30 分に 2 回以上） | app の log。DB を手で操作した人がいないか |
| A04 | 更新の一時停止の仕組みの警告 | app の log の `errorCode=BACKUP_QUIESCE_…` |
| A08 | 初回の準備の mode の記録が出た（Steady の間） | **身に覚えが無ければ、侵入を疑う**。承認した再開か確かめる |
| A09 | app が起動に失敗した | app の log の最後の ERROR（設定の誤りなど）。`[schema guard]` で始まる時は 3 通り: 「途中で終わっている」なら DB の手順書の 6 章。「artifactと一致しない」なら、log の案内のとおりに `migrate` を実行せず、まず `verify`（3.6 の 6）。「確認できない」なら DB の状態・接続・権限 |
| A10 | app の memory が足りない | `TaskSize` を `Large` にする。続くなら製品の提供元へ |
| A11 | ClamAV の署名が古い（48 時間以上） | 外への通信（NAT・proxy・mirror） |
| A12 | ClamAV の署名の取得・起動の警告が続く | app の log の `[ses-clamav] WARN`。外への通信（NAT・proxy・mirror）。その間に上げた file は保存を拒まれて隔離される（検査が始まった後に、管理者が「隔離中のファイル」で再検査する） |
| A13 | 入口（ALB）の 5xx が多い | app が動いているか（A15〜A17） |
| A14 | app の 5xx が多い | app の log |
| A15 | app の状態の判定が不健康になった（300 秒ほど応答しない。この後 ECS が app を止めて作り直す） | app の log・DB の状態 |
| A16 | 健康な app が無い | ECS の service の event |
| A17 | 動いている task が無い | ECS の service の event（image・秘密の値・起動の失敗） |
| A18 | task 全体の memory が 90% を超えた（container 1 つの不足は A10・A31） | `TaskSize` を `Large` にする |
| A19 | DB の空きが少ない | 自動の拡張を待つ（空きが 1 割ほどになると始まる）。戻らなければ `DbMaxAllocatedStorageGiB` に達していないか |
| A20 | DB の CPU が高い | `DbInstanceClass`、遅い処理 |
| A21 | DB の接続が多い | 接続元。手作業の接続が残っていないか |
| A22 | DB の memory が少ない | `DbInstanceClass` |
| A23 | DB の disk の I/O の余裕が少ない | `DbInstanceClass` |
| A24 | DB の disk の通信の余裕が少ない | `DbInstanceClass` |
| A25 | 3 時間の間、file の backup が 1 つも終わっていない | AWS Backup の画面。作った直後は、最初の backup が終わるまで出る |
| A26 | file の backup が失敗した | AWS Backup の job の理由 |
| A27 | app の入替え（起動）に失敗した | ECS の service の event・app の log |
| A28 | 証明書の期限まで 30 日を切った | ACM の画面（自動の更新が止まっていないか） |
| A31 | app または移行用の task の container が memory の不足で止められた（ClamAV だけの不足は、同じ task の中で起こし直されるので鳴らない。A12 で分かる） | どちらの task かを ECS の画面で見る。app なら `TaskSize` を `Large` にする。移行用の task なら DB の手順書の 6 章の「強制終了」 |
| A32 | 保全の記録の DB の空きが 2 GiB を下回った（使う時だけ） | 15-hold-journal の `DbMaxAllocatedStorageGiB` に達していないか。止まると、保全の対象かを確かめられず、削除の処理が止まる |

このほか、DB の event（切替え・停止・保守・復旧・容量）も同じ宛先に届きます（保全の記録の DB を使う時は、その DB の event も）。A01〜A04 と A08〜A12 は、log に出る固定の語で数えます。
A05〜A07・A29・A30 は、撤去した画面「機能の開放」の警報の番号で、使い直しません。
login の失敗・lock・二段階認証の失敗などの数（計測値の名前が `ses.auth.` で始まる物）は、警報にしていません。`/actuator/prometheus` から企業の
監視へ取り込んでください（4.5 の `MetricsScraperCidr`）。

## 9. backup と、DB・file を戻す

| 対象 | 方法 | 戻せる範囲 |
|---|---|---|
| DB | RDS の自動 backup（35 日） | 5 分ほど前までの、任意の時点 |
| file | AWS Backup（1 時間ごと。35 日） | 最後の backup まで。開始の幅（1 時間）を含め、最大で 2 時間ほど前 |
| 保全の記録の DB（使う時だけ） | RDS の自動 backup（35 日）と AWS Backup（1 日 1 回。35 日。業務の data と別の置き場所） | 5 分ほど前までの、任意の時点 |

**backup の task はありません。** 上の表のとおり、DB は RDS の自動 backup で、file は AWS Backup で取ります（保全の記録の DB は、その両方）。
自社の server で動かす MySQL のための backup の道具は、AWS では使いません。

**DB と file を過去の時点に戻す時は、同じ場所の `restore.md`（以下「戻す手順書」）に従います。** 戻す必要が起きたら、まず 7.3 で app を止め、
何も消さずに、戻す手順書の 2 章で、戻すかと、戻す時点を決めます。**本番で初めて行わないでください。** 使い始める前に、戻す手順書の 16 章の演習を
行い、各段の所要時間を記録しておきます（RTO 4 時間に収まるかは、その値で判断します）。

製品を新しい版にする作業の失敗から前の版へ戻す時は、戻す手順書ではなく、版上げの手順書（7.4）の 11 章に従います。

戻す手順書の要点です。手順を自分の判断で変えると、次の所で取り返しが付かなくなることがあります。

- 戻した DB は、元の DB と **名前を入れ替えて** 使います（元の DB は名前を変えて残します）。10-data を別の名前でもう一度作っても、戻した DB は
  使えません。DB の利用者の password・鍵が新しく作られるため、接続できず、暗号化した data（二段階認証・口座番号・資格の番号）も読めません。
- 戻す DB には、parameter group（出力の `DbParameterGroupName`）・subnet group（`DbSubnetGroupName`）・security group（`DbSecurityGroupId`）だけで
  なく、2 つの AZ・削除の保護・自動 backup 35 日・error log の出力・容量の上限・管理者の password の管理も、元と同じに指定する必要があります。
  parameter group を指定し忘れると、時刻が UTC になり、業務の日時が 9 時間ずれます。
- file は DB と一緒に戻しません。戻した時点より後に消えた file だけを、AWS Backup の写しから補います。定期の処理を先に動かすと、戻した時点より後に
  受け取った file が「どこからも参照されていない」として消されるので、確かめ終わるまで止めたままにします。
- 戻した時点より後に行われた機能の開閉と、個人情報の削除を、log（10-data の出力の `AppLogGroupName`）で確かめてやり直す必要があります。log は
  `LogRetentionDays` の日数だけ残ります。
- DB を戻すと、表ごとの ID の続きと、請求書・契約・見積・受注・お問い合わせの番号の続きも戻ります。
  **app を起動する前に、戻す手順書の 6.6 で ID の続きを進め、失われた登録を一覧にします。** そのまま起動すると、失われた登録の ID と番号が別の
  登録にもう一度振られ、保全の対象・外部システムへの公開の ID・契約書の PDF・請求書などの番号が、別の物を指します。
- 外部システムとの連携は、利用者を入れた後に、外部システムの担当者に知らせてから開き直します（戻す手順書の 11 章の 6）。
- **保全の記録の DB は、業務の DB と一緒に戻しません**（戻すと、戻した時点より後に始めた保全が消え、止めるべき削除を止められなくなります）。この
  DB を戻すのは、DB の手順書の 7.1 の条件を満たし、製品の提供元の指示がある時だけです（版上げを取りやめて前の版へ戻す時は、
  版上げの手順書の 13 章）。
- 利用者を入れる前なら、元の DB へ戻せます（切り戻し）。元の DB は、7 日以上残してから消します。

## 10. 消す時の注意

- 30-app は data を持たないので、削除し、1 分ほど置いて作り直せます（入口の DNS の登録だけ変わります）。警報の暗号化の鍵は残るので、要らなければ KMS の画面で削除を
  予約します。
- **Parameter Store の `/<10-data の名前>/app-stack` を手で消さないでください**（消しても app は動き続けますが、2 つ目の 30-app を、動き出す前に
  止められなくなります）。30-app を削除すれば、一緒に消えます。
- 10-data を削除しようとしても、DB の削除の保護・stack の削除保護・30-app からの参照で止まります。**業務を終える時だけ**、順に外します。
- 15-hold-journal も同じです。30-app の `HoldJournalStackName` は空にしないので、業務を終える時に 30-app の後で消します。残る物も 10-data と同じです。
  **Parameter Store の `/<15-hold-journal の名前>/hold-journal-user` も、手で消さないでください。**
- 10-data を削除しても、次の物は **残ります**: DB の最後の snapshot と自動 backup、EFS、鍵、backup、秘密の値、log。費用も掛かり続けます。
- **鍵と秘密の値は、残した snapshot・backup を読むために要ります**。先に消すと、二度と読めません。消す順番は、snapshot・backup・EFS →
  秘密の値 → 鍵です。法令や契約で決めた保存の期間が過ぎるまで消さないでください。
- 同じ stack の名前で作り直すと、残した物（log・秘密の値・backup の置き場所・image の置き場所）と名前が重なって失敗します。別の名前で作ります。
- 初期管理者の password（`initial-admin`）は、最初の login で変更した後、`IncludeInitialAdminPassword` を `false` にして 30-app を更新すれば、
  Secrets Manager の画面で削除してかまいません（template からは消さない）。

## 11. 費用の注意

使っていなくても掛かる主な費用: RDS（2 つの AZ で 2 台分）と storage、NAT gateway（`PerAz` は 2 つ）、Fargate の task、ALB、WAF、EFS と backup、
Secrets Manager（既定で 20 個と、DB の管理者の 1 個）、KMS の鍵（3 つ）、CloudWatch の警報（24 個。うち 1 個は保全の記録の DB を使う時だけ）と
log の保存。金額は AWS の見積りの道具で確かめてください。

- 追加の機能で増える費用は 7.6 の表のとおりです（保全の記録の DB は、DB 1 台・鍵 1 つ・秘密の値 3 個・backup が増えます）。使わない時は増えません。
- 準備と点検の task（3.6）は、動かした時間だけ Fargate の費用が掛かります。
- DB を戻した後は、元の DB を消すまで、DB の費用が 2 倍ほど掛かります。演習でも、一時の DB の分が掛かります（戻す手順書の 16.3）。
- 製品を新しい版にする時は、手で取った DB の snapshot と file の backup を消すまで、その容量の分が掛かります。前の版へ戻した時は、名前を変えて
  残した DB を消すまで、DB の費用が 2 倍ほど掛かります（版上げの手順書の 12 章と 16.3）。

- 検証の環境では、`DbMultiAz` を `false`、`NatGatewayMode` を `Single`、`DbInstanceClass` を小さくすると下がります（本番では使わない）。
- 検証が終わったら、10 章の「残る物」まで消さないと費用が続きます。
- `DesiredCount` を `0` にしても、止まるのは Fargate の費用だけです。

## 12. 付録A 検証用の account での確認の手順

本番で使う前に、検証用の account で一度通して確かめます。CloudShell だけで行えます（region は本番と同じにします）。「この版ではまだ行えない作業」
（冒頭の表）に当たる所は、行えるようになった版で確かめます。

### A.1 作る前（AWS による template の検査）

```bash
# 5 つの file を CloudShell に上げてから、S3 経由で検査する（30-app は大きいため、直接は渡せない）
aws s3 mb s3://<検査用の bucket の名前>
for t in 00-network 10-data 15-hold-journal 20-registry 30-app; do
  aws s3 cp $t.yaml s3://<検査用の bucket の名前>/$t.yaml
  aws cloudformation validate-template --template-url https://<検査用の bucket の名前>.s3.<region>.amazonaws.com/$t.yaml
done
# DB の instance class・版・証明書の認証局が、この region で使えること
aws rds describe-orderable-db-instance-options --engine mysql --engine-version 8.4.13 --db-instance-class db.m7g.large \
  --query 'OrderableDBInstanceOptions[].[EngineVersion,DBInstanceClass,StorageType,MultiAZCapable]' --output text
aws rds describe-certificates --query 'Certificates[].CertificateIdentifier'
```

エラーが無く、parameter の説明と一覧が日本語で読めることを確かめます。

### A.2 変更セットで確かめる（作らずに見る）

1. 画面で stack を作る最後の所で「変更セットの作成」を選び、作られる物の一覧が 1 章と合うことを確かめます。
2. わざと誤った組合せ（例: `Phase` が `Bootstrap` で `SchedulerEnabled` が `true`、別の VPC の subnet）を書き、作る前に日本語の理由で
   拒まれることを確かめます。
3. 次の違反は、template の静的な検査では確かめられない書き方（規則の中で subnet の AZ を読む）を使っているため、**必ず 1 つずつ** 試します（B28）。
   10-data で、同じ AZ の 2 つの subnet（`AppSubnetA`・`AppSubnetB`、`DbSubnetA`・`DbSubnetB`）。30-app で、同じ AZ の 2 つの subnet（ALB、app）と、
   ALB に無い AZ の app の subnet。どれも、作る前に拒まれます。

### A.3 作って確かめる

3 章の順に作り、次を確かめます（番号の順が、先に確かめたい順です）。

1. 10-data: 作成が通る。RDS の画面で、parameter group が「同期中」、版が 8.4.13、公開なし、暗号化あり、自動 backup 35 日、削除の保護あり。
   AWS Backup の割当てができている。Secrets Manager の画面で、自動の 14 個に値があり、`oidc`・`smtp`・`freee`・`calendar-google`・`calendar-microsoft` に値が無い。
2. stack policy: 10-data の template の `PasswordLength` を 1 つ変えた変更セットを作り、実行が **拒まれる** ことを確かめる（変更セットに secret の
   「変更」が出ることも見る）。`DbSubnetA` と `DbSubnetB` を入れ替えた変更セットで、DB が「置換」にならないことを見る（実行はしない）。
   `get-stack-policy` で、貼った policy が見える（7.5）。貼る前の `get-stack-policy` の出力（`None` か）も記録する。
3. 2 つ目の 30-app: 1 つ目を `DesiredCount` が `0` で作った後、同じ `DataStackName` で、`DesiredCount` が **0 の時と 1 の時の両方** を作ろうとして、
   `AppStackLockParameter` の名前の重なりで拒まれる。どちらでも、service・ALB・security group の規則が **1 つも作られない**（stack の「イベント」で
   確かめる）。拒まれたのが作成の前の検査か、resource の作成かを記録する。1 つ目には何も起きず、**1 つ目の鍵（Parameter Store）も残っている**。
   30-app を削除した直後に作り直す（失敗の想定）のと、1 分ほど置いて作り直すのを、1 回ずつ試す。2 章の権限だけを持つ利用者でも作り、足りない権限
   （`ssm:ListTagsForResource` など）を記録して、製品の提供元へ知らせる。
4. 送信元の範囲だけを変える変更セットで、`AppTaskDefinition` が出ないこと、`Service` がどう出るか（「条件付き」「動的」）を記録する（7.2 の見方の
   確かめ）。実行した後、task が入れ替わらない。
5. 更新の 3 段（7.1）: 設定の変更ができる。`BootstrapExpiresAt` を過去の時刻にした 2 段目の後に 3 段目を行うと、数分で失敗し、`DesiredCount` が
   0 に戻り、**旧い設定の app が起動しない**。A09・A16・A27 が届く。3 段目の途中の「更新のキャンセル」で 0 に戻せる。**2 回目の 0→1** でも新しい入替えが
   始まる（同じ印を繰り返し使うため）。状態の判定が通らない設定での 3 段目が、失敗と判定されるまでの時間を記録する（30 分ほどの想定）。
6. 緊急の閉鎖（7.3）: 各段をわざと 1 回ずつ失敗させる。先に「緊急に止める」を行ってからの 1 段目も試す。
7. `DesiredCount` を 0 にして数十分置き、**A16・A17 が「OK」か「データ不足」のまま** であること（「アラーム」に入らないこと）を見る。その後、起動に
   失敗する設定で 3 段目を行い、A09・A16・A27 が届く（A17・A18 は、service の更新が成功した後に有効になるため、この失敗では届かない）。
8. 秘密の値の戻し方（5 章。**検証用の account だけで**。本番では行わない）: 一時の policy（7.5）を指定して、秘密の値の `PasswordLength` を変える
   更新を 2 通り行う。(1) そのまま成功させる (2) 必ず失敗する変更（実在しない `CACertificateIdentifier` など）も入れて、取り消させる。どちらでも、
   一覧（`--include-deprecated`）で元の値の版が見つかり、戻せる。(2) の後に元の値の版の label が無くなるか、template を正しい物へ戻す更新で
   もう一度値が変わるかを記録する。さらに、値が変わった後に task を 1 回起動し直し、二段階認証を 1 つ登録してから元の値へ戻し、その登録が
   読めないことと、一覧（`list-secret-version-ids`）に `SES_WRONG_1` の版が残っていることを確かめる（値は表示しない。app が動く版になってから）。
9. 移行用の task: `help` と、3.6 の 2〜8（`net preflight` → `db accounts create` → `migrate --mode=fresh` → `verify --mode=fresh` →
   `db accounts check` → `uploads init`）が全て終了 code 0。3.6 の 9 の後に、DB の管理者の task の role と点検の role が消えている。
10. ECS: task の 2 つの container が動き、app が HEALTHY。`/tmp`・ClamAV の書込み先の権限の error が無い。EFS の mount に成功している。
11. EFS: app の task 以外から届かない（security group）。同じ VPC の中に試験用の EC2 を作って EFS の security group を一時的に開き、
    (1) IAM を使わない mount が拒まれる (2) EFS の権限の無い role で拒まれる (3) `elasticfilesystem:*` を持つ別の role で **mount できるか** を記録する
    （できても想定のとおり。補助の拒否が効いていれば拒まれる）。終わったら EC2 と規則を消す。
12. DB の切替え: RDS の画面の「再起動」で「フェイルオーバーし再起動」を選び、app の task が作り直されず、login が切れないことを確かめる。
13. 3.9 の入口の確認。host 名を変えた要求（`curl -k https://<AlbDnsName>/login`）が 404。WAF の log に cookie・認証・query が出ない。
14. 警報: mail の確認が届く。SNS の画面の「メッセージの発行」で届く。`DesiredCount` が 1 の間に task を手で止め、task が自動で起動し直す。
    app・移行用・ClamAV の 3 つの container の memory を、わざと 1 回ずつ使い切らせ、A31 が届くかを記録する（B23。ClamAV は届かない想定）。
15. AWS Backup: 1 時間ほどで復旧ポイントができ、A25 が解ける。**24 時間置いて、復旧ポイントの間隔** を記録する（最大 2 時間ほどの想定）。
16. BackupRole の信頼関係に `aws:SourceAccount` の条件を足して backup が続くかを試し、結果を製品の提供元へ知らせる（続けば次の版で足す）。
17. 追加の機能（7.6）を 1 つずつ有効にし、変更セットで増える物が 7.6 の表のとおりで、既定に戻すと消える（保全の記録の DB の stack は消さない）。
    外部システムの受信では、決めた送信元からの `/external-api/` の下だけが届き、他の送信元と、書き方を変えた path（`/External-API/`・
    `/x/../external-api/`）が 403 か 404 になる（B29）。
18. 保全の記録の DB（7.6 の 1〜8）: 4 と 6 の `journal accounts create`・`check` が終了 code 0（6 を 5 の前に行うと終了 code 3 で何も変わらない）。
    `--app-user` を `ses_journal_appender` 以外にすると、何も変えずに終了 code 2。6・7 の後、app の log で、保全の記録の DB の起動時検査が
    合格する（app 用の利用者の権限と、保全の記録の DB の確かめ）。
19. 緊急の入口（7.8。`Phase` が `Steady` の時）: 先に、管理者の画面の帯に「緊急のアカウント 0/1 件」が出ていないことを見る。7.8 の 2 の 1 行で期限の値を
    確かめてから、開ける 3 段と閉じる 3 段を 1 回ずつ行う。開けた時に、有効な管理者全員に通知が届き、app の log に
    `[緊急の入口] 緊急の口座を期限 ... まで開きました` が出て、緊急の口座が login の画面からパスワードと認証アプリで入れる。閉じた時に、緊急の
    口座の login が切れ、通知が届く。
20. 10 章の順で消し、残った物が一覧のとおりであることを確かめる。
21. LOCAL の方式: 3 章の順に、別の名前の 10-data と 30-app を、`LoginMode` を `LOCAL` にして作る（`Oidc` で始まる項目は空、10-data の `oidc`
    の秘密の値は入れない。消したばかりの名前は、削除を待つ物と重なることがあるため別の名前にする）。3.7・3.8 を通し、日常の管理者 2 名が
    パスワードと認証アプリで login できる。緊急の口座は設定コードで最初の設定を終え、画面の上の帯に「緊急のアカウント 0/1 件」が出ない。
    緊急の口座は、緊急の入口を開けていない間は login できない（拒まれる）ことも確かめる（入れることは 19 と同じ開け閉めで確かめる）。
    終わったら、10 章の順で消す。

22. DB と file を戻す: 20 か 21 で消す前の環境で、戻す手順書の 16.2（演習 2）を通し、B32〜B50 を確かめる。各段の所要時間を、戻す手順書の
    15 章の表に書く。本番の account でも、使い始める前に戻す手順書の 16.1（演習 1。本番を止めない）を行い、本番と同じ量の DB を戻す時間を測る。
23. 製品を新しい版にする: 新しい版を受け取る度に、本番の前に、版上げの手順書の 16.2（演習 2。旧い版で作った検証用の環境を、新しい版へ上げ、
    わざと失敗させて前の版へ戻し、もう一度上げる）を通し、B51〜B60 を確かめる。各段の所要時間を、版上げの手順書の 15 章の表に書く。本番の
    account でも、版上げの手順書の 16.1（演習 1。本番を止めない）を行い、本番と同じ量の DB の snapshot を取る時間と、snapshot から DB を作る時間を
    測る。

## 13. 付録B 実際の AWS で確かめる点

template は静的に検査してありますが、次の点は実際の AWS でだけ確かめられます。付録A の中で確かめ、違っていれば製品の提供元へ知らせてください。

| # | 確かめる点 | 違っていた時 |
|---|---|---|
| B1 | parameter・出力の日本語の説明と、`Rules` の日本語の理由が、画面で化けない | 表示だけの問題。動きは変わらない |
| B2 | 自動で作る秘密の値が、英数字だけ・決めた長さ・1 つの key の JSON になる | 起動の時に、鍵の形の error で止まる |
| B3 | 空の値の環境変数（`BREAK_GLASS_USERNAMES` など）を ECS が受け付ける | task definition の登録で失敗する（捨てられても app の既定は空なので困らない） |
| B4 | parameter group の全ての値を RDS が受け付け、`time_zone`・`log_bin_trust_function_creators` が効く | 移行用の image が検査で拒む |
| B5 | `db.m7g.large` と `rds-ca-rsa2048-g1` が region で使える | 作成で失敗する |
| B6 | EFS の補助の拒否（`aws:PrincipalArn`）の結果の記録（AWS の文書では、mount の時に判定されない） | 判定されなくても、匿名の拒否・IAM の許可・security group で守る（A.3 の 11） |
| B7 | EFS の access point の途中の directory（`/ses-manager/files`）の持ち主 | app が書けない |
| B8 | Fargate で、書込み先（`/tmp` と ClamAV の 4 つ）の owner が image の指定のとおりになる（文書では確認済み） | app・ClamAV が起動しない |
| B9 | metric `NumberOfBackupJobsCompleted` に vault の次元がある | A25 が鳴り続ける |
| B10 | 暗号化した SNS topic に、CloudWatch・EventBridge・RDS の通知が届く（許可の書き方は AWS の文書のとおり） | 警報の mail が届かない |
| B11 | `AWS/ECS` の `CPUUtilization` の件数が、task が 0 の時に途切れる（A17） | A17 が鳴らない（A16 で分かる） |
| B12 | 最初の作成に失敗した時、`RetainExceptOnCreate` の物が残らない（DB は削除の保護で残る） | 残った物を手で消してから作り直す |
| B13 | stack policy（書き方は AWS の文書の例のとおり）が、作り直し・削除と、秘密の値・鍵の変更を実際に拒む | 変更セットを必ず見る |
| B14 | app・移行用の image が、image の中の RDS の認証局の一覧（`/app/rds-ca/rds-ca.p12`）で DB の証明書を確かめて接続できる | 移行用の task が終了 code 8 で終わる |
| B15 | log の語の検索の、除く指定（A12 の `-"signature-age"`）が働く | A12 が鳴り続ける |
| B16 | 初めて ECS・ALB・RDS・AWS Backup を使う account で、AWS の service 用の role が自動で作られる | 作成に失敗する（もう一度更新すると通ることがある） |
| B17 | `DesiredCount` を 0 から 1 にした時、`ForceNewDeployment` の印の変更で新しい入替えが始まり、起動の失敗を ECS が判定する（AWS の文書は印を「毎回違う値」と書くが、この template は `desired-0` と `desired-1` を繰り返し使う。2 回目の 0→1 も確かめる） | 更新が終わらず、A27 が鳴らない（「更新のキャンセル」で戻す） |
| B18 | 3 段目の失敗で、`DesiredCount` が 0 の状態に戻る（旧い task definition の app が起動しない） | 7.3 の「緊急に止める」を行い、製品の提供元へ |
| B19 | 2 つ目の 30-app が、Parameter Store の名前の重なりで、service・ALB・security group の規則を作る前に拒まれる（`DesiredCount` が 1 でも） | 手順で防ぐ（`DataStackName` を必ず確かめ、1 つ目を消すまで作らない） |
| B20 | DB の容量が自動で増えた後の 10-data の更新が、容量を減らす変更と見なされない | 更新に失敗する（7.2） |
| B21 | DB の切替え（60〜120 秒ほど）の間に、ALB の判定で task が止められない | 全員の login が切れる |
| B22 | ALB が、利用者の付けた `X-Forwarded-Proto` を上書きする | 転送先が http になる |
| B23 | ECS の event の `containers.reason` が `OutOfMemoryError` で始まる（A31） | A31 が鳴らない（A10・A16 で分かる） |
| B24 | 送信元の範囲（`ClientCidr`）を変える変更セットに `AppTaskDefinition` が出ず、`Service` が「条件付き」「動的」で出るだけで、task が入れ替わらない | 7.2 の見方を直す（製品の提供元へ知らせる） |
| B25 | 自動で作る規則を変える更新が取り消された時に、秘密の値がもう一度作られ、元の値の版が label 無しで残る（A.3 の 8） | 5 章の戻し方を直す（製品の提供元へ知らせる） |
| B26 | `DesiredCount` が 0 の間、ALB の `HealthyHostCount` が「データ無し」になる（A16） | A16 が「アラーム」に入ったままになり、次の起動の失敗で新しく届かない（A09・A27 で分かる） |
| B27 | 2 章の権限だけで、鍵（Parameter Store）を作り・更新し・消せる | 足りない権限を 2 章に足す（製品の提供元へ知らせる） |
| B28 | `validate-template` が全ての template を受け付け、subnet の AZ の規則（A.2 の 3）が違反の入力を作る前に拒む | 作成が途中で失敗する。製品の提供元へ知らせる |
| B29 | WAF の規則（書かれたままの path と、書き方を揃えた path の両方で確かめる）が、決めた送信元からの `/external-api/` の下だけを通す | 外部システムから届かないか、他の送信元から届く。製品の提供元へ知らせる |
| B30 | 点検の task が、app と同じ access point で EFS を mount できる（file system policy と点検の role） | `uploads init` が失敗する |
| B31 | parameter の形の検査（`AllowedPattern`）が、否定の先読みと大文字小文字を区別しない指定（`DataStackName`・`HoldJournalStackName` の `aws`・`ssm` で始まる名前を拒む形）を、試験と同じに解釈する | `aws`・`ssm` で始まる名前が作成の途中で失敗するか、正しい名前が拒まれる。製品の提供元へ知らせる |
| B32 | 戻す時点を指定して作った DB が使えるようになる（`available`）までの時間（容量で変わる） | 戻す手順書の 15 章の判断を、測った値で行う |
| B33 | 戻す時点を指定して DB を作る命令（戻す手順書の 5.2）が、全ての指定（parameter group・security group・容量の上限・証明書の認証局・log の出力・自動の版上げの無効・タグ）を受け付けて反映し、元の DB のタグを写すか | 戻す手順書の 5.3 で、DB の変更で合わせる。受け付けない指定を製品の提供元へ知らせる |
| B34 | 戻した DB の、DB の管理者の password の管理（`MasterUserSecret`）が引き継がれるか、空になるか。空の時に、10-data の鍵（`SecretsKeyArn`）を指定して管理させられる | 別の鍵で作られた時は、名前を入れ替える前に止め、製品の提供元へ |
| B35 | 名前を入れ替えた後、元の host 名（`DbHost`）が戻した DB を指すまでの時間 | 戻す手順書の 5.5 のとおり、置いてから確かめ直す |
| B36 | 名前を入れ替えた後も、app と移行用の task が、DB の証明書の host 名を確かめて接続できる | 移行用の task が終了 code 8 で終わる。切り戻し（戻す手順書の 13 章）を考え、製品の提供元へ |
| B37 | `DbRestoreMark` を変えた 10-data の更新で、DB が置換されず、出力の `DbMasterSecretArn` が戻した DB の secret に変わる。その後の drift の検出で、DB に想定外の差が出ない | 出力が古いままだと、DB の管理者の task を使えない（app は動く）。製品の提供元へ |
| B38 | 名前を入れ替えた時、DB の event の通知（30-app）の対象が、どちらの DB に付くか | 戻す手順書の 5.7 で付け替える |
| B39 | 名前を入れ替えた後、DB の警報（A19〜A24。DB の名前で見る）が、戻した DB の値を見る | 警報が「データ不足」のままになる。製品の提供元へ |
| B40 | AWS Backup で新しい file system に戻した時の、中の directory の置き場所と、使える IAM role・鍵 | 戻す手順書の 7.3 の 1 の `find` で探す。戻せない時は製品の提供元へ |
| B41 | file を補う端末が、本番の file system に uploads の access point を通して書け（10-data の file system の policy が、parameter に書いた role を通す）、戻した file system を読むだけで mount できる | file を補えない。無い file は利用者にもう一度受け取ってもらい、製品の提供元へ |
| B42 | 戻す手順書の 3.1 の権限だけで、全ての段を行える | 足りない権限を記録し、製品の提供元へ知らせる |
| B43 | 止めた古い DB が 7 日で自動で起動すること。古い DB を消した後も、自動 backup が保存期間の間残り、その時点へ戻せること | 費用の見込みを直す |
| B44 | 戻した DB の `server_uuid` と `hostname`（`verify` の証拠の `server.serverUuid`・`server.hostname`）が、元の DB と違う | `hostname` が違えば、戻す手順書の 5.5 の 1 はそのまま使える。両方が同じなら、5.5 の 2 か 3 で確かめ、製品の提供元へ知らせる（DB の命令の、同じ server を拒む確かめが働かない） |
| B45 | 名前を変えた古い DB（`-db-old-`）の接続先に、移行用の task が、DB の証明書の host 名を確かめて接続できる（戻す手順書の 6.6 の `--compare-host`） | `--compare-host` を外して実行する（余裕の値だけで進める）。失われた登録の一覧は、操作の記録と社内の記録から作る |
| B46 | 戻した DB に、CloudFormation が付ける予約のタグ（`aws:cloudformation:` で始まる物）が付かなくても、10-data の更新（タグの付け替え）と drift の検出が行える。タグで費用や資源を集計している時に、戻した DB が集計から漏れないか | 更新が失敗する時は、利用者を入れる前なら戻す手順書の 13 章で元へ戻し、製品の提供元へ。集計の漏れは、戻した DB に会社のタグを付けて補う |
| B47 | drift の検出（戻す手順書の 5.6 の 5）が、DB のどの項目を比べ、差をどの形で出すか（比べない項目があるか） | 比べない項目は、戻す手順書の 5.3 の表で確かめる。手順を直すため、製品の提供元へ知らせる |
| B48 | DB が `available` でない間（名前の変更の直後など）に 10-data を更新した時、CloudFormation が待つか、失敗するか | 失敗した時は、`available` を待ってから更新し直す（手順は `available` を待ってから更新する） |
| B49 | AWS Backup で新しい file system に戻した時の、自動 backup の既定と、file system policy の有無 | 自動 backup は、戻す手順書の 7.1 の 4 で無効にする。policy が付いていて読むだけの mount が拒まれる時は、製品の提供元へ |
| B50 | CloudShell の session が、操作の無い時にどれだけで切れるか | 長い待ちの前に、控える値（task の ARN・一時の物の ID）を記録しておく。待ちは同じ命令で続けられる |
| B51 | snapshot から DB を作る命令（版上げの手順書の 11.3）が、全ての指定（parameter group・subnet group・security group・2 つの AZ・証明書の認証局・log の出力・自動の版上げの無効・削除の保護）を受け付けて反映し、作った後の DB の変更（11.5 の 2）で、容量の上限・保守の時間帯・SQL の文を残す機能の無効が反映される | 版上げの手順書の 11.5 で、DB の変更で合わせる。受け付けない指定を製品の提供元へ知らせる |
| B52 | snapshot から作った DB の、DB の管理者の password の管理（`MasterUserSecret`）が空になるか。空の時に、10-data の鍵（`SecretsKeyArn`）を指定して管理させられる | 別の鍵で作られた時は、名前を入れ替える前に止め、製品の提供元へ |
| B53 | 手で取る DB の snapshot が `available` になるまでの時間と、snapshot から作った DB が `available` になるまでの時間（容量で変わる） | 版上げの手順書の 15.2 の作業の時間枠を、測った値で決める |
| B54 | 新しい image を写した後も、旧い digest の image が置き場所に残り、旧い template と旧い digest で更新し直した 30-app で、旧い版の app と移行用の task が起動する | 旧い一式から写し直す（版上げの手順書の 11.4 の 5）。製品の提供元へ知らせる |
| B55 | `DbRestoreMark` を変えた 15-hold-journal の更新で、DB が置換されず、出力の `DbMasterSecretArn` が作った DB の secret に変わる。その後の drift の検出で、DB に想定外の差が出ない | 出力が古いままだと、保全の記録の DB の管理者の task を使えない（app は動く）。製品の提供元へ |
| B56 | 保全の記録の DB の名前を入れ替えた後も、AWS Backup の 1 日 1 回の backup が、入れ替えた DB で続く | AWS Backup の画面で、オンデマンドの backup を取り、製品の提供元へ知らせる |
| B57 | DB の版を上げた版の失敗から戻した時（版上げの手順書の 2 章）、snapshot から作った DB が snapshot の DB の版で作られ、旧い template で 10-data を更新し直せる | snapshot の版が違えば、版上げの手順書の 11.5 の 1 で（名前を入れ替える前に）止め、製品の提供元へ。旧い template での 10-data の更新で、置換か秘密の値・鍵の変更が出た時は、版上げの手順書の 11.7 の 3 のとおり中止して名前を逆に入れ替え、製品の提供元へ |
| B58 | 10-data の backup の role で、file のオンデマンドの backup（保持 35 日）を取れる（版上げの手順書の 6.4） | AWS Backup の画面の「オンデマンドバックアップを作成」で取る。role の権限を製品の提供元へ知らせる |
| B59 | 版上げの手順書の 3.1 の権限だけで、全ての段を行える | 足りない権限を記録し、製品の提供元へ知らせる |
| B60 | snapshot から作った DB の `server_uuid` と `hostname`（`verify` の証拠の `server.serverUuid`・`server.hostname`）が、元の DB と違う | 両方が同じなら、名前を入れ替えた DB に繋がったかを `DbiResourceId` と時間を置いた再実行で確かめ、製品の提供元へ知らせる |
