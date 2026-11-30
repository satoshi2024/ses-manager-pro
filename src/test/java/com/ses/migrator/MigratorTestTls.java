package com.ses.migrator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 実 MySQL の試験の TLS（使い捨ての認証局と server の証明書。JDK の keytool だけで作る）。MySQL が自動で作る証明書は host 名を
 * 持たず {@code sslMode=VERIFY_IDENTITY} を通らないため、接続する host 名の証明書を渡す。
 */
final class MigratorTestTls {

    static final String STORE_PASSWORD = "changeit";

    private final Path directory;

    private MigratorTestTls(Path directory) {
        this.directory = directory;
    }

    static MigratorTestTls create(Path directory, String host) throws Exception {
        Files.createDirectories(directory);
        MigratorTestTls tls = new MigratorTestTls(directory);
        String extra = host.equals("localhost") || host.equals("127.0.0.1") ? ""
                : host.matches("[0-9.]+") ? ",ip:" + host : ",dns:" + host;
        tls.keytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname",
                "CN=ses-migrator-test-ca", "-ext", "bc:critical=ca:true", "-keystore", "ca.p12", "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD);
        tls.keytool("-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname",
                "CN=ses-migrator-test-server", "-keystore", "server.p12", "-storetype", "PKCS12", "-storepass", STORE_PASSWORD);
        tls.keytool("-certreq", "-alias", "server", "-keystore", "server.p12", "-storepass", STORE_PASSWORD, "-file", "server.csr");
        tls.keytool("-gencert", "-alias", "ca", "-keystore", "ca.p12", "-storepass", STORE_PASSWORD, "-validity", "2", "-rfc",
                "-ext", "san=dns:localhost,ip:127.0.0.1" + extra, "-infile", "server.csr", "-outfile", "server-cert.pem");
        tls.keytool("-exportcert", "-alias", "ca", "-keystore", "ca.p12", "-storepass", STORE_PASSWORD, "-rfc", "-file", "ca.pem");
        tls.keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", "trust.p12", "-storetype", "PKCS12",
                "-storepass", STORE_PASSWORD);
        Files.writeString(directory.resolve("server-key.pem"), tls.privateKeyPem());
        return tls;
    }

    byte[] certificateAuthority() throws IOException {
        return Files.readAllBytes(directory.resolve("ca.pem"));
    }

    byte[] serverCertificate() throws IOException {
        return Files.readAllBytes(directory.resolve("server-cert.pem"));
    }

    byte[] serverKey() throws IOException {
        return Files.readAllBytes(directory.resolve("server-key.pem"));
    }

    /** URL に足す信頼の一覧（{@code FLYWAY_URL} が許す属性だけ）。 */
    String trustParameters() {
        return "&trustCertificateKeyStoreUrl=" + directory.resolve("trust.p12").toUri().toString().replace("%7E", "~")
                + "&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=" + STORE_PASSWORD;
    }

    private String privateKeyPem() throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(directory.resolve("server.p12"))) {
            store.load(in, STORE_PASSWORD.toCharArray());
        }
        Key key = store.getKey("server", STORE_PASSWORD.toCharArray());
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(key.getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    private void keytool(String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new IllegalStateException("試験の証明書を作れません: " + output);
        }
    }
}
