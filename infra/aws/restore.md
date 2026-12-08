# DB と file を戻す（AWS）

業務の DB を過去の時点に戻す手順と、その演習の手順です。AWS に置いた環境（`infra/aws/README.md`。以下「README」）だけに使います。
DB の命令・終了 code・証拠の読み方は `ops/migrator/README.md`（以下「DB の手順書」）に従い、この手順書には、AWS の操作と、その順番だけを
書きます。製品を新しい版にする作業と、その失敗から前の版へ戻す手順は、同じ場所の `upgrade.md`（以下「版上げの手順書」）で、この手順書とは
別です。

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
- CloudShell は、操作の無い時間が続くと session が切れ、変数（`TASK`・`SG` など）が消えます（B50）。長い待ち（5.2・5.4・6.4・7.1）の間は、
  時々 CloudShell の画面を操作します。待ちの命令が切れた時は、同じ命令をもう一度実行すれば、続きから待てます。task を実行した時は、
  `echo "$TASK"` で出た ARN を 3.2 の表に控えます（切れた後は、`TASK=<控えた ARN>` と入れ直してから続けます）。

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
| 製品を新しい版にする作業（DB の更新。DB の手順書の 3.2）が、利用者を入れる前に失敗した | この手順ではない。版上げの手順書の 11 章に従う（DB の手順書の 6 章の案内も、その中で読む） |
| 製品を新しい版にした後、利用者を入れてから問題が見つかった | まず、製品の提供元の直した版で、もう一度版を上げる。それでも前の版へ戻すと決めた時は、版上げの手順書の 14.3 に書いた違いを読んでから、この手順で戻す |
| file だけが消えた（DB は正しい） | DB は戻さない。7 章の方法で、消えた file だけを補う |
| 保全の記録の DB の障害 | 業務の DB は戻さない（14 章） |
| 戻すと決めたが、元の instance が壊れていて名前を変えられない（状態が `storage-full`・`incompatible-` で始まる物、または消えている） | 戻す。5.4 の終わりの「1 つ目の名前の変更ができない時」に従う |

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
  - RDS: `rds:RestoreDBInstanceToPointInTime`・`rds:ModifyDBInstance`・`rds:RebootDBInstance`・`rds:StopDBInstance`・`rds:StartDBInstance`・
    `rds:DeleteDBInstance`・`rds:CreateDBSnapshot`・`rds:DeleteDBSnapshot`・`rds:AddTagsToResource`・`rds:DescribeDBInstances`・
    `rds:DescribeDBInstanceAutomatedBackups`・`rds:DescribeDBSnapshots`・`rds:DescribeEventSubscriptions`・
    `rds:AddSourceIdentifierToSubscription`・`rds:RemoveSourceIdentifierFromSubscription`
  - DB の設定の確かめ（5.6 の 5）: `cloudformation:DetectStackResourceDrift`・`cloudformation:DescribeStackResourceDrifts`
  - task の取り直し（5.1 の 2）: `ecs:ListTasks`
  - DB の管理者の password を RDS に管理させるため: `secretsmanager:CreateSecret`・`secretsmanager:TagResource`・`secretsmanager:RotateSecret`、
    10-data の鍵（`SecretsKeyArn`）への `kms:DescribeKey`・`kms:CreateGrant`・`kms:GenerateDataKey`・`kms:Decrypt`
  - log の照合と保存期間: `logs:StartQuery`・`logs:GetQueryResults`・`logs:FilterLogEvents`・`logs:DescribeLogGroups`・`logs:PutRetentionPolicy`
  - file を補う時（7 章）: `backup:StartRestoreJob`・`backup:DescribeRestoreJob`・`backup:ListRecoveryPointsByBackupVault`・
    `backup:StartBackupJob`、AWS Backup の role への `iam:PassRole`、`elasticfilesystem:CreateMountTarget`・`elasticfilesystem:DeleteMountTarget`・
    `elasticfilesystem:DescribeMountTargets`・`elasticfilesystem:DeleteFileSystem`・`elasticfilesystem:DescribeFileSystems`・
    `elasticfilesystem:DescribeBackupPolicy`・`elasticfilesystem:PutBackupPolicy`、`ec2:RunInstances`・`ec2:TerminateInstances`・
    `ec2:DescribeInstances`・`ec2:CreateSecurityGroup`・`ec2:DeleteSecurityGroup`・`ec2:DescribeSecurityGroups`・
    `ec2:AuthorizeSecurityGroupIngress`、補う端末の role（下）への `iam:PassRole`、Session Manager の接続（`ssm:StartSession`）
  - 足りない権限があれば、演習で分かります（README の付録B の B42）。
- file を補う端末（7 章）の用意。使う時だけ 10-data の parameter に書きます（平時は空のまま）。
  - IAM role（EC2 の instance profile にする）: Session Manager で接続できる権限（AWS の管理する policy `AmazonSSMManagedInstanceCore`）と、
    10-data の出力の `UploadsAccessPointId` の access point を通した、本番の file system（`FileSystemId`）への `elasticfilesystem:ClientMount`・
    `elasticfilesystem:ClientWrite`（条件 `elasticfilesystem:AccessPointArn` にその access point の ARN、`aws:SecureTransport` に `true`）。app・
    信頼文書や証明書の file を書く担当者とは別の role にします。本番の file system の file system policy は、他の role を拒むだけなので、
    この端末が uploads の access point の外を mount しないように止めるのは、この role の policy の条件です。次の形で付けます（`<FileSystemId>`・
    `<UploadsAccessPointId>` は 10-data の出力の値）。

    ```json
    {
      "Version": "2012-10-17",
      "Statement": [
        {
          "Effect": "Allow",
          "Action": ["elasticfilesystem:ClientMount", "elasticfilesystem:ClientWrite"],
          "Resource": "arn:aws:elasticfilesystem:<AWS の region>:<AWS の account ID>:file-system/<FileSystemId>",
          "Condition": {
            "StringEquals": {
              "elasticfilesystem:AccessPointArn": "arn:aws:elasticfilesystem:<AWS の region>:<AWS の account ID>:access-point/<UploadsAccessPointId>"
            },
            "Bool": { "aws:SecureTransport": "true" }
          }
        }
      ]
    }
    ```

    一時の file system（7.1 で backup から戻す写し）への権限は、この policy に書きません。一時の file system へは、7.2 で作る一時の
    security group で、この端末からだけ届くようにします（AWS Backup で戻した file system に file system policy が付くかは B49）。
  - security group: 入口の規則は無し。出口は、VPC の CIDR への 2049 番（EFS）と、`0.0.0.0/0` への 443 番（Session Manager と、EFS の mount の
    道具の入手。VPC の中に Session Manager の入口が無いので、NAT を通ります）。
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
| `<RDS の画面の host 名>` | RDS の画面で、人が確かめて書く（README の 3.6 の 4。`<DbHost>` と同じ値になる） | |
| `<PublicHostName>` | 30-app の parameter | |
| `LogRetentionDays`・`FileRestoreRoleArn`・`FileRestoreSecurityGroupId`（`<FileRestoreSecurityGroupId>`） | 10-data の parameter（後の 2 つは、3.1 で用意した role と security group。7 章の間だけ書く） | |
| `<AWS の region>`・`<AWS の account ID>` | CloudShell の画面の右上（3.1 の policy に書く） | |
| 元の instance の `DbiResourceId`・`server.serverUuid`・`server.hostname` | 5.1 の 1 と 2 | |
| `<古い instance の host 名>` | 6.6 の 1 の命令（名前を変えた後の `<10-data の名前>-db-old-<印>` の接続先） | |
| 移行用の task の ARN（`TASK`） | task を実行した時の `echo "$TASK"`（1 章） | |
| `<一時の file system の ID>`・一時の security group の ID・`<端末の instance ID>` | 7.1 の 3・7.2 の 2・7.2 の 3 | |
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
   - `ClientCidr` を作業する端末の address（/32）、`ClientCidr2`・`ClientCidr3` を空（利用者を入れない）。9 章・10 章の画面の操作を、別の人が
     別の端末で行う時（個人情報の管理者など）は、`ClientCidr2` にその端末の address（/32）を書く
   - 外部システムからの参照・受信の parameter（`EnablePartnerInbound`・`PartnerCidr`・`PartnerCidr2`・`PartnerCidr3`）は変えない。最初の起動で
     その機能も閉じ、閉じている間、app は外部システムからの要求を全て拒む。開き直すのは 11 章の 6
   - `EnableDatabaseAdminTask` が `false` であることを確かめる（5.6 の更新の前提）
