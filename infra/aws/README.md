# AWS に置く（CloudFormation）

業務システムを、自社の AWS に置くための template と手順です。AWS の画面（マネジメントコンソール）と CloudShell だけで作業できます。
source code・build の道具・Terraform 等は要りません。template は自社の審査のために全て読める形にしてあり、Lambda・macro・入れ子の stack は
使っていません。

## 目次

1. 全体の形
2. 始める前に決めること・用意する物
3. 作る順番
4. parameter の意味
5. 秘密の値
6. 変えると作り直しになる物
7. 更新と設定の変更
8. 警報の一覧
9. backup と、DB を戻す時の注意
10. 消す時の注意
11. 費用の注意
12. 付録A 検証用の account での確認の手順
13. 付録B 実際の AWS で確かめる点

## 1. 全体の形

| stack | file | 作る物 | 作り直し |
|---|---|---|---|
| 00-network | `cloudformation/00-network.yaml` | VPC・subnet・NAT。**既にある VPC を使うなら作らない** | できる（中に何も無ければ） |
| 10-data | `cloudformation/10-data.yaml` | 鍵・DB・file・backup・秘密の値・log の置き場所 | **できない**（業務の data を持つ） |
| 20-registry | `cloudformation/20-registry.yaml` | image の置き場所 3 つ | 通常はしない |
| 30-app | `cloudformation/30-app.yaml` | app・入口（ALB・WAF）・警報・移行用の task | できる（data を持たない） |

- app は ECS Fargate の task 1 つで動きます（同時に 2 つは動かせません。入替えの間は短く止まります）。同じ task の中で、受け取った file を検査する
  ClamAV が動きます。
- DB は RDS for MySQL 8.4.13（2 つの AZ）、file は EFS です。DB の表は app ではなく、移行用の image（1 回だけ動く task）が作り、更新します。
- 30-app は 10-data と 20-registry の出力を読みます。30-app がある間、読まれている出力は変えられず、10-data と 20-registry は削除できません。

## 2. 始める前に決めること・用意する物

| 物 | 内容 |
|---|---|
| AWS account と region | 1 つの account・region に 1 組。検証用は別の account を推奨します |
| 作業する人の権限 | CloudFormation と、上の表の物を作る権限（IAM role の作成を含む）。作成の画面で「IAM リソースを作成する場合があることを承認」に印を付けます |
| host 名と証明書 | 利用者が開く host 名（例 `ses.example.com`）と、同じ region の ACM の証明書（DNS での検証なら自動で更新されます） |
| single sign-on（OIDC） | IdP に登録した client の id と secret、5 つの URL（issuer・authorization・token・jwks・userinfo）。IdP が二段階認証を必須にしていること |
| 納品された image | app・移行用・ClamAV の 3 つと、その digest の一覧 |
| 警報を受ける mail address | 運用の担当者に届く address（group の address を推奨） |
| network | 新しい VPC を作るか、既にある VPC を使うか（下） |

既にある VPC を使う時の条件:

- VPC と ALB の subnet の範囲が、10.0.0.0/8・172.16.0.0/12・192.168.0.0/16・100.64.0.0/10 の中にある。
- **ALB 専用の subnet が 2 つ**（別々の AZ。他の物を置かない）。app が「経路のヘッダーを信頼する範囲」になるためです。
- app 用の subnet が 2 つ（別々の AZ。NAT 等で外の 443 番へ出られる）。出る先は IdP・AWS の API（ECR・Secrets Manager・CloudWatch Logs）・
  ClamAV の署名の配布元・freee（使う時）・mail の server（使う時）です。
- DB 用の subnet が 2 つ（別々の AZ。外へ出る経路が無い）。
- VPC の DNS の 2 つの設定（DNS 解決・DNS ホスト名）が有効。

## 3. 作る順番

### 3.1 どの stack にも共通の注意

- 画面の「テンプレートファイルのアップロード」で作ります（30-app は大きいので、CLI で直接渡すことはできません）。
- **stack の名前は後から変えられません**。英小文字・数字・hyphen だけで付けます（例 `ses-prod-network`・`ses-prod-data`・`ses-prod-registry`・
  `ses-prod-app`）。DB・log・image の置き場所・秘密の値の名前は、stack の名前から作られます。
