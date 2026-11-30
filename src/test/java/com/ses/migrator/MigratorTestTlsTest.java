package com.ses.migrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/** 実 MySQL の試験に渡す TLS の部品（Docker 不要）。認証局・host 名・鍵の組が正しくなければ、実 MySQL の試験は接続で失敗する。 */
class MigratorTestTlsTest {

    @TempDir
    Path work;

    @Test
    void serverの証明書は認証局が署名し接続するhost名を持ち鍵と組になる() throws Exception {
        MigratorTestTls tls = MigratorTestTls.create(work.resolve("tls"), "172.17.0.1");
        X509Certificate authority = certificate(tls.certificateAuthority());
        X509Certificate server = certificate(tls.serverCertificate());

        server.verify(authority.getPublicKey());
        assertThat(authority.getBasicConstraints()).as("認証局の証明書").isNotNegative();
        assertThat(server.getSubjectAlternativeNames().stream().map(name -> String.valueOf(name.get(1))))
                .containsExactlyInAnyOrder("localhost", "127.0.0.1", "172.17.0.1");
        String pem = new String(tls.serverKey(), StandardCharsets.US_ASCII);
        assertThat(pem).startsWith("-----BEGIN PRIVATE KEY-----\n").endsWith("-----END PRIVATE KEY-----\n");
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", ""));
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        assertThat(key.getModulus()).isEqualTo(((RSAPublicKey) server.getPublicKey()).getModulus());

        // 信頼の一覧の URL は、接続先の URL の検査を通る形である
        JdbcTarget target = JdbcTarget.parse("jdbc:mysql://localhost:3306/ses_x?sslMode=VERIFY_IDENTITY" + tls.trustParameters()
                + "&serverTimezone=Asia/Tokyo", "localhost", "ses_x");
        assertThat(target.trustStorePassword()).isEqualTo(MigratorTestTls.STORE_PASSWORD);
    }

    private static X509Certificate certificate(byte[] pem) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(pem));
    }
}