4. app が止まっていることを確かめます（`0 0` と出る）。3 段目（`DesiredCount` を `1`）は、8 章で行います。

   ```bash
   aws ecs describe-services --cluster <ClusterName> --services <ServiceName> --query 'services[0].[desiredCount,runningCount]' --output text
   ```

## 5. DB を戻す

### 5.1 元の DB を記録する

1. 元の instance の値を記録します（`DbiResourceId`・容量・DB の管理者の secret・DB の版）。`DbiResourceId` は、名前を入れ替えた後も元の
   instance を見分けられる値で、古い instance を消した後に、残した自動 backup から戻す時にも要ります（12 章の 2）。15 章の表の下にも書きます。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db \
     --query 'DBInstances[0].[DBInstanceStatus,DbiResourceId,AllocatedStorage,MasterUserSecret.SecretArn,EngineVersion]' --output text
   ```

2. 元の DB に繋がるなら、移行用の task で `verify` を実行し、証拠の `server.serverUuid` と `server.hostname` を記録します（読むだけです。
   5.5 で、戻した DB に繋がったことを確かめるのに使います）。繋がらなければ空欄にします（5.5 の 2 か 3 で確かめます）。実行の形は README の
   3.6 の 4 と同じです。

   ```bash
   TASK=$(aws ecs run-task --cluster <ClusterName> --launch-type FARGATE --task-definition <MigratorTaskDefinitionArn> \
     --network-configuration '<MigratorNetworkConfiguration>' \
     --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["verify","--mode=upgrade","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]}]}' \
     --query 'tasks[0].taskArn' --output text)
   echo "$TASK"                    # 3.2 の表に控える（何も出なければ task は始まっていない。上の error を確かめる）
   # 止まるまで待つ（1 回の待ちは 10 分ほどで終わるので、止まるまで繰り返す。task は止めない）
   until aws ecs wait tasks-stopped --cluster <ClusterName> --tasks "$TASK"; do echo 'まだ動いています。待ち続けます（Ctrl+C でやめられます）'; done
   aws ecs describe-tasks --cluster <ClusterName> --tasks "$TASK" --query 'tasks[0].[stoppedReason,containers[0].exitCode,containers[0].reason]'
   # この task の証拠のまとめ（終了 code と、接続した DB）
   aws logs tail <MigratorLogGroupName> --log-stream-names "migrator/ses-migrator/${TASK##*/}" --since 3h --format short \
     | grep -F 'SES_MIGRATOR_RESULT' | sed 's/^.*SES_MIGRATOR_RESULT //' | jq '{exitCode, server, uploads: .schema.uploads}'
   ```

   以下、移行用の task は全て、この形で実行し、この形で確かめます（替えるのは `--task-definition`・`--network-configuration`・`command` だけ。
   `environment` は上書きしません）。CloudShell の session が切れた時は、`TASK=<控えた ARN>` と入れ直してから、待ちから続けます。控え忘れた
   時は、task の一覧（動いている間は `aws ecs list-tasks --cluster <ClusterName> --desired-status RUNNING`、止まった後は `--desired-status STOPPED`）
   から、`aws ecs describe-tasks --cluster <ClusterName> --tasks <上の一覧から選んだ ARN> --query 'tasks[0].[startedAt,overrides.containerOverrides[0].command]'`
   で、始めた時刻と命令が合う物を選びます。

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
- 作り終わるまで待ちます（時間は容量で変わります。B32）。`available` になったら次へ進みます。CloudShell の session が切れて待ちが止まった時は、
  同じ命令をもう一度実行します。

  ```bash
  until [ "$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-r<印> --query 'DBInstances[0].DBInstanceStatus' --output text)" = available ]; do sleep 60; done
  ```

### 5.3 戻した instance の設定を確かめ、そろえる

1. 設定を表示します。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-r<印> --query 'DBInstances[0].{pg:DBParameterGroups[0].DBParameterGroupName,apply:DBParameterGroups[0].ParameterApplyStatus,subnet:DBSubnetGroup.DBSubnetGroupName,sg:VpcSecurityGroups[].VpcSecurityGroupId,multiAz:MultiAZ,encrypted:StorageEncrypted,key:KmsKeyId,ca:CACertificateIdentifier,protect:DeletionProtection,logs:EnabledCloudwatchLogsExports,public:PubliclyAccessible,backup:BackupRetentionPeriod,secret:MasterUserSecret,storage:AllocatedStorage,maxStorage:MaxAllocatedStorage,type:StorageType,class:DBInstanceClass,version:EngineVersion,port:Endpoint.Port,minor:AutoMinorVersionUpgrade,copyTags:CopyTagsToSnapshot,window:PreferredBackupWindow,maint:PreferredMaintenanceWindow,pi:PerformanceInsightsEnabled,og:OptionGroupMemberships[0].OptionGroupName}'
   ```

   | 項目 | 期待 |
   |---|---|
   | `pg`・`apply` | `<DbParameterGroupName>`・`in-sync`（`pending-reboot` なら 3 で再起動する） |
   | `subnet`・`sg` | `<DbSubnetGroupName>`・`<DbSecurityGroupId>` だけ |
   | `multiAz` | `DbMultiAz` の値（15 章の選択肢で 1 つの AZ にした時だけ `false`） |
   | `encrypted`・`key` | `true`・元の instance と同じ鍵 |
   | `ca`・`protect`・`logs`・`public` | `rds-ca-rsa2048-g1`・`true`・`error`・`false` |
   | `maxStorage`・`type` | `DbMaxAllocatedStorageGiB` の値・`gp3` |
   | `class`・`version` | `DbInstanceClass` の値・5.1 の 1 の DB の版 |
   | `port`・`minor`・`copyTags` | `3306`・`false`・`true` |
   | `backup`・`window`・`maint`・`pi` | 下の 2 の後に `35`・`17:00-17:30`・`sat:18:00-sat:19:00`・`false` |
   | `og` | `default:mysql-8-4`（MySQL 8.4 用の既定の option group） |
   | `secret` | 下の 4 で決める |

   違う項目があれば、`modify-db-instance` で合わせます（指定を受け付けなかった時も同じ。B33。合わせる指定は 5.6 の 5 の表）。`version` が
   違う時と、`og` が既定と違う時は、自分では合わせず、ここで止めて製品の提供元へ知らせます（まだ何も入れ替えていません）。設定は 5.6 の 5 で、
   template の全ての項目と、もう一度比べます。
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

1 つ目の名前の変更（元の instance を `-db-old-<印>` にする）ができない時:

- 元の instance の状態が `storage-full` の時は、先に容量を増やし（`aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db
  --allocated-storage <今より大きい値> --apply-immediately`）、`available` に戻ってから名前を変えます。
- 状態が `incompatible-` で始まる時（`incompatible-parameters` など）は、名前を変えられないことがあります。戻した instance は `-db-r<印>` の
  まま残し、製品の提供元に相談します（元の instance を消して名前を空ける形は、元の instance の data を失うので、提供元と決めます）。
- 元の instance が消えている時は、1 つ目を飛ばし、2 つ目から行います。5.2 の命令は、`--source-db-instance-identifier` の代わりに
  `--source-dbi-resource-id <元の DbiResourceId>` を使い、残った自動 backup から戻します（値は
  `aws rds describe-db-instance-automated-backups --query 'DBInstanceAutomatedBackups[].[DBInstanceIdentifier,DbiResourceId,Status]' --output text`
  で分かります）。5.1 の値は空欄になり、5.5 は 3 の方法で確かめます。6.6 の 1 は `--compare-host` を外して実行します。

### 5.5 名前を入れ替えた後に、元の名前に繋がること

名前の入替えが DNS に反映されるまで、数分掛かることがあります（B35）。その間に確かめると、古い instance（`-db-old-<印>`）を確かめてしまいます。
6.2 の `verify` が戻した instance に繋がったことを、次のうち使える最初の方法で確かめます。

1. 5.1 の 2 の値がある時: 6.2 の証拠の `server.serverUuid` と `server.hostname` の **どちらかが** 5.1 の 2 の値と違えば、戻した instance です
   （B44）。両方が同じなら、まだ元の instance に繋がっています。10 分ほど置いて、もう一度実行します。
2. 5.1 の 2 の値が無い時（名前を変える前に、元の DB に繋がらなかった時）: 6.6 の 2 の `lost-records` を、6.2 の前に実行します。
   `--compare-host` は名前を変えた後の古い instance の接続先なので、DNS の反映に関わらず古い instance に繋がります。`--expect-host` の側も
   古い instance のままなら、同じ server なので、何も比べずに終了 code 3 で終わります（検査の「比べる instance が、戻した DB と別の server」が
   不合格）。その時は 10 分ほど置いて、もう一度実行します。終了 code 0 なら、戻した instance に繋がっています。
   終了 code 8 の時は、message で分けます。
   - message に `--compare-host` が出る: 古い instance に繋がらないので、3 の方法で確かめます。
   - message が「DB の利用者名か password が違うか、この接続元からの login が許されていません」で始まる: 戻す時点より後に移行用の利用者の
     password を替えていたため、戻した instance に拒まれています（古い instance は今の password を受け付けます）。6.2 へ進み、6.5 で直した
     後、6.2 を実行し直す前に、この確かめをもう一度実行します。
   - それ以外: 名前を入れ替えた直後で、戻した instance が、まだ接続を受け付けていないことがあります。数分置いて、もう一度実行します。続く時は、
     DB の手順書の 4 章に従います。
3. 古い instance に、どちらの名前でも繋がらない時（壊れている・消えている時）: 6.2 が繋がれば、繋がった先は戻した instance です。念のため、
   演習で測った B35 の時間に 10 分を足した時間を、5.4 の後に置いてから 6.2 を行います。

### 5.6 10-data を更新し、CloudFormation に読み直させる

1. 30-app の `EnableDatabaseAdminTask` が `false` であることを確かめます（`true` の間は、DB の管理者の secret の出力が 30-app に読まれていて、
   この更新が失敗します）。続けて、戻した instance に DB の管理者の secret が付き、その鍵が `<SecretsKeyArn>` であることを確かめ直します。
   secret が無い instance で更新すると、出力の `DbMasterSecretArn` が作れずに更新が失敗し、元に戻す処理も同じ理由で失敗することがあります。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].MasterUserSecret.[SecretArn,SecretStatus,KmsKeyId]' --output text
   ```

   3 つの値が出て、2 つ目が `active`、3 つ目が `<SecretsKeyArn>` と同じことを確かめます。何も出ない時は、5.3 の 4 に戻ります。
2. 10-data を、次のとおりに変えて、変更セットを見てから更新します（app は止まったままでかまいません）。
   - `DbRestoreMark` を `<印>`
   - `DbAllocatedStorageGiB` を、5.3 の 1 の `storage` の値（template の値より大きい時だけ。README の 7.2）
   - `EnableOperationsTask` を `true`（6 章の照合に使う）
3. 変更セットで、`Db` が「変更」に出て「置換」が False であることを確かめます。他に出てよいのは、次の物だけです。
   - `EnableOperationsTask` を `true` にした分の、点検の task の物と、`FileSystem` の「変更」（file system policy に点検の task の role が足される）
   - `AppDatabaseUrlSecret`（app の DB の接続先の秘密の値）の「変更」。DB の接続先を読み直すために出ることがあり、接続先の値は変わりません
     （README の 7.2 の例外と同じ）

   **「置換」が True の物がある時・他の秘密の値や鍵が出た時は中止します**（README の 7.2）。まだ元の instance へ戻せます（13 章の 3 から）。
4. 更新の後、出力の `DbMasterSecretArn` が、戻した instance の secret と同じことを確かめます（B37）。

   ```bash
   aws cloudformation describe-stacks --stack-name <10-data の名前> --query "Stacks[0].Outputs[?OutputKey=='DbMasterSecretArn'].OutputValue" --output text
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].MasterUserSecret.SecretArn' --output text
   ```

   違う時は、DB の管理者の task を使う作業（6.3 と 6.5）を行わずに進めます（app と 6.2・6.4 の確かめは、DB の管理者の secret を使いません）。
   製品の提供元へ知らせます。
5. 戻した instance の設定が template と同じかを、drift の検出で確かめます。5.2 で外した指定や 5.3 で合わせ忘れた設定は、CloudFormation の更新
   では直りません（CloudFormation は template の値どうしを比べ、変わっていない項目には触らないためです）。

   ```bash
   aws cloudformation detect-stack-resource-drift --stack-name <10-data の名前> --logical-resource-id Db \
     --query 'StackResourceDrift.[StackResourceDriftStatus,PropertyDifferences[].[PropertyPath,DifferenceType,ExpectedValue,ActualValue]]' --output text
   ```

   最初の行が `IN_SYNC` なら済みです。`MODIFIED` の時は、続く行（項目・差の種類・template の値・今の値）ごとに、下の表のとおり合わせてから、
   もう一度確かめます（どの項目を比べるかは B47）。合わせる命令は、どれも
   `aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db <指定> --apply-immediately` の形です。

   | 項目 | 合わせ方（`<指定>`） |
   |---|---|
   | `AutoMinorVersionUpgrade` | `--no-auto-minor-version-upgrade`（残すと、保守の時間帯に MySQL の版が自動で上がり、製品が確かめた版から外れる） |
   | `MaxAllocatedStorage` | `--max-allocated-storage <DbMaxAllocatedStorageGiB の値>`（無いと容量が自動で増えず、容量切れで止まる） |
   | `DBInstanceClass` | `--db-instance-class <DbInstanceClass の値>` |
   | `AllocatedStorage` | 今の値の方が大きい時は、`DbAllocatedStorageGiB` を今の値にして 10-data を更新する（README の 7.2）。小さい時は製品の提供元へ |
   | `StorageType` | `--storage-type gp3` |
   | `MultiAZ` | `--multi-az`（15.2 で 1 つの AZ で戻した時は、利用者を入れた後に行う） |
   | `PubliclyAccessible` | `--no-publicly-accessible` |
   | `Port` | `--db-port-number 3306` |
   | `VPCSecurityGroups` | `--vpc-security-group-ids <DbSecurityGroupId>` |
   | `DBParameterGroupName` | `--db-parameter-group-name <DbParameterGroupName>`。続けて 5.3 の 3 の再起動 |
   | `CACertificateIdentifier` | `--ca-certificate-identifier rds-ca-rsa2048-g1` |
   | `BackupRetentionPeriod`・`PreferredBackupWindow`・`PreferredMaintenanceWindow`・`EnablePerformanceInsights` | 5.3 の 2 の命令の指定 |
   | `CopyTagsToSnapshot` | `--copy-tags-to-snapshot` |
   | `DeletionProtection` | `--deletion-protection` |
   | `EnableCloudwatchLogsExports` | `--cloudwatch-logs-export-configuration '{"EnableLogTypes":["error"]}'`（`error` の他が出ている時は、それを `DisableLogTypes` に書く） |
   | `ManageMasterUserPassword`・`MasterUserSecret` | 5.3 の 4 と同じ（鍵が違う時は、製品の提供元へ） |
   | `Tags` | `ses-db-restore-mark` の値が `<印>` でなければ、2 からやり直す。他のタグの差は、`aws rds add-tags-to-resource` で 10-data の stack と同じタグを付ける（B46） |
   | `EngineVersion`・`Engine`・`MasterUsername`・`DBSubnetGroupName`・`StorageEncrypted`・`KmsKeyId`・`DBInstanceIdentifier` | 自分では変えない。13 章の 3 から元の instance へ戻し、製品の提供元へ知らせる |
   | `AllowMajorVersionUpgrade`・`DeleteAutomatedBackups` | instance に残る設定ではない（版を上げる時・消す時の指定）。差が出ても何もしない |

### 5.7 DB の event の通知を確かめる

30-app の DB の event の通知が、元の名前（`<10-data の名前>-db`）を指していることを確かめます（B38）。

```bash
aws rds describe-event-subscriptions --query 'EventSubscriptionsList[].[CustSubscriptionId,SnsTopicArn,join(`,`,SourceIdsList || `[]`)]' --output text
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
- 戻した instance に繋がったことを、5.5 の方法で確かめる（証拠の `server.serverUuid`・`server.hostname`）。新しい `server.serverUuid` は、
  保全の記録の DB の命令（14 章）で使うので、15 章の表の下に書きます。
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

