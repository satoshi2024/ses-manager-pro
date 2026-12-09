# 納品物の署名の鍵

企業へ渡す納品物（zip）の中の checksum の一覧 `SHA256SUMS` に、OpenSSL の Ed25519 で署名します（`SHA256SUMS.sig`）。署名は
`.github/workflows/release.yml` の署名の job が、`v*` の tag の push の時だけ行います（`sign-delivery.sh`）。その job だけが
Environment `release` を使い、署名の鍵（secret）を読めます。手動の実行（workflow_dispatch）は署名の無い「試し」で、secret を参照しない
別の job が固めます（名前の末尾が `-TRIAL-UNSIGNED`、image の tag の末尾が `-trial`）。検査の無い commit を手動の試しで動かさないで
ください（CI の check が全て success になった commit だけを指定します。そうでなければ release の job が止まります）。

| 物 | 置き場所 | 秘密か |
|---|---|---|
| 秘密鍵（PEM・passphrase なし） | GitHub の Environment `release` の secret `RELEASE_SIGNING_KEY` だけ（repository secret にしない）。repo・CI の log・手元の作業 directory に残さない | 秘密 |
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

- 秘密鍵に passphrase を付けません（GitHub の secret から、人の入力なしに使うため）。そのぶん、file と secret の扱いを下の 2 章のとおりにします。
- 秘密鍵の控えは、会社の秘密の保管の決まり（金庫・秘密の管理の service 等）に従って、offline で 1 つだけ持ちます。控えを持たない
  場合、失った時は 5 章の手順で鍵を替えます。

## 2. 秘密鍵を Environment `release` の secret に登録する

repository secret には置きません。repository secret は、どの branch・どの workflow の job からも読めるためです。Environment `release`
の secret にし、その deployment の規則で `v*` の tag だけに渡します。`release.yml` では、署名の job だけが `environment: release` を
持ち、その job は tag の push の時だけ動きます（起動の仕方と tag の名前だけで決め、手動の実行では動きません）。

### 2.1 Environment を作る

1. repository の Settings → Environments → New environment で、名前を `release` にします。
2. Deployment branches and tags を Selected branches and tags にし、Add deployment branch or tag rule で Ref type を Tag、Name pattern
   を `v*` にします。branch の規則は足しません（branch からの実行は、この Environment の secret を読めなくなります）。
3. 推奨: Required reviewers に、署名を承認する人を 1〜2 人入れ、Prevent self-review を有効にします。入れると、tag の push の後、
   承認されるまで署名の job が待ちます（build の job は待たずに動きます）。workflow は、reviewer が居ても居なくても同じように動きます。
   承認は tag を打ってから 7 日以内に行います（署名の前の一式は 7 日で消えます）。過ぎた時は、その release の実行を
   Re-run all jobs で build からやり直します（Re-run failed jobs では、消えた一式を取得できず直りません）。
4. 推奨: Allow administrators to bypass configured protection rules を外します（管理者も同じ規則で承認を受けます）。

### 2.2 secret を登録する

Environment `release` の画面の Environment secrets → Add environment secret で、名前を `RELEASE_SIGNING_KEY`、値を
`release-signing-key.pem` の中身全体（`-----BEGIN PRIVATE KEY-----` の行から `-----END PRIVATE KEY-----` の行まで）にします。
gh を使う時は、値を画面に出さずに登録できます。

```bash
gh secret set RELEASE_SIGNING_KEY --env release --repo <owner>/<repository> < release-signing-key.pem
# Environment の secret にあり、repository secret には無いことを確かめる（値は出ない）
gh secret list --env release --repo <owner>/<repository>
gh secret list --repo <owner>/<repository>
```

同じ名前の repository secret が残っていれば消します（`gh secret delete RELEASE_SIGNING_KEY --repo <owner>/<repository>`）。登録の後、
手元の `release-signing-key.pem` は、1 章の控えのほかは消します。値を chat・mail・issue・PR に貼りません。

### 2.3 `v*` の tag を作れる人を絞る（tag の ruleset）

deployment の規則は tag の名前しか見ないため、`v*` の tag を作れる人を ruleset で絞ります。

1. Settings → Rules → Rulesets → New ruleset → New tag ruleset で、名前を `release tags`、Enforcement status を Active にします。
2. Target tags → Add target → Include by pattern で `v*` を足します。
3. Rules で Restrict creations・Restrict updates・Restrict deletions を有効にします（tag を作る・動かす・消すことを、bypass の一覧の
   人だけに許します）。