- 「スタックの失敗オプション」は、**「正常にプロビジョニングされたリソースを保持する」** を選びます。失敗した時に自動で取り消させず、原因を直して
  続けるためです（DB の作成には時間が掛かり、削除の保護も付いています。30-app では、取消しで旧い版の app が起動するのを防ぎます）。
- 10-data と 20-registry は、作成の画面の「スタックポリシー」に `stack-policy-10-data.json`・`stack-policy-20-registry.json` の中身を貼ります。
  作り直しと削除になる変更を、CloudFormation が拒むようになります。
- 作成の後に「削除保護」を有効にします（00-network・10-data・20-registry・30-app の全て）。

### 3.2 00-network（既にある VPC を使うなら飛ばす）

1. VPC の範囲を社内の network と重ならないように決めて作ります。
2. 出力の `AlbSubnetCidrs`・`NatPublicIps` を控えます（前者は 30-app に写し、後者は取引先や IdP の許可の一覧に使います）。

### 3.3 10-data

1. VPC と subnet を選び、DB の大きさを決めて作ります（20〜30 分ほど掛かります）。
2. 出力の `DbHost`・`DbMasterSecretArn` を控えます。
3. 5 章のとおりに、人が入れる秘密の値を入れます。

### 3.4 20-registry

1. 作ります（parameter はありません）。
2. 納品された 3 つの image を、**digest を変えずに** 出力の 3 つの置き場所へ写します。写した後、ECR の画面の digest が納品の一覧と同じことを
   確かめます（tag を付け直して push すると digest が変わることがあります）。

### 3.5 30-app（止めたまま作る）

1. `Phase` を `Bootstrap`、`DesiredCount` を `0`、`BootstrapExpiresAt` をとりあえず明日の時刻、`ClientCidr` を作業する端末の address（`/32`）にします。
2. 作った後、警報の mail address に **AWS からの確認の mail** が届きます。mail の中の link を開くまで、警報は届きません。
3. 出力の `AlbDnsName` を、社内の DNS に host 名（`PublicHostName`）の CNAME として登録します。

### 3.6 DB を作る

1. DB の schema と 2 つの利用者（`ses_migrator`・`ses_app`）を、DB の管理者（出力 `DbMasterSecretArn` の secret）で作ります。SQL は
   `ops/migrator/README.md` の 2.1 です。2 つの利用者の password は、Secrets Manager の `<10-data の名前>/db-migrator`・`<10-data の名前>/db-app` の
   値を使います。接続元には、app 用の subnet と、30-app の出力の `JobSecurityGroupId` を使います。
2. 移行用の image で表を作ります（手順・終了 code・証拠は `ops/migrator/README.md`）。値は 30-app の出力から取りますが、**`--expect-host` は
   RDS の画面で確かめた host 名を、人が書きます**（接続先の取違えを見つけるため）。

   ```bash
   aws ecs run-task --cluster <ClusterName> --launch-type FARGATE --task-definition <MigratorTaskDefinitionArn> \
     --network-configuration '<MigratorNetworkConfiguration>' \
     --overrides '{"containerOverrides":[{"name":"ses-migrator","command":["migrate","--mode=fresh","--expect-host=<RDS の画面の host 名>","--expect-schema=ses_manager_db"]}]}'
   ```

3. 終了 code が 0 であることを確かめ、log（出力の `MigratorLogGroupName`）の最後の行（証拠）を保存します。
4. **すぐに DB の snapshot を手で取ります**（RDS の画面の「スナップショットの取得」）。
5. file の置き場所（EFS）の最初の directory を、製品の手順書の「file の置き場所の初期化」に従って作ります。**作らずに app を起動しないでください**。

### 3.7 初回の起動

1. `BootstrapExpiresAt` を、これから 24 時間以内の時刻に書き直し、`DesiredCount` を `1` にして stack を更新します。
2. 作業する端末から `https://<PublicHostName>/login` を開き、初期管理者で login します。password は Secrets Manager の
   `<10-data の名前>/initial-admin` の値です。最初の login で変更を求められます。
3. 製品の手順書に従って、管理者の登録・二段階認証・IdP の登録と結び付けを行います。
4. 期限までに終わらなければ、新しい期限を書いて stack を更新します（app が起動し直します）。

### 3.8 初回の準備を終える

1. `Phase` を `Steady`、`BootstrapExpiresAt` を空、`BreakGlassUsernames` を緊急用の管理者 2 名、`ClientCidr` を利用者の範囲にして更新します。
2. single sign-on で login できることを確かめます。
3. 定期の処理を始める前に、DB の「最新の復元可能時刻」が 10 分以内であることと、AWS Backup の画面に file の復旧ポイントが 1 つ以上あることを
   確かめ、`SchedulerEnabled` を `true` にして更新します。
