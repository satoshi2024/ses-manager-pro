# 製品を新しい版にする（AWS）

製品を新しい版にする手順と、失敗した時に前の版へ戻す手順、その演習の手順です。AWS に置いた環境（`infra/aws/README.md`。以下「README」）
だけに使います。DB の命令・終了 code・証拠の読み方は `ops/migrator/README.md`（以下「DB の手順書」）に、納品物の確かめ方と image の写し方は
納品物の一式の `README.md`（以下「納品の一式の手順書」）に従い、この手順書には、AWS の操作と、その順番だけを書きます。業務を始めた後に
DB と file を過去の時点へ戻す手順は、同じ場所の `restore.md`（以下「戻す手順書」）で、この手順書とは別です。

**本番で初めて行わないでください。** 新しい版を受け取ったら、本番の前に 16 章の演習を行い、各段の所要時間を 15 章の表に記録します。

## 目次

1. 版上げの形と、この手順書の書き方
2. 戻せる変更と戻せない変更
3. 準備（平時に済ませる物と、作業の前に控える値）
4. 新しい納品物を確かめ、image を写す
5. 止める・定期の処理を止めたままにする
6. 版上げの前の記録
7. stack と DB を新しい版にする
8. app を起動する（作業の端末だけ・定期の処理は止めたまま）
9. 業務の確かめ
10. 利用者を入れる（ここから先は前の版へ戻れない）
11. 失敗から前の版へ戻す
12. 片付け
13. 保全の記録の DB
14. 外部への送信と、ID の巻き戻り
15. 所要時間の記録
16. 演習

## 1. 版上げの形と、この手順書の書き方

版上げで変わる物は、3 つの image（app・移行用・ClamAV）、template と stack policy、DB の表です。この製品では、次の形で版を上げます。

1. 新しい image を 20-registry の置き場所へ写します（4 章）。置き場所は上書きできない設定で、消す規則も無いので、旧い版の image も残ります。
2. app を止め、定期の処理を止め、作業する端末の他から開けない設定にします（5 章）。その後で、旧い template・parameter・image の digest を
   記録し、DB の snapshot と file の backup を取ります（6 章）。
3. stack を新しい template と digest で更新し、新しい移行用の image で DB を更新します（7 章）。
4. 新しい版の app を、作業する端末だけから開ける設定で、定期の処理を止めたまま起動し、業務を確かめます（8 章・9 章）。
5. 利用者を入れます（10 章）。**ここから先は、前の版へ戻せません**（利用者の入力が失われるため）。

利用者を入れる前に失敗した時は、次の形で前の版へ戻します（11 章）。

- 6 章の snapshot から、新しい instance を仮の名前（`<10-data の名前>-db-r<印>`）で作り、戻す手順書と同じ形で名前を入れ替えます。更新した
  instance は `<10-data の名前>-db-ng-<印>` に名前を変えて残し、作った instance を元の名前 `<10-data の名前>-db` にします。10-data を、
  `DbRestoreMark` に作業の印を書いて更新し、CloudFormation に読み直させます。
- 30-app を、6 章で記録した旧い template と旧い digest で更新し直します。旧い版の移行用の image で DB を確かめてから、旧い版の app を起動します。

この形にした理由:

- 旧い版の app は、新しい版で更新した DB では起動しません（DB の表と版が合わないため）。DB の中の変更だけを取り消す方法は無いので、更新の前の
  状態へは、更新の前の snapshot から作った instance でしか戻れません。
- 名前を入れ替えるので、10-data の DB の名前・接続先・秘密の値・鍵は変わりません。作った instance は 10-data の DB（`Db`）として CloudFormation に
  管理され続け、次の版上げもそのまま行えます（戻す手順書の 1 章と同じ理由）。
- 定期の処理を止め、利用者を入れずに確かめるので、更新してから戻すまでの間に、利用者の入力も、外への送信もありません。戻しても、失う業務の data が
  ありません（14 章）。

書き方の決まり:

- `<10-data の名前>` などは stack の名前、`<DbHost>` などは stack の出力の値、`DbRestoreMark` などは parameter です（README の 4 章）。
- `<印>` は、この作業の印です。作業の日付の 8 桁とし、同じ日に 2 回目なら最後に英小文字を 1 つ足します。**10-data（使う時は 15-hold-journal も）の
  今の `DbRestoreMark` と同じ値にはしません**（同じ値では、11.7 の更新で CloudFormation が DB を読み直しません）。
- 「旧い版」は今動いている版、「新しい版」は受け取った版です。「旧い一式」は今動いている版の納品物（zip）、「新しい一式」は受け取った納品物です。
- 命令は CloudShell（本番と同じ region）で実行します。時刻は、命令に書く物は UTC、業務の確かめでは日本時間です。6 章で作る
  `~/upgrade-<印>` の directory は、CloudShell の保存される領域（home）に置きます。
- 各段の開始と終了の時刻を、15 章の表に書きながら進めます。
- CloudShell は、操作の無い時間が続くと session が切れ、変数（`TASK`・`JOB` など）が消えます（B50）。長い待ち（6.3・6.4・7.3・11.3）の間は、
  時々 CloudShell の画面を操作します。待ちの命令が切れた時は、同じ命令をもう一度実行すれば、続きから待てます。task を実行した時は、
  `echo "$TASK"` で出た ARN を 3.2 の表に控えます（切れた後は、`TASK=<控えた ARN>` と入れ直してから続けます）。6.4 の `JOB` も同じに、
  切れた後は `JOB=<控えた ID>` と入れ直します。
- DB と snapshot の待ちの命令は、待っても変わらない状態（`available`、または `failed`・`deleting`・`incompatible-` で始まる物など）になると
  止まり、最後にその状態を表示します。作る DB と snapshot の待ちは、相手が無い時も、`NotFound` を含む error の文を表示して止まります
  （作った直後に出た時は、同じ待ちの命令をもう一度実行します）。名前の入替えの待ちは、新しい名前がまだ無い間は待ち続けます。
  `available` 以外が出た時は、その段で止め、RDS の画面の「ログとイベント」で理由を確かめて、製品の提供元へ知らせます。

## 2. 戻せる変更と戻せない変更

版上げで変わる物ごとに、前の版へ戻せるかと、そのための決まりです。製品の提供元は、新しい版を、この決まりに合う形で出します。下の表で「別の版」と
書いた変更を含む版は、その版の `CHANGELOG.md` にそう書き、その版だけの手順を渡します（この手順書だけでは行いません）。ただし、DB の版を
上げる版が失敗した時に前の版へ戻すのは、この手順書の 11 章です（その時だけの違いは、11.7 の 2 と 13.2 の 5 に書きます）。

| 変わる物 | 前の版へ戻せるか | 決まり・戻し方 |
|---|---|---|
| app・移行用・ClamAV の image | 戻せる | 旧い digest の image は 20-registry に残る（上書きできない設定で、消す規則が無い。B54）。30-app を旧い digest で更新し直す（11.4） |
| 30-app の template と parameter | 戻せる | data を持たない。6.1 で保存した旧い template と parameter で更新し直す（11.4） |
| 業務の DB の表（DB の更新） | その場では戻せない | 6 章の snapshot から作った instance と、名前を入れ替えて戻す（11 章）。利用者を入れた後は、この方法では戻さない（14.3） |
| 保全の記録の DB の表 | その場では戻せない | 13 章 |
| 10-data・15-hold-journal・20-registry の template | 戻さない | 新しい版は、resource・出力・parameter を **足すだけ** にし、消したり名前を変えたりしない。旧い 30-app が、新しい 10-data の出力を読めるようにするため（30-app が読んでいる出力は、CloudFormation も消させない）。前の版へ戻す時も、新しい template のまま使う（DB の版を上げる版を除く。下） |
| 秘密の値・鍵 | 増やせても消せない | stack policy が、削除と作り直しを拒む（自動で作る物は、変更も拒む）。消すと、その値で暗号化した data が読めなくなる。新しい版で増えた秘密の値は、前の版へ戻しても残る（使われないだけ） |
| stack policy | 戻さない | 新しい版の policy は、増えた秘密の値・鍵も守る。前の版へ戻す時も、新しい policy のまま |
| DB の版（`EngineVersion`） | **下げられない**（RDS は DB の版を下げられない） | DB の版を上げる版は、製品の他の変更と分けた **別の版** にし、DB の版の上げ方は、その版の手順に従う。その版が失敗した時は、11 章で 6 章の snapshot から戻す（snapshot の版で作られる。11.5 の 1 で確かめる。B57）。その時だけ、10-data（と 15-hold-journal）も旧い template で更新し直す（11.7 の 2・13.2 の 5） |
| file の置き場所の形（EFS の中の directory の分け方と、file の名前の付け方。`current` が指す版の directory を切り替えることを含む） | 版上げでは変えない | EFS は入れ替えられない（stack policy と残す設定）ので、形を変える時は **別の版** にし、その版だけの手順を渡す。file の中身も、版上げでは変わらない（11.10 の照合で確かめる） |
| 追加の機能の開閉・設定 | DB と一緒に戻る | DB に持つので、11 章で DB を戻すと、6 章の時点の状態に戻る |

次の時は、この決まりに合わない版です。実行せずに製品の提供元へ問い合わせます（7.1）。後の 3 つは、変更セットに「削除」として出ません。
2 つ目と 3 つ目は 7.1 の 1 で template と stack policy を比べて、4 つ目は 7.1 の 2 で変更セットの「変更」を見て見つけます。

- 10-data・15-hold-journal・20-registry の変更セットに「削除」が出た
- 新しい stack policy で、拒む文（Deny）が減った
- 新しい template で、出力が減った（出力は resource ではありません）
- `Db` か DB の parameter group の「変更」が出て、新しい一式の `CHANGELOG.md` に、その変更と、前の版の app でも使えることが書かれていない

## 3. 準備（平時に済ませる物と、作業の前に控える値）

### 3.1 平時に済ませる物

- 16 章の演習を行い、15 章の表に所要時間を記録しておく。新しい版を受け取る度に、本番の前に検証用の account で行う（16.2）。
- 旧い一式（今動いている版の納品物の zip）と、受け取った時の公開鍵と指紋を、社内の置き場所に残しておく。新しい版を業務の責任者が受け入れるまで
  消さない（旧い digest の image が無い時に、写し直すのに使う。11.4 の 5）。
- 作業する人の権限（README の 2 章の物に加えて）:
  - RDS: `rds:CreateDBSnapshot`・`rds:DescribeDBSnapshots`・`rds:RestoreDBInstanceFromDBSnapshot`・`rds:ModifyDBInstance`・
    `rds:RebootDBInstance`・`rds:StopDBInstance`・`rds:DeleteDBInstance`・`rds:DeleteDBSnapshot`・`rds:AddTagsToResource`・
    `rds:DescribeDBInstances`・`rds:DescribeEventSubscriptions`・`rds:AddSourceIdentifierToSubscription`・
    `rds:RemoveSourceIdentifierFromSubscription`
  - 暗号化した snapshot から DB を作るため: 10-data の DB の鍵（`alias/<10-data の名前>-data`）と、保全の記録の DB の鍵（`<JournalKeyArn>`。
    使う時）への `kms:DescribeKey`・`kms:CreateGrant`
  - DB の管理者の password を RDS に管理させるため: `secretsmanager:CreateSecret`・`secretsmanager:TagResource`・`secretsmanager:RotateSecret`、
    10-data の鍵（`<SecretsKeyArn>`）と保全の記録の DB の鍵（`<JournalKeyArn>`）への `kms:DescribeKey`・`kms:CreateGrant`・
    `kms:GenerateDataKey`・`kms:Decrypt`
  - 旧い template・parameter・stack policy の記録と、DB の設定の確かめ: `cloudformation:DescribeStacks`・`cloudformation:GetTemplate`・
    `cloudformation:GetStackPolicy`・`cloudformation:SetStackPolicy`・`cloudformation:DescribeChangeSet`・`cloudformation:DescribeStackResource`・
    `cloudformation:DetectStackResourceDrift`・`cloudformation:DescribeStackResourceDrifts`
  - image: 納品の一式の手順書の 4 章の物と、`ecr:DescribeImages`・`ecs:DescribeTaskDefinition`
  - file の backup（6.4）: `backup:StartBackupJob`・`backup:DescribeBackupJob`・`backup:ListRecoveryPointsByBackupVault`、10-data の backup の
    role（10-data の resource の `BackupRole`）への `iam:PassRole`
  - 移行用の task の実行と、app の止まり方の確かめ（README の 3.6 と同じ）: `ecs:RunTask`・`ecs:DescribeTasks`・`ecs:DescribeServices`・
    `ecs:ListTasks`
  - log の照合と保存期間: `logs:StartQuery`・`logs:GetQueryResults`・`logs:FilterLogEvents`・`logs:DescribeLogGroups`・
    `logs:PutRetentionPolicy`
  - file を補う時（11.10 の 2 で `missing` が 1 以上の時）: 戻す手順書の 3.1 の「file を補う時（7 章）」の権限と、同じ 3.1 の補う端末の用意
  - 足りない権限があれば、演習で分かります（README の付録B の B59）。
