package com.ses.migrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code net preflight}: app を起動する前に、app が使う相手（DB・IdP・mail・ウイルスの検査・外の HTTPS）と file の保存先へ、この network から届くかを
 * 確かめる。DB を変えず、秘密を1つも送らない（{@link NetProbe}）。引数で求められた物だけを確かめ、求められていない物は「確かめていない」と記録する。
 */
final class NetPreflight implements MigratorCommand {

    static final String OIDC = "oidc-issuer";
    static final String SMTP = "smtp";
    static final String SMTP_TLS = "smtp-tls";
    static final String CLAMD = "clamd";
    static final String HTTPS = "https";
    static final Duration TIMEOUT = Duration.ofSeconds(10);
    /** 1つの確認の全体の上限（少しずつ返し続ける相手や、返らない file system で止まり続けない）。 */
    static final Duration OVERALL = Duration.ofSeconds(60);

    private static final Logger log = LoggerFactory.getLogger(NetPreflight.class);
    private static final String GROUP = "network";
    private static final String STARTTLS = "starttls";
    private static final String IMPLICIT = "implicit";
    private static final Pattern ENDPOINT = Pattern.compile("([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?):([0-9]{1,5})");
    private static final Set<String> PROXIES = Set.of("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY");

    private final Map<String, String> processEnvironment;

    NetPreflight() {
        this(System.getenv());
    }

    NetPreflight(Map<String, String> processEnvironment) {
        this.processEnvironment = processEnvironment;
    }

    @Override
    public String name() {
        return "net preflight";
    }

    @Override
    public Set<String> options() {
        return Set.of(JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA, OIDC, SMTP, SMTP_TLS, CLAMD, HTTPS, UploadsCommands.ROOT);
    }

    @Override
    public Set<String> environment() {
        return Set.of(MigratorEnvironment.URL, MigratorEnvironment.APP_USER, MigratorEnvironment.APP_PASSWORD);
    }

    @Override
    public String usage() {
        return "net preflight [--expect-host=<DB の host> --expect-schema=<schema>] [--oidc-issuer=<IdP の issuer>] [--smtp=<host:port> "
                + "[--smtp-tls=starttls|implicit]] [--clamd=<host:port>] [--https=<https の URL>] [--uploads-root=<保存先の path>]\n"
                + "      app が使う相手へ、この network から届くかを確かめる（1つ以上を指定する。秘密を送らず、DB を変えない）";
    }