4. 初期管理者の password を変えた後は、`IncludeInitialAdminPassword` を `false` にできます。

`Steady` から `Bootstrap` へは戻しません（戻しても app は起動しません）。

### 3.9 入口の確認

作業する端末から次を確かめます（`<host>` は `PublicHostName`）。

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/login                       # 200（login の画面）
curl -s -o /dev/null -w '%{http_code}\n' http://<host>/login                        # 301（https への転送）
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/external-api/v1/ping        # 403 か 404
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/actuator/health             # 403 か 404
curl -s -o /dev/null -w '%{http_code}\n' https://<host>/actuator/prometheus         # 403 か 404
```

数日の間、WAF の log（出力の `WafLogGroupName`）で、正規の利用者の要求が 4 つのヘッダーの規則（`header-…`）に当たっていないことを確かめてから、
`ForwardedHeaderRuleAction` を `BLOCK` にします。その後は、次の 4 つが 403 になります。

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
| `AppSubnetA` | 必須 | app を動かす subnet（EFS の口もここに作る） |
| `AppSubnetB` | 必須 | 同じ。別の AZ |
| `DbSubnetA` | 必須 | DB を置く subnet |
| `DbSubnetB` | 必須 | 同じ。別の AZ |
| `DbInstanceClass` | `db.m7g.large` | DB の大きさ。後から変えられる（短く止まる） |
| `DbAllocatedStorageGiB` | `100` | DB の容量。後から増やせる（減らせない） |
| `DbMaxAllocatedStorageGiB` | `500` | 容量を自動で増やす上限 |
| `DbMultiAz` | `true` | 2 つの AZ に置く。本番は `true` のまま |
| `TrustDocumentWriterRoleArn` | 空 | 個人情報の保全の解除を使う時だけ、信頼文書を書く担当者の IAM role。その role には、出力の access point への mount と書込みの許可を自社で付ける |
| `LogRetentionDays` | `400` | app・移行用の task・WAF・DB の log を残す日数。DB を戻した後の照合に使うため、戻せる範囲（35 日）より長くする |

### 4.3 20-registry

parameter はありません。

### 4.4 30-app

| parameter | 既定 | 意味 |
|---|---|---|
| `DataStackName` | `ses-prod-data` | 10-data の stack の名前 |
| `RegistryStackName` | `ses-prod-registry` | 20-registry の stack の名前 |
| `VpcId` | 必須 | 10-data と同じ VPC |
| `AlbSubnetA` | 必須 | ALB 専用の subnet |
| `AlbSubnetB` | 必須 | 同じ。別の AZ |
| `AlbSubnetCidrs` | 必須 | 上の 2 つの subnet の範囲（例 `10.80.0.0/24,10.80.1.0/24`）。00-network の出力を写す。**間違えると login の画面が表示されない**。subnet の範囲をそのまま書く（途中の address を書くと app が起動しない） |
| `AppSubnetA` | 必須 | 10-data と同じ物 |
| `AppSubnetB` | 必須 | 10-data と同じ物 |
| `PublicHostName` | 必須 | 利用者が開く host 名。他の host 名の要求は 404 になる |
| `CertificateArn` | 必須 | 上の host 名の証明書（ACM、同じ region） |
| `AlbScheme` | `internet-facing` | `internal` は社内の network からだけ使う時。変えると ALB が作り直しになり、DNS の登録も変わる |
| `ClientCidr` | 必須 | 画面を開ける送信元の範囲。Bootstrap の間は作業する端末だけ |
| `ClientCidr2` | 空 | 同じ（2 つ目） |
| `ClientCidr3` | 空 | 同じ（3 つ目） |
| `ForwardedHeaderRuleAction` | `COUNT` | 経路を偽る 4 種類のヘッダーの扱い（3.9） |
| `RateLimitPerFiveMinutes` | `20000` | 同じ送信元からの 5 分間の要求の上限。超えた送信元は 403 になる |
| `MetricsScraperCidr` | 空 | 監視の server から計測値を読む時だけ、その送信元。空なら外から誰も読めない |
| `MetricsScraperUsername` | `metrics-scraper` | 計測値を読む機械用の利用者名（password は自動で作られる） |
| `AppImageDigest` | 必須 | app の image の digest（`sha256:` と 64 桁） |
| `MigratorImageDigest` | 必須 | 移行用の image の digest |
| `ClamavImageDigest` | 必須 | ClamAV の image の digest |
| `Phase` | 必須 | `Bootstrap`（初回の準備）か `Steady`（その後） |
| `DesiredCount` | `0` | app の数。`0`（停止）か `1`（稼働） |
| `BootstrapExpiresAt` | 空 | Bootstrap の時だけ。準備の期限（app を起動する時から 24 時間以内。例 `2026-01-31T18:00:00+09:00`） |
| `BreakGlassUsernames` | 空 | Steady の時だけ。single sign-on が使えない時の、緊急用の管理者 2 名 |
| `SchedulerEnabled` | `false` | 定期の処理（file の清掃・契約の更新・通知など）。通常の運用では `true` |
| `IncludeInitialAdminPassword` | `true` | 移行用の task に初期管理者の password を渡すか |
| `OidcIssuerUri` | 必須 | IdP の issuer。末尾の `/` の有無まで同じに書く |
| `OidcAuthorizationUri` | 必須 | IdP の authorization_endpoint |
| `OidcTokenUri` | 必須 | IdP の token_endpoint |
| `OidcJwkSetUri` | 必須 | IdP の jwks_uri |
| `OidcUserInfoUri` | 必須 | IdP の userinfo_endpoint |
| `OidcAcceptedMfaAmr` | 空 | IdP が二段階認証の時だけ返す `amr` の値。空なら既定（`mfa,otp,fido,fido2`） |
| `OidcAcceptedMfaAcr` | 空 | IdP が二段階認証の時だけ返す `acr` の値 |
| `MailEnabled` | `false` | mail を送るか |
| `SmtpHost` | 空 | mail の server |
| `SmtpPort` | `587` | mail の server の port（STARTTLS） |
| `MailFrom` | 空 | 送信元の mail address |
| `FreeeEnabled` | `false` | freee と連携するか |
| `FreeeClientId` | 空 | freee の client id |
| `FreeeRedirectUri` | 空 | freee に登録した redirect URI |
| `ClamavPrivateMirror` | 空 | 社内の署名の mirror（443 番） |
| `ClamavProxyServer` | 空 | 署名の取得に使う、認証の無い proxy |
| `ClamavProxyPort` | 空 | 上の proxy の port |
| `ClamavMaxSignatureAgeHours` | 空 | 署名の古さの上限（時間）。空なら 120 |
| `TaskSize` | `Standard` | `Standard`（2 vCPU・6 GiB）か `Large`（4 vCPU・14 GiB） |
| `AlarmEmail` | 空 | 警報を送る mail address |
| `DbFreeStorageAlarmGiB` | `20` | DB の空きがこれを下回ったら警報（GiB） |
| `DbConnectionsAlarm` | `60` | DB の接続の数がこれを超えたら警報 |
| `ResumeLedgerCopyAlignmentEnabled` | `false` | 経歴書の取込みの控えを、文書の保存の規則に合わせて処分の対象にするか。規則を決めるまで `false` |
| `PrivacyTrustAnchorFile` | 空 | 個人情報の保全の解除を使う時だけ。信頼文書の file |
| `PrivacyTrustMaxDocumentAge` | 空 | 信頼文書の有効な期間（5 分〜31 日。例 `7d`） |
| `FeatureEnablementAllowed` | `true` | 追加の機能の緊急の総スイッチ。`false` で起動すると、開いている追加の機能が全て閉じる |
| `QuiesceDisabledTicket` | 空 | 更新の一時停止の仕組みの不具合の時だけ、承認された変更の番号（`CHG-1234` の形） |

社内の proxy について: app 自身（IdP・freee・mail への通信）は proxy を使えません。app 用の subnet から直接外へ出られるようにしてください。
proxy を使えるのは ClamAV の署名の取得だけです。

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
| `db-app` | 自動 | `username`・`password` |
| `db-app-url` | 自動（秘密ではない。app の接続先） | `url` |
| `db-migrator` | 自動 | `username`・`password` |
| `initial-admin` | 自動 | `password` |
| `oidc` | **人が入れる（必須）** | `client_id`・`client_secret` |
| `smtp` | **人が入れる（mail を使う時）** | `username`・`password` |
| `freee` | **人が入れる（freee を使う時）** | `client_secret` |

人が入れる 3 つは、最初は値がありません。入れずに起動すると、task が「秘密の値を取れない」で止まります。

1. Secrets Manager の画面で secret を開き、「シークレットの値を取得する」→「シークレットの値を設定」を選びます。
2. 「プレーンテキスト」に JSON を貼ります（例: `{"client_id":"…","client_secret":"…"}`）。前後に空白や改行を入れません。
3. 値を変えた後は、ECS の画面で service の「新しいデプロイの強制」を行うと、app が新しい値で起動します。

注意:

- **自動で作られた値を、画面で書き換えたり「ローテーション」を有効にしたりしないでください**（暗号化した data が読めなくなります）。
- CloudShell で値を入れる時は、命令の履歴に値を残さないよう、画面から入れることを勧めます。
- DB の管理者（master）の password は、RDS が別の secret（出力の `DbMasterSecretArn`）で自動で管理し、定期に変わります。

## 6. 変えると作り直しになる物

次の物は、変えると AWS が **別の物を作り直します**。parameter にせず、template の中で固定するか、stack の名前から作っています。template の値を
書き換えないでください。3.1 の stack policy を貼ってあれば、誤って変えても CloudFormation が拒みます。

| 物 | 変えてはいけない値 | 作り直すとどうなるか |
|---|---|---|
| DB（`Db`） | 名前・種類・暗号化・鍵・port・subnet group・管理者の名前 | 空の DB になる（古い DB は snapshot が残る） |
| file（`FileSystem`） | 暗号化・鍵・性能の方式 | 空の file system になる（古い物は残る） |
| access point（`UploadsAccessPoint`・`PrivacyTrustAccessPoint`） | 置き場所・uid・gid | 別の directory を指す |
| 鍵（`DataKey`・`SecretsKey`） | 消さない・無効にしない | その鍵で暗号化した物が全て読めなくなる |
| backup の置き場所（`BackupVault`） | 名前・鍵 | 以前の backup が別の所に残る |
| 秘密の値 | 名前・自動で作る規則（`GenerateSecretString`） | 値が変わり、暗号化した data が読めなくなる。DB に接続できなくなる |
| log（`AppLogGroup` 等） | 名前 | 以後の log が別の所に出る |
| image の置き場所 | 名前・暗号化の方式 | 空になる |
| VPC | `VpcCidr` | 中の物が全て作り直しになる（使われている間は失敗する） |

DB の版（8.4.13）は、製品の新しい版で確かめた後に、製品の提供元が template ごと替えます。自動の版上げは無効にしてあります。

## 7. 更新と設定の変更

- 設定を変える時は、stack の「更新」で parameter を変えます。ECS や RDS の画面で直接変えないでください（次の更新で戻ります）。
- 更新の前に「変更セット」を作り、**「置換」が True の resource が無いこと**（30-app の task definition と、その入替え以外）を確かめます。
- 製品を新しい版にする時: (1) 新しい image を 20-registry の置き場所へ写す → (2) `DesiredCount` を `0` にして更新 → (3) DB の snapshot を手で
  取る → (4) 30-app を新しい template と digest で更新（`DesiredCount` は `0` のまま）→ (5) 移行用の task で `migrate --mode=upgrade` →
  (6) `DesiredCount` を `1` にして更新。(5) の後に旧い版の app は起動できません（戻すには (3) の snapshot から戻します）。
- DB の容量が自動で増えた後に 10-data を更新する時は、先に `DbAllocatedStorageGiB` を RDS の画面の今の大きさに合わせます（小さい値のままだと、
  容量を減らす変更と見なされて失敗することがあります）。
- **app の起動に失敗しても、旧い版へは自動で戻りません**。ECS は失敗として止まり、警報が出ます。log を見て原因を直し、もう一度更新します。

## 8. 警報の一覧

警報の名前は `<30-app の名前>-A01-…` の形です。`DesiredCount` が 0 の間、A13〜A18 は通知しません。

| 番号 | 意味 | まず見る所 |
|---|---|---|
| A01 | 同じ行の同時の更新がぶつかった（5 分に 5 回以上） | app の log の `errorCode=LOCK_CONFLICT`。続くなら製品の提供元へ |
| A02 | 更新が止まった、または仕組みが止められている | app の log の `errorCode=BACKUP_QUIESCE_…`。`FENCED` は DB への接続（停止・切替え・接続の数）を確かめる。DB が戻れば自動で戻る。`STARTUP_ABORT` は起動の中止 |
| A03 | 更新の一時停止の要求を拒んだ（30 分に 2 回以上） | app の log。DB を手で操作した人がいないか |
| A04 | 更新の一時停止の仕組みの警告 | app の log の `errorCode=BACKUP_QUIESCE_…` |
| A05 | 追加の機能を閉じる記録を DB に書けない | **app を再起動せず**、DB の状態を直す |
| A06 | 追加の機能が自動で閉じた | 画面「機能の開放」の理由 |
| A07 | 追加の機能の状態を読めない・評価できない | DB の状態。続くなら製品の提供元へ |
| A08 | 初回の準備の mode の記録が出た（Steady の間） | **身に覚えが無ければ、侵入を疑う**。承認した再開か確かめる |
| A09 | app が起動に失敗した | app の log の最後の ERROR（設定の誤り・DB の版の不一致など） |
| A10 | app の memory が足りない | `TaskSize` を `Large` にする。続くなら製品の提供元へ |
| A11 | ClamAV の署名が古い（48 時間以上） | 外への通信（NAT・proxy・mirror） |
| A12 | ClamAV の署名の取得・起動の警告が続く | app の log の `[ses-clamav] WARN`。その間、受け取った file は検査を待つ |
| A13 | 入口（ALB）の 5xx が多い | app が動いているか（A15〜A17） |
| A14 | app の 5xx が多い | app の log |
| A15 | app の状態の判定が不健康 | app の log・DB の状態 |
| A16 | 健康な app が無い | ECS の service の event |
| A17 | 動いている task が無い | ECS の service の event（image・秘密の値・起動の失敗） |
| A18 | task の memory が 90% を超えた | `TaskSize` を `Large` にする |
| A19 | DB の空きが少ない | `DbMaxAllocatedStorageGiB` |
| A20 | DB の CPU が高い | `DbInstanceClass`、遅い処理 |
| A21 | DB の接続が多い | 接続元。手作業の接続が残っていないか |
| A22 | DB の memory が少ない | `DbInstanceClass` |
| A23 | DB の disk の I/O の余裕が少ない | `DbInstanceClass` |
| A24 | DB の disk の通信の余裕が少ない | `DbInstanceClass` |
| A25 | 3 時間の間、file の backup が 1 つも終わっていない | AWS Backup の画面。作った直後は、最初の backup が終わるまで出る |
| A26 | file の backup が失敗した | AWS Backup の job の理由 |
| A27 | app の入替えに失敗した | ECS の service の event・app の log |
| A28 | 証明書の期限まで 30 日を切った | ACM の画面（自動の更新が止まっていないか） |

このほか、DB の event（切替え・停止・保守・復旧・容量）も同じ宛先に届きます。A01〜A04 と A09・A14 は、log に出る固定の語で数えます。

## 9. backup と、DB を戻す時の注意

| 対象 | 方法 | 戻せる範囲 |
|---|---|---|
| DB | RDS の自動 backup（35 日） | 5 分ほど前までの、任意の時点 |
| file | AWS Backup（1 時間ごとと、毎日 02:30。35 日） | 最後の backup まで（最大で 1 時間ほど前） |

DB を戻す時の手順は製品の手順書に従います。ここでは、間違えると取り返しが付かない点だけを書きます。

1. 先に `DesiredCount` を `0` にします。
2. 戻す DB には、**10-data の出力の `DbParameterGroupName`・`DbSubnetGroupName`・`DbSecurityGroupId` を必ず指定します**。parameter group を
   指定し忘れると、時刻が UTC になり、業務の日時が 9 時間ずれます。
3. 元の DB を別の名前に変えてから、戻した DB に元の名前を付けます（接続先が変わらないため、他の設定を直さずに済みます）。
4. **file は DB と一緒に戻しません**。戻した後に、DB から参照されているのに無くなった file だけを AWS Backup から取り出します。
5. 最初の起動は、`FeatureEnablementAllowed` を `false`、`SchedulerEnabled` を `false` にします。定期の処理を先に動かすと、戻した時点より後に受け取った
   file が「どこからも参照されていない」として消されます。
6. log（`AppLogGroupName`）で、戻した時点より後に行われた機能の開閉と、個人情報の削除を確かめ、必要ならやり直します。

## 10. 消す時の注意

- 30-app は data を持たないので、削除して作り直せます（入口の DNS の登録だけ変わります）。警報の暗号化の鍵は残るので、要らなければ KMS の画面で削除を
  予約します。
- 10-data を削除しようとしても、DB の削除の保護・stack の削除保護・30-app からの参照で止まります。**業務を終える時だけ**、順に外します。
- 10-data を削除しても、次の物は **残ります**: DB の最後の snapshot と自動 backup、EFS、鍵、backup、秘密の値、log。費用も掛かり続けます。
- **鍵と秘密の値は、残した snapshot・backup を読むために要ります**。先に消すと、二度と読めません。消す順番は、snapshot・backup・EFS →
  秘密の値 → 鍵です。法令や契約で決めた保存の期間が過ぎるまで消さないでください。
- 同じ stack の名前で作り直すと、残した物（log・秘密の値・backup の置き場所・image の置き場所）と名前が重なって失敗します。別の名前で作ります。
- 初期管理者の password（`initial-admin`）は、最初の login で変更した後、`IncludeInitialAdminPassword` を `false` にして 30-app を更新すれば、
  Secrets Manager の画面で削除してかまいません（template からは消さない）。

## 11. 費用の注意

使っていなくても掛かる主な費用: RDS（2 つの AZ で 2 台分）と storage、NAT gateway（`PerAz` は 2 つ）、Fargate の task、ALB、WAF、EFS と backup、
Secrets Manager（17 個と、DB の管理者の 1 個）、KMS の鍵（3 つ）、CloudWatch の警報（26 個）と log の保存。金額は AWS の見積りの道具で確かめてください。

- 検証の環境では、`DbMultiAz` を `false`、`NatGatewayMode` を `Single`、`DbInstanceClass` を小さくすると下がります（本番では使わない）。
- 検証が終わったら、10 章の「残る物」まで消さないと費用が続きます。
- `DesiredCount` を `0` にしても、止まるのは Fargate の費用だけです。

## 12. 付録A 検証用の account での確認の手順

本番で使う前に、検証用の account で一度通して確かめます。CloudShell だけで行えます（region は本番と同じにします）。

### A.1 作る前（AWS による template の検査）

```bash
# 4 つの file を CloudShell に上げてから、S3 経由で検査する（30-app は大きいため、直接は渡せない）
aws s3 mb s3://<検査用の bucket の名前>
for t in 00-network 10-data 20-registry 30-app; do
  aws s3 cp $t.yaml s3://<検査用の bucket の名前>/$t.yaml
  aws cloudformation validate-template --template-url https://<検査用の bucket の名前>.s3.<region>.amazonaws.com/$t.yaml