- 版上げの間に変える 30-app の parameter の、今の値を控えておく（`ClientCidr`・`ClientCidr2`・`ClientCidr3`・`SchedulerEnabled`）。10 章（前の版へ
  戻した時は 11.12）で、この値に戻します。

### 3.2 作業の前に控える値

| 値 | どこから | 控えた値 |
|---|---|---|
| `<10-data の名前>`・`<20-registry の名前>`・`<30-app の名前>`・`<15-hold-journal の名前>`（使う時） | CloudFormation の画面 | |
| `<DbHost>`・`<DbParameterGroupName>`・`<DbSubnetGroupName>`・`<DbSecurityGroupId>`・`<SecretsKeyArn>` | 10-data の出力 | |
| `<AppLogGroupName>`・`<MigratorLogGroupName>`・`<FileSystemId>`・`<BackupVaultName>` | 10-data の出力 | |
| `DbInstanceClass`・`DbMaxAllocatedStorageGiB`・`DbAllocatedStorageGiB`・`DbRestoreMark` | 10-data の parameter | |
| `<ClusterName>`・`<ServiceName>`・`<MigratorTaskDefinitionArn>`・`<MigratorNetworkConfiguration>` | 30-app の出力（30-app を更新する度に読み直す。task definition の ARN は、image を替える度に変わる） | |
| `<MigratorOpsTaskDefinitionArn>`・`<OpsNetworkConfiguration>` | 30-app の出力（11.10 の 2 で点検の task を作った後に出る） | |
| `<JournalMigratorTaskDefinitionArn>`・`<JournalNetworkConfiguration>` | 30-app の出力（保全の記録の DB を使う時。task definition の ARN は、30-app を更新する度に変わるので読み直す） | |
| `<保全の記録の DB の host 名>`・`<保全の記録の DB の log>`・`<保全の記録の DB の backup の置き場所>`・`<JournalKeyArn>` | 15-hold-journal の出力の `DbHost`・`MigratorLogGroupName`・`BackupVaultName`・`JournalKeyArn` | |
| `<保全の記録の DB の parameter group>`・`<保全の記録の DB の subnet group>`・`<保全の記録の DB の security group>` | 15-hold-journal の出力の `DbParameterGroupName`・`DbSubnetGroupName`・`DbSecurityGroupId` | |
| `<15-hold-journal の DbInstanceClass の値>`・`<15-hold-journal の DbMaxAllocatedStorageGiB の値>`・15-hold-journal の `DbRestoreMark` | 15-hold-journal の parameter | |
| `<RDS の画面の host 名>` | RDS の画面で、人が確かめて書く（README の 3.6 の 4。`<DbHost>` と同じ値になる） | |
| `<PublicHostName>` | 30-app の parameter | |
| `<AWS の region>`・`<AWS の account ID>` | CloudShell の画面の右上 | |
| `<新しい一式の directory>` | 4 章の 1 で、新しい一式の `cloudformation/` と `CHANGELOG.md` を写した先（`~/delivery-<新しい版>`） | |
| 旧い版・`<新しい版>` | 旧い一式と新しい一式の `CHANGELOG.md`（納品の連絡の版と同じこと） | |
| 新しい image の 3 つの digest | 4 章の 4（写す道具が最後に表示する） | |
| `<今の DB の版>`・`<業務の DB の server_uuid>`・`server.hostname` | 6.2 の `verify` の証拠の `schema.latestVersion`・`server.serverUuid`・`server.hostname`（前の版へ戻した後の `server_uuid` は 11.10 の新しい値） | |
| `<保全の記録の DB の今の版>` | 6.2 の `journal verify` の証拠の `schema.latestVersion` | |
| 移行用の task の ARN（`TASK`）・file の backup の job の ID（`JOB`） | task を実行した時の `echo "$TASK"`（1 章）・6.4 の `echo "$JOB"` | |
| 作業する端末の address（/32） | 社内の network の担当 | |
| 30-app の `ClientCidr`・`ClientCidr2`・`ClientCidr3`・`SchedulerEnabled` の今の値 | 30-app の parameter | |
| `<印>`・app を止めた時刻・DB の更新を始めた時刻（UTC・日本時間） | 1 章・5 章の 5・7.3 | |

## 4. 新しい納品物を確かめ、image を写す

app を止める前に行えます（作業の日より前に済ませてかまいません）。

1. 新しい一式を、納品の一式の手順書の 3 章のとおりに確かめます。公開鍵は版が変わっても同じなので、旧い一式を受け取った時の公開鍵と指紋を使います。
   zip の SHA-256 は、新しい一式の物を、製品の提供元から別の経路で受け取ります。表示された版が、納品の連絡の版と同じことを確かめます。
   確かめた後、展開した directory で次を実行し、新しい一式の `cloudformation/` と `CHANGELOG.md` を CloudShell の保存される領域（home）へ
   写します。写した先（`~/delivery-<新しい版>`）を、3.2 の表に `<新しい一式の directory>` として控えます。納品の一式の手順書のとおり `/tmp` に
   展開した時は、CloudShell を閉じると消えるので、4 章と 7 章を別の日に行うと、7 章・9 章で使えなくなるためです（image は写さないので、
   home の容量は足ります）。以後、「新しい一式の `CHANGELOG.md`」は、写した `<新しい一式の directory>/CHANGELOG.md` を読みます。

   ```bash
   mkdir -p ~/delivery-<新しい版> && cp -r cloudformation CHANGELOG.md ~/delivery-<新しい版>/ && ls ~/delivery-<新しい版> ~/delivery-<新しい版>/cloudformation
   ```

2. 新しい一式の `CHANGELOG.md` で、この版の変更と、版上げの前に要る作業（新しい parameter・追加の機能の扱い）を読みます。2 章の「別の版」に当たる
   変更が書かれている時は、この手順書だけで進めず、その版の手順に従います。
3. 20-registry の今の template と stack policy を保存し、新しい一式の物と違うかを比べます（2 つとも「同じ」と出れば、何もしません）。

   ```bash
   cd <新しい一式の directory>
   aws cloudformation get-template --stack-name <20-registry の名前> --template-stage Original --query TemplateBody --output text \
     > <20-registry の名前>.yaml
   aws cloudformation get-stack-policy --stack-name <20-registry の名前> --query StackPolicyBody --output text > <20-registry の名前>.policy.json
   diff -B -q <20-registry の名前>.yaml cloudformation/20-registry.yaml && echo 同じ
   diff <(jq -S . <20-registry の名前>.policy.json) <(jq -S . cloudformation/stack-policy-20-registry.json) && echo 同じ
   ```

   違う時は、写す前に、同じ directory で、7.1 の 1 と同じ 2 つの確かめ（拒む文と出力が減っていないこと）を次の命令で行います。何も出なければ、
   減っていません。行が出た時は、実行せずに製品の提供元へ問い合わせます。初めの 2 行は、比べる命令の定義です（7.1 の 1 の物と同じ。CloudShell を
   開き直した時は、もう一度実行します）。

   ```bash
   deny() { jq -r '.Statement[] | select(.Effect == "Deny") | ([.Action] | flatten[]) as $a | ([.Resource] | flatten[]) as $r | "\($a) \($r)"' "$1" | sort -u; }
   outputs() { awk '/^Outputs:/{f=1;next} /^[^ #]/{f=0} f && /^  [A-Za-z0-9]+:/{print $1}' "$1" | sort; }
   comm -23 <(deny <20-registry の名前>.policy.json) <(deny cloudformation/stack-policy-20-registry.json)
   comm -23 <(outputs <20-registry の名前>.yaml) <(outputs cloudformation/20-registry.yaml)
   ```

   続けて、7.1 の 2 の形（stack policy を入れ替えてから、変更セットを見て更新）で 20-registry を更新します（20-registry は app に関わらないので、
   app を止めずに更新できます）。

4. 新しい image を、納品の一式の手順書の 4 章のとおりに 20-registry の置き場所へ写します（`--check-only` で確かめてから写します）。最後に表示される
   3 つの digest を、3.2 の表に控えます。
5. 置き場所に、旧い digest（30-app の parameter の `AppImageDigest`・`MigratorImageDigest`・`ClamavImageDigest`）と新しい digest の、両方の
   image があることを確かめます。

   ```bash
   for r in app migrator clamav; do
     aws ecr describe-images --repository-name <20-registry の名前>/$r --query 'imageDetails[].[imageDigest,join(`,`,imageTags || `[]`)]' --output text
   done
   ```

## 5. 止める・定期の処理を止めたままにする

版上げを確かめ終わるまで、定期の処理を止め、利用者を入れません。定期の処理が動くと、作業する端末で確かめている間に、通知・外部システム・freee
への送信や、番号を振る処理が動きます。前の版へ戻すと、それらの記録は DB から消えますが、外へ出た物は戻りません。

1. 利用者に、止める時刻と、使えるようになる見込みの時刻を知らせます（時間枠は 15.2）。
2. 外部システムとの連携を使う時は、外部システムの担当者に、止める間を知らせます。続けて、画面「機能の開放」で「外部システムからの参照・受信」を
   閉じます（理由に「版上げの作業」と書きます）。閉じている間、app は外部システムからの要求を全て拒みます。版上げの後に外部システムから書き込まれ、
   前の版へ戻した時に黙って失われる物を無くすためです。開き直すのは 10 章の 4（前の版へ戻した時は 11.12 の 2）です。
   **「外部システムへの送信」は閉じません。** 定期の処理を止めている間は送られません。閉じると、送る前の event が、開き直した後の特別な送り直しを
   待つ物に移されます。
3. 30-app を、`DesiredCount` だけを `0` にして更新します（README の 7.1 の 3 段の 1 段目）。
4. `DesiredCount` が `0` のまま、次のとおりに変えて更新します（2 段目）。変える前の値は 3.2 の表に控えてあります。
   - `SchedulerEnabled` を `false`（定期の処理を止める）
   - `ClientCidr` を作業する端末の address（/32）、`ClientCidr2`・`ClientCidr3` を空（利用者を入れない）。9 章の画面の操作を、別の人が別の端末で
     行う時は、`ClientCidr2` にその端末の address（/32）を書く
   - `FeatureEnablementAllowed` と、外部システムとの連携の parameter は変えない（変えると、開いている機能が閉じ、開き直しが要る）
   - `EnableDatabaseAdminTask` が `false` であることを確かめる（11.7 の更新の前提）
