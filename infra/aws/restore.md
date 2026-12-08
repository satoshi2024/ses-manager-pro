# DB と file を戻す（AWS）

業務の DB を過去の時点に戻す手順と、その演習の手順です。AWS に置いた環境（`infra/aws/README.md`。以下「README」）だけに使います。
DB の命令・終了 code・証拠の読み方は `ops/migrator/README.md`（以下「DB の手順書」）に従い、この手順書には、AWS の操作と、その順番だけを
書きます。

**本番で初めて行わないでください。** 使い始める前に 16 章の演習を行い、各段の所要時間を 15 章の表に記録します。

## 目次

1. 戻し方の形と、この手順書の書き方
2. 戻すかを決める・戻す時点を決める
3. 準備（平時に済ませる物と、作業の前に控える値）
4. 止める・定期の処理を止めたままにする
5. DB を戻す
6. 戻した DB と file を確かめる
7. 無くなった file を補う（必要な時だけ）
8. app を起動する（定期の処理は止めたまま）
9. 業務の確かめ
10. 機能の開閉と、個人情報の削除のやり直し
11. 定期の処理を戻し、利用者を入れる
12. 古い instance の片付け（すぐには消さない）
13. 切り戻し（元の instance へ戻す）
14. 保全の記録の DB を戻さない理由と、例外
15. 所要時間の記録と、RTO 4 時間の判断
16. 演習

## 1. 戻し方の形と、この手順書の書き方

RDS で DB を過去の時点に戻すと、**元の instance とは別の、新しい instance** ができます（元の instance は変わりません）。この製品では、次の形で
戻します。

1. 戻した instance を、仮の名前（`<10-data の名前>-db-r<印>`）で作り、設定を 10-data の template と同じにそろえます。
2. 元の instance の名前を `<10-data の名前>-db-old-<印>` に変え、戻した instance の名前を、元の名前 `<10-data の名前>-db` に変えます。
   RDS の接続先（host 名）は名前から決まるので、app と移行用の task は、設定を変えずに戻した instance へ接続します。
3. 10-data を、parameter `DbRestoreMark` に作業の印を書いて更新します。CloudFormation が、入れ替えた instance の値（DB の管理者の secret など）を
   読み直します。

この形にした理由:

- 10-data の DB の名前・接続先・秘密の値・鍵は変わりません。戻した instance は 10-data の DB（`Db`）として CloudFormation に管理され続け、次の更新も
  そのまま行えます。30-app の parameter を足したり、接続先を手で書き換えたりする必要がありません。
- 元の instance は名前を変えて残るので、結果が悪ければ、名前を逆に入れ替えて元へ戻せます（13 章）。
- 10-data の template の中で戻す（作り直す）形は取りません。stack policy が DB の作り直しを拒み、作り直せたとしても元の instance が消えるためです。

書き方の決まり:

- `<10-data の名前>` などは stack の名前、`<DbHost>` などは stack の出力の値、`DbRestoreMark` などは parameter です（README の 4 章）。
- `<印>` は、この作業の印です。作業の日付の 8 桁（例 `20261208`）とし、同じ日に 2 回目なら最後に英小文字を 1 つ足します（例 `20261208b`）。
- 命令は CloudShell（本番と同じ region）で実行します。時刻は、命令に書く物は UTC、業務の確かめでは日本時間です。日本時間への読み替えは
  `TZ=JST-9 date -d '2026-12-08T01:15:00Z'` で確かめられます。
- 各段の開始と終了の時刻を、15 章の表に書きながら進めます。

## 2. 戻すかを決める・戻す時点を決める

被害が広がっている間は、判断の前に、4 章の 1（緊急に止める）だけを先に行ってかまいません（止めるだけなら、何も失いません）。

### 2.1 戻すか

DB を戻すと、**戻した時点より後に入力された全ての data が消えます**（全員の入力・承認・送信の記録を含みます）。戻すのは、他の方法で直せない
時だけです。業務の責任者と IT の担当者で決め、決めた時刻と決めた人を 15 章の表に書きます。

| 起きたこと | 戻すか |
|---|---|
| 誤った操作・不具合で、業務の data が広く壊れた・消えた（画面で直せる量ではない） | 戻す（壊れる直前の時点へ） |
| 不正な侵入で data が書き換えられた疑いがある | 侵入の経路を断ってから、書き換えの前の時点へ戻す。log と古い instance は消さない |
| 一部の data の誤り（画面で直せる量） | 戻さない。画面で直す |
| DB の instance・AZ の障害 | 戻さない。RDS が別の AZ へ切り替える（README の 8 章の DB の event）。切り替わらない時も、まず AWS の障害の情報を確かめる |
| app が起動しない・設定の誤り | 戻さない。README の 8 章（A09）と 7 章 |
| DB の更新（DB の手順書の 3.2）が失敗した | この手順ではない。DB の手順書の 6 章に従う |
| file だけが消えた（DB は正しい） | DB は戻さない。7 章の方法で、消えた file だけを補う |
| 保全の記録の DB の障害 | 業務の DB は戻さない（14 章） |

戻せる範囲は、DB が 35 日前から 5 分ほど前まで、file が最後の backup まで（最大で 2 時間ほど前）です（README の 9 章）。

### 2.2 戻す時点

1. 壊れた時刻を決めます。誤った操作なら、その操作の log（10.1 の一覧。`API操作監査` の行）の時刻、それ以外は利用者の報告や警報の時刻です。
   戻す時点は、その少し前（1 分ほど前）にします。最新の状態が欲しい時は、下の `LatestRestorableTime` をそのまま使います。