done
```

エラーが無く、parameter の説明と一覧が日本語で読めることを確かめます。

### A.2 変更セットで確かめる（作らずに見る）

1. 画面で stack を作る最後の所で「変更セットの作成」を選び、作られる物の一覧が 1 章と合うことを確かめます。
2. わざと誤った組合せ（例: `Phase` が `Bootstrap` で `SchedulerEnabled` が `true`、別の VPC の subnet）を書き、作る前に日本語の理由で拒まれることを
   確かめます。

### A.3 作って確かめる

3 章の順に作り、次を確かめます。

1. RDS の画面: parameter group が「同期中」、版が 8.4.13、公開なし、暗号化あり、自動 backup 35 日、削除の保護あり。
2. Secrets Manager の画面: 自動の 13 個に値があり、`oidc`・`smtp`・`freee` に値が無い。
3. 移行用の task: `help` → `migrate --mode=fresh` → `verify --mode=fresh` が終了 code 0。
4. ECS の画面: task の 2 つの container が動き、app が HEALTHY。`/tmp`・ClamAV の書込み先の権限の error が無い。EFS の mount に成功している。
5. 3.9 の入口の確認。host 名を変えた要求（`curl -k https://<AlbDnsName>/login`）が 404。
6. 警報: mail の確認が届く。SNS の画面の「メッセージの発行」で届く。`DesiredCount` が 1 の間に task を手で止め、A17 か A16 が届き、task が自動で
   起動し直す。