4. Bypass list に、版を出すことを任された人（または team）だけを足します。
5. 確かめる: 一覧に無い人の `git push origin v<版>` が拒まれる。`gh api repos/<owner>/<repository>/rulesets` に、この ruleset がある。

### 2.4 source code の提供の申し出の会社名と宛先を設定する（repository の variables）

納品物の第三者の license の一覧（`THIRD-PARTY-NOTICES.txt`）の 4 節には、GPL 等の物の source code の提供の申し出（どなたからの求めにも
応じ、最後にその版を提供した日から少なくとも 3 年、保守を提供する期間がそれより長ければその間、媒体と送付の実費を超えない費用で提供する）
と、提供元の会社名と求めの宛先を書きます。この 2 つは repo に書かず、正式の版を作る前に repository の variables に入れます。

1. repository の Settings → Secrets and variables → Actions → Variables の Repository variables → New repository variable で、次の
   2 つを登録します（Environment の variables にはしません）。
   - `SOURCE_OFFER_PROVIDER`: 提供元の会社名（1 行）。
   - `SOURCE_OFFER_ADDRESS`: 求めの宛先。住所・部署・会社の連絡用の mail address 等（複数の行にしてよい）。個人の名前・個人の mail address
     は書きません。
2. gh を使う時は `gh variable set SOURCE_OFFER_PROVIDER --repo <owner>/<repository> --body "<会社名>"` 等で登録し、
   `gh variable list --repo <owner>/<repository>` で 2 つがあることを確かめます。複数の行の宛先は、画面の Value の欄で改行を入れるか、
   1 行ずつ書いた file から `gh variable set SOURCE_OFFER_ADDRESS --repo <owner>/<repository> < 宛先.txt` で登録します。file は BOM の
   無い UTF-8 で保存します（値の先頭に BOM（見えない文字 U+FEFF）が入ると、確かめの step で止まります。CRLF の改行は使えます）。

- 正式の版（`v*` の tag）は、どちらかが空（空白だけを含む）か、使えない文字（制御文字・双方向の制御文字等。宛先の行の区切りは改行だけ）を
  含むなら、最初の確かめの step（Check the version and the delivery sources）で、JAR と image を作る前に止まります（SBOM の step でも同じ
  ことを確かめます）。手動の試しは、無い物を「（正式の版では、…がここに入ります）」の置き換えの文にして続けます。
- build の job が一覧を作り、署名の job と試しの job が同じ値で作り直して byte で比べます。repository の variables はどの job からも同じ
  値で読めるので、この形にします。Environment `release` に同じ名前の variable を作ると、署名の job だけ値が変わり、照合で止まります。
- 値を変えた後に作った版から、一覧の文が変わります。前に渡した版の一覧は変わりません。

### 2.5 tag を打つ

1. main の CI（`ci.yml`）の 10 個の check（`scripts/release/required-checks.txt` の名前）が、tag を打つ commit で全て success になった
   ことを確かめます（GitHub の commit の画面、または `gh run list --workflow ci.yml --branch main --commit <40 桁の commit>`）。
2. その commit に `v<年>.<月>.<連番>` の tag を打って push します。
3. release の job が「CI の実行が終わっていない」「success でない」で止まった時は、新しい tag を打たず、CI の完了（失敗なら直して
   成功）を待ってから、その release の実行を re-run します（Re-run all jobs）。
4. Environment に reviewer を入れた時、承認は tag を打ってから 7 日以内に行います（署名の前の一式は 7 日で消えます）。過ぎた時は、その release の実行を
   Re-run all jobs で build からやり直します（Re-run failed jobs では、消えた一式を取得できず直りません）。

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
- 秘密鍵が漏れた（漏れたかもしれない）時: 直ちに Environment `release` の secret `RELEASE_SIGNING_KEY` を消し、新しい鍵に替えます。企業へ、漏れた鍵の指紋と、
  それを使わないことを連絡し、必要な版を新しい鍵で作り直して渡します。

## 6. 確かめ方（鍵を使わずに）

`bash scripts/release/verify-delivery-test.sh` は、試験の中で使い捨ての鍵を作り、署名と確認の両方を試します（鍵は終わると消え、
file に残りません）。