点検の task（`<MigratorOpsTaskDefinitionArn>` と `<OpsNetworkConfiguration>`）で実行します（DB の手順書の 9.3。読むだけです）。本番の全ての
file を読むので、file が多いと時間が掛かります（待ちが切れた時は、5.1 の 2 の待ちを実行し直します）。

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

### 6.6 ID と番号の巻き戻りに備える（app を起動する前に必ず）

DB を戻すと、表ごとの ID の続き（次に振る番号）と、請求書・契約・見積・受注・お問い合わせの番号の続きも、戻す時点の値に戻ります。そのまま
app を起動すると、戻す時点より後に作られて失われた登録の ID と番号が、別の登録にもう一度振られます。この製品では、次の物が ID か番号で外と
結び付いているので、取り違えが起きます。

| 結び付いている物 | そのまま起動した時に起きること | 防ぎ方 |
|---|---|---|
| 保全（個人情報の保存期間と保全を使う時） | 保全の記録の DB は戻さないので（14 章）、戻す時点より後に始めた保全は、失われた ID を指したまま戻る。その ID が別の人に振られると、別の人の削除が止まり、入れ直した本人（新しい ID）は守られない | 1 の後は失われた ID が振られないので、別の人を指さない。本人の保全は、入れ直した後の新しい ID で始め直す（10.2 の 2） |
| 外部システムへの公開の ID（外部システムとの連携を使う時） | 公開の ID は内部の ID から作るので、失われた ID が別の登録に振られると、外部システムが持っている公開の ID で、別の登録の data が届く | 1 の後は同じ公開の ID が別の登録に付かない。外部システムが持つ、失われた登録の公開の ID は、無い物として扱ってもらう（11 章の 6） |
| 契約書の PDF（保存先 `contracts/<契約の ID>/`） | 戻す時点より後の契約の PDF は file system に残る。app は起動の度に、DB に登録の無い PDF を、directory の ID の契約の物として登録するので、その ID が別の契約に振られると、別の契約の書類として表示される | 1 の後は失われた ID が振られないので、どの契約にも付かない。入れ直した契約には、PDF を添付し直す（9 章の 7） |
| 請求書の番号（請求月ごとの通し番号） | 番号は、その月の最後の番号の次を振る（ID の続きとは別）。戻す時点より後に顧客へ送った番号が、別の顧客の請求書にもう一度振られる | 1 では防げない。2 の一覧で番号を確かめ、同じ顧客に同じ番号で作り直すか、番号を明示的に取り消す（9 章の 6） |
| 契約・見積・受注・お問い合わせの番号（月ごとの通し番号。契約は開始月、他は作った日の月） | 請求書の番号と同じく、その月の最後の番号の次を振る。戻す時点より後に相手へ出した番号（契約書・見積書・注文請書の PDF、顧客の portal のお問い合わせ）が、別の物にもう一度振られる。契約の番号は、11 章の 3 の後、定期の処理が毎日作る自動更新の草案にも振られる | 1 では防げない。2 の一覧で番号を確かめ、11 章の 3 の前に、相手ごとに同じ番号で作り直すか、番号を飛ばすか、相手に知らせる（9 章の 8） |