    @Override
    public String execute(MigratorContext context) throws MigratorException {
        MigratorArguments arguments = context.arguments();
        if (arguments.options().isEmpty()) {
            throw usage(name() + " には、確かめる相手を1つ以上指定します");
        }
        MigratorEvidence evidence = context.evidence();
        // 引数の誤りは、1つも接続する前に全て見つける
        JdbcTarget database = arguments.optional(JdbcTarget.EXPECT_HOST) == null && arguments.optional(JdbcTarget.EXPECT_SCHEMA) == null ? null
                : JdbcTarget.of(context);
        URI issuer = url(arguments, OIDC);
        URI outside = url(arguments, HTTPS);
        Matcher smtp = endpoint(arguments, SMTP);
        Matcher clamd = endpoint(arguments, CLAMD);
        String smtpTls = arguments.optional(SMTP_TLS);
        if (smtpTls != null && (smtp == null || !Set.of(STARTTLS, IMPLICIT).contains(smtpTls))) {
            throw usage("--" + SMTP_TLS + " は、--" + SMTP + " と一緒に " + STARTTLS + " か " + IMPLICIT + " を書きます");
        }
        Path uploads = path(arguments);
        NetProbe probe = new NetProbe(defaultTls(), TIMEOUT);

        log.info("相手へ届くかを確かめます（秘密は送りません）");
        if (database == null) {
            skipped(evidence, "DB");
        } else {
            NetProbe databaseProbe = new NetProbe(trust(database), TIMEOUT);
            probe(evidence, "DB へ、証明書を検証した暗号化の通信で届く（login はしない）", "DB の security group・subnet の route・DNS と、証明書の認証局（FLYWAY_URL の "
                    + "trustCertificateKeyStoreUrl）を確かめてください", () -> databaseProbe.mysql(database.host(), database.port()));
        }
        if (issuer == null) {
            skipped(evidence, "IdP");
        } else {
            probe(evidence, "IdP の設定と鍵を取れ、発行者が一致する", "外への route（NAT など）・firewall・proxy と、IdP の issuer の値を確かめてください",
                    () -> probe.oidc(issuer));
        }
        if (smtp == null) {
            skipped(evidence, "mail");
        } else {
            boolean implicit = IMPLICIT.equals(smtpTls);
            probe(evidence, "mail の server へ、証明書を検証した暗号化の通信で届く（login・送信はしない）", "外への route・firewall（送信の port の制限）と、mail の server の"
                    + "暗号化の方式（--" + SMTP_TLS + "）を確かめてください", () -> probe.smtp(smtp.group(1), Integer.parseInt(smtp.group(2)), implicit));
        }
        if (clamd == null) {
            skipped(evidence, "ウイルスの検査（app と同じ task の中で動かす構成では、この命令からは確かめられない）");
        } else {
            probe(evidence, "ウイルスの検査が応答する", "ウイルスの検査の service が動いていること、security group を確かめてください",
                    () -> probe.clamd(clamd.group(1), Integer.parseInt(clamd.group(2))));
        }
        if (outside == null) {
            skipped(evidence, "外への HTTPS");
        } else {
            probe(evidence, "外の HTTPS へ、証明書を検証して届く", "外への route（NAT など）・firewall・proxy を確かめてください", () -> probe.https(outside));
        }
        if (uploads == null) {
            skipped(evidence, "file の保存先への書込み");
        } else {
            probe(evidence, "file の保存先に書き、読み、消せる", "EFS の mount target・security group・access point・task role を確かめてください",
                    () -> NetProbe.efs(uploads));
        }
        Set<String> proxies = new TreeSet<>(processEnvironment.keySet().stream().map(name -> name.toUpperCase(java.util.Locale.ROOT))
                .filter(PROXIES::contains).toList());
        evidence.observe(GROUP, "proxy の環境変数", proxies.isEmpty() ? "無い" : String.join("、", proxies)
                + "（app と移行用の image は、この環境変数を使わない。proxy の無い route で届く必要がある）");
        DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "届かない相手があります");
        return "指定された相手の全てに届きました";
    }

    interface Body {
        String run() throws IOException;
    }

    /** 全体の上限を付けて実行する（上限を越えたら、待つのをやめて不合格にする）。 */
    static String limited(Body body, Duration limit) throws IOException {
        FutureTask<String> task = new FutureTask<>(body::run);
        Thread thread = new Thread(task, "ses-net-probe");
        thread.setDaemon(true);
        thread.start();
        try {
            return task.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            task.cancel(true);
            throw new NetProbe.Unexpected("確認が " + limit.toSeconds() + " 秒で終わらない");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new NetProbe.Unexpected("中断された");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof IOException io) {
                throw io;
            }
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(failure.getCause());
        }
    }

    private static void probe(MigratorEvidence evidence, String title, String fix, Body body) {
        String observed;
        boolean ok = false;
        try {
            observed = limited(body, OVERALL);
            ok = true;
        } catch (NetProbe.Unexpected unexpected) {
            observed = unexpected.getMessage();
        } catch (SocketTimeoutException late) {
            observed = "応答が " + TIMEOUT.toSeconds() + " 秒で来ない";
        } catch (IOException | RuntimeException failure) {
            // 例外の message は相手の応答や path を含み得るため使わない
            observed = reason(failure) + "（" + SafeFailure.describe(failure) + "）";
        }
        evidence.check(GROUP, title, ok, observed, fix);
    }

    private static String reason(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 8; current = current.getCause(), depth++) {
            String type = current.getClass().getName();
            if (type.startsWith("javax.net.ssl.") || type.startsWith("java.security.cert.") || type.startsWith("sun.security.")) {
                return "通信の暗号化か、証明書（認証局・名前・期限）の検証に失敗した";
            }
            if (type.equals("java.net.UnknownHostException") || type.equals("java.nio.channels.UnresolvedAddressException")) {
                return "名前を解決できない";
            }
            if (type.equals("java.net.ConnectException") || type.equals("java.net.NoRouteToHostException")) {
                return "接続できない";
            }
        }
        return "確かめられない";
    }

    private static void skipped(MigratorEvidence evidence, String what) {
        evidence.observe(GROUP, what, "確かめていない（引数で求められていない）");
    }

    private static URI url(MigratorArguments arguments, String option) throws MigratorException {
        String value = arguments.optional(option);
        try {
            return value == null ? null : NetProbe.uri(value);
        } catch (NetProbe.Unexpected invalid) {
            throw usage("--" + option + " は " + invalid.getMessage());
        }
    }

    private static Matcher endpoint(MigratorArguments arguments, String option) throws MigratorException {
        String value = arguments.optional(option);
        if (value == null) {
            return null;
        }
        Matcher matcher = ENDPOINT.matcher(value);
        if (!matcher.matches() || Integer.parseInt(matcher.group(2)) < 1 || Integer.parseInt(matcher.group(2)) > 65_535) {
            throw usage("--" + option + " は host:port だけを書きます");
        }
        return matcher;
    }

    private static Path path(MigratorArguments arguments) throws MigratorException {
        String value = arguments.optional(UploadsCommands.ROOT);
        if (value == null) {
            return null;
        }
        try {
            Path path = Path.of(value);
            if (path.isAbsolute() && path.normalize().equals(path) && path.getParent() != null) {
                return path;
            }
        } catch (InvalidPathException invalid) {
            // 下で拒む
        }
        throw usage("--" + UploadsCommands.ROOT + " は、保存先を mount した絶対 path を書きます（例 /app/uploads）");
    }

    private static SSLContext defaultTls() throws MigratorException {
        try {
            return SSLContext.getDefault();
        } catch (GeneralSecurityException failure) {
            throw new MigratorException(MigratorExit.CONNECTION_FAILED, "通信の暗号化を準備できません（" + SafeFailure.describe(failure) + "）");
        }
    }

    /** DB の接続と同じ信頼の一覧（URL の {@code trustCertificateKeyStoreUrl}。無ければ既定）。 */
    static SSLContext trust(JdbcTarget target) throws MigratorException {
        String location = parameter(target.url(), "trustCertificateKeyStoreUrl");
        if (location == null) {
            return defaultTls();
        }
        try (InputStream in = Files.newInputStream(Path.of(URI.create(location)))) {
            String type = parameter(target.url(), "trustCertificateKeyStoreType");
            KeyStore store = KeyStore.getInstance(type == null ? "JKS" : type);
            String password = target.trustStorePassword();
            store.load(in, password == null ? null : password.toCharArray());
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return context;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException failure) {
            throw new MigratorException(MigratorExit.CONNECTION_FAILED, "FLYWAY_URL の trustCertificateKeyStoreUrl の file を読めません（"
                    + SafeFailure.describe(failure) + "）");
        }
    }

    private static String parameter(String url, String name) {
        return List.of(url.substring(url.indexOf('?') + 1).split("&")).stream().filter(pair -> pair.startsWith(name + "="))
                .map(pair -> pair.substring(name.length() + 1)).findFirst().orElse(null);
    }

    private static MigratorException usage(String message) {
        return new MigratorException(MigratorExit.USAGE, message);
    }
}