2. 戻せる最も新しい時点（`LatestRestorableTime`）と、最も古い時点を確かめます。戻す時点は、この間でなければなりません。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].LatestRestorableTime' --output text
   aws rds describe-db-instance-automated-backups --db-instance-identifier <10-data の名前>-db --query 'DBInstanceAutomatedBackups[0].RestoreWindow'
   ```

3. 戻す時点を、UTC と日本時間の両方で 15 章の表に書きます（例 `2026-12-08T01:15:00Z` = 日本時間 10:15）。以下、この時点を「戻す時点」と
   呼びます。

## 3. 準備（平時に済ませる物と、作業の前に控える値）

### 3.1 平時に済ませる物

- 16 章の演習を行い、15 章の表に所要時間を記録しておく。
- 作業する人の権限（README の 2 章の物に加えて）:
  - RDS: `rds:RestoreDBInstanceToPointInTime`・`rds:ModifyDBInstance`・`rds:RebootDBInstance`・`rds:StopDBInstance`・`rds:DeleteDBInstance`・
    `rds:AddTagsToResource`・`rds:DescribeDBInstances`・`rds:DescribeDBInstanceAutomatedBackups`・`rds:DescribeEventSubscriptions`・
    `rds:AddSourceIdentifierToSubscription`・`rds:RemoveSourceIdentifierFromSubscription`
  - DB の管理者の password を RDS に管理させるため: `secretsmanager:CreateSecret`・`secretsmanager:TagResource`・`secretsmanager:RotateSecret`、
    10-data の鍵（`SecretsKeyArn`）への `kms:DescribeKey`・`kms:CreateGrant`・`kms:GenerateDataKey`・`kms:Decrypt`
  - log の照合: `logs:StartQuery`・`logs:GetQueryResults`・`logs:FilterLogEvents`・`logs:PutRetentionPolicy`
  - file を補う時（7 章）: `backup:StartRestoreJob`・`backup:DescribeRestoreJob`・`backup:ListRecoveryPointsByBackupVault`・
    `backup:StartBackupJob`、AWS Backup の role への `iam:PassRole`、`elasticfilesystem:CreateMountTarget`・`elasticfilesystem:DeleteMountTarget`・
    `elasticfilesystem:DeleteFileSystem`・`elasticfilesystem:DescribeFileSystems`、EC2 の作成と削除・security group の作成と削除・Session Manager
  - 足りない権限があれば、演習で分かります（README の付録B の B42）。
- file を補う端末（7 章）の用意。使う時だけ 10-data の parameter に書きます（平時は空のまま）。
  - IAM role（EC2 の instance profile にする）: Session Manager で接続できる権限（AWS の管理する policy `AmazonSSMManagedInstanceCore`）と、
    10-data の出力の `UploadsAccessPointId` の access point を通した、本番の file system（`FileSystemId`）への `elasticfilesystem:ClientMount`・
    `elasticfilesystem:ClientWrite`（条件 `elasticfilesystem:AccessPointArn` にその access point の ARN、`aws:SecureTransport` に `true`）。app・
    信頼文書や証明書の file を書く担当者とは別の role にします。
  - security group: 入口の規則は無し。出口は、VPC の CIDR への 2049 番（EFS）と、443 番（Session Manager と、EFS の mount の道具の入手）。
- 戻す時に変える 30-app の parameter の、今の値を控えておく（`ClientCidr`・`ClientCidr2`・`ClientCidr3`・`SchedulerEnabled`・
  `FeatureEnablementAllowed`）。11 章で、この値に戻します。

### 3.2 作業の前に控える値

| 値 | どこから | 控えた値 |
|---|---|---|
| `<10-data の名前>`・`<30-app の名前>` | CloudFormation の画面 | |
| `<DbHost>`・`<DbParameterGroupName>`・`<DbSubnetGroupName>`・`<DbSecurityGroupId>`・`<SecretsKeyArn>` | 10-data の出力 | |
| `<AppLogGroupName>`・`<MigratorLogGroupName>`・`<FileSystemId>`・`<UploadsAccessPointId>`・`<BackupVaultName>` | 10-data の出力 | |
| `DbInstanceClass`・`DbMaxAllocatedStorageGiB`・`DbAllocatedStorageGiB`・`AppSubnetA`・`VpcId` | 10-data の parameter | |
| `<ClusterName>`・`<ServiceName>`・`<MigratorTaskDefinitionArn>`・`<MigratorNetworkConfiguration>` | 30-app の出力 | |
| `<MigratorAdminTaskDefinitionArn>`・`<MigratorOpsTaskDefinitionArn>`・`<OpsNetworkConfiguration>` | 30-app の出力（6.1 の後に出る） | |
| `<VPC の CIDR>` | README の 3.6 の 3 と同じ値 | |
| 作業する端末の address（/32） | 社内の network の担当 | |
| 30-app の `ClientCidr`・`ClientCidr2`・`ClientCidr3`・`SchedulerEnabled`・`FeatureEnablementAllowed` の今の値 | 30-app の parameter | |
| 戻す時点（UTC・日本時間）・`<印>` | 2 章・1 章 | |

## 4. 止める・定期の処理を止めたままにする

戻した DB を確かめ終わるまで、定期の処理と追加の機能を止め、利用者を入れません。定期の処理が先に動くと、戻した時点より後に受け取った file が
「どこからも参照されていない」として消され、送信の処理が戻した DB の古い状態のまま動きます。

1. **緊急に止めます**（README の 7.3）。

   ```bash
   aws ecs update-service --cluster <ClusterName> --service <ServiceName> --desired-count 0
   ```

2. 30-app を、`DesiredCount` だけを `0` にして更新します（README の 7.1 の 3 段の 1 段目。template の値が `1` のままなので、1 から始めます）。
3. `DesiredCount` が `0` のまま、次のとおりに変えて更新します（2 段目）。変える前の値は 3.2 の表に控えてあります。
   - `SchedulerEnabled` を `false`（定期の処理を止める）
   - `FeatureEnablementAllowed` を `false`（最初の起動で、開いていた追加の機能を全て閉じる。10 章で開き直す）
   - `ClientCidr` を作業する端末の address（/32）、`ClientCidr2`・`ClientCidr3` を空（利用者を入れない）
   - `EnableDatabaseAdminTask` が `false` であることを確かめる（5.6 の更新の前提）
4. app が止まっていることを確かめます（`0 0` と出る）。3 段目（`DesiredCount` を `1`）は、8 章で行います。

   ```bash
   aws ecs describe-services --cluster <ClusterName> --services <ServiceName> --query 'services[0].[desiredCount,runningCount]' --output text
   ```

## 5. DB を戻す

### 5.1 元の DB を記録する

1. 元の instance の値を記録します（`DbiResourceId`・容量・DB の管理者の secret）。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db \
     --query 'DBInstances[0].[DBInstanceStatus,DbiResourceId,AllocatedStorage,MasterUserSecret.SecretArn]' --output text
   ```

2. 元の DB に繋がるなら、移行用の task で `verify` を実行し、証拠の `server.serverUuid` を記録します（読むだけです。6.2 で、戻した DB に繋がった
   ことを、この値と違うことで確かめます）。繋がらなければ空欄にします。実行の形は README の 3.6 の 4 と同じです。

   ```bash
   TASK=$(aws ecs run-task --cluster <ClusterName> --launch-type FARGATE --task-definition <MigratorTaskDefinitionArn> \
     --network-configuration '<MigratorNetworkConfiguration>' \
     --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["verify","--mode=upgrade","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]}]}' \
     --query 'tasks[0].taskArn' --output text)
   aws ecs wait tasks-stopped --cluster <ClusterName> --tasks "$TASK"
   aws ecs describe-tasks --cluster <ClusterName> --tasks "$TASK" --query 'tasks[0].[stoppedReason,containers[0].exitCode,containers[0].reason]'
   # この task の証拠のまとめ（終了 code と、接続した DB）
   aws logs tail <MigratorLogGroupName> --log-stream-names "migrator/ses-migrator/${TASK##*/}" --since 3h --format short \
     | grep -F 'SES_MIGRATOR_RESULT' | sed 's/^.*SES_MIGRATOR_RESULT //' | jq '{exitCode, server, uploads: .schema.uploads}'
   ```

   以下、移行用の task は全て、この形で実行し、この形で確かめます（替えるのは `--task-definition`・`--network-configuration`・`command` だけ。
   `environment` は上書きしません）。

### 5.2 戻した instance を作る

全ての指定を、10-data の template と同じにします。**`--db-parameter-group-name` を忘れると、時刻が UTC になり、業務の日時が 9 時間ずれます。**
鍵は元の instance と同じ物（10-data の鍵）が自動で使われます。

```bash
aws rds restore-db-instance-to-point-in-time \
  --source-db-instance-identifier <10-data の名前>-db \
  --target-db-instance-identifier <10-data の名前>-db-r<印> \
  --restore-time <戻す時点（UTC。例 2026-12-08T01:15:00Z）> \
  --db-instance-class <DbInstanceClass の値> \
  --db-subnet-group-name <DbSubnetGroupName> \
  --vpc-security-group-ids <DbSecurityGroupId> \
  --db-parameter-group-name <DbParameterGroupName> \
  --multi-az \
  --no-publicly-accessible \
  --port 3306 \
  --storage-type gp3 \
  --max-allocated-storage <DbMaxAllocatedStorageGiB の値> \
  --ca-certificate-identifier rds-ca-rsa2048-g1 \
  --copy-tags-to-snapshot \
  --deletion-protection \
  --enable-cloudwatch-logs-exports error \
  --no-auto-minor-version-upgrade
```

