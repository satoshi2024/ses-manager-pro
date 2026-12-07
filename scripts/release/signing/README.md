# 納品物の署名の鍵

企業へ渡す納品物（zip）の中の checksum の一覧 `SHA256SUMS` に、OpenSSL の Ed25519 で署名します（`SHA256SUMS.sig`）。署名は
`.github/workflows/release.yml` が、`v*` の tag の時だけ行います（`sign-delivery.sh`）。手動の実行（workflow_dispatch）は署名の無い
「試し」で、名前の末尾が `-TRIAL-UNSIGNED` になります。

| 物 | 置き場所 | 秘密か |
|---|---|---|
| 秘密鍵（PEM・passphrase なし） | GitHub の Actions の secret `RELEASE_SIGNING_KEY` だけ。repo・CI の log・手元の作業 directory に残さない | 秘密 |
| 公開鍵（PEM） | この directory の `release-signing-public-key.txt` | 秘密ではない |
| 公開鍵の指紋（DER の SHA-256。64 桁） | 企業への連絡と、配備の記録 | 秘密ではない |

`sign-delivery.sh` は、secret の秘密鍵が `release-signing-public-key.txt` と対でなければ署名しません（企業が持っている公開鍵で確かめ
られない一式を作らないため）。tag の時に secret か公開鍵が無ければ、release の job は失敗します。署名の後、job は同じ公開鍵で
`verify-delivery.sh` を動かし、確かめられることを見てから zip を保存します。

## 1. 鍵を作る（初めの 1 回。製品の提供元の担当者が自分の端末で行う）

OpenSSL 3.0 以上（Git for Windows の Git Bash・Linux・macOS の新しい版）で、**repo の外の**、自分だけが読める directory で行います。

```bash
umask 077
mkdir -p ~/ses-release-signing && cd ~/ses-release-signing
openssl genpkey -algorithm ed25519 -out release-signing-key.pem
openssl pkey -in release-signing-key.pem -pubout -out release-signing-public-key.txt
# 公開鍵の指紋（64 桁）。企業へ渡し、配備の記録に残す
openssl pkey -pubin -in release-signing-public-key.txt -outform DER | sha256sum
```

- 秘密鍵に passphrase を付けません（GitHub の secret から、人の入力なしに使うため）。そのぶん、file の扱いを下の 2 章のとおりにします。
- 秘密鍵の控えは、会社の秘密の保管の決まり（金庫・秘密の管理の service 等）に従って、offline で 1 つだけ持ちます。控えを持たない
  場合、失った時は 5 章の手順で鍵を替えます。

## 2. 秘密鍵を GitHub の secret に登録する

GitHub の repository の Settings → Secrets and variables → Actions → New repository secret で、名前を `RELEASE_SIGNING_KEY`、値を
`release-signing-key.pem` の中身全体（`-----BEGIN PRIVATE KEY-----` の行から `-----END PRIVATE KEY-----` の行まで）にします。
gh を使う時は、値を画面に出さずに登録できます。

```bash
gh secret set RELEASE_SIGNING_KEY --repo <owner>/<repository> < release-signing-key.pem
```

登録の後、手元の `release-signing-key.pem` は、1 章の控えのほかは消します。値を chat・mail・issue・PR に貼りません。

## 3. 公開鍵を repo に置く

1. `release-signing-public-key.txt` を、この directory（`scripts/release/signing/`）に写します。
2. 中身が公開鍵であることを確かめます: 1 行目が `-----BEGIN PUBLIC KEY-----` で、`PRIVATE` の語が無く、
   `openssl pkey -pubin -in scripts/release/signing/release-signing-public-key.txt -noout` が成功する。
3. branch で commit し、PR で main に入れます。`ReleaseWorkflowTest` が、この directory に README と公開鍵のほかの file が無いこと、
   公開鍵が Ed25519 の公開鍵の PEM であることを確かめます。

## 4. 企業へ公開鍵を渡す

公開鍵の file・公開鍵の指紋・zip の SHA-256（release の job が `<zip の名前>.sha256` として一緒に保存します）の 3 つを、**zip とは別の
経路**で渡します。例: zip は file の受渡しの service で送り、公開鍵の file と 2 つの値は契約の担当者どうしの連絡で送り、指紋は電話等で
読み合わせる。企業の手順は、納品物の `README.md` の 3 章です。

公開鍵は版が変わっても同じです。初回に 1 度渡せば、次の版からは zip の SHA-256 だけを別の経路で渡します。

## 5. 鍵を替える・漏れた時

- 替える時: 1〜3 章で新しい鍵を作り、secret と `release-signing-public-key.txt` を同じ時に替えます（片方だけ替えると、
  `sign-delivery.sh` が対でないとして止まります）。企業へ、新しい公開鍵と指紋を 4 章の経路で渡し、どの版から新しい鍵かを伝えます。
  前の版の一式は、前の公開鍵で確かめます。
- 秘密鍵が漏れた（漏れたかもしれない）時: 直ちに secret `RELEASE_SIGNING_KEY` を消し、新しい鍵に替えます。企業へ、漏れた鍵の指紋と、
  それを使わないことを連絡し、必要な版を新しい鍵で作り直して渡します。

## 6. 確かめ方（鍵を使わずに）

`bash scripts/release/verify-delivery-test.sh` は、試験の中で使い捨ての鍵を作り、署名と確認の両方を試します（鍵は終わると消え、
file に残りません）。