1 と 2 は、6.2〜6.5 が済んだ後、8 章（app を起動する）の **前** に行います。app が一度起動した後に 1 を行っても、起動の間に振られた ID は
戻せません。

1. ID の続きを進めます（DB の手順書の 11.1）。古い instance の状態と接続先を確かめ（`available` でなければ、`aws rds start-db-instance` で起動して
   待ちます）、移行用の task で実行します（5.1 の 2 と同じ形）。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-old-<印> --query 'DBInstances[0].[DBInstanceStatus,Endpoint.Address]' --output text
   ```

   ```json
   "command":["restore","advance-ids","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--compare-host=<古い instance の host 名>"]
   ```

   - 終了 code 0: 証拠の事後の確認の行（`phase` が `after`）に、表ごとの「前 → 後」が出ます。まとめの `schema.changes`（進めた表の数）と
     `schema.lastOperationAt`（戻した DB の、最後の操作の記録の時刻。日本時間）を、15 章の表の下に書きます。`lastOperationAt` が戻す時点より
     1 分以上後なら、違う時点の DB です（記録の時刻は app の server の時計なので、DB の時計との小さなずれは許します）。8 章へ進まず、5.2 の
     `--restore-time` を確かめます。
   - 終了 code 8 で、message に `--compare-host` が出る時: 古い instance に繋がりません。止まっていれば起動してから実行し直します。壊れていて
     繋がらない時（B45 で繋がらないと分かった時を含む）は、`--compare-host` を外して実行します（余裕の 1 億だけで進めます。DB の手順書の 11.1）。
   - 終了 code 3: 証拠の不合格の行の直し方（`fix`）に従います。「app の全ての instance が止まっている」が不合格なら、4 章の 4 の命令で app が
     止まっていることを確かめ、5 分置いてから実行し直します。「比べる instance が、戻した DB と別の server」が不合格なら、6.2〜6.4 も古い
     instance を確かめていた恐れがあります（6.4 の `missing` は、7 章で補う file を決めます）。DNS の反映を待ち（5.5）、6.2〜6.4 をやり直して
     から、実行し直します。
   - 終了 code 6（途中で止まった）: 同じ命令を、そのまま実行し直します（進め終えた表は変えません）。
   - それ以外は、DB の手順書の 4 章に従います。app を起動する前なら、何度実行しても同じ結果になるので、迷った時は実行し直してかまいません。

2. 失われた登録の一覧を作ります（DB の手順書の 11.2。どちらの DB も読むだけです）。1 と同じ形で、command を次に替えます。

   ```json
   "command":["restore","lost-records","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--compare-host=<古い instance の host 名>"]
   ```

   一覧は、検査の行（`group` が「戻す時点より後の登録」）に出ます。CloudShell で file にし、9 章・10 章の担当者に渡します（ID・番号・状態・
   時刻だけで、氏名などは含みません）。

   ```bash
   aws logs tail <MigratorLogGroupName> --log-stream-names "migrator/ses-migrator/${TASK##*/}" --since 3h --format short \
     | grep -F 'SES_MIGRATOR_CHECK' | sed 's/^.*SES_MIGRATOR_CHECK //' \
     | jq -r 'select(.group == "戻す時点より後の登録") | "\(.title)\t\(.observed)"' > lost-records.txt
   cat lost-records.txt
   ```

   - 「要員（…）」などの行は、表ごとの件数と作成の時刻の範囲、「要員の ID」などの行は、失われた ID の範囲です。
   - 「請求書の番号 2026-12（送付済）」などの行は、請求月と、古い instance での状態ごとの番号です。「請求書の番号 2026-12（戻した DB の最後の
     番号）」の行は、app がその月に次に振る番号の 1 つ前の番号です。
   - 「契約の番号」「見積の番号」「受注の番号」の行も同じ形です（月は番号の中の年月。削除した物は「・削除」）。「お問い合わせの番号 2026-12」の
     行は、月だけでまとめます（状態は出しません）。
   - 終了 code 7 は、1 つの表が 10 万件を越えた時です（戻す時点が大きく違うか、古い instance ではない DB と比べています）。`--compare-host` を
     確かめます。検査の「お問い合わせの番号を振る tenant が 1 つ」が不合格の時も終了 code 7 です（お問い合わせの番号は、tenant ごとに振られる
     ので数えません。他の行は出ています）。証拠の行を製品の提供元へ送ります。
   - 古い instance に繋がらない時は、この一覧は作れません。9 章の 3 の操作の一覧（作成の操作 `method=POST`）と、社内の記録から作ります。

   1 と 2 が済めば、古い instance は 13 章（切り戻し）の時だけ要ります。11 章を終えたら、止めてかまいません（12 章の 1）。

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
4. 一時の file system の自動 backup が無効なことを確かめます（有効だと、AWS Backup の自動の置き場所に業務の file の写しが作られ、7.4 で
   file system を消しても残ります。B49）。

   ```bash
   aws efs describe-backup-policy --file-system-id <一時の file system の ID> --query 'BackupPolicy.Status' --output text
   ```

   `ENABLED` か `ENABLING` と出たら、無効にします（`PolicyNotFound` の error が出た時は、無効です）。

   ```bash
   aws efs put-backup-policy --file-system-id <一時の file system の ID> --backup-policy Status=DISABLED
   ```

### 7.2 補う端末を用意する

1. 10-data を、`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` に 3.1 で用意した role と security group を書いて更新します（app には
   関わりません）。この端末だけが、本番の file system に届くようになります。変更セットに出るのは、`FileSystem` の「変更」（file system policy
   に端末の role が足される）と、`FileSystemFromFileRestoreWorker` の「追加」（端末からの 2049 番の入口）だけです。他の物が出たら中止します。
2. 一時の file system に、一時の security group と mount target を作ります（本番の file system には作りません）。

   ```bash
   SG=$(aws ec2 create-security-group --group-name <10-data の名前>-restore-<印> --description "Temporary access to the restored copy of the files" \
     --vpc-id <VpcId> --query GroupId --output text)
   echo "$SG"                      # 3.2 の表に控える（7.4 では名前で引き直す）
   aws ec2 authorize-security-group-ingress --group-id "$SG" --protocol tcp --port 2049 --source-group <FileRestoreSecurityGroupId>
   aws efs create-mount-target --file-system-id <一時の file system の ID> --subnet-id <AppSubnetA> --security-groups "$SG"
   ```

3. EC2 の画面で、端末を 1 台作ります。Amazon Linux 2023、subnet は `AppSubnetA`、公開の address は無し、security group は
   `FileRestoreSecurityGroupId`、IAM の instance profile は 3.1 の role。端末の instance ID を 3.2 の表に控え、Session Manager で接続します。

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
     | jq -r '.observed' | tr ' ' '\n' | sed '/^$/d' | grep -vF '（略）' | sort -u > missing.txt
   wc -l missing.txt
   ```

   `wc -l` の行数を、証拠の `schema.uploads` の `missing` の件数と比べます。少ない時は、一覧が件数の上限（100 件）か、検査の行の長さの上限で
   切られています（契約書の PDF のように長い名前で起きます）。長さで切られた最後の名前は、`（略）` と一緒に除いてあるので、3・4 の後の照合で
   もう一度出ます。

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
# mount target は少し後に消える。何も出なくなるまで待つ
until [ -z "$(aws efs describe-mount-targets --file-system-id <一時の file system の ID> --query 'MountTargets[].MountTargetId' --output text)" ]; do sleep 15; done
aws efs delete-file-system --file-system-id <一時の file system の ID>
# 一時の security group は名前で引く（7.2 の変数は、session が切れると消えるため）
SG=$(aws ec2 describe-security-groups --filters Name=group-name,Values=<10-data の名前>-restore-<印> --query 'SecurityGroups[0].GroupId' --output text)
echo "$SG"                                       # 7.2 で控えた ID と同じこと
aws ec2 delete-security-group --group-id "$SG"
```

`delete-security-group` が `DependencyViolation` で拒まれた時は、mount target の network の接続が、まだ外れていません。数分置いて、最後の命令を
実行し直します。

10-data を、`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` を空に戻して更新します（11 章の 7 でも確かめます）。

## 8. app を起動する（定期の処理は止めたまま）

**6.6 の 1（ID の続きを進める）が終了 code 0 で終わってから行います。** app が一度起動すると、その間に振られた ID は戻せません。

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
   作成の操作（`method=POST`）は、6.6 の 2 の一覧と照らします。入れ直した登録は、前と別の ID になります（6.6 の 1 の後なので、前の ID は
   振られません）。入れ直しは、11 章で利用者を入れた後に、業務の担当者が行ってもかまいません（6 と 8 で番号を扱う物を除きます）。
   保全の対象の人は 10.2 の 2、請求書は 6、契約書の PDF は 7、契約・見積・受注・お問い合わせの番号は 8 のとおりに扱います。
   給与明細の操作（`/api/payroll`）は、この一覧に出ません。給与の担当者の記録で確かめます。
4. 利用者の口座の操作（`uri=/api/users/` で始まる行）を確かめます。戻す時点より後に取り消した設定コード（`/security/activation` の DELETE）は、
   戻した DB では、まだ使えるように戻っています。同じ操作を、管理者の画面でもう一度行います。戻す時点より後に作った口座・変えた権限・登録した
   認証アプリ・変えた password も、戻す時点の状態に戻っています。
5. 外部への送信: 戻す時点より後に送った物は、戻した DB では未送信に戻っていることがあり、定期の処理を戻す（11 章の 3）か、機能を開き直すと、
   もう一度送られます。11 章の前に、送信の種類ごとに次のとおり扱います。

   | 送信 | もう一度出る時 | 扱い |
   |---|---|---|
   | 通知の外への転送（社内の chat。管理者の画面で転送先を設定している時） | 11 章の 3 の後、すぐ | 社内の chat の利用者に、同じ通知が再び届くことがあると、事前に知らせる |
   | mail（請求書の送付・提案の mail など） | 自動では出ない（利用者が送る操作をした時だけ） | 3 の一覧の送付の操作と、送った側の記録（送信済みの mail）を照らし、戻した DB で未送付に戻った物を、もう一度送らない（請求書は 6 と合わせる） |
   | 定期の管理の報告（使う時） | 10.1 で開き直し、11 章の 3 の後の、次の予定の時刻 | 戻す時点より後に配った報告が、もう一度作られて配られることがある。受け取る人に、事前に知らせる |
   | 外部システムへの送信（使う時） | 11 章の 6 で開き直した後（同じ event の ID のまま送り直す） | 11 章の 6 で、外部システムの担当者に知らせてから開く |
   | freee（使う時） | 11 章の 3 の後、すぐ | 会計・支払連携の画面の未送信の一覧と freee の側の取引を照らし、freee に既にある物の送信を取り消す |
6. 請求書の番号（6.6 の 2 の一覧に「請求書の番号」の行がある時）: 戻す時点より後に作った請求書は番号ごと失われ、その月の次の請求書には、
   失われた番号がもう一度振られます。番号は手で決められないので、経理の担当者が、請求月ごとに次のとおり扱います。**この扱いを終える
   （作り直しと取消を済ませる）まで、その月の請求書を作りません。扱いは、11 章の 3 で利用者を入れる前に終えます。**
   - 「（未送付）」の番号: 顧客に渡っていなければ、そのまま作り直してかまいません（同じ番号がもう一度振られます）。PDF を顧客に渡していた
     時は、「（送付済）」と同じに扱います。
   - 「（送付済）」の番号（「（入金済）」「（一部入金）」など、未送付でない物も同じ）: 同じ顧客の同じ内容の請求書に、同じ番号を振り直します。実績と検収を入れ直してから、送った時と同じ順に、同じ顧客・
     同じ請求月で作り直します（順は、一覧の番号の小さい順です。中身は、3 の一覧の `uri=/api/invoices/generate` の行と、送った PDF で確かめ
     ます）。作った請求書の番号・顧客・金額が、送った PDF と同じことを確かめます。
   - 同じ顧客に同じ番号で作り直せない時（実績が変わった、その顧客には請求しない、など）: その番号を明示的に取り消します。その番号が振られる
     請求書を作り（別の顧客の物になります）、すぐに「取消」を申請して承認します。取消は、承認されてから行われます。取り消した番号は使われた
     まま残り、次の請求書には次の番号が振られます（取り消した請求書の実績は、もう一度請求できます）。番号を送った顧客には、その番号の請求書を
     取り消したことを知らせ、要るなら新しい番号の請求書を送ります。その月に作れる請求書が無い時（検収の済んだ実績が無い時）は、その月の
     請求書を作る前に、製品の提供元へ問い合わせます。
     - 請求月の締めを済ませてある時は、その月の請求書は作ることも取り消すこともできません。月次の締めの画面で締めを解除し（承認が要ります）、
       番号を扱い終えてから締め直します。
     - 外部システムとの連携を使う時は、番号を飛ばすためだけに作った請求書の、作成と取消の event も、11 章の 6 で外部システムへ届きます。
       作った請求書の番号と時刻を控え、11 章の 6 の知らせに含めます。
   - 「・取消」の付いた番号（戻す時点より後に取り消した物）: 未送付でなかった物（「（送付済・取消）」など）は、「（送付済）」と同じに扱います。
     「（未送付・取消）」は、そのまま作り直してかまいません。
   - 番号は、一覧の「（戻した DB の最後の番号）」の次から振られます。1 件作るごとに、振られた番号が決めたとおりかを確かめます。
7. 契約書の PDF: 戻す時点より後に作った契約に添付した PDF は、file system に残りますが、6.6 の 1 の後は、どの契約にも付きません（6.4 の
   `old`・`recent` のうち、`contracts/` で始まる名前の物）。契約を入れ直した時は、手元の PDF（署名を済ませた物）を添付し直します。手元に
   無い時は、file system の `contracts/<6.6 の 2 の一覧の契約の ID>/` の下に残っているので、取り出し方を製品の提供元へ問い合わせます。
8. 契約・見積・受注・お問い合わせの番号（6.6 の 2 の一覧に「契約の番号」「見積の番号」「受注の番号」「お問い合わせの番号」の行がある時）:
   請求書の番号と同じく、番号は手で決められず、その月の最後の番号の次が振られるので、失われた番号は、同じ月の次の登録にもう一度振られます。
   月は、契約は契約の開始月、見積・受注・お問い合わせは作った日の月です（月が替わっていれば、見積・受注・お問い合わせの前の月の番号は、もう
   振られません。相手に知らせるだけです）。相手（顧客・取引先）に渡っていない番号（書類を出していない契約・見積・受注）は、そのままで
   かまいません。渡った番号は、担当者が番号ごとに次のどれかで扱います。
   - **扱いは、11 章の 3 で利用者を入れる前に終えます（作り直しと飛ばしを済ませます）。** 11 章の 3 の後は、利用者の登録に番号が振られ
     始めます。契約の番号は、定期の処理が毎日 7:30 に作る自動更新の草案にも、人の操作無しに振られます（失われた自動更新の草案は、元の契約の
     終了日が近ければ、この処理がもう一度作ります）。
   - 順: 作り直しと飛ばし（下の 2 つ）は、月ごとに、一覧の番号の小さい順に 1 件ずつ行い、その月の他の物より先に済ませます（同じ月の番号は、
     作った順に振られるため）。
   - 同じ番号で作り直す: 渡した書類と同じ相手・同じ内容の物を作ります。中身は、3 の一覧と、相手に渡した書類から取ります（契約・見積・受注は、
     提案・商機・見積・受注からの草案や自動更新でも作られるので、3 の一覧に作成の行が無い物もあります）。顧客が portal から登録したお問い
     合わせは、3 の一覧にも出ないので、中身を顧客に確かめ、担当者が代わりに登録します。作った物の番号が、渡した番号と同じことを確かめます。
   - 番号を飛ばす（作り直さない番号の後に、作り直す番号がある時など）: その番号が振られる物（契約は、その月を開始月にした契約）を作り、
     すぐに削除します。削除した物の番号は使われたまま残り、次の物には次の番号が振られます（作ったばかりの契約・見積・受注は削除できます）。
     お問い合わせは削除できないので、飛ばせません。外部システムとの連携を使う時は、作った契約の event が 11 章の 6 で外部システムへ届くので
     （削除は届きません）、作った契約の番号と時刻を控え、11 章の 6 の知らせに含めます。
   - 相手に知らせる: 作り直さない番号は、相手に、その番号の書類（お問い合わせは、その問い合わせ）が失われたことと、要るなら新しい番号で出し
     直すことを知らせます。飛ばしていない番号は、別の物にもう一度振られることも知らせます。お問い合わせは、顧客の portal から消えています。
   - 番号は、一覧の「（戻した DB の最後の番号）」の次から振られます。1 件作るごとに、振られた番号が決めたとおりかを確かめます。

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
7. 業務に要る機能を、1 つずつ開き直します（(a) の機能は、原因の解消を確かめてから）。**外部システムとの連携（外部システムからの参照・受信と、
   外部システムへの送信）は、ここでは開きません。** 11 章の 6 で、外部システムの担当者に知らせてから開きます（ここで開くと、切り戻しが
   できる間に、外部システムからの書き込みが戻した DB に入り、切り戻すと失われるためです）。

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
   対象は、ID ではなく本人（社内の記録の氏名など）で確かめます。保全の対象の人が、戻す時点より後に登録した人（6.6 の 2 の一覧の ID の人）なら、
   戻した DB にはいません。9 章で入れ直した後（入れ直しを 11 章の後に行う時は、その後すぐ）の **新しい ID** で、保全を始め直します。古い ID の
   保全は、6.6 の 1 の後は誰も指さないので害はありません。11 章の後に、二人の確認で解除します。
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
   保持期間は、file の backup と同じ 35 日にします（個人情報を含む写しを、期限なく残さないため）。
2. 戻した DB の「最新の復元可能時刻」が、今から 10 分以内であることを確かめます（戻した instance の自動 backup が始まっていること。README の
   3.8 の 3 と同じ）。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].LatestRestorableTime' --output text
   ```