7. AWS Backup の画面: 1 時間以内に復旧ポイントができ、A25 が解ける。
8. 起動の失敗: `BootstrapExpiresAt` を過去の時刻にして更新し、旧い task へ戻らずに止まり、A09・A27 が届く。直して更新すると起動する。
9. 作り直しの保護: 10-data の stack の更新で `DbSubnetA` と `DbSubnetB` を入れ替えて変更セットを作り、DB が「置換」にならないことを確かめる（実行はしない）。
10. DB を任意の時点に戻し、9 章の点を確かめ、掛かった時間を記録する。
11. 最後に 10 章の順で消し、残った物が一覧のとおりであることを確かめる。

## 13. 付録B 実際の AWS で確かめる点

template は静的に検査してありますが、次の点は実際の AWS でだけ確かめられます。付録A の中で確かめ、違っていれば製品の提供元へ知らせてください。

| # | 確かめる点 | 違っていた時 |
|---|---|---|
| B1 | parameter・出力の日本語の説明と、`Rules` の日本語の理由が、画面で化けない | 表示だけの問題。動きは変わらない |
| B2 | parameter の形の検査（先読み・大文字小文字を区別しない指定）が、AWS でも同じに働く | 誤った値が通っても、app が起動を拒む |
| B3 | 自動で作る秘密の値が、英数字だけ・決めた長さ・1 つの key の JSON になる | 起動の時に、鍵の形の error で止まる |
| B4 | 空の値の環境変数（`BREAK_GLASS_USERNAMES` など）を ECS が受け付ける | task definition の登録で失敗する |
| B5 | parameter group の全ての値を RDS が受け付け、`time_zone`・`log_bin_trust_function_creators`・`require_secure_transport` が効く | 移行用の image が検査で拒む |
| B6 | RDS に版 8.4.13 があり、`db.m7g.large` と `rds-ca-rsa2048-g1` が region で使える | 作成で失敗する |
| B7 | EFS の policy に許可（Allow）が無くても、task role の許可だけで mount できる。条件 `aws:PrincipalArn` が評価される | app が EFS を mount できない／一覧に無い role も IAM の許可があれば mount できる |
| B8 | EFS の access point の親の directory（`/ses-manager/files` など）が自動で作られる | mount で失敗する |
| B9 | Fargate で、書込み先（`/tmp` と ClamAV の 4 つ）の owner が image の指定のとおりになる | app・ClamAV が起動しない |
| B10 | AWS Backup が、直接指定した EFS を「サービスのオプトイン」の設定に依らず取る。metric `NumberOfBackupJobsCompleted` に vault の次元がある | A25 が鳴り続ける |
| B11 | WAF の「ヘッダーの長さが 0 以上」が、ヘッダーのある要求だけに当たる | 全ての要求が当たる／当たらない（`COUNT` の間に log で分かる） |
| B12 | WAF の log を CloudWatch Logs へ書く許可が自動で付く | WAF の log の作成で失敗する |
| B13 | 暗号化した SNS topic に、CloudWatch・EventBridge・RDS の通知が届く | 警報の mail が届かない |
| B14 | `AWS/ECS` の `CPUUtilization` の件数が、task が 0 の時に途切れる（A17） | A17 が鳴らない（A16 で分かる） |
| B15 | ALB の削除と作り直し・`Scheme` の変更の動き | 手で消す必要がある |
| B16 | 最初の作成に失敗した時、`RetainExceptOnCreate` の物が残らない（DB は削除の保護で残る） | 残った物を手で消してから作り直す |
| B17 | stack policy が、作り直しと削除を実際に拒む | 変更セットの「置換」を必ず見る |
| B18 | app・移行用の image が、RDS の証明書の認証局を信頼して接続できる | 移行用の task が終了 code 8 で終わる |
| B19 | AWS Backup が、EFS と backup の置き場所の鍵を使える（EFS の policy の拒否が backup を妨げない） | A25・A26 が鳴る |
| B20 | log の語の検索（「どれか」の `?` と、除く `-`）が働く。検証用の app の log に語を出して A01 等が鳴る | 警報が鳴らない／鳴り続ける |
| B21 | 初めて ECS・ALB・RDS・AWS Backup を使う account で、AWS の service 用の role が自動で作られる | 作成に失敗する（もう一度更新すると通ることがある） |
| B22 | ECS の service の作成・更新が、`DesiredCount` が 0 の時にすぐ終わり、1 の時は起動の成功を待つ | stack の更新が終わらない |
| B23 | EFS の mount target と RDS の security group の規則が、app の起動より前にできている | 最初の起動だけ失敗する |
| B24 | DB の容量が自動で増えた後の 10-data の更新が、容量を減らす変更と見なされない | 更新に失敗する（7 章） |