- `--multi-az` は、10-data の `DbMultiAz` が `true` の時の指定です（`false` なら `--no-multi-az`。15 章の選択肢も同じ）。
- 命令が指定を受け付けずに止まった時（`Unknown options` など）は、その指定だけを外して実行し直し、5.3 で合わせます（B33）。parameter group・
  subnet group・security group の 3 つは外しません（受け付けない時は、ここで止めて製品の提供元へ知らせます）。
- 10-data の stack にタグを付けている時は、同じタグを `--tags Key=<名前>,Value=<値>` で付けます（RDS が元のタグを写すかは B33）。
- 作り終わるまで待ちます（時間は容量で変わります。B32）。`available` と出たら次へ進みます。

  ```bash
  until [ "$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-r<印> --query 'DBInstances[0].DBInstanceStatus' --output text)" = available ]; do sleep 60; done
  ```

### 5.3 戻した instance の設定を確かめ、そろえる

1. 設定を表示します。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-r<印> --query 'DBInstances[0].{pg:DBParameterGroups[0].DBParameterGroupName,apply:DBParameterGroups[0].ParameterApplyStatus,subnet:DBSubnetGroup.DBSubnetGroupName,sg:VpcSecurityGroups[].VpcSecurityGroupId,multiAz:MultiAZ,encrypted:StorageEncrypted,key:KmsKeyId,ca:CACertificateIdentifier,protect:DeletionProtection,logs:EnabledCloudwatchLogsExports,public:PubliclyAccessible,backup:BackupRetentionPeriod,secret:MasterUserSecret,storage:AllocatedStorage}'
   ```

   | 項目 | 期待 |
   |---|---|
   | `pg`・`apply` | `<DbParameterGroupName>`・`in-sync`（`pending-reboot` なら 3 で再起動する） |
   | `subnet`・`sg` | `<DbSubnetGroupName>`・`<DbSecurityGroupId>` だけ |
   | `multiAz` | `DbMultiAz` の値（15 章の選択肢で 1 つの AZ にした時だけ `false`） |
   | `encrypted`・`key` | `true`・元の instance と同じ鍵 |
   | `ca`・`protect`・`logs`・`public` | `rds-ca-rsa2048-g1`・`true`・`error`・`false` |
   | `secret` | 下の 4 で決める |

   違う項目があれば、`modify-db-instance` で合わせます（指定を受け付けなかった時も同じ。B33）。
2. 自動 backup の保存期間・時間帯と、SQL の文を残す機能を、template と同じにします。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-r<印> \
     --backup-retention-period 35 --preferred-backup-window 17:00-17:30 --preferred-maintenance-window sat:18:00-sat:19:00 \
     --no-enable-performance-insights --apply-immediately
   ```

3. `apply` が `pending-reboot` の時だけ、再起動して `in-sync` になるのを待ちます。

   ```bash
   aws rds reboot-db-instance --db-instance-identifier <10-data の名前>-db-r<印>
   ```