3. 9 章の 6 と 8 の番号の扱い（作り直し・取消・飛ばし）を終えてから行います（この後は、利用者の登録と定期の処理が番号を振り始めます）。
   30-app を、README の 7.1 の 3 段で更新します。2 段目で、
   `SchedulerEnabled` と `ClientCidr`・`ClientCidr2`・`ClientCidr3` を、3.2 の表に控えた元の値に戻します。3 段目が終わった時刻を、15 章の表の
   「利用者を入れた時刻」に書きます。
4. 30 分ほど後に、app の log で、保全の読み直しが済んだことを確かめます（保全を使う時）。次の語が続けて出ていなければ、済んでいます。

   ```bash
   aws logs tail <AppLogGroupName> --since 30m --format short | grep -F '[privacy-hold]'
   ```

   `[privacy-hold] 判断を保留します（gateはUNAVAILABLEのまま）` か `[privacy-hold] reconcilerの実行に失敗しました` が続く時は、削除が止まった
   ままです（安全の側）。保全の記録の DB の状態を確かめ、直らなければ製品の提供元へ問い合わせます。
5. 10.3 の 4 で残した削除をやり直します。10.2 の 2 で重なった保全と、古い ID の保全は、要らない方を二人の確認で解除します。
6. 外部システムとの連携を使う時は、外部システムの担当者に次を知らせてから、画面「機能の開放」で、外部システムからの参照・受信と、外部
   システムへの送信を開き直し、README の 7.6 のとおり起動し直します（確認の画面の接続の内容を確かめます）。
   - 戻す時点（日本時間）から 4 章で止めた時刻までに、外部システムが受け取った公開の ID と data は、こちらでは失われた。その公開の ID は、
     無い物として扱い、要る data は取り直してほしい（入れ直した登録には、新しい公開の ID が付く）。
   - その間に外部システムから送られた data は、こちらに無い。もう一度送ってほしい。
   - その間にこちらから送った event が、同じ event の ID で再び届く。受け手が同じ event の ID を 2 度処理する時は、開く前に、受け手の側で
     止めてもらう。
   - 番号を飛ばすためだけに作った請求書・契約（9 章の 6 と 8 で控えた番号と時刻）の event も届く。その登録は、無い物として扱ってほしい。