5. app が止まっていることを確かめます（`0 0` と出る）。確かめた時刻を、15 章の表と 3.2 の表に「app を止めた時刻」として書きます。

   ```bash
   aws ecs describe-services --cluster <ClusterName> --services <ServiceName> --query 'services[0].[desiredCount,runningCount]' --output text
   ```

## 6. 版上げの前の記録

前の版へ戻す時に要る物を、ここで全て残します。**6.1〜6.3 と、6.4 の job の開始（job の ID を 3.2 の表に控える）と、6.5 の記録（後で
書き足す欄を除く）を終えるまで、7 章へ進みません。** 6.5 に書いた file の backup の復旧ポイント（6.4 の 2 の代わりの物を含む）の `COMPLETED`
は、8 章の前に確かめます（6.4 の job は時間が掛かるので、待つ間に 7 章を進めてかまいません。DB の更新は file を変えません）。

6 章で版上げを取りやめる時（6.2 の `verify` が直せない、snapshot や file の backup を取れない時）は、30-app も DB もまだ変わっていません。
11.1 の表の「6 章で取りやめた」の行に従います（app は止めたままです）。

### 6.1 旧い template・parameter・stack policy と、旧い image の digest

1. 今の template（作った時・更新した時に渡した物）と parameter と stack policy を、stack ごとに保存します。保全の記録の DB を使わない時は、
   `<15-hold-journal の名前>` を外します。

   ```bash
   mkdir -p ~/upgrade-<印> && cd ~/upgrade-<印>
   for s in <10-data の名前> <20-registry の名前> <30-app の名前> <15-hold-journal の名前>; do
     aws cloudformation get-template --stack-name "$s" --template-stage Original --query TemplateBody --output text > "$s.yaml"
     aws cloudformation describe-stacks --stack-name "$s" --query 'Stacks[0].Parameters' > "$s.parameters.json"
     aws cloudformation get-stack-policy --stack-name "$s" --query StackPolicyBody --output text > "$s.policy.json"
   done
   ls -l
   ```

   `.yaml` の file が空の stack があれば、その stack の名前を確かめて、やり直します。30-app の parameter は 5 章の後の値（app を止め、定期の処理を
   止め、作業する端末だけ）なので、11.4 で、そのまま戻す先に使えます。
2. 旧い image の digest を表示し、6.5 の記録に書きます（4 章の 5 で、置き場所にあることを確かめてあります）。

   ```bash
   jq -r '.[] | select(.ParameterKey | endswith("ImageDigest")) | "\(.ParameterKey) \(.ParameterValue)"' <30-app の名前>.parameters.json
   ```

### 6.2 DB の版と server を記録する

旧い版の移行用の task（30-app は、まだ旧い版です）で `verify` を実行し、証拠の `schema.latestVersion`（`<今の DB の版>`。7.3 の `--from-version`
に書く値）、`server.serverUuid`、`server.hostname`、`product.version`（旧い版）を記録します（読むだけです）。実行の形は README の 3.6 の 4 と同じです。

```bash
TASK=$(aws ecs run-task --cluster <ClusterName> --launch-type FARGATE --task-definition <MigratorTaskDefinitionArn> \
  --network-configuration '<MigratorNetworkConfiguration>' \
  --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["verify","--mode=upgrade","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]}]}' \
  --query 'tasks[0].taskArn' --output text)
echo "$TASK"                    # 3.2 の表に控える（何も出なければ task は始まっていない。上の error を確かめる）
# 止まるまで待つ（1 回の待ちは 10 分ほどで終わるので、止まるまで繰り返す。task は止めない）
until aws ecs wait tasks-stopped --cluster <ClusterName> --tasks "$TASK"; do echo 'まだ動いています。待ち続けます（Ctrl+C でやめられます）'; done
aws ecs describe-tasks --cluster <ClusterName> --tasks "$TASK" --query 'tasks[0].[stoppedReason,containers[0].exitCode,containers[0].reason]'
# この task の証拠のまとめ（終了 code・製品の版・接続した DB・DB の版）
aws logs tail <MigratorLogGroupName> --log-stream-names "migrator/ses-migrator/${TASK##*/}" --since 3h --format short \
  | grep -F 'SES_MIGRATOR_RESULT' | sed 's/^.*SES_MIGRATOR_RESULT //' \
  | jq '{exitCode, version: .product.version, server, schema: (.schema | {latestVersion, appliedVersioned, appliedRepeatable})}'
```

以下、移行用の task は全て、この形で実行し、この形で確かめます（替えるのは `--task-definition`・`--network-configuration`・`command` と、log の
置き場所だけ。`environment` は上書きしません）。終了 code が 0 でなければ、7 章へ進まずに、DB の手順書の 4 章のとおりに直して実行し直します
（`verify` は DB を変えません）。直せずに版上げを取りやめる時は、11.1 の表の「6 章で取りやめた」の行に従います。

保全の記録の DB を使う時は、保全の記録の DB の移行用の task（`<JournalMigratorTaskDefinitionArn>` と `<JournalNetworkConfiguration>`。log は
`<保全の記録の DB の log>`）で `journal verify` を実行し、証拠の `schema.latestVersion`（`<保全の記録の DB の今の版>`）を記録します。
`<業務の DB の server_uuid>` は、上の `verify` の `server.serverUuid` です。

```json
"command":["journal","verify","--mode=upgrade","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>"]
```

### 6.3 DB の snapshot を取る

app が止まった後に取ります（DB の手順書の 3.2 の 2。保全の記録の DB は DB の手順書の 7.1 の 2）。

1. 業務の DB の値を記録します（`DbiResourceId`・容量・DB の管理者の secret・DB の版）。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db \
     --query 'DBInstances[0].[DBInstanceStatus,DbiResourceId,AllocatedStorage,MasterUserSecret.SecretArn,EngineVersion]' --output text
   ```

2. 業務の DB の snapshot を手で取り、`available` になるまで待ちます（時間は容量で変わります。B53）。`available` 以外で止まった時は、
   7 章へ進まずに、11.1 の表の「6 章で取りやめた」の行に従います。

   ```bash
   aws rds create-db-snapshot --db-instance-identifier <10-data の名前>-db --db-snapshot-identifier <10-data の名前>-pre-<印>
   until s=$(aws rds describe-db-snapshots --db-snapshot-identifier <10-data の名前>-pre-<印> --query 'DBSnapshots[0].Status' --output text 2>&1)
     case "$s" in available|failed|deleting|*NotFound*) true ;; *) false ;; esac
   do sleep 60; done; echo "$s"
   aws rds describe-db-snapshots --db-snapshot-identifier <10-data の名前>-pre-<印> \
     --query 'DBSnapshots[0].[Status,SnapshotCreateTime,EngineVersion,AllocatedStorage]' --output text
   ```

3. 保全の記録の DB を使う時は、同じ形で、`<15-hold-journal の名前>-db` の snapshot を `<15-hold-journal の名前>-pre-<印>` として取ります
   （1 の命令も、instance の名前を替えて実行し、記録します）。

### 6.4 file の backup を取る

AWS Backup で、file のオンデマンドの backup を取ります。前の版へ戻した時に file が欠けていれば、この復旧ポイントから補います（11.10 の 2）。
保持期間は、file の backup と同じ 35 日にします。

1. job を始めます。10-data の backup の role は、名前を CloudFormation が付けるので（長い stack 名では切られます）、10-data の resource の
   `BackupRole` から名前を読みます。

   ```bash
   ROLE=$(aws cloudformation describe-stack-resource --stack-name <10-data の名前> --logical-resource-id BackupRole \
     --query StackResourceDetail.PhysicalResourceId --output text)
   echo "$ROLE"                    # 10-data の backup の role の名前（何も出なければ、stack の名前を確かめる）
   JOB=$(aws backup start-backup-job --backup-vault-name <BackupVaultName> \
     --resource-arn arn:aws:elasticfilesystem:<AWS の region>:<AWS の account ID>:file-system/<FileSystemId> \
     --iam-role-arn "arn:aws:iam::<AWS の account ID>:role/$ROLE" --lifecycle DeleteAfterDays=35 --query BackupJobId --output text)
   echo "$JOB"                     # 3.2 の表に控える（何も出なければ job は始まっていない。上の error を確かめる）
   ```

   job の ID を控え、6.5 の記録を書いて残したら（復旧ポイントの ARN は、2 の後に書き足します）、7 章へ進んでかまいません（6 章の始めの
   決まり）。6.5 を飛ばして 7 章へ進みません。
2. 8 章の前に、job が終わったことを確かめます（終わっていなければ待ちます）。

   ```bash
   until s=$(aws backup describe-backup-job --backup-job-id "$JOB" --query State --output text); [ "$s" != CREATED ] && [ "$s" != PENDING ] && [ "$s" != RUNNING ]; do sleep 60; done; echo "$s"
   aws backup describe-backup-job --backup-job-id "$JOB" --query RecoveryPointArn --output text
   ```

   最後の前の行が `COMPLETED` なら済みです。復旧ポイントの ARN（最後の行）を 6.5 の記録に書き足します。それ以外の値の時は、AWS Backup の画面の
   「ジョブ」で理由を確かめ、1 から取り直します（B58）。**6.5 に書いた復旧ポイント（下の代わりの物を含む）が `COMPLETED` になるまで、
   8 章（app の起動）へ進みません。** 取り直しても `COMPLETED` にならない時は、7.3 の前なら版上げを取りやめ、11.1 の表に従います（7.1・7.2 で
   stack を更新する前なら「6 章で取りやめた」の行、更新した後なら「7.1・7.2」の行）。7.3 の後なら、5 章の 5 の時刻より後に始まった 1 時間
   ごとの file の backup（README の 9 章）が `COMPLETED` になるのを AWS Backup の画面で待ち、その復旧ポイントの ARN を、代わりの物として
   6.5 に書きます（6.5 の書式の「代わりの物か」に、そう書きます）。

### 6.5 記録を残す

次の書式に書き、15 章の表と一緒に、社内の記録に残します（CloudShell の外にも残します）。7 章の前に、分かっている所まで書いて残します。
後で書き足す欄は 3 つです。6.4 の復旧ポイントの ARN は 6.4 の 2 の後（8 章の前）に、DB の更新を始めた時刻と業務の DB の更新の証拠は 7.3 で、
保全の記録の DB の更新の証拠は 7.4 で書き足します。

```text
版上げの前の記録
- 印 / 作業の日 / 作業した人:
- 旧い版 / 新しい版:
- 旧い一式の file の名前と置き場所:
- 旧い image の digest（app / migrator / clamav）:
- 新しい image の digest（app / migrator / clamav）:
- 旧い template・parameter・stack policy の置き場所: CloudShell の ~/upgrade-<印>
- 業務の DB: DbiResourceId / EngineVersion / AllocatedStorage / DB の管理者の secret
- 業務の DB の verify: schema.latestVersion / server.serverUuid / server.hostname / product.version
- 業務の DB の snapshot: <10-data の名前>-pre-<印>（作った時刻）
- 保全の記録の DB（使う時）: journal verify の schema.latestVersion / snapshot <15-hold-journal の名前>-pre-<印>
- file のオンデマンドの backup: job の ID / 復旧ポイントの ARN（6.4 の 2 の後に書き足す） / 代わりの物か（6.4 の 2）
- 10-data の今の DbRestoreMark / 15-hold-journal の今の DbRestoreMark:
- app を止めた時刻 / DB の更新を始めた時刻（UTC・日本時間。DB の更新を始めた時刻は 7.3 で書き足す）:
- 業務の DB の更新（7.3 で書き足す）: 終了 code / product.version / schema.latestVersion / schema.appliedVersioned / snapshot <10-data の名前>-post-<印>
- 保全の記録の DB の更新（使う時。7.4 で書き足す）: 終了 code / schema.appliedVersioned / schema.appliedRepeatable / schema.journalBefore /
  （失敗した時）schema.journalAfter と recovery.changedByThisRun