4. DB の管理者の password を RDS に管理させます（B34）。1 の `secret` が空なら、次を実行します。値があり、その `KmsKeyId` が `<SecretsKeyArn>` と
   同じなら、何もしません。**別の鍵なら、ここで止めます**（まだ何も入れ替えていないので、元の DB のまま待てます。製品の提供元へ知らせます）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-r<印> \
     --manage-master-user-password --master-user-secret-kms-key-id <SecretsKeyArn> --apply-immediately
   ```

5. `available` に戻るのを待ちます（5.2 と同じ命令）。

### 5.4 名前を入れ替える

1 つ目の変更が終わってから、2 つ目を行います。入れ替えの間は、どちらの名前にも繋がりません（app は止まっています）。

```bash
aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db --new-db-instance-identifier <10-data の名前>-db-old-<印> --apply-immediately
until [ "$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-old-<印> --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)" = available ]; do sleep 30; done
aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-r<印> --new-db-instance-identifier <10-data の名前>-db --apply-immediately
until [ "$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)" = available ]; do sleep 30; done
```

入れ替わったことを確かめます。`Endpoint.Address` が 10-data の出力の `<DbHost>` と同じで、`DbiResourceId` が 5.1 の 1 の値と **違う** こと。

```bash
aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].[Endpoint.Address,DbiResourceId,InstanceCreateTime]' --output text
```

1 つ目の後に 2 つ目が失敗した時は、1 つ目を逆に行い（`-db-old-<印>` を `-db` へ）、元の形に戻してから原因を確かめます。

### 5.5 名前を入れ替えた後に、元の名前に繋がること

名前の入替えが DNS に反映されるまで、数分掛かることがあります（B35）。6.2 の `verify` の証拠の `server.serverUuid` が 5.1 の 2 の値と同じなら、
まだ元の instance に繋がっています。10 分ほど置いて、もう一度実行します。

### 5.6 10-data を更新し、CloudFormation に読み直させる

1. 30-app の `EnableDatabaseAdminTask` が `false` であることを確かめます（`true` の間は、DB の管理者の secret の出力が 30-app に読まれていて、
   この更新が失敗します）。
2. 10-data を、次のとおりに変えて、変更セットを見てから更新します（app は止まったままでかまいません）。
   - `DbRestoreMark` を `<印>`
   - `DbAllocatedStorageGiB` を、5.3 の 1 の `storage` の値（template の値より大きい時だけ。README の 7.2）
   - `EnableOperationsTask` を `true`（6 章の照合に使う）
3. 変更セットで、`Db` が「変更」に出て「置換」が False であることを確かめます（他に出るのは、`EnableOperationsTask` を `true` にした分の、
   点検の task の物です）。**「置換」が True の物がある時・秘密の値や鍵が出た時は中止します**（README の 7.2）。まだ元の instance へ戻せます
   （13 章の 3 から）。
4. 更新の後、出力の `DbMasterSecretArn` が、戻した instance の secret と同じことを確かめます（B37）。

   ```bash
   aws cloudformation describe-stacks --stack-name <10-data の名前> --query "Stacks[0].Outputs[?OutputKey=='DbMasterSecretArn'].OutputValue" --output text
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].MasterUserSecret.SecretArn' --output text
   ```

   違う時は、DB の管理者の task を使う作業（6.3 と 6.5）を行わずに進めます（app と 6.2・6.4 の確かめは、DB の管理者の secret を使いません）。
   製品の提供元へ知らせます。

### 5.7 DB の event の通知を確かめる

30-app の DB の event の通知が、元の名前（`<10-data の名前>-db`）を指していることを確かめます（B38）。

```bash
aws rds describe-event-subscriptions --query 'EventSubscriptionsList[].[CustSubscriptionId,SnsTopicArn,join(`,`,SourceIdsList)]' --output text
```

30-app の通知は、SNS の topic が 30-app の警報の topic（名前に `<30-app の名前>` を含む）の行です。その行に `<10-data の名前>-db-old-<印>` が出て、
`<10-data の名前>-db` が無い時だけ、付け替えます。

```bash
aws rds remove-source-identifier-from-subscription --subscription-name <その行の名前> --source-identifier <10-data の名前>-db-old-<印>
aws rds add-source-identifier-to-subscription --subscription-name <その行の名前> --source-identifier <10-data の名前>-db
```

## 6. 戻した DB と file を確かめる

### 6.1 確かめる task を作る

30-app を、`EnableDatabaseAdminTask` と `EnableOperationsTask` を `true` にして更新します（app は変わらないので、そのまま更新できます。
README の 3.6 の 1）。出力に `<MigratorAdminTaskDefinitionArn>`・`<MigratorOpsTaskDefinitionArn>`・`<OpsNetworkConfiguration>` が出ます。

### 6.2 DB の確認（verify）

5.1 の 2 と同じ形で、移行用の task を実行します。

```json
"command":["verify","--mode=upgrade","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]
```

- 終了 code が 0。
- 証拠の `server.serverUuid` が 5.1 の 2 の値と違う（違わなければ 5.5）。新しい値は、保全の記録の DB の命令（14 章）で使うので、15 章の表に書きます。
- 証拠の `server.timeZone` が `Asia/Tokyo`（違えば parameter group が付いていません。5.3 に戻ります）。
- 終了 code が 8（login が拒まれた）なら、戻す時点より後に DB の利用者の password を替えていました（README の 7.7）。6.5 で直します。
- それ以外の失敗は、DB の手順書の 4 章と 6 章に従います。**DB の手順書が「snapshot から戻す」と案内しても、行わずに 13 章（切り戻し）を
  考えます。**

### 6.3 DB の利用者と権限（db accounts check）

DB の管理者の task（`<MigratorAdminTaskDefinitionArn>` と `<MigratorNetworkConfiguration>`）で実行します（DB の手順書の 8.3）。

```json
"command":["db","accounts","check","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--migrator-user=ses_migrator","--app-user=ses_app","--client-cidr=<VPC の CIDR>"]
```

### 6.4 file の照合（uploads verify）

点検の task（`<MigratorOpsTaskDefinitionArn>` と `<OpsNetworkConfiguration>`）で実行します（DB の手順書の 9.3。読むだけです）。

```json
"command":["uploads","verify","--uploads-root=/app/uploads","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--names=show"]
```

証拠の `schema.uploads` を、15 章の表に書きます。

- `missing`（参照のある file が無い）: 戻す時点より後に消えた file です。**この手順の中だけは**、7 章の方法で、backup の写しから同じ名前の
  file だけを補います（DB の手順書の 9.3 の「file を足したり消したりしない」の例外です。足すのは、DB が参照している名前の file だけです）。
  戻す時点より後に、個人情報の削除で消した file も含まれます。補った後、10 章の削除のやり直しで、もう一度消えます。
- `old`・`recent`（参照の無い file）: 戻す時点より後に受け取った file です。**消しません**。11 章の前に file の backup を取ります。
- `size`・`hash`・`area`・`name`・`irregular`: 手で直しません。件数と一覧を記録します。戻す時点の直前に受け取った file では、`area` が出ることが
  あります（app はその file を開かずに拒むので、利用者に、もう一度受け取ってもらえば済みます）。それ以外が出た時は、製品の提供元へ問い合わせます
  （業務は続けられます）。

### 6.5 password が違う時（必要な時だけ）

6.2 か 6.4 が終了 code 8 で終わった時だけ行います。DB の管理者の task で、今の secret の値（`AWSCURRENT`）に替えてから、他の password を
使えなくします（DB の手順書の 8.4。`DatabaseAdminRotate` は `none` のまま）。下は app 用の利用者（6.4 で失敗）の例です。移行用の利用者
（6.2 で失敗）なら、`app` を `migrator` に替えます。

```json
"command":["db","accounts","create","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--migrator-user=ses_migrator","--app-user=ses_app","--client-cidr=<VPC の CIDR>","--rotate-password=app"]
```

```json
"command":["db","accounts","create","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--migrator-user=ses_migrator","--app-user=ses_app","--client-cidr=<VPC の CIDR>","--discard-old-password=app"]
```

拒まれた時は、証拠の直し方（`fix`）に従います。その後、失敗した確かめ（6.2 か 6.4）を実行し直します。

## 7. 無くなった file を補う（必要な時だけ）

6.4 の `missing` が 0 なら、この章は飛ばします。**補うのは、DB が参照していて、本番の file system に無い名前の file だけです。** 本番の file
system の他の file には触りません。

所要時間が RTO に収まらない時は、この章を 11 章の後（利用者を入れた後）に行ってもかまいません。その間、無い file は開けませんが、他の業務は
使えます（15 章）。

### 7.1 backup の写しを、新しい file system に戻す

時間が掛かるので、5 章と同時に始めてもかまいません。

1. AWS Backup の画面の「バックアップボールト」で `<BackupVaultName>` を開き、`<FileSystemId>` の復旧ポイントから、**戻す時点より後で最も早い物**
   を選びます。CloudShell でも一覧を見られます。

   ```bash
   aws backup list-recovery-points-by-backup-vault --backup-vault-name <BackupVaultName> \
     --query 'RecoveryPoints[].[CreationDate,Status,RecoveryPointArn]' --output text | sort
   ```

2. 「復元」で、「新しいファイルシステムに復元」を選びます。暗号化は有効にし、鍵は `alias/<10-data の名前>-data` を選びます。IAM role は
   「IAM ロールを選択」で、名前が `<10-data の名前>-BackupRole-` で始まる role を選びます（B40）。
3. 復元の job が「完了」になったら、新しい file system の ID（以下「一時の file system」）を控えます。

### 7.2 補う端末を用意する

1. 10-data を、`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` に 3.1 で用意した role と security group を書いて更新します（app には
   関わりません）。この端末だけが、本番の file system に届くようになります。
2. 一時の file system に、一時の security group と mount target を作ります（本番の file system には作りません）。

   ```bash
   SG=$(aws ec2 create-security-group --group-name <10-data の名前>-restore-<印> --description "Temporary access to the restored copy of the files" \
     --vpc-id <VpcId> --query GroupId --output text)
   aws ec2 authorize-security-group-ingress --group-id "$SG" --protocol tcp --port 2049 --source-group <FileRestoreSecurityGroupId>
   aws efs create-mount-target --file-system-id <一時の file system の ID> --subnet-id <AppSubnetA> --security-groups "$SG"
   ```

3. EC2 の画面で、端末を 1 台作ります。Amazon Linux 2023、subnet は `AppSubnetA`、公開の address は無し、security group は
   `FileRestoreSecurityGroupId`、IAM の instance profile は 3.1 の role。Session Manager で接続します。

### 7.3 補う

端末の上で行います。

1. 2 つの file system を mount します。一時の file system は読むだけ、本番の file system は uploads の access point を通します（B41）。

   ```bash
   sudo dnf install -y amazon-efs-utils
   sudo mkdir -p /mnt/backup /mnt/uploads
   sudo mount -t efs -o tls,ro <一時の file system の ID>:/ /mnt/backup
   sudo mount -t efs -o tls,iam,accesspoint=<UploadsAccessPointId> <FileSystemId>:/ /mnt/uploads
   ls -l /mnt/uploads                        # current -> v0 のように、current が版の directory を指している
   # 写しの中の uploads の場所（current がある directory）を探す（置かれる場所は B40）
   sudo find /mnt/backup -maxdepth 8 -type l -name current -path '*/ses-manager/files/uploads/current'
   ```

2. 6.4 の証拠から、無い file の名前を `missing.txt` に 1 行に 1 つずつ書きます。CloudShell で作って（`TASK` は 6.4 の task）、端末に貼ります。
   名前は server が作った乱数の名前で、元の file 名や個人情報は含みません。一覧は 100 件までなので、それより多ければ、この 2〜4 を繰り返します。

   ```bash
   aws logs tail <MigratorLogGroupName> --log-stream-names "migrator/ses-migrator/${TASK##*/}" --since 3h --format short \
     | grep -F 'SES_MIGRATOR_CHECK' | grep -F '参照のある file が無い（保存名' | sed 's/^.*SES_MIGRATOR_CHECK //' \
     | jq -r '.observed' | tr ' ' '\n' | sed '/^$/d' | sort -u > missing.txt
   wc -l missing.txt
   ```

3. 写しの中で同じ名前の file を探し、本番の同じ場所へ、上書きせずに写します（`SRC` は 1 で見つけた directory から最後の `/current` を除いた物）。

   ```bash
   SRC='<1 で見つけた directory>'
   umask 027
   while read -r n; do
     b=$(basename "$n")
     found=$(sudo find "$SRC/current/" -type f -name "$b")
     if [ "$(printf '%s\n' "$found" | grep -c .)" != 1 ]; then echo "写しに無いか、2 つ以上ある: $n"; continue; fi
     rel=${found#"$SRC/current/"}
     if [ -e "/mnt/uploads/current/$rel" ]; then echo "既にある: $rel"; continue; fi
     sudo mkdir -p "$(dirname "/mnt/uploads/current/$rel")"
     sudo cp -n --preserve=mode,timestamps "$found" "/mnt/uploads/current/$rel" && echo "補った: $rel"
   done < missing.txt
   ```

4. 6.4 の照合を実行し直します。`missing` が 0 になるまで、2〜4 を繰り返します。写しに無かった名前は、戻す時点の直前の復旧ポイントでも 7.1 から
   試します。どの写しにも無い file は補えません（file を受け取ってから最初の backup の前に消えた物）。名前と件数を記録し、業務の確かめ（9 章）で、
   利用者にもう一度受け取ってもらいます。

### 7.4 片付ける（補い終わったら、すぐ）

一時の file system は、業務の file の写し（個人情報を含む）です。補い終わったら、その日のうちに消します。

```bash
sudo umount /mnt/backup /mnt/uploads          # 端末の上で
```

```bash
aws ec2 terminate-instances --instance-ids <端末の instance ID>
aws efs describe-mount-targets --file-system-id <一時の file system の ID> --query 'MountTargets[].MountTargetId' --output text
aws efs delete-mount-target --mount-target-id <上の ID>
aws efs delete-file-system --file-system-id <一時の file system の ID>      # mount target が消えてから
aws ec2 delete-security-group --group-id "$SG"
```

10-data を、`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` を空に戻して更新します。

## 8. app を起動する（定期の処理は止めたまま）

1. 30-app を、`DesiredCount` だけを `1` にして更新します（4 章の 3 段の 3 段目）。`SchedulerEnabled` と `FeatureEnablementAllowed` は `false`、
   送信元は作業する端末だけのままです。
2. app の log で、起動を確かめます。

   ```bash
   aws logs tail <AppLogGroupName> --since 30m --format short \
     | grep -E 'FEATURE_ENABLEMENT_MASTER_CLOSED|FEATURE_AUTO_CLOSE_PENDING|schema guard|privacy-journal'
   ```

   - `errorCode=FEATURE_ENABLEMENT_MASTER_CLOSED` が出る（総スイッチで、開いていた追加の機能が全て閉じた。想定のとおり）。
   - `errorCode=FEATURE_AUTO_CLOSE_PENDING` が出ない（出たら 10.1 の 4）。
   - `[schema guard]` で始まる行が出ない（出たら README の 8 章の A09）。
   - 保全の記録の DB を使う時は、`[privacy-journal] Journal の起動時検査に適合しました（hold の効力・開放の条件とも）` が出る。

## 9. 業務の確かめ

作業する端末から `https://<PublicHostName>/login` を開き、日常の管理者で login します（戻す時点より後に password を替えた人は、前の password に
戻っています）。

1. 戻す時点までの data があり、その後の data が無いこと（最後に登録された案件・勤怠などの時刻が、戻す時点の少し前であること。時刻は日本時間）。
2. 戻す時点より前に受け取った file を、いくつか開けること（7 章で補った file を含む）。
3. **戻す時点より後に行われた操作の一覧** を、app の log から作ります。CloudWatch の画面の「Logs Insights」で `<AppLogGroupName>` を選び、時刻の
   範囲を「戻す時点」から「4 章で止めた時刻」までにして（画面の UTC と日本時間の切替えに注意）、次を実行します。

   ```text
   fields @timestamp, @message
   | filter @message like "API操作監査" and @message like /status=2\d\d /
   | sort @timestamp asc
   ```

   POST・PUT・DELETE の操作が 1 行ずつ出ます（`user=` は操作した人、`uri=` は操作の対象）。業務の担当者と分け、入力し直す物を決めます。
   給与明細の操作（`/api/payroll`）は、この一覧に出ません。給与の担当者の記録で確かめます。
4. 利用者の口座の操作（`uri=/api/users/` で始まる行）を確かめます。戻す時点より後に取り消した設定コード（`/security/activation` の DELETE）は、
   戻した DB では、まだ使えるように戻っています。同じ操作を、管理者の画面でもう一度行います。戻す時点より後に作った口座・変えた権限・登録した
   認証アプリ・変えた password も、戻す時点の状態に戻っています。
5. 外部への送信: 戻す時点より後に送った物（freee への取引・mail・外部システムへの送信）が、戻した DB では未送信に戻っていることがあります。
   定期の処理を戻すと、もう一度送られます。freee を使う時は、11 章の前に、会計・支払連携の画面の未送信の一覧と freee の側の取引を照らし、
   freee に既にある物の送信を取り消します。

結果が悪く、戻した DB を使えないと決めた時は、13 章（切り戻し）へ進みます。

## 10. 機能の開閉と、個人情報の削除のやり直し

### 10.1 機能の開閉と設定

戻した DB の、追加の機能の開閉・設定・履歴は、戻す時点の状態です。8 章の起動で全て閉じたので、戻す時点より後の変更を log で確かめてから、
開き直します。画面「機能の開放」の操作は、日常の管理者（個人情報の機能は、個人情報の管理者）が行います。

1. Logs Insights（9 章の 3 と同じ範囲）で、戻す時点より後の開閉と設定の変更を出します。

   ```text
   fields @timestamp, @message
   | filter @message like /FEATURE_ENABLEMENT_EVENT/
   | sort @timestamp asc
   ```

   各行の `subjectType=` が `FEATURE` なら機能の開閉、`SETTING` なら設定の変更です。`eventType=` が `CLOSED`（手で閉じた）・`AUTO_CLOSED`
   （app が閉じた）は閉じた、`OPENED` は開いた、`CHANGED` は設定を変えた、`reason=` は理由の区分です。`subjectType=` が `SUBGATE` の行と、
   他の `eventType=` の行は、app が条件を確かめて書いた記録で、やり直す操作はありません。
2. 機能の名前を確かめます。`subjectKey=` は機能の内部の名前で、画面には出ません。同じ `subjectKey=` の、戻す時点より **前** の行を log で探し、
   その時刻の行を画面「機能の開放」の履歴で見ると、機能の名前が分かります（戻す時点より前に一度も操作していない機能は、戻した DB では閉じた
   ままなので、開き直す時に初めて決めれば足ります）。設定は、`subjectKey=` の最後の部分で分かります。

   | `subjectKey=` の最後の部分 | 画面の設定の名前 |
   |---|---|
   | `visible-since` | 顧客に見せるお問い合わせの範囲 |
   | `source-codes` | 取り込みを許す元のシステム |
   | `due-days` | 請求への回答の日数 |
   | `package-max-age` | 開示する資料を保存する期間 |
   | `identity-rule-ref` | 本人確認の手順書の名称と版 |

3. 次の 2 つの一覧を作ります。
   - (a) 戻す時点より後に **閉じた** 機能と、その理由。閉じた原因が解消したと確かめるまで、開き直しません。
   - (b) 戻す時点より後に **変えた** 設定。log には値が出ないので、変えた値は社内の記録から取ります（記録が無ければ、決め直します）。
4. 画面「機能の開放」の一覧で、全ての機能が閉じている（「閉」「自動で閉じた」「手で閉じた」のどれか）ことを確かめます。8 章の 2 の log に
   `errorCode=FEATURE_AUTO_CLOSE_PENDING` が出ていた時は、閉じたことを DB に書けていない機能があります。画面でその機能を閉じるか、30-app の
   service を入れ替えて（`aws ecs update-service --cluster <ClusterName> --service <ServiceName> --force-new-deployment`）起動し直し、もう一度
   確かめます。**1 つでも開いたまま残っている間は、次へ進みません**（総スイッチを戻すと、誰の操作も無しに開きます）。
5. 30-app を、README の 7.1 の 3 段で、`FeatureEnablementAllowed` を `true` に戻します（2 段目で変えます）。
6. (b) の設定を、画面の「設定」で入れ直します（理由に「DB を戻した後の入れ直し」と書きます）。設定を使う機能より先に入れ直します。
   本人確認の手順書の名称と版は、進行中の請求を確かめてから入れ直します（前の名称で本人確認を済ませた、終わっていない請求は、受け付け直しが
   要ります）。
7. 業務に要る機能を、1 つずつ開き直します（(a) の機能は、原因の解消を確かめてから）。外部システムからの参照・受信を開いた時は、確認の画面の
   接続の内容を確かめ、開いた後に README の 7.6 のとおり起動し直します。

### 10.2 保全（個人情報の保存期間と保全を使う時）

保全の記録の DB は戻していないので、戻す時点より後に始めた保全・解除した保全も、保全の記録の DB に残っています。app は、定期の処理を戻した後
（11 章）に、その記録を読み直します。読み直すまでは、保全の対象かを確かめる必要がある削除を拒みます（安全の側に止まります）。

ただし、**戻した DB の保全の一覧に無い保全を、戻す時点より後に始めていた時** は、読み直しで戻らないことがあります（戻す時点まで、一度も保全を
始めていなかった時）。

1. Logs Insights（9 章の 3 と同じ範囲）で、保全と、本人からの請求の操作を出します。

   ```text
   fields @timestamp, @message
   | filter @message like "API操作監査" and @message like /uri=\/api\/privacy\/\S+ status=2\d\d /
   | sort @timestamp asc
   ```

2. `method=POST uri=/api/privacy/holds ` の行（保全を始めた）があり、その保全が、画面の保全の一覧に無ければ、10.3 の前に、個人情報の管理者が
   社内の記録のとおりに、同じ対象の保全を始め直します（保全が重なっても、削除が止まるだけです。要らない方は、11 章の後に二人の確認で解除します）。
3. 本人からの請求: 戻す時点より後に受け付けた請求は、戻した DB にありません。社内の受付の記録から受け付け直し、期限は元の受付日から数えて
   管理します。戻す時点より前に受け付け、その後に進めた請求は、戻す時点の段階に戻っているので、続きから進め直します。

### 10.3 個人情報の削除のやり直し

1. Logs Insights（9 章の 3 と同じ範囲）で、削除の操作を出します。

   ```text
   fields @timestamp, @message
   | filter @message like "API操作監査" and @message like /method=DELETE uri=\S+ status=2\d\d /
   | sort @timestamp asc
   ```

2. 戻した DB にある物（戻す時点より前に登録された物）の削除を、画面でやり直します（`uri=` の最後の番号が、対象の番号です）。戻す時点より後に
   登録し、その後に消した物は、戻した DB にもありません。
3. 保存期間を過ぎた data の定期の削除は、11 章で定期の処理を戻すと、もう一度行われます（やり直す操作は要りません）。
4. 「保全の対象か確かめられない」として拒まれた削除（app の log の `[privacy-hold] 保全holdの対象であるか判定できないため処分を拒否します`）は、
   11 章の 4 の後にやり直します。

## 11. 定期の処理を戻し、利用者を入れる

**この章を終えると、切り戻し（13 章）はできなくなります**（利用者が入力した data と、定期の処理が片付けた file は、元の instance へ持って
行けないため）。

1. file の backup を取ります。AWS Backup の画面の「保護されたリソース」で `<FileSystemId>` を選び、「オンデマンドバックアップを作成」で
   `<BackupVaultName>` に取り、完了を待ちます。定期の処理は、戻す時点より後に受け取った file（6.4 の `old`・`recent`）を片付けるためです。
2. 戻した DB の「最新の復元可能時刻」が、今から 10 分以内であることを確かめます（戻した instance の自動 backup が始まっていること。README の
   3.8 の 3 と同じ）。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].LatestRestorableTime' --output text
   ```

3. 30-app を、README の 7.1 の 3 段で更新します。2 段目で、`SchedulerEnabled` と `ClientCidr`・`ClientCidr2`・`ClientCidr3` を、3.2 の表に
   控えた元の値に戻します。3 段目が終わった時刻を、15 章の表の「利用者を入れた時刻」に書きます。
4. 30 分ほど後に、app の log で、保全の読み直しが済んだことを確かめます（保全を使う時）。次の語が続けて出ていなければ、済んでいます。

   ```bash
   aws logs tail <AppLogGroupName> --since 30m --format short | grep -F '[privacy-hold]'
   ```

   `[privacy-hold] 判断を保留します（gateはUNAVAILABLEのまま）` か `[privacy-hold] reconcilerの実行に失敗しました` が続く時は、削除が止まった
   ままです（安全の側）。保全の記録の DB の状態を確かめ、直らなければ製品の提供元へ問い合わせます。
5. 10.3 の 4 で残した削除をやり直します。10.2 の 2 で重なった保全は、要らない方を解除します。
6. 30-app を、`EnableDatabaseAdminTask` と `EnableOperationsTask` を `false` に戻して更新し、その後で 10-data の `EnableOperationsTask` を `false`
   に戻します（README の 3.6 の 9）。

## 12. 古い instance の片付け（すぐには消さない）

古い instance（`<10-data の名前>-db-old-<印>`）は、**7 日以上**、業務の責任者が戻した結果を受け入れるまで残します。

1. 残す間の費用を抑える時は、止められます（7 日で自動で起動し直します。B43）。

   ```bash
   aws rds stop-db-instance --db-instance-identifier <10-data の名前>-db-old-<印>
   ```

2. 消す時は、削除の保護を外し、最後の snapshot を取って消します。自動 backup は残します（その保存期間の間は、戻す前の時点へも戻せます）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-old-<印> --no-deletion-protection --apply-immediately
   aws rds delete-db-instance --db-instance-identifier <10-data の名前>-db-old-<印> \
     --final-db-snapshot-identifier <10-data の名前>-db-old-<印>-final --no-delete-automated-backups
   ```

3. 作業の間に RDS が作った log の置き場所（`/aws/rds/instance/<10-data の名前>-db-r<印>/error` など。元の
   `/aws/rds/instance/<10-data の名前>-db/error` は 10-data の物）は、保存期間がありません。一覧を出し、10-data の物以外を、10-data の
   `LogRetentionDays` と同じ日数にします。

   ```bash
   aws logs describe-log-groups --log-group-name-prefix /aws/rds/instance/<10-data の名前>-db- --query 'logGroups[].[logGroupName,retentionInDays]' --output text
   aws logs put-retention-policy --log-group-name <上の一覧の名前> --retention-in-days <LogRetentionDays の値>
   ```

4. 10-data の `DbRestoreMark` は、次に戻す時まで、そのまま残します（空に戻すと、DB のタグを外す更新になるだけです）。

## 13. 切り戻し（元の instance へ戻す）

戻した DB の結果が悪かった時に、元の instance へ戻します。**11 章の前（利用者を入れる前）までだけ** 行えます。元の instance は、戻すと決めた
時の状態のまま（壊れた data を含めて）です。

1. app を止めます（4 章の 1 と 2）。`DesiredCount` が `0` になったことを確かめます。
2. 30-app の `EnableDatabaseAdminTask` を `false` にして更新します（`true` の時だけ）。
3. 名前を逆に入れ替えます（戻した instance は `<10-data の名前>-db-ng-<印>` にして残します）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db --new-db-instance-identifier <10-data の名前>-db-ng-<印> --apply-immediately
   until [ "$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-ng-<印> --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)" = available ]; do sleep 30; done
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-old-<印> --new-db-instance-identifier <10-data の名前>-db --apply-immediately
   until [ "$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)" = available ]; do sleep 30; done
   ```

   元の instance を止めていた時は、先に起動します（`aws rds start-db-instance`）。
4. 10-data を、`DbRestoreMark` を `<印>-back` にして更新し、5.6 の 3 と 4 と同じく確かめます（`DbMasterSecretArn` が元の instance の secret に戻る）。
5. 5.7 の DB の event の通知を確かめます（指す先が `<10-data の名前>-db`）。
6. 6.2 の `verify` を実行し、`server.serverUuid` が 5.1 の 2 の値（元の instance）と同じことを確かめます。
7. 30-app を README の 7.1 の 3 段で更新し、2 段目で `SchedulerEnabled`・`FeatureEnablementAllowed`・`ClientCidr`・`ClientCidr2`・`ClientCidr3`
   を 3.2 の表の元の値に戻します。`EnableDatabaseAdminTask`・`EnableOperationsTask` は `false` に戻します（10-data の `EnableOperationsTask` も）。
8. 7 章で補った file は、本番の file system に残ります（元の instance では、戻す時点より後に消えた file です。参照が無いので、定期の処理が
   片付けます）。10.2 の 2 で始め直した保全も、保全の記録の DB に残ります。要らなければ、二人の確認で解除します。
9. `<10-data の名前>-db-ng-<印>` は、原因を調べ終わったら、12 章の 2 と 3 と同じ形で消します。

## 14. 保全の記録の DB を戻さない理由と、例外

「個人情報の保存期間と保全」を使う時の、保全の記録の DB（15-hold-journal）は、**業務の DB と一緒に戻しません。**

- この DB は、保全（削除を止める記録）の正本です。戻すと、戻した時点より後に始めた保全が消え、止めるべき削除を止められなくなります。
- 業務の DB だけを戻しても、app は保全の記録の DB を読み直して、保全の状態を合わせます（定期の処理を戻した後。11 章の 4）。合わせ終わるまでは、
  保全の対象かを確かめる必要がある削除を拒みます。
- 業務の DB の instance が替わると、その DB の `server_uuid` が変わります。保全の記録の DB の命令（README の 7.6、DB の手順書の 8.6）を後で
  実行する時は、`--app-server-uuid` に 6.2 で書いた新しい値を使います（host は同じ `<RDS の画面の host 名>` です）。

例外:

1. 保全の記録の DB の更新に失敗した時は、DB の手順書の 7.1 に従います（その条件を満たす時だけ、更新の直前に取った snapshot から戻します）。
   これは業務の DB を戻す作業とは別です。
2. 保全の記録の DB そのものが壊れた時は、業務の DB を戻さず、保全の記録の DB も自分では戻しません。app は保全の対象かを確かめられない削除を
   拒んだまま動くので、業務は続けられます。製品の提供元へ問い合わせます。戻すと決まった時は、戻した時点より後に始めた保全を、10.2 の 1 の
   一覧（`/api/privacy/holds`）から始め直します。

## 15. 所要時間の記録と、RTO 4 時間の判断

### 15.1 記録の表

本番の作業と演習の両方で、この表に書きます。時刻は日本時間です。演習で測った値は、次の本番と演習の目安になります。

| # | 段 | 演習 1 の所要（本番の account） | 演習 2 の所要（検証用の account） | 本番の開始 | 本番の終了 | 本番の所要 | 担当 |
|---|---|---|---|---|---|---|---|
| 0 | 戻すと決めた時刻（RTO の起点）・決めた人 | − | | | − | − | |
| 1 | 4 章 止める・30-app の 1・2 段目 | − | | | | | |
| 2 | 5.1〜5.2 戻した instance を作る（`available` まで） | | | | | | |
| 3 | 5.3 設定をそろえる | | | | | | |
| 4 | 5.4〜5.5 名前の入替え | − | | | | | |
| 5 | 5.6〜5.7 10-data の更新・通知 | − | | | | | |
| 6 | 6 章 確かめる | | | | | | |
| 7 | 7 章 file を補う（7.1 の復元の job を含む） | | | | | | |
| 8 | 8 章 app を起動する | − | | | | | |
| 9 | 9 章 業務の確かめ | − | | | | | |
| 10 | 10 章 機能・削除のやり直し | − | | | | | |
| 11 | 11 章の 1〜3 利用者を入れた時刻（RTO の終点） | − | | | | | |
| − | 合計（0 から 11 まで） | | | | | | |

戻す時点（UTC・日本時間）・`<印>`・6.2 の新しい `server.serverUuid`・6.4 の `schema.uploads`・補えなかった file の件数も、表の下に書きます。

### 15.2 RTO 4 時間の判断

RTO は、戻すと決めた時刻（表の 0）から、利用者を入れた時刻（表の 11）までです。**4 時間に収まるかは、演習で測った値だけで判断します**（測って
いない段の時間を、推測で埋めません）。

1. 演習 1 の 2・3・6・7（本番と同じ量の DB と file）と、演習 2 の他の段を足し、判断と連絡に掛かる時間を加えます。
2. 4 時間に収まり、余裕があれば、そのまま使います。
3. 収まらない時は、次を組み合わせて、もう一度演習で測ります。
   - DB を 1 つの AZ で戻し（5.2 の `--multi-az` を `--no-multi-az` に替える）、利用者を入れた後に 2 つの AZ にする
     （`aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db --multi-az --apply-immediately`）。その間、AZ の障害に弱くなります。
   - file の補い（7 章）を、利用者を入れた後に行う（その間、無い file は開けません）。
   - 7.1 の復元の job を、5 章と同時に始める。9 章の 3 と 10 章の log の一覧を、5 章の待ち時間の間に作る。
4. それでも収まらない時は、業務の責任者に RTO の見直しを諮ります。判断の結果を、演習の記録（16.5）に残します。

戻せる範囲（RPO）は、DB が 5 分ほど、file が最大で 2 時間ほどです（README の 9 章）。

## 16. 演習

本番で使う前に 1 回、その後は年に 1 回以上と、DB の容量が大きく増えた時・製品の版を上げた時に行います。演習は 2 つに分けます。

| 演習 | 場所 | 確かめること | 本番への影響 |
|---|---|---|---|
| 1 | 本番の account | 本番と同じ量の DB を戻す時間、戻した DB の中身（`verify`）、file の照合の件数 | 無し（一時の DB を作って消すだけ。app・DB・file は変えない） |
| 2 | 検証用の account | 4〜13 章の全ての段と、README の付録B の B32〜B43 | 無し |

### 16.1 演習 1（本番の account。本番を止めない）

本番の app・DB・file は変えません。変えるのは、一時の DB を作って消すことと、点検の task を一時的に作ることだけです。

1. 戻す時点を決めます（`LatestRestorableTime` か、その少し前）。演習の印は日付の 8 桁です。
2. 5.2 と同じ命令で、一時の DB を作ります。所要時間を測るため、指定は本番と同じにし、次の 3 つだけを替えます。

   - `--target-db-instance-identifier <10-data の名前>-drill-<日付>`
   - `--deletion-protection` を `--no-deletion-protection` に替える
   - `--enable-cloudwatch-logs-exports error` を外す（log の置き場所を残さない）

   `available` までの時間を、15 章の表の 2 に書きます。5.3 の 1 の命令で設定を表示し、結果を記録します（`secret` の値は B34 の確認に使います）。
3. 10-data を、`EnableOperationsTask` を `true` にして更新し、続けて 30-app を、`EnableOperationsTask` を `true` にして更新します（app は変わらない
   ので、そのまま更新できます）。
4. 一時の DB の host 名を確かめます。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-drill-<日付> --query 'DBInstances[0].Endpoint.Address' --output text
   ```

5. 移行用の task で、一時の DB を確かめます。**演習の時だけ、接続先（`FLYWAY_URL`）を上書きします**（本番の DB に繋がないため。接続先は
   `--expect-host` と同じ host 名でなければ繋がりません）。

   ```bash
   URL=$(aws ecs describe-task-definition --task-definition <MigratorTaskDefinitionArn> \
     --query "taskDefinition.containerDefinitions[0].environment[?name=='FLYWAY_URL'].value | [0]" --output text)
   DRILL_URL=${URL/<DbHost>/<演習の DB の host 名>}
   echo "$DRILL_URL" | grep -F '<演習の DB の host 名>'          # 演習の DB の host 名に替わったこと（出なければ、やめる）
   OVERRIDES=$(jq -cn --arg url "$DRILL_URL" '{"containerOverrides":[{"name":"ses-migrator","environment":[{"name":"FLYWAY_URL","value":$url}],"command":["verify","--mode=upgrade","--expect-host=<演習の DB の host 名>","--expect-schema=ses_manager_db"]}]}')
   TASK=$(aws ecs run-task --cluster <ClusterName> --launch-type FARGATE --task-definition <MigratorTaskDefinitionArn> \
     --network-configuration '<MigratorNetworkConfiguration>' --overrides "$OVERRIDES" --query 'tasks[0].taskArn' --output text)
   ```

   5.1 の 2 と同じ形で、終了 code と証拠を確かめます（`server.timeZone` が `Asia/Tokyo`、`schema.latestVersion` が本番と同じ）。所要時間を
   15 章の表の 6 に書きます。
6. 点検の task で、一時の DB の参照と、本番の file を照合します（file は読むだけです）。5 と同じ形で、task definition を
   `<MigratorOpsTaskDefinitionArn>`、network を `<OpsNetworkConfiguration>` にし、`jq` の中の command を次に替えます。

   ```bash
   OVERRIDES=$(jq -cn --arg url "$DRILL_URL" '{"containerOverrides":[{"name":"ses-migrator","environment":[{"name":"FLYWAY_URL","value":$url}],"command":["uploads","verify","--uploads-root=/app/uploads","--expect-host=<演習の DB の host 名>","--expect-schema=ses_manager_db"]}]}')
   ```

   `URL` は、`<MigratorOpsTaskDefinitionArn>` の task definition から取り直します。証拠の `schema.uploads` の `missing` が、本番で戻した時に補う
   file の目安です（戻す時点より後に消えた file の数）。
7. （任意）file の backup を新しい file system へ戻す時間を測ります。7.1 の 1〜3 を行い、完了までの時間を 15 章の表の 7 に書いたら、
   一時の file system をすぐに消します（`aws efs delete-file-system`。mount target は作りません）。
8. 一時の DB を消します（演習の DB は、業務の DB の写しです。その日のうちに消します）。

   ```bash
   aws rds delete-db-instance --db-instance-identifier <10-data の名前>-drill-<日付> --skip-final-snapshot --delete-automated-backups
   ```

9. 30-app を、`EnableOperationsTask` を `false` に戻して更新し、その後で 10-data の `EnableOperationsTask` を `false` に戻します。
10. 残った物が無いことを確かめます（何も出なければ済み）。

    ```bash
    aws rds describe-db-instances --query "DBInstances[?contains(DBInstanceIdentifier, '-drill-')].DBInstanceIdentifier" --output text
    aws efs describe-file-systems --query "FileSystems[?FileSystemId!='<FileSystemId>'].[FileSystemId,CreationTime]" --output text
    ```

    2 つ目の命令は、15-hold-journal の file system など、他の file system も出します。7 で作った物が無いことだけを確かめます。

本番の account では、一時の DB で app を起動しません。1 つの 10-data に作れる 30-app は 1 つだけで（README の 1 章）、app の秘密の値と鍵、
file の置き場所は本番の物を共有するためです。app の起動を含む確かめは、演習 2 で行います。

### 16.2 演習 2（検証用の account。通しの演習）

README の付録A の環境（本番と同じ template・同じ版）で、4〜13 章を全て通します。

1. 準備: 画面から、案件などの data を入れ、file を数個受け取り、追加の機能を 1 つ以上開き、設定を 1 つ以上変えます（保全を使うなら、保全を
   1 件始めます）。15 分ほど置いて、file の backup が 1 つ以上あることを AWS Backup の画面で確かめます。
2. 戻す時点を記録し、その後に次を行います: data を 1 件登録して 1 件消す、受け取った file を 1 つ消す（定期の処理か画面で）、機能を 1 つ閉じる、
   設定を 1 つ変える、（使うなら）保全を 1 件始める、設定コードを 1 つ取り消す。
3. 4〜11 章を行い、各段の所要時間を 15 章の表に書きます。6.4 で `missing` が 1 件以上出て、7 章で 0 にできること、10 章で 2 の操作を log から
   全て見つけられることを確かめます。
4. もう一度 4〜6 章を行ってから、13 章の切り戻しを行い、元の instance に戻ることを確かめます（11 章の前に切り戻す練習）。
5. 12 章の片付けを行います（演習では 7 日を待たずに消してかまいません）。
6. README の付録B の B32〜B43 を確かめ、結果を記録します。違っていた点は、製品の提供元へ知らせます。

### 16.3 費用の注意

- 戻した instance・一時の DB は、通常の DB と同じく、動いている時間と容量の分だけ掛かります（2 つの AZ なら 2 台分）。
- 古い instance は、12 章で消すまで掛かります（止めても、容量の分は掛かります）。消した後も、残した自動 backup と最後の snapshot の分が掛かります。
- AWS Backup から戻すと、戻した量に応じた料金が掛かることがあります。一時の file system と端末も、消すまで掛かります。
- 演習 2 は、検証用の環境の全体の費用が掛かります。終わったら README の 10 章の順で消します。
- 金額は AWS の見積りの道具で確かめてください。

### 16.4 片付けの確認

演習の後に、次が残っていないことを確かめます。

- `<10-data の名前>-drill-<日付>`（演習 1）、`-db-old-`・`-db-ng-`・`-db-r` で始まる instance（演習 2）
- 一時の file system・mount target・security group・端末
- 10-data の `FileRestoreRoleArn`・`FileRestoreSecurityGroupId` が空、`EnableOperationsTask` が `false`
- 30-app の `EnableDatabaseAdminTask`・`EnableOperationsTask` が `false`

### 16.5 結果の記録の書式

```text
DB と file を戻す演習の記録
- 実施日 / 実施した人 / 確かめた人:
- 演習: 1（本番の account） / 2（検証用の account）
- 戻す時点（UTC / 日本時間）:
- DB の容量（GiB） / instance class / 2 つの AZ か:
- 各段の所要時間: 15 章の表のとおり（表を添える）
- verify の終了 code / server.timeZone / schema.latestVersion:
- uploads verify の schema.uploads（missing・old・recent・その他）:
- 補えなかった file の件数:
- 付録B の確かめた点と結果（B32〜B43）:
- 片付けの確認（16.4）:
- RTO 4 時間の判断（15.2）と、その理由:
- 手順書と違った所・直す所:
```