7. 30-app を、`EnableDatabaseAdminTask` と `EnableOperationsTask` を `false` に戻して更新し、その後で 10-data の `EnableOperationsTask` を `false`
   に戻します（README の 3.6 の 9）。10-data の `FileRestoreRoleArn` と `FileRestoreSecurityGroupId` が空であることも確かめます（7.4 の最後。
   空でない間は、補う端末の role が本番の file system に書けます）。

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

   残した自動 backup から戻す時は、名前では引けないので、5.1 の 1 で控えた `DbiResourceId` を使います（5.2 の命令の
   `--source-db-instance-identifier` の代わりに `--source-dbi-resource-id <元の DbiResourceId>`）。最後の snapshot は業務の data の写しなので、
   自動 backup と同じ 35 日を過ぎたら消します。11 章の 1 のオンデマンドの file の backup は、保持期間を過ぎると AWS Backup が消します。

   ```bash
   aws rds delete-db-snapshot --db-snapshot-identifier <10-data の名前>-db-old-<印>-final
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
6. 6.2 の `verify` を実行し、`server.serverUuid` と `server.hostname` が 5.1 の 2 の値（元の instance）と同じことを確かめます（5.1 の 2 が空欄
   の時は、6.2 で書いた戻した instance の値と違うこと）。6.6 の 1 で進めた ID の続きは、戻した instance だけの変更で、元の instance は変わって
   いません。
7. 30-app を README の 7.1 の 3 段で更新し、2 段目で `SchedulerEnabled`・`FeatureEnablementAllowed`・`ClientCidr`・`ClientCidr2`・`ClientCidr3`
   を 3.2 の表の元の値に戻し、`EnableDatabaseAdminTask`・`EnableOperationsTask` を `false` に戻します。その後で、10-data の
   `EnableOperationsTask` を `false` に戻します（逆の順では、30-app が 10-data の出力を読んだままなので、10-data の更新が失敗します）。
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
   これは業務の DB を戻す作業とは別です。AWS での戻し方（snapshot から作り、名前を入れ替え、15-hold-journal の `DbRestoreMark` で読み直させる）は、
   版上げの手順書の 13 章です。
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

次の値も、表の下に書きます: 戻す時点（UTC・日本時間）・`<印>`・5.1 の 1 の `DbiResourceId`・5.1 の 2 と 6.2 の `server.serverUuid` と
`server.hostname`・6.4 の `schema.uploads`・6.6 の 1 の `schema.changes` と `schema.lastOperationAt`・6.6 の 2 の `schema.lostRecords`・補えなかった
file の件数。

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

| 演習 | 場所 | 確かめること | 業務への影響 |
|---|---|---|---|
| 1 | 本番の account | 本番と同じ量の DB と file を戻す時間、戻した DB の中身（`verify`）、ID の続きを進める命令、file の照合の件数 | 無し（一時の DB と file system を作って消し、点検の task を一時的に作る。本番の DB と file は変えないが、6 で本番の全ての file を読む） |
| 2 | 検証用の account | 4〜13 章の全ての段と、README の付録B の B32〜B50 | 無し |

### 16.1 演習 1（本番の account。本番を止めない）

本番の app・DB・file は変えません。変えるのは、一時の DB を作って消すことと、点検の task を一時的に作ることだけです。

1. 戻す時点を決めます（`LatestRestorableTime` か、その少し前）。演習の印は日付の 8 桁です。
2. 5.2 と同じ命令で、一時の DB を作ります。所要時間を測るため、指定は本番と同じにし、次の 3 つだけを替えます。

   - `--target-db-instance-identifier <10-data の名前>-drill-<日付>`
   - `--deletion-protection` を `--no-deletion-protection` に替える
   - `--enable-cloudwatch-logs-exports error` を外す（log の置き場所を残さない）

   `available` までの時間を、15 章の表の 2 に書きます。5.3 の 1 の命令で設定を表示し、結果を記録します（`secret` の値は B34 の確認に使います）。
   続けて、5.3 の 2 と 4 を一時の DB に行い（命令の `<10-data の名前>-db-r<印>` を `<10-data の名前>-drill-<日付>` に替える）、`available` に
   戻るまでの時間を 15 章の表の 3 に書きます（4 で作られる secret は、一時の DB を消すと一緒に消えます。B34）。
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

   続けて、同じ形で `jq` の中の command を次の 2 つに替えて 1 つずつ実行し、6.6 の 1 と 2 を一時の DB で練習します。一時の DB の ID の続きを
   進め、本番の DB は読むだけです（`<DbHost>` を古い instance の代わりにします）。`lost-records` の一覧は、戻す時点より後に本番で作られた
   登録です。演習の記録には件数（`schema.lostRecords`）だけを書き、一覧は残しません。

   ```text
   "command":["restore","advance-ids","--expect-host=<演習の DB の host 名>","--expect-schema=ses_manager_db","--compare-host=<DbHost>"]
   "command":["restore","lost-records","--expect-host=<演習の DB の host 名>","--expect-schema=ses_manager_db","--compare-host=<DbHost>"]
   ```
6. 点検の task で、一時の DB の参照と、本番の file を照合します（file は読むだけです。本番の全ての file を読むので、利用の少ない時間に
   行います）。5 と同じ形で、task definition を
   `<MigratorOpsTaskDefinitionArn>`、network を `<OpsNetworkConfiguration>` にし、`jq` の中の command を次に替えます。

   ```bash
   OVERRIDES=$(jq -cn --arg url "$DRILL_URL" '{"containerOverrides":[{"name":"ses-migrator","environment":[{"name":"FLYWAY_URL","value":$url}],"command":["uploads","verify","--uploads-root=/app/uploads","--expect-host=<演習の DB の host 名>","--expect-schema=ses_manager_db"]}]}')
   ```

   `URL` は、`<MigratorOpsTaskDefinitionArn>` の task definition から取り直します。証拠の `schema.uploads` の `missing` が、本番で戻した時に補う
   file の目安です（戻す時点より後に消えた file の数）。
7. file の backup を新しい file system へ戻す時間を測ります（容量に比例し、最も読めない段なので、必ず行います）。7.1 の 1〜4 を行い、
   完了までの時間を 15 章の表の 7 に書いたら、一時の file system をすぐに消します（`aws efs delete-file-system`。mount target は作りません）。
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
   設定を 1 つ変える、（使うなら）保全を 1 件始める、設定コードを 1 つ取り消す、請求書と見積を 1 件ずつ作る。
3. 4〜11 章を行い、各段の所要時間を 15 章の表に書きます。6.4 で `missing` が 1 件以上出て、7 章で 0 にできること、6.6 の 2 の一覧に 2 で登録した
   data と請求書・見積の番号が出て、6.6 の 1 の後に登録した data の ID が、一覧の ID と重ならないこと、9 章の 6 で請求書の番号を取り消して飛ばせる
   こと（取消の承認を含む）、9 章の 8 で見積を同じ番号で作り直せること、10 章で 2 の操作を log から全て見つけられることを確かめます。
4. もう一度 4〜6 章を行ってから、13 章の切り戻しを行い、元の instance に戻ることを確かめます（11 章の前に切り戻す練習）。
5. 12 章の片付けを行います（演習では 7 日を待たずに消してかまいません）。
6. README の付録B の B32〜B50 を確かめ、結果を記録します。違っていた点は、製品の提供元へ知らせます。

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
- ID の続きを進める命令の終了 code / schema.changes / 失われた登録の件数（schema.lostRecords）:
- 付録B の確かめた点と結果（B32〜B50）:
- 片付けの確認（16.4）:
- RTO 4 時間の判断（15.2）と、その理由:
- 手順書と違った所・直す所:
```