```

## 7. stack と DB を新しい版にする

### 7.1 10-data・15-hold-journal・20-registry（template が変わる時だけ）

1. 新しい一式の template と stack policy が、今の物と違うかを比べます（何も出ず「同じ」と出た stack は、更新しません）。

   ```bash
   cd ~/upgrade-<印>
   diff -B -q <10-data の名前>.yaml <新しい一式の directory>/cloudformation/10-data.yaml && echo 同じ
   diff <(jq -S . <10-data の名前>.policy.json) <(jq -S . <新しい一式の directory>/cloudformation/stack-policy-10-data.json) && echo 同じ
   ```

   15-hold-journal（`15-hold-journal.yaml`・`stack-policy-15-hold-journal.json`）と 20-registry（`20-registry.yaml`・
   `stack-policy-20-registry.json`。4 章の 3 で更新した時は「同じ」と出ます）も、名前を替えて同じに比べます。

   違う stack は、次の 2 つを確かめます（どちらも変更セットには出ません。2 章。15-hold-journal・20-registry は、名前を替えて同じに確かめます）。
   何も出なければ、減っていません。行が出た時は、実行せずに製品の提供元へ問い合わせます。
   - 今の stack policy で拒んでいる変更（1 行に、変更の種類と resource が 1 つずつ）が、新しい policy でも拒まれていること。
   - 今の template の出力が、新しい template にも全てあること。

   ```bash
   deny() { jq -r '.Statement[] | select(.Effect == "Deny") | ([.Action] | flatten[]) as $a | ([.Resource] | flatten[]) as $r | "\($a) \($r)"' "$1" | sort -u; }
   outputs() { awk '/^Outputs:/{f=1;next} /^[^ #]/{f=0} f && /^  [A-Za-z0-9]+:/{print $1}' "$1" | sort; }
   comm -23 <(deny <10-data の名前>.policy.json) <(deny <新しい一式の directory>/cloudformation/stack-policy-10-data.json)
   comm -23 <(outputs <10-data の名前>.yaml) <(outputs <新しい一式の directory>/cloudformation/10-data.yaml)
   ```

2. 違う stack は、10-data、15-hold-journal、20-registry の順に、README の 7.5 のとおり、**stack policy を新しい file に入れ替えてから**、変更セットを
   見て更新します（app は止まったままです。README の 7.5 の命令は、`<新しい一式の directory>/cloudformation` に移ってから実行します）。
   - 10-data は README の 7.2 の見方のとおりです（「置換」が True の物、`AppDatabaseUrlSecret` 以外の秘密の値・鍵の「変更」が出たら中止）。
   - 15-hold-journal も同じです（「置換」が True の物、秘密の値・鍵の「変更」が出たら中止）。
   - どの stack も、「削除」が出たら中止します（2 章の決まりに合わない版です）。
   - 10-data・15-hold-journal で、`Db` か DB の parameter group の「変更」が出た時は、新しい一式の `CHANGELOG.md` に、その変更と、前の版の
     app でも使えることが書かれていることを確かめます。書かれていない時は中止します（前の版へ戻しても、この 2 つは新しい template のままです）。
   - 新しい版で増えた parameter は、新しい一式の `CHANGELOG.md` の指示が無ければ既定のままにします。
3. 中止した時・更新に失敗して元に戻った時は、DB は変わっていません。11.1 の表に従います。

### 7.2 30-app を新しい template と digest にする（app は止めたまま）

1. 30-app を、「既存テンプレートを置き換える」で新しい一式の `cloudformation/30-app.yaml` にし、`AppImageDigest`・`MigratorImageDigest`・
   `ClamavImageDigest` を新しい digest（4 章の 4）にして、変更セットを作ります。`DesiredCount` は `0`、`SchedulerEnabled` は `false`、送信元は
   作業する端末だけのままにします。新しい版で増えた parameter は、7.1 の 2 と同じに扱います。
2. 変更セットを README の 7.2 の見方で確かめてから実行します（「置換」が True になってよいのは task definition だけです）。
3. 出力を読み直し（`<MigratorTaskDefinitionArn>` などが新しい版の物に変わります）、移行用の task が新しい digest を使うことを確かめます（最後が
   `@` と新しい migrator の digest）。

   ```bash
   aws ecs describe-task-definition --task-definition <MigratorTaskDefinitionArn> --query 'taskDefinition.containerDefinitions[0].image' --output text
   ```

4. 失敗して元に戻った時は、DB は変わっていません。11.1 の表に従います。

### 7.3 業務の DB を更新する

DB の手順書の 3.2 の 3 と 4 を行います。新しい版の移行用の task（7.2 の 3 で読み直した `<MigratorTaskDefinitionArn>`）で、6.2 と同じ形で
実行します。始めた時刻を、15 章の表と 3.2 の表に「DB の更新を始めた時刻」として書き、6.5 の記録にも書き足します。task が終わるまで、
どの stack も更新しません（DB の手順書の 3.3）。

```json
"command":["migrate","--mode=upgrade","--from-version=<今の DB の版>","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]
```

- 終了 code が 0 で、証拠の `product.version` が新しい版、`schema.latestVersion` が新しい DB の版になったこと。この 3 つと
  `schema.appliedVersioned` を、6.5 の記録に書きます。
- 成功したら、もう一度 snapshot を取ります（DB の手順書の 3.2 の 4。6.3 の 2 の命令の `-pre-<印>` を `-post-<印>` に替えます）。その
  名前も 6.5 の記録に書きます。
- **終了 code が 0 になるまで、`DesiredCount` を `0` のままにします**。失敗した時・証拠の最後の行が無い時は、11.1 の表に従います。

### 7.4 保全の記録の DB を更新する（使う時だけ）

DB の手順書の 7.1 の 3 を行います。保全の記録の DB の移行用の task（7.2 の 3 で読み直した `<JournalMigratorTaskDefinitionArn>` と
`<JournalNetworkConfiguration>`。log は `<保全の記録の DB の log>`）で実行します。`<業務の DB の server_uuid>` は 6.2 の値のままです（DB の更新では
変わりません）。

```json
"command":["journal","migrate","--mode=upgrade","--from-version=<保全の記録の DB の今の版>","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>"]
```

- 終了 code が 0。証拠の `schema.appliedVersioned`・`schema.appliedRepeatable`（この版で保全の記録の DB の表を変えたか。13.1 で使う）と
  `schema.journalBefore` を、6.5 の記録に書きます。
- 失敗した時は、証拠の `schema.journalAfter` と `recovery.changedByThisRun` も 6.5 の記録に書き、11.1 の表に従います。

### 7.5 その版だけに要る段（`CHANGELOG.md` に書かれている時だけ）

新しい一式の `CHANGELOG.md` に、版上げの間に行う段が書かれている時は、7.4 の後、8 章の前に行います（`CHANGELOG.md` に別の時機が書かれていれば、
そのとおりにします）。例えば、保全の記録の DB に表が増えた版では、app が使う利用者に、増えた表への権限を付けます（表ごとの権限のため。
README の 7.6 の `journal accounts create` と `journal accounts check`）。

- `EnableDatabaseAdminTask` を `true` にして行った時は、終わったら `false` に戻してから 8 章へ進みます。`true` のままでは、11 章へ進んだ時に、
  11.7 と 13.2 の 5 の更新が失敗します。
- 失敗した時は、app を止めたまま、`CHANGELOG.md` の案内に従います。案内が無ければ、製品の提供元へ問い合わせます。

## 8. app を起動する（作業の端末だけ・定期の処理は止めたまま）

**7.3（使う時は 7.4 も）が終了 code 0 で終わり、6.5 に書いた file の backup の復旧ポイント（6.4 の 2 の代わりの物を
含む）が `COMPLETED` になってから行います。** 6.5 の記録に、その復旧ポイントの ARN を書き足してあることと、7.5 の段がある時は、
それも終えたことを確かめます。

1. 30-app を、`DesiredCount` だけを `1` にして更新します（5 章の 3 段の 3 段目）。`SchedulerEnabled` は `false`、送信元は作業する端末だけの
   ままです。
2. app の log で、起動を確かめます。

   ```bash
   aws logs tail <AppLogGroupName> --since 30m --format short \
     | grep -E 'schema guard|privacy-journal|FEATURE_AUTO_CLOSE_PENDING|FEATURE_ENABLEMENT_EVENT'
   ```

   - `[schema guard]` で始まる行が出ない（出たら、README の 8 章の A09 を読み、11.1 の表に従う）。
   - 保全の記録の DB を使う時は、`[privacy-journal] Journal の起動時検査に適合しました（hold の効力・開放の条件とも）` が出る。
   - `errorCode=FEATURE_AUTO_CLOSE_PENDING` が出ない。
   - `FEATURE_ENABLEMENT_EVENT` の行のうち `eventType=AUTO_CLOSED` の物は、新しい版の起動で自動で閉じた機能です（警報 A06 も届きます）。
     `subjectKey=` と時刻を控え、9 章の 4 で扱います。
3. 起動に失敗した時（`DesiredCount` が `0` に戻り、A09・A16・A27 が届いた時）は、11.1 の表に従います。

## 9. 業務の確かめ

作業する端末から `https://<PublicHostName>/login` を開き、日常の管理者で login します。**確かめは、見るだけの操作で行います。** 登録・変更・削除、
file の受け取り、保全と本人からの請求の操作、mail・請求書・freee の送信は行いません（前の版へ戻した時に失われ、その ID と番号が別の登録に
もう一度振られるため。14.2）。業務の担当者が、登録まで確かめる必要があると決めた時は、行った操作を控えます（前の版へ戻す時は 14.2 の 2 を
行います）。

1. 6 章の時点までの data があること（最後に登録された案件・勤怠などの時刻が、5 章で止めた時刻の少し前であること。時刻は日本時間）。
2. 6 章より前に受け取った file を、いくつか開けること。
3. 業務に使う画面が開き、新しい一式の `CHANGELOG.md` に書かれた変更が、書かれたとおりに見えること。
4. 画面「機能の開放」で、5 章の前に開いていた機能が開いていること（5 章の 2 で閉じた「外部システムからの参照・受信」を除く）。8 章の 2 で自動で
   閉じた機能は、画面の理由を確かめます。条件を直せば開ける物は、10 章の 3 で開き直します。理由が分からない時と、「外部システムへの送信」が
   自動で閉じた時（送る前の event の扱いが要ります）は、製品の提供元へ問い合わせます。
5. 確かめの間の操作を、app の log で確かめます。CloudWatch の画面の「Logs Insights」で `<AppLogGroupName>` を選び、時刻の範囲を 8 章の 1 から
   今までにして（画面の UTC と日本時間の切替えに注意）、次を実行します。

   ```text
   fields @timestamp, @message
   | filter @message like "API操作監査" and @message like /status=2\d\d /
   | sort @timestamp asc
   ```

   行が出た時は、登録・変更・削除が行われています（`user=` は操作した人、`uri=` は操作の対象）。件数と時刻を 15 章の表の下に書きます。
6. 業務の責任者と IT の担当者で、新しい版を使うかを決め、決めた時刻と決めた人を 15 章の表に書きます。使うなら 10 章、使えないなら 11 章へ
   進みます。

## 10. 利用者を入れる（ここから先は前の版へ戻れない）

**この章の 2 を終えると、11 章（前の版へ戻す）はできなくなります**（利用者が入力した data と、定期の処理が送った物は、6 章の snapshot へ
持って行けないため）。後で問題が見つかった時は、14.3 に従います。

1. 7.3 の後の snapshot（`<10-data の名前>-post-<印>`）が `available` であることを確かめます。
2. 30-app を、README の 7.1 の 3 段で更新します。2 段目で、`SchedulerEnabled` と `ClientCidr`・`ClientCidr2`・`ClientCidr3` を、3.2 の表に
   控えた元の値に戻します。3 段目が終わった時刻を、15 章の表の「利用者を入れた時刻」に書きます。
3. 9 章の 4 で開き直すと決めた機能を、画面「機能の開放」で 1 つずつ開き直します。
4. 5 章の 2 で「外部システムからの参照・受信」を閉じた時は、外部システムの担当者に知らせてから、画面「機能の開放」で開き直し、README の 7.6 の
   とおり起動し直します（確認の画面の接続の内容を確かめます）。
5. 30 分ほど後に、警報が届いていないことと、定期の処理が動いていることを確かめます。保全を使う時は、app の log に
   `[privacy-hold] 判断を保留します（gateはUNAVAILABLEのまま）` が続けて出ていないことも確かめます。
6. 利用者に、新しい版を使えるようになったことを知らせます。片付けは 12 章の 1 です。

## 11. 失敗から前の版へ戻す

**利用者を入れる前（10 章の 2 の前）までだけ** 行えます。6 章の snapshot は app を止めた後に取った物なので、戻しても、失うのは作業する端末の
確かめの間の操作だけです。

### 11.1 戻すか

| 起きたこと | どうするか |
|---|---|
| 4 章で、新しい一式の確かめか、image を写すことに失敗した | 版上げを始めない（app は動いたまま）。製品の提供元へ |
| 6 章で取りやめた（5 章で app を止めた後。6.2 の `verify` が直せない、snapshot か file の backup を取れない） | 30-app も DB も変わっていない。DB は戻さない。DB の手順書が、app を起動しないと案内した時（直せない終了 code 7 など）と「製品の提供元へ」と案内した時は、app を止めたまま製品の提供元へ問い合わせる。それ以外は 11.11・11.12 を行う（5 章の 2 で閉じた機能も、11.12 の 2 で開き直す） |
| 7.1・7.2 の更新を中止した、または更新が失敗して元に戻った（7.3 の前） | DB は変わっていない。DB は戻さない。30-app が新しい版になっていれば 11.4 で戻し、11.11・11.12 を行う（5 章の 2 で閉じた機能も、11.12 の 2 で開き直す） |
| 7.3 の DB の更新が失敗した | DB の手順書の 6 章に従う。「snapshot から戻す」と案内された時は 11.2 から。DB が変わっていない（`changedByThisRun` が `false`）時は、上の行と同じ。続きの実行を案内された時は、その案内のとおり（30-app を変えずに、同じ image で）。「製品の提供元へ」と案内された時は、app を止めたまま待つ |
| 7.3 が終了 code 7 で終わり、直して `verify` を合格させられない（または時間枠に収まらない） | 11.2 から（6 章の snapshot は DB の更新の前の物なので、版上げを取りやめるのと同じ） |
| 7.4 の保全の記録の DB の更新が失敗した | 業務の DB は 11.2 から戻す。保全の記録の DB は 13 章 |
| 8 章・9 章で、新しい版の app が起動しない・業務に使えない | 11.2 から |
| 10 章の 2 の後（利用者を入れた後）に問題が見つかった | この章では戻さない。14.3 |

戻すと決めた時刻と決めた人を、15 章の表に書きます。

### 11.2 止める

1. app が動いていれば、30-app を `DesiredCount` だけを `0` にして更新します（急ぐ時は、先に README の 7.3 の「緊急に止める」を行います）。
   5 章の 5 の命令で `0 0` を確かめます。
2. 移行用の task が動いていないことを確かめます（何も出なければ済み）。動いている時は止めずに、終わるのを待ちます（DB の手順書の 3.3）。

   ```bash
   aws ecs list-tasks --cluster <ClusterName> --desired-status RUNNING --output text
   ```

3. 30-app の `EnableDatabaseAdminTask` が `false` であることを確かめます（11.7 の更新の前提）。

### 11.3 snapshot から instance を作る

6 章の snapshot から、仮の名前の instance を作ります。全ての指定を、10-data の template と同じにします。**`--db-parameter-group-name` を忘れると、
時刻が UTC になり、業務の日時が 9 時間ずれます。** 鍵は snapshot と同じ物（10-data の鍵）が自動で使われます。

```bash
aws rds restore-db-instance-from-db-snapshot \
  --db-instance-identifier <10-data の名前>-db-r<印> \
  --db-snapshot-identifier <10-data の名前>-pre-<印> \
  --db-instance-class <DbInstanceClass の値> \
  --db-subnet-group-name <DbSubnetGroupName> \
  --vpc-security-group-ids <DbSecurityGroupId> \
  --db-parameter-group-name <DbParameterGroupName> \
  --multi-az \
  --no-publicly-accessible \
  --port 3306 \
  --storage-type gp3 \
  --ca-certificate-identifier rds-ca-rsa2048-g1 \
  --copy-tags-to-snapshot \
  --deletion-protection \
  --enable-cloudwatch-logs-exports error \
  --no-auto-minor-version-upgrade
```

- 容量の上限（`MaxAllocatedStorage`）・保守の時間帯・SQL の文を残す機能は、snapshot から作る命令では指定できません（AWS CLI の命令が
  受け付けません）。11.5 の 2 で合わせます。
- `--multi-az` は、10-data の `DbMultiAz` が `true` の時の指定です（`false` なら `--no-multi-az`）。
- 命令が指定を受け付けずに止まった時（`Unknown options` など）は、その指定だけを外して実行し直し、11.5 で合わせます（B51）。parameter group・
  subnet group・security group の 3 つは外しません（受け付けない時は、ここで止めて製品の提供元へ知らせます）。
- 10-data の stack にタグを付けている時は、同じタグを `--tags Key=<名前>,Value=<値>` で付けます。
- 作り終わるまで待ちます（時間は容量で変わります。B53）。待つ間に 11.4 を行ってかまいません。最後に `available` 以外が出た時は、ここで止め、
  製品の提供元へ知らせます（まだ何も入れ替えていません。1 章）。

  ```bash
  until s=$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-r<印> --query 'DBInstances[0].DBInstanceStatus' --output text 2>&1)
    case "$s" in available|failed|deleting|stopped|storage-full|restore-error|incompatible-*|inaccessible-*|insufficient-*|*NotFound*) true ;; *) false ;; esac
  do sleep 60; done; echo "$s"
  ```

### 11.4 30-app を旧い版に戻す

1. CloudShell の「アクション」の「ファイルのダウンロード」で、6.1 で保存した `<30-app の名前>.yaml` を作業する端末に保存します（path には、
   `cd ~/upgrade-<印> && pwd` で出た directory の後に `/<30-app の名前>.yaml` を付けて書きます）。旧い一式の `cloudformation/30-app.yaml` も
   同じ物です（どちらを使っても、3 で parameter を確かめます）。
2. 30-app を、「既存テンプレートを置き換える」で 1 の file にし、変更セットを作ります。`AppImageDigest`・`MigratorImageDigest`・
   `ClamavImageDigest` を旧い digest（6.1 の 2）にし、他の parameter は 6.1 で保存した値にします（`DesiredCount` は `0`、`SchedulerEnabled` は
   `false`、送信元は作業する端末だけ。6.1 は 5 章の後に保存したためです）。新しい版で増えた parameter は、旧い template には無いので消えます。
3. 実行する前に、変更セットの parameter が、6.1 で保存した物と同じことを確かめます（何も出なければ同じ）。違う行があれば、変更セットを消して
   2 から作り直します。

   ```bash
   cd ~/upgrade-<印>
   diff <(jq -S 'sort_by(.ParameterKey)' <30-app の名前>.parameters.json) \
     <(aws cloudformation describe-change-set --stack-name <30-app の名前> --change-set-name <変更セットの名前> --query Parameters | jq -S 'sort_by(.ParameterKey)')
   ```

4. 変更セットを README の 7.2 の見方で確かめてから実行します。出力を読み直し（`<MigratorTaskDefinitionArn>` などが旧い版の物に変わります）、
   移行用の task が旧い digest を使うことを確かめます（7.2 の 3 の命令。最後が `@` と旧い migrator の digest）。
5. 11.10 の task が image を取れずに止まった時（止まった理由が `CannotPullContainerError`）は、旧い digest の image が置き場所にありません
   （B54）。旧い一式を、納品の一式の手順書の 4 章のとおりに写し直してから、11.10 をやり直します。

### 11.5 作った instance の設定を確かめ、そろえる

1. 戻す手順書の 5.3 の 1 の命令（instance の名前は同じ `<10-data の名前>-db-r<印>`）で設定を表示し、同じ表で確かめます。`version` は、
   6.3 の 1 で記録した DB の版です（snapshot の版で作られます）。違う項目は、2〜4 と、戻す手順書の 5.6 の 5 の表の指定で合わせます。`version` が
   違う時と、`og` が既定と違う時は、自分では合わせず、ここで止めて製品の提供元へ知らせます（まだ何も入れ替えていません）。
2. snapshot から作る命令で指定できない物と、自動 backup の保存期間・時間帯を、template と同じにします。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-r<印> \
     --max-allocated-storage <DbMaxAllocatedStorageGiB の値> \
     --backup-retention-period 35 --preferred-backup-window 17:00-17:30 --preferred-maintenance-window sat:18:00-sat:19:00 \
     --no-enable-performance-insights --apply-immediately
   ```

3. 1 の `apply` が `pending-reboot` の時だけ、再起動して `in-sync` になるのを待ちます。

   ```bash
   aws rds reboot-db-instance --db-instance-identifier <10-data の名前>-db-r<印>
   ```

4. DB の管理者の password を RDS に管理させます（B52）。1 の `secret` が空なら、次を実行します。値があり、その `KmsKeyId` が `<SecretsKeyArn>` と
   同じなら、何もしません。**別の鍵なら、ここで止めます**（まだ何も入れ替えていません。製品の提供元へ知らせます）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-r<印> \
     --manage-master-user-password --master-user-secret-kms-key-id <SecretsKeyArn> --apply-immediately
   ```

5. `available` に戻るのを待ちます（11.3 と同じ命令。`available` 以外が出た時は、ここで止めます）。

### 11.6 名前を入れ替える

1 つ目の変更が終わってから、2 つ目を行います。入れ替えの間は、どちらの名前にも繋がりません（app は止まっています）。

```bash
aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db --new-db-instance-identifier <10-data の名前>-db-ng-<印> --apply-immediately
until s=$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db-ng-<印> --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)
  case "$s" in available|failed|storage-full|restore-error|incompatible-*|inaccessible-*|insufficient-*) true ;; *) false ;; esac
do sleep 30; done; echo "$s"
```

1 つ目の最後に `available` が出てから、2 つ目を行います。

```bash
aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db-r<印> --new-db-instance-identifier <10-data の名前>-db --apply-immediately
until s=$(aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)
  case "$s" in available|failed|storage-full|restore-error|incompatible-*|inaccessible-*|insufficient-*) true ;; *) false ;; esac
do sleep 30; done; echo "$s"
```

入れ替わったことを確かめます。`Endpoint.Address` が 10-data の出力の `<DbHost>` と同じで、`DbiResourceId` が 6.3 の 1 の値と **違う** こと。

```bash
aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].[Endpoint.Address,DbiResourceId,InstanceCreateTime]' --output text
```

- 1 つ目の後に 2 つ目が失敗した時は、1 つ目を逆に行い（`-db-ng-<印>` を `-db` へ）、元の形に戻してから原因を確かめます。
- 名前の入替えが DNS に反映されるまで、数分掛かることがあります（B35）。繋がった先は、11.10 の 1 の `verify` で確かめます。

### 11.7 10-data を更新し、CloudFormation に読み直させる

1. 30-app の `EnableDatabaseAdminTask` が `false` であることを確かめます（`true` の間は、DB の管理者の secret の出力が 30-app に読まれていて、
   この更新が失敗します）。続けて、作った instance に DB の管理者の secret が付き、その鍵が `<SecretsKeyArn>` であることを確かめ直します
   （3 つの値が出て、2 つ目が `active`、3 つ目が `<SecretsKeyArn>` と同じこと。何も出ない時は、11.5 の 4 に戻ります）。

   ```bash
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].MasterUserSecret.[SecretArn,SecretStatus,KmsKeyId]' --output text
   ```

2. 10-data を、今の template のまま、次のとおりに変えて、変更セットを見てから更新します（app は止まったままでかまいません）。
   - `DbRestoreMark` を `<印>`（今の値と違うこと。1 章）
   - `DbAllocatedStorageGiB` を、11.5 の 1 の `storage` の値（template の値より大きい時だけ。README の 7.2）
   - `EnableOperationsTask` を `true`（11.10 の 2 の照合に使う）

   **DB の版を上げる版（2 章）を戻す時だけ**、「既存テンプレートを置き換える」で、6.1 で保存した `<10-data の名前>.yaml` にします（B57）。
3. 変更セットを、戻す手順書の 5.6 の 3 のとおりに確かめます（`Db` が「変更」で「置換」が False。他に出てよいのは、点検の task の物と
   `FileSystem` の「変更」、`AppDatabaseUrlSecret` の「変更」だけ）。**「置換」が True の物がある時・他の秘密の値や鍵が出た時は中止します。**
   まだ元の instance へ戻せます（名前を逆に入れ替え、製品の提供元へ知らせます）。
4. 更新の後、出力の `DbMasterSecretArn` が、作った instance の secret と同じことを確かめます（B37）。違う時は、製品の提供元へ知らせます
   （app と 11.10 の確かめは、DB の管理者の secret を使いません）。

   ```bash
   aws cloudformation describe-stacks --stack-name <10-data の名前> --query "Stacks[0].Outputs[?OutputKey=='DbMasterSecretArn'].OutputValue" --output text
   aws rds describe-db-instances --db-instance-identifier <10-data の名前>-db --query 'DBInstances[0].MasterUserSecret.SecretArn' --output text
   ```

5. 作った instance の設定が template と同じかを、drift の検出で確かめます。最初の行が `IN_SYNC` なら済みです。`MODIFIED` の時は、戻す手順書の
   5.6 の 5 の表のとおり合わせてから、もう一度確かめます（B47）。

   ```bash
   aws cloudformation detect-stack-resource-drift --stack-name <10-data の名前> --logical-resource-id Db \
     --query 'StackResourceDrift.[StackResourceDriftStatus,PropertyDifferences[].[PropertyPath,DifferenceType,ExpectedValue,ActualValue]]' --output text
   ```

### 11.8 DB の event の通知を確かめる

30-app の DB の event の通知が、元の名前（`<10-data の名前>-db`）を指していることを確かめます（B38）。

```bash
aws rds describe-event-subscriptions --query 'EventSubscriptionsList[].[CustSubscriptionId,SnsTopicArn,join(`,`,SourceIdsList || `[]`)]' --output text
```

30-app の通知は、SNS の topic が 30-app の警報の topic（名前に `<30-app の名前>` を含む）の行です。その行に `<10-data の名前>-db-ng-<印>` が出て、
`<10-data の名前>-db` が無い時だけ、付け替えます。

```bash
aws rds remove-source-identifier-from-subscription --subscription-name <その行の名前> --source-identifier <10-data の名前>-db-ng-<印>
aws rds add-source-identifier-to-subscription --subscription-name <その行の名前> --source-identifier <10-data の名前>-db
```

### 11.9 保全の記録の DB（使う時だけ）

13.1 で戻すかを決め、戻す時は 13.2 を行います。戻さない時も、11.10 の 3 の確かめは行います。

### 11.10 旧い版の移行用の image で確かめる

1. 旧い版の移行用の task（11.4 の 4 で読み直した `<MigratorTaskDefinitionArn>`）で、6.2 と同じ形で `verify` を実行します（新しい版の image は、
   旧い版の DB を「版が古い」と判定します）。

   ```json
   "command":["verify","--mode=upgrade","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]
   ```

   - **終了 code に関わらず、先に** 証拠の `server.serverUuid` と `server.hostname` を見ます。両方が 6.2 の値と同じなら、まだ名前を変えた
     instance（新しい版の表を持つ）に繋がっていて、旧い版の image は「DB の版が新しい」として終了 code 0 になりません（B35）。10 分ほど置いて、
     もう一度実行します。`server` が空（繋がらなかった）の時も、同じに 10 分ほど置いて実行し直します。**どちらかが** 6.2 の値と違えば、
     作った instance に繋がっています（B60）。
   - 作った instance に繋がった時: 終了 code が 0。証拠の `product.version` が旧い版、`schema.latestVersion` が 6.2 の `<今の DB の版>`、
     `server.timeZone` が `Asia/Tokyo`。
   - 新しい `server.serverUuid` を、3.2 の表の `<業務の DB の server_uuid>` に書き直します（13.3 と、後の保全の記録の DB の命令で使います）。
   - 作った instance に繋がって失敗した時と、30 分ほど実行し直しても `server` が変わらない・空のままの時は、DB の手順書の 4 章に従います。
     **DB の手順書が「snapshot から戻す」と案内しても、もう一度戻さずに**、app を止めたまま製品の提供元へ問い合わせます。
2. file を照合します。30-app を、`EnableOperationsTask` だけを `true` にして更新し（app は変わらないので、そのまま更新できます）、出力の
   `<MigratorOpsTaskDefinitionArn>` と `<OpsNetworkConfiguration>` の点検の task で実行します（DB の手順書の 9.3。読むだけです）。

   ```json
   "command":["uploads","verify","--uploads-root=/app/uploads","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db","--names=show"]
   ```

   - `missing`（参照のある file が無い）が 0 であること。版上げでは file を変えないので、通常は 0 です。1 以上の時は、戻す手順書の 7 章の方法で、
     6.5 に書いた復旧ポイント（6.4 の物か、6.4 の 2 の代わりの物。戻す手順書の 7.1 の 1 の「戻す時点より後で最も早い物」の代わり）から
     補います。
   - `old`・`recent`（参照の無い file）は消しません（確かめの間に新しい版の app が受け取った file などです）。
3. 保全の記録の DB を使う時は、13.3 の `journal verify` を行います。
4. 9 章の 5 で行が出ていた時は、14.2 の 2 を行います。

### 11.11 旧い版の app を起動する（作業の端末だけ・定期の処理は止めたまま）

1. 30-app を、`DesiredCount` だけを `1` にして更新します。`SchedulerEnabled` は `false`、送信元は作業する端末だけのままです。
2. 8 章の 2 と同じに、app の log で起動を確かめます。
3. 9 章の 1 と 2 を確かめます。旧い版の app が起動しない時は、app を止めたまま、製品の提供元へ問い合わせます。

### 11.12 利用者を入れる

1. 30-app を、README の 7.1 の 3 段で更新します。2 段目で、`SchedulerEnabled` と `ClientCidr`・`ClientCidr2`・`ClientCidr3` を 3.2 の表に控えた
   元の値に戻し、`EnableOperationsTask` を `false` に戻します。その後で、10-data の `EnableOperationsTask` を `false` に戻します（逆の順では、
   30-app が 10-data の出力を読んだままなので、10-data の更新が失敗します）。11.7・11.10 を行っていない時（6 章や 7.1・7.2 で取りやめた時）は、
   `EnableOperationsTask` を変えていないので、この 2 つは飛ばします。3 段目が終わった時刻を、15 章の表に書きます。
2. 5 章の 2 で「外部システムからの参照・受信」を閉じた時は、外部システムの担当者に知らせてから、画面「機能の開放」で開き直し、README の 7.6 の
   とおり起動し直します。
3. 利用者に、前の版のまま使えるようになったことを知らせます。
4. 7.3・7.4 の証拠の行と、8 章の後の app の log を、製品の提供元へ送ります（7.3 の前に取りやめた時は、取りやめた理由と、その時の証拠の行や
   画面の error を送ります）。直した版を受け取ったら、この手順書で、もう一度版を上げます。

## 12. 片付け

1. 版上げが成功した時（10 章を終えた時）:
   - 手で取った snapshot（`<10-data の名前>-pre-<印>`・`<10-data の名前>-post-<印>`・`<15-hold-journal の名前>-pre-<印>`）は、業務の data の
     写しで、消すまで残り、費用が掛かります。業務の責任者が新しい版を受け入れ、自動 backup と同じ 35 日を過ぎたら消します。

     ```bash
     aws rds delete-db-snapshot --db-snapshot-identifier <10-data の名前>-pre-<印>
     ```

   - 6.4 の file の backup は、保持期間（35 日）を過ぎると AWS Backup が消します。
   - 旧い一式・CloudShell の `~/upgrade-<印>` と `~/delivery-<新しい版>` は、新しい版を業務の責任者が受け入れるまで残します。20-registry の旧い版の image は、消さなくて
     かまいません（容量の分だけ費用が掛かります）。消す時も、一つ前の版の image は残します。
2. 前の版へ戻した時（11 章を終えた時）:
   - 名前を変えた instance（`<10-data の名前>-db-ng-<印>`。13.2 を行った時は `<15-hold-journal の名前>-db-ng-<印>` も）は、製品の提供元が原因を
     調べ終わるまで残します。残す間は止められます（7 日で自動で起動し直します。B43）。消す時は、戻す手順書の 12 章の 2 と同じ形で、名前の
     `-db-old-<印>` を `-db-ng-<印>` に替えて消します（最後の snapshot を取り、35 日を過ぎたら消します）。

     ```bash
     aws rds stop-db-instance --db-instance-identifier <10-data の名前>-db-ng-<印>
     ```

   - 手で取った snapshot は、直した版で版上げが成功するまで残し、その後は 1 と同じに扱います。
   - 作業の間に RDS が作った log の置き場所（`/aws/rds/instance/<10-data の名前>-db-r<印>/error` など）は、戻す手順書の 12 章の 3 と同じに、
     10-data の `LogRetentionDays` と同じ日数にします。
   - 10-data（と 15-hold-journal）の `DbRestoreMark` は、次に戻す時まで、そのまま残します。

## 13. 保全の記録の DB

「個人情報の保存期間と保全」を使う時の、保全の記録の DB（15-hold-journal）の扱いです。この DB は保全の記録の **正本** です。戻すと、snapshot の
後に始めた保全が消え、止めるべき削除を止められなくなります（DB の手順書の 7.1）。そこで、版上げの間は、保全の記録が増えない形で進めます
（6.3 の snapshot は app を止めた後に取り、定期の処理を止め、利用者を入れず、9 章では保全の操作をしません）。

### 13.1 戻すか

業務の DB を戻さない時は、保全の記録の DB も戻しません。業務の DB を戻す時は、7.4 の結果で決めます。

| 7.4 の結果 | 保全の記録の DB |
|---|---|
| 実行していない（7.3 までに失敗した） | 戻さない（変わっていない） |
| 終了 code 0 で、`schema.appliedVersioned` と `schema.appliedRepeatable` が両方 `0` | 戻さない（表は変わっていない） |
| 終了 code 0 で、どちらかが 1 以上 | 下の確かめの後に戻す（13.2）。旧い版の app は、新しい版の表の保全の記録の DB を使えず、保全の対象かを確かめられない削除を拒み続けるため |
| 失敗して、証拠の `recovery.changedByThisRun` が `false` | 戻さない（表を変える前に止まったので、変わっていない） |
| 失敗して、`recovery.changedByThisRun` が `true` か空 | DB の手順書の 7.1 の 4 の条件（`schema.journalBefore` と `schema.journalAfter` が同じで、`journalAfter` が空でない）を満たす時だけ、下の確かめの後に戻す（13.2）。満たさない時は戻さず、製品の提供元へ |

戻す前に、6.3 の snapshot の後に保全の記録が増えていないことを確かめます。Logs Insights（9 章の 5 と同じ形）で、時刻の範囲を 5 章で app を
止めた時刻から今までにして、次を実行します。

```text
fields @timestamp, @message
| filter @message like "API操作監査" and @message like /uri=\/api\/privacy\/\S+ status=2\d\d /
| sort @timestamp asc
```

この一覧と、9 章の 5 の一覧の **両方に行が無い時だけ** 戻します。行がある時は戻さず、製品の提供元へ問い合わせます（旧い版の app は、保全の対象かを
確かめられない削除を拒んだまま動きます。安全の側です）。

### 13.2 戻し方

11.3〜11.8 と同じ形で、保全の記録の DB の値で行います。

1. 30-app の `EnableDatabaseAdminTask` が `false` であることを確かめます（`true` の間は、保全の記録の DB の管理者の secret の出力が 30-app に
   読まれていて、5 の更新が失敗します）。
2. 6.3 の snapshot から、仮の名前の instance を作ります（`--multi-az` は 15-hold-journal の `DbMultiAz` の値に合わせます）。

   ```bash
   aws rds restore-db-instance-from-db-snapshot \
     --db-instance-identifier <15-hold-journal の名前>-db-r<印> \
     --db-snapshot-identifier <15-hold-journal の名前>-pre-<印> \
     --db-instance-class <15-hold-journal の DbInstanceClass の値> \
     --db-subnet-group-name <保全の記録の DB の subnet group> \
     --vpc-security-group-ids <保全の記録の DB の security group> \
     --db-parameter-group-name <保全の記録の DB の parameter group> \
     --multi-az \
     --no-publicly-accessible \
     --port 3306 \
     --storage-type gp3 \
     --ca-certificate-identifier rds-ca-rsa2048-g1 \
     --copy-tags-to-snapshot \
     --deletion-protection \
     --enable-cloudwatch-logs-exports error \
     --no-auto-minor-version-upgrade
   ```

   作り終わるまで待ちます（`available` 以外が出た時は、ここで止めます。1 章）。

   ```bash
   until s=$(aws rds describe-db-instances --db-instance-identifier <15-hold-journal の名前>-db-r<印> --query 'DBInstances[0].DBInstanceStatus' --output text 2>&1)
     case "$s" in available|failed|deleting|stopped|storage-full|restore-error|incompatible-*|inaccessible-*|insufficient-*|*NotFound*) true ;; *) false ;; esac
   do sleep 60; done; echo "$s"
   ```

3. 設定をそろえます。11.5 の 1 と同じ確かめ方で、時間帯と鍵は、保全の記録の DB の物です（`pg`・`subnet`・`sg` は 3.2 の表の保全の記録の DB の
   値、`maxStorage` は `<15-hold-journal の DbMaxAllocatedStorageGiB の値>`、`window`・`maint` は下の値、`version` は 6.3 の 3 で記録した DB の版）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <15-hold-journal の名前>-db-r<印> \
     --max-allocated-storage <15-hold-journal の DbMaxAllocatedStorageGiB の値> \
     --backup-retention-period 35 --preferred-backup-window 19:00-19:30 --preferred-maintenance-window sat:20:00-sat:21:00 \
     --no-enable-performance-insights --apply-immediately
   ```

   11.5 の 1 の確かめ方の `apply` が `pending-reboot` の時だけ、11.5 の 3 と同じに再起動し（instance の名前は
   `<15-hold-journal の名前>-db-r<印>`）、`in-sync` になるのを待ちます。

   DB の管理者の secret が空の時だけ、次を実行します（値があり、その `KmsKeyId` が `<JournalKeyArn>` と同じなら何もしません。**別の鍵なら、
   ここで止めます**）。`available` に戻るのを待ちます（2 の待ちの命令。`available` 以外が出た時は、ここで止めます）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <15-hold-journal の名前>-db-r<印> \
     --manage-master-user-password --master-user-secret-kms-key-id <JournalKeyArn> --apply-immediately
   ```

4. 名前を入れ替えます（1 つ目の変更が終わってから、2 つ目を行います）。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <15-hold-journal の名前>-db --new-db-instance-identifier <15-hold-journal の名前>-db-ng-<印> --apply-immediately
   until s=$(aws rds describe-db-instances --db-instance-identifier <15-hold-journal の名前>-db-ng-<印> --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)
     case "$s" in available|failed|storage-full|restore-error|incompatible-*|inaccessible-*|insufficient-*) true ;; *) false ;; esac
   do sleep 30; done; echo "$s"
   ```

   1 つ目の最後に `available` が出てから、2 つ目を行います。

   ```bash
   aws rds modify-db-instance --db-instance-identifier <15-hold-journal の名前>-db-r<印> --new-db-instance-identifier <15-hold-journal の名前>-db --apply-immediately
   until s=$(aws rds describe-db-instances --db-instance-identifier <15-hold-journal の名前>-db --query 'DBInstances[0].DBInstanceStatus' --output text 2>/dev/null)
     case "$s" in available|failed|storage-full|restore-error|incompatible-*|inaccessible-*|insufficient-*) true ;; *) false ;; esac
   do sleep 30; done; echo "$s"
   ```

5. 15-hold-journal を、今の template のまま、`DbRestoreMark` を `<印>` にして、変更セットを見てから更新します。**DB の版を上げる版（2 章）を
   戻す時だけ**、「既存テンプレートを置き換える」で、6.1 で保存した `<15-hold-journal の名前>.yaml` にします（11.7 の 2 と同じ。B57）。`Db` が「変更」で「置換」が False で、
   他に何も出ないことを確かめます（他の物が出たら中止します）。更新の後、出力の `DbMasterSecretArn` が作った instance の secret と同じことと
   （B55）、drift の検出で差が無いことを確かめます（差が出た時は、戻す手順書の 5.6 の 5 の表のとおり、保全の記録の DB の値で合わせます）。

   ```bash
   aws cloudformation describe-stacks --stack-name <15-hold-journal の名前> --query "Stacks[0].Outputs[?OutputKey=='DbMasterSecretArn'].OutputValue" --output text
   aws rds describe-db-instances --db-instance-identifier <15-hold-journal の名前>-db --query 'DBInstances[0].MasterUserSecret.SecretArn' --output text
   aws cloudformation detect-stack-resource-drift --stack-name <15-hold-journal の名前> --logical-resource-id Db \
     --query 'StackResourceDrift.[StackResourceDriftStatus,PropertyDifferences[].[PropertyPath,DifferenceType,ExpectedValue,ActualValue]]' --output text
   ```

6. 11.8 の命令で、30-app の DB の event の通知が `<15-hold-journal の名前>-db` を指していることを確かめます（`-db-ng-<印>` を指していれば
   付け替えます）。
7. 次の日に、保全の記録の DB の 1 日 1 回の backup が、入れ替えた instance で続いていることを確かめます（B56。新しい復旧ポイントがあること）。

   ```bash
   aws backup list-recovery-points-by-backup-vault --backup-vault-name <保全の記録の DB の backup の置き場所> \
     --query 'RecoveryPoints[].[CreationDate,Status,ResourceArn]' --output text | sort
   ```

### 13.3 確かめる

11.4 の後の、旧い版の保全の記録の DB の移行用の task（`<JournalMigratorTaskDefinitionArn>`）で、6.2 と同じ形で `journal verify` を実行します。
業務の DB の instance が替わったので、`<業務の DB の server_uuid>` には 11.10 の 1 の新しい値を使います（host は同じ `<RDS の画面の host 名>`
です。戻す手順書の 14 章と同じ）。

```json
"command":["journal","verify","--mode=upgrade","--expect-host=<保全の記録の DB の host 名>","--expect-schema=privacy_journal","--app-db-host=<RDS の画面の host 名>","--app-server-uuid=<業務の DB の server_uuid>"]
```

- 終了 code が 0 で、証拠の `schema.latestVersion` が 6.2 の `<保全の記録の DB の今の版>` であること（13.2 を行ったかに関わらず）。
- 違う時（13.1 で戻さなかった時を含む）は、旧い版の app は保全の対象かを確かめられない削除を拒んだまま動きます。製品の提供元へ問い合わせます。
- 後で保全の記録の DB の命令（README の 7.6、DB の手順書の 8.6）を実行する時も、`--app-server-uuid` に 11.10 の 1 の新しい値を使います。

## 14. 外部への送信と、ID の巻き戻り

### 14.1 外部への送信

版上げの間（5 章から 10 章の 2 まで）は、定期の処理が止まり、利用者が入らないので、9 章で送る操作をしなければ、外へ出る物はありません。前の版へ
戻しても、送り直しも、外部システムへの取消しの知らせも要りません。

| 送信 | 版上げの間 | 前の版へ戻した時 |
|---|---|---|
| 通知の外への転送（社内の chat。管理者の画面で転送先を設定している時） | 溜まった通知は、定期の処理が止まっているので送らない。10 章の 2（戻した時は 11.12 の 1）の後に送られる。ただし、画面の操作で作られた通知は、その操作の直後に送られる（9 章で登録などの操作をした時だけ） | 6 章の後に作られた通知は、戻した DB に無い。9 章の操作で送られた通知は、社内の chat の読み手に、無い物として扱うよう知らせる |
| mail（請求書の送付・提案の mail など） | 自動では出ない（利用者が送る操作をした時だけ）。9 章では送らない | 9 章で送ってしまった物は、戻した DB では未送付。同じ物をもう一度送らない |
| 定期の管理の報告（使う時） | 止まる。10 章の 2 の後の、次の予定の時刻に作られる | 同じ（11.12 の 1 の後） |
| 外部システムへの送信（使う時） | 定期の処理が止まっているので送らない（閉じない。5 章の 2） | 送っていないので、外部システムへの知らせは要らない |
| 外部システムからの参照・受信（使う時） | 5 章の 2 で閉じ、全て拒む。外部システムには、止める間を事前に知らせる | 11.12 の 2 で開き直す |
| freee（使う時） | 定期の処理が止まっているので送らない | 同じ（11.12 の 1 の後） |

### 14.2 ID の巻き戻り

1. 利用者を入れる前に戻すなら、ID と番号の巻き戻りは、通常は起きません。DB を戻すと、表ごとの ID の続きと、請求書などの番号の続きが 6 章の時点の
   値に戻りますが、6 章の後に振られた ID と番号は、作業する端末の確かめ（9 章）の分だけで、外（利用者・顧客・外部システム・保全の記録）の誰も
   持っていないためです。定期の処理を止めているので、自動更新の草案などにも番号は振られていません。
2. 9 章の 5 で行が出た時（確かめの間に、登録・変更・削除をした時）だけ、11.11 の前に、旧い版の移行用の task で ID の続きを進めます（DB の手順書の
   11.1）。6.2 と同じ形で、command を次に替えます。

   ```json
   "command":["restore","advance-ids","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]
   ```

   - `--compare-host` は付けません。名前を変えた instance（`-db-ng-<印>`）は新しい版の表を持ち、この命令は同じ DB の版の DB としか比べないため
     （DB の手順書の 11.1）、余裕（1 億）だけで進めます。
   - 終了 code 0: 証拠の `schema.changes`（進めた表の数）を、15 章の表の下に書きます。
   - 終了 code 3 で、「app の全ての instance が止まっている」が不合格なら、11.2 の 1 で app が止まっていることを確かめ、5 分置いてから実行し直します。
     終了 code 6 なら、同じ命令をそのまま実行し直します。それ以外は、DB の手順書の 4 章に従います。
   - 確かめの間に添付した契約書の PDF は file system に残りますが、この命令の後は、どの契約にも付きません。確かめの間に顧客へ番号を渡して
     しまった請求書などは、戻す手順書の 9 章の 6 と 8 のとおりに扱います。
3. 利用者を入れた後は、14.3 に従います。

### 14.3 利用者を入れた後に問題が見つかった時

- まず、製品の提供元の直した版を受け取り、この手順書で、もう一度版を上げます。前の版へ戻すと、利用者を入れた後の全ての入力が失われます。
- それでも前の版へ戻すと業務の責任者が決めた時は、戻す手順書に従います。戻す時点は、5 章で app を止めた時刻から、7.3 で DB の更新を始めた時刻
  までの間です（その間、DB は変わっていません）。戻す手順書と違う所は、次のとおりです。
  - 戻す手順書の 6 章の前に、11.4 で 30-app を旧い版に戻し、戻す手順書の 6.2 の `verify` は旧い版の移行用の image で行います。
  - その時の 11.4 の 2・3 の「6.1 で保存した値」は、次のとおりに読み替えます。`SchedulerEnabled`・`FeatureEnablementAllowed`・`ClientCidr`・
    `ClientCidr2`・`ClientCidr3` は、戻す手順書の 4 章の 3 で変えた今の値のままにします（`FeatureEnablementAllowed` を `false` のままにしないと、
    戻した DB で開いていた機能が、閉じられないまま起動します）。10 章の後に変えた parameter（変えた記録がある物）も、今の値のままにします。
    11.4 の 3 の `diff` には、これらの行だけが出ます。
  - 戻す手順書の 10 章・11 章で、戻す手順書の 3.2 の表に控えた値へ戻す時も、旧い template に無い parameter（新しい版で増えた物）は、30-app に
    無いので戻しません。
  - 戻す手順書の 6.6 の 1 は、`--compare-host` を外して実行します（古い instance は新しい版の表を持ち、比べられません）。戻す手順書の 6.6 の 2 の
    一覧は作れないので、戻す手順書の 9 章の 3 の操作の一覧と、社内の記録から作ります。
  - 7.4 で保全の記録の DB の表を変えた版では、保全の記録の DB を戻せず（利用者の操作で記録が増えているため。13.1）、旧い版の app は、保全の対象か
    を確かめられない削除を拒み続けます。戻す前に、製品の提供元と扱いを決めます。

## 15. 所要時間の記録

### 15.1 記録の表

本番の作業と演習の両方で、この表に書きます。時刻は日本時間です。演習で測った値は、次の本番と演習の目安になります。

| # | 段 | 演習 1 の所要（本番の account） | 演習 2 の所要（検証用の account） | 本番の開始 | 本番の終了 | 本番の所要 | 担当 |
|---|---|---|---|---|---|---|---|
| 1 | 4 章 新しい一式を確かめ、image を写す（app を止める前） | − | | | | | |
| 2 | 5 章 止める（app を止めた時刻） | − | | | | | |
| 3 | 6 章 版上げの前の記録（6.3 の snapshot・6.4 の backup を含む） | | | | | | |
| 4 | 7.1〜7.2 stack と 30-app の更新 | − | | | | | |
| 5 | 7.3〜7.4 DB の更新（始めた時刻） | − | | | | | |
| 6 | 8 章 app を起動する | − | | | | | |
| 7 | 9 章 業務の確かめ（決めた時刻・決めた人） | − | | | | | |
| 8 | 10 章 利用者を入れた時刻 | − | | | | | − |
| − | 版上げの合計（2 から 8 まで） | − | | | | | |
| 9 | 11.1〜11.2 戻すと決めた時刻・決めた人・止める | − | | | | | |
| 10 | 11.3〜11.5 snapshot から作り、設定をそろえる（`available` まで） | | | | | | |
| 11 | 11.4 30-app を旧い版に戻す | − | | | | | |
| 12 | 11.6〜11.8 名前の入替え・10-data の更新・通知 | − | | | | | |
| 13 | 13 章 保全の記録の DB（戻す時） | − | | | | | |
| 14 | 11.10 旧い版の移行用の image で確かめる（14.2 の 2 を含む） | − | | | | | |
| 15 | 11.11 旧い版の app を起動する | − | | | | | |
| 16 | 11.12 利用者を入れた時刻 | − | | | | | − |
| − | 戻す合計（9 から 16 まで。11 は 10 と重ねてよい） | | | | | | |

次の値も、表の下に書きます: `<印>`・旧い版と新しい版・6.5 の記録・7.3 の `schema.appliedVersioned`・7.4 の `schema.appliedVersioned` と
`schema.appliedRepeatable`・9 章の 5 の件数・（戻した時）11.10 の `server.serverUuid` と `server.hostname`・`schema.uploads`・14.2 の 2 の
`schema.changes`。

### 15.2 作業の時間枠

利用者に知らせる時間枠（5 章の 1）は、**演習で測った値だけで決めます**（測っていない段の時間を、推測で埋めません）。

1. 版上げの合計と、戻す合計を足し、判断と連絡に掛かる時間を加えます。失敗した時に、同じ時間枠の中で前の版へ戻せるようにするためです。
2. 本番と同じ量の DB の snapshot を取る時間（表の 3）と、snapshot から作る時間（表の 10）は、演習 1 の値を使います。他の段は、演習 2 の値を
   使います。
3. DB の更新（表の 5）の時間は、表の data の量で変わり、検証用の account の少ない data では測れません。新しい一式の `CHANGELOG.md` に、大きな表の
   変更が書かれている時は、製品の提供元に目安を確かめ、その値を足します。
4. 時間枠に収まらない時は、業務の少ない日に作業を移すか、業務の責任者に時間枠を諮ります。判断の結果を、演習の記録（16.5）に残します。

## 16. 演習

新しい版を受け取る度に、本番の前に行います。演習は 2 つに分けます。

| 演習 | 場所 | 確かめること | 業務への影響 |
|---|---|---|---|
| 1 | 本番の account | 本番と同じ量の DB の snapshot を取る時間と、snapshot から DB を作る時間 | 無し（一時の snapshot と DB を作って消す。本番の DB は読むだけ） |
| 2 | 検証用の account | 4〜14 章の全ての段（版上げ → 失敗させる → snapshot から戻す → もう一度版上げ）と、README の付録B の B51〜B60 | 無し |

### 16.1 演習 1（本番の account。本番を止めない）

本番の app・DB・file は変えません。変えるのは、一時の snapshot と DB を作って消すことだけです。演習の印は日付の 8 桁です。

1. 本番の DB の snapshot を、6.3 の 2 の命令で、名前を `<10-data の名前>-drill-<日付>` に替えて取ります（app は止めません）。`available` までの
   時間を、15 章の表の 3 に書きます。
2. 11.3 と同じ命令で、1 の snapshot から一時の DB を作ります。所要時間を測るため、指定は本番と同じにし、次の 4 つだけを替えます。

   - `--db-instance-identifier <10-data の名前>-drill-<日付>`
   - `--db-snapshot-identifier <10-data の名前>-drill-<日付>`
   - `--deletion-protection` を `--no-deletion-protection` に替える
   - `--enable-cloudwatch-logs-exports error` を外す（log の置き場所を残さない）

   `available` までの時間を測ります。続けて、11.5 の 2 と 4 を一時の DB に行い（命令の `<10-data の名前>-db-r<印>` を
   `<10-data の名前>-drill-<日付>` に替える）、`available` に戻るまでの時間を足して、15 章の表の 10 に書きます。戻す手順書の 5.3 の 1 の命令で
   設定を表示し、結果を記録します（B51・B52 の確かめに使います）。
3. 一時の DB と snapshot を消します（業務の DB の写しです。その日のうちに消します）。

   ```bash
   aws rds delete-db-instance --db-instance-identifier <10-data の名前>-drill-<日付> --skip-final-snapshot --delete-automated-backups
   aws rds delete-db-snapshot --db-snapshot-identifier <10-data の名前>-drill-<日付>
   ```

4. 残った物が無いことを確かめます（何も出なければ済み。instance は消えるまで数分掛かります）。

   ```bash
   aws rds describe-db-instances --query "DBInstances[?contains(DBInstanceIdentifier, '-drill-')].DBInstanceIdentifier" --output text
   aws rds describe-db-snapshots --snapshot-type manual --query "DBSnapshots[?contains(DBSnapshotIdentifier, '-drill-')].DBSnapshotIdentifier" --output text
   ```

本番の account では、一時の DB で app を起動しません。1 つの 10-data に作れる 30-app は 1 つだけで（README の 1 章）、app の秘密の値と鍵、
file の置き場所は本番の物を共有するためです。app の起動と、前の版へ戻すことを含む確かめは、演習 2 で行います。

### 16.2 演習 2（検証用の account。通しの演習）

README の付録A の環境を、**旧い版**（本番と同じ版・同じ template・同じ parameter の形）で作り、受け取った新しい版へ上げます。

1. 準備: 画面から、案件などの data を入れ、file を数個受け取り、本番で使う追加の機能を開きます（保全を使うなら、15-hold-journal も作り、保全を
   1 件始めます）。15 分ほど置いて、file の backup が 1 つ以上あることを AWS Backup の画面で確かめます。
2. 4〜9 章を行い、各段の所要時間を 15 章の表に書きます。9 章では、14.2 の 2 を練習するため、案件を 1 件登録します（9 章の 5 で行が出ること）。
3. 9 章で「使えない」と決め（演習なので、不具合が無くても）、11 章で戻します。保全の記録の DB を使う時は、7.4 で表が変わらなかった時も、練習のため
   13.2 を行います（13.1 の確かめの一覧に行が無いことも確かめます）。
4. 戻した後、旧い版の app で、1 の data と file があり、2 で登録した案件が無いこと、14.2 の 2 の後に登録した data の ID が、2 で登録した案件の
   ID と重ならないことを確かめます。
5. もう一度 4〜10 章を行い、新しい版で利用者を入れるまでを通します（`<印>` は、3 の印と違う物にします。1 章）。
6. 12 章の片付けを行います（演習では、製品の提供元の調べを待たずに消してかまいません）。
7. README の付録B の B51〜B60 を確かめ、結果を記録します。違っていた点は、製品の提供元へ知らせます。

### 16.3 費用の注意

- 手で取った snapshot は、消すまで、容量の分だけ掛かります（12 章）。
- snapshot から作った instance・一時の DB は、通常の DB と同じく、動いている時間と容量の分だけ掛かります（2 つの AZ なら 2 台分）。名前を変えた
  instance は、12 章で消すまで掛かります（止めても、容量の分は掛かります）。
- 6.4 の file の backup は、保持期間の間、容量の分だけ掛かります。
- 演習 2 は、検証用の環境の全体の費用が掛かります。終わったら README の 10 章の順で消します。
- 金額は AWS の見積りの道具で確かめてください。

### 16.4 片付けの確認

演習の後に、次が残っていないことを確かめます。

- `<10-data の名前>-drill-<日付>` の instance と snapshot（演習 1）
- `-db-ng-`・`-db-r` で始まる instance と、`-pre-`・`-post-` で始まる手で取った snapshot（演習 2。環境を消さずに残す時）
- 10-data の `EnableOperationsTask` が `false`、30-app の `EnableDatabaseAdminTask`・`EnableOperationsTask` が `false`

### 16.5 結果の記録の書式

```text
製品を新しい版にする演習の記録
- 実施日 / 実施した人 / 確かめた人:
- 演習: 1（本番の account） / 2（検証用の account）
- 旧い版 / 新しい版:
- DB の容量（GiB） / instance class / 2 つの AZ か:
- 各段の所要時間: 15 章の表のとおり（表を添える）
- DB の更新の終了 code / schema.appliedVersioned（保全の記録の DB も）:
- 戻した後の verify の終了 code / product.version / schema.latestVersion / server.serverUuid が変わったか:
- uploads verify の schema.uploads（missing・old・recent・その他）:
- ID の続きを進める命令の終了 code / schema.changes:
- 付録B の確かめた点と結果（B51〜B60）:
- 片付けの確認（16.4）:
- 作業の時間枠の判断（15.2）と、その理由:
- 手順書と違った所・直す所:
```
