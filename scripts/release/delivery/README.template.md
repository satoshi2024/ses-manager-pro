# SES Manager Pro 納品物の一式

{{TRIAL_NOTICE}}| 項目 | 内容 |
|---|---|
| 版 | `{{VERSION}}` |
| 識別（commit） | `{{COMMIT}}` |
| 種類 | {{KIND}} |
| DB | {{DATABASE}}（DB の表の版 {{SCHEMA_VERSION}}、保全の記録の DB の表の版 {{JOURNAL_VERSION}}） |

自社の AWS に業務システムを入れるための一式です。source code・build の道具・Docker は要りません。

## 1. 中身

| 物 | 内容 |
|---|---|
{{CONTENTS}}

image は次の 3 つです。**digest は、自社の置き場所（ECR）へ写した後も変わりません。** 変わっていたら使わないでください。

| image | file | digest |
|---|---|---|
{{IMAGES}}

## 2. 最初にすること

1. この一式が、製品の提供元が作った物のままであることを確かめる（3 章）。
2. `cloudformation/README.md` の 1 章・2 章を読み、決めることと用意する物をそろえる。login の方式を `OIDC` にする時は、AWS に作る前に、
   `manual/admin-guide.md`（管理者の手順書）の 4.1 の値で、IdP に client を登録する。
3. `cloudformation/README.md` の 3 章の順に、AWS に作る。image の置き場所（20-registry）を作った後に、image を写す（4 章）。
4. DB を作る（`migrator/README.md`）。
5. 同じ 3 章の続きで、起動して最初の管理者で login する。
6. login した後の画面の作業（管理者の登録・二段階認証・single sign-on の登録・追加の機能の開放）は、`manual/admin-guide.md`（管理者の手順書）
   に従う。

`task-definitions/offline/` の照合の道具（PowerShell）は、値を入れる前の雛形を `-Mode Template` で、値を入れた JSON を `-Mode Actual` で
確かめます。移行用の task の `-Purpose Journal`・`-Purpose JournalAdmin`（保全の記録の DB 用）は、雛形が業務の DB 用と共通で、業務の DB の
secret を持つため、`-Mode Template` では通りません。保全の記録の DB 用の値を入れた JSON を `-Mode Actual` で確かめてください
（`migrator/README.md`）。

## 3. 受け取った一式を確かめる

製品の提供元から、**この一式とは別の経路で**（例: 一式は file の受渡しの service、鍵と指紋は契約の担当者どうしの連絡）、次の 3 つを受け取ります。

- 公開鍵の file
- 公開鍵の指紋（64 桁）
- zip の SHA-256（64 桁）

一式と一緒に届いた鍵や指紋では、確かめたことになりません。

### 3.1 展開する前

zip の SHA-256 が、受け取った値と同じことを確かめます。

```bash
sha256sum {{PACKAGE}}.zip
```

Windows では `Get-FileHash -Algorithm SHA256 {{PACKAGE}}.zip` です（値の大文字と小文字の違いは問いません）。

### 3.2 展開した後

道具そのものも一式の中にあるので、**先に、道具を使わずに** 2 つの命令で確かめます（CloudShell か Git Bash。openssl は 3.0 以上）。

```bash
cd {{PACKAGE}}
# 公開鍵の指紋。受け取った値と同じことを、目で見比べる
openssl pkey -pubin -in <公開鍵の file> -outform DER | sha256sum
# 「Signature Verified Successfully」と出る
openssl pkeyutl -verify -pubin -inkey <公開鍵の file> -rawin -in SHA256SUMS -sigfile SHA256SUMS.sig
# 何も出なければ、道具の file は一覧のとおり
grep -E ' (verify-delivery\.(sh|ps1)|push-image\.sh)$' SHA256SUMS | sha256sum --check --strict --quiet
```

次に、道具で全ての file を確かめます（一覧に無い file が紛れていないことも見ます）。

```bash
bash verify-delivery.sh --public-key <公開鍵の file> --public-key-sha256 <公開鍵の指紋>
```

Windows の PowerShell（5.1・7）では次のとおりです（Git for Windows に入っている openssl を使います）。

```powershell
powershell -ExecutionPolicy Bypass -File verify-delivery.ps1 -PublicKey <公開鍵の file> -PublicKeySha256 <公開鍵の指紋>
```

終了 code が 0 で、表示された版が、受け取った連絡の版と同じなら、確かめ終わりです。0 でなければ、一式を使わずに製品の提供元へ連絡してください。

公開鍵は版が変わっても同じです。変える時は、製品の提供元が、別の経路で新しい公開鍵と指紋を渡します。

## 4. image を自社の置き場所へ写す

`cloudformation/README.md` の 3.4（20-registry）を作った後に行います。bash と AWS CLI v2 だけを使います（Docker は要りません）。

```bash
bash push-image.sh --account <AWS account の 12 桁> --region <region> --registry <20-registry の stack の名前> --check-only   # 確かめるだけ
bash push-image.sh --account <AWS account の 12 桁> --region <region> --registry <20-registry の stack の名前>
```

- 接続している account・region・置き場所が指定と違う時、同じ名前の別の image がある時は、何も書かずに止まります。
- 途中で止まったら、原因を直して、同じ命令をもう一度実行します（写し終わった部分は飛ばします）。
- 名前（tag）は `{{TAG}}` です。置き場所の tag は上書きできない設定なので、同じ版を別の中身で写すことはできません。
- 試しの一式は tag の末尾が `-trial` で、署名がありません。署名の無い一式は `--allow-unsigned-trial` を付けなければ写しません（正式の一式には
  付けません）。試しの一式を本番の置き場所へ写さないでください。
- 最後に表示される 3 つの digest を、30-app の parameter（`AppImageDigest`・`MigratorImageDigest`・`ClamavImageDigest`）に写します。1 章の表と
  同じことを確かめてください。

要る権限: `ecr:DescribeRepositories`・`ecr:BatchCheckLayerAvailability`・`ecr:BatchGetImage`・`ecr:InitiateLayerUpload`・`ecr:UploadLayerPart`・
`ecr:CompleteLayerUpload`・`ecr:PutImage`（20-registry の 3 つの置き場所だけでよい）。docker login のための権限は要りません。

作業する場所:

- **CloudShell**: 保存される領域（home）は 1 GB なので、image（合計で約 {{SIZE_MIB}} MiB）を含む一式を展開すると足りないことがあります。zip を
  自社の S3 の bucket に置き、`aws s3 cp` で `/tmp` の下へ写して展開します（`/tmp` は CloudShell を閉じると消えます。`df -h /tmp` で空きを
  確かめてください）。
- **Windows の端末**: Git for Windows の Git Bash と AWS CLI v2 で動きます。一時的な file は、一番大きい部分の大きさだけ使います（場所は環境変数
  `TMPDIR` で変えられます）。

## 5. 困った時

| 起きたこと | すること |
|---|---|
| 3 章の確認が失敗する | 一式を使わない。受け取り直しても同じなら、製品の提供元へ連絡する |
| 4 章が「何も書いていません」と出て止まる | 出た文のとおりに直して、もう一度実行する |
| DB の作成・更新が失敗する | `migrator/README.md` の 6 章だけに従う |
| 製品の提供元へ連絡する時 | 表紙の版と識別、出た文、`migrator/README.md` の 5 章の証拠の行を送る。**password・鍵・token は送らない** |
