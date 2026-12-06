# RDS の証明書の束

`global-bundle.pem` は、AWS が公開している Amazon RDS の認証局（root CA）の証明書の束です。app と移行用の image は、これから作った
truststore（image の中の `/app/rds-ca/rds-ca.p12`）で、接続先の DB の証明書を検証します。公開されている証明書だけで、秘密鍵は入っていません。

| 項目 | 値 |
|---|---|
| 取得元 | `https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem` |
| 取得日 | 2026-11-30 |
| 大きさ | 174,560 byte |
| SHA-256 | `90a6f1a7978a1b1b096dca6c57511ca48d3b8cf052f8e704baf358f34ea2f21b` |
| 枚数 | 114（全て自己署名の root CA。期限は 2061 年から 2126 年） |
| 東京 region | `rds-ca-rsa2048-g1`（2061 年まで）、`rds-ca-rsa4096-g1`・`rds-ca-ecc384-g1`（2121 年まで） |

## 使い方

接続の URL に、次の3つを足します（`sslMode=VERIFY_IDENTITY` と一緒に使います）。

```
trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit
```

`changeit` は秘密ではありません（公開されている証明書だけの file を読むための決まった値です）。

## 更新の手順

AWS が新しい認証局を足した時（AWS の告知）と、試験が「1 年以内に切れる証明書」を表示した時に更新します。file の中身は手で直しません。

1. 上の取得元から download し、AWS の文書にある取得元と一致すること、TLS の証明書の検証に成功したことを確かめる。
2. 今の束との差（増えた・減った証明書の subject と fingerprint）を一覧にし、変更の記録に残す。
3. `global-bundle.pem` を置き換え、SHA-256 と枚数を、`Dockerfile`・この文書・`scripts/release/verify-release-image.sh`・
   `scripts/release/verify-migrator-image.sh`・試験（`RdsCaBundleTest`）で同時に更新する（1つでも違えば build か試験が失敗する）。
4. image を作り直して配備する。DB の側の認証局を替える（RDS の `ca-certificate-identifier`）のは、新しい image を配備した後にする。
