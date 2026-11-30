package com.ses.migrator;

import com.ses.config.ReleaseArtifactProfileGuard;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

/**
 * 動いている製品の JAR。納品する JAR の印（{@link ReleaseArtifactProfileGuard#MARKER}）と、印の付いた MANIFEST の製品の版・commit、
 * JAR の SHA-256。
 *
 * <p>migrator は印の無い JAR・class からの実行を拒む（開発の版で本番の DB を変えない）。外す引数・環境変数・system property は
 * 作らない。試験は、印を持つ MANIFEST を class path の先頭に足して動かす。</p>
 *
 * @param release   納品する JAR の印があるか。読めない MANIFEST は印が無いものとして扱う（拒む側）
 * @param jarSha256 1つの JAR から起動した時の SHA-256（class path が JAR 1つでなければ {@code null}）
 */
record MigratorBuild(boolean release, String version, String commit, String jarSha256) {

    private static final String VERSION = "SES-Product-Version";
    private static final String COMMIT = "SES-Product-Commit";

    static MigratorBuild detect(ClassLoader classLoader) {
        Attributes marked = markedAttributes(classLoader);
        return new MigratorBuild(marked != null, marked == null ? null : marked.getValue(VERSION),
                marked == null ? null : marked.getValue(COMMIT), jarSha256(System.getProperty("java.class.path", "")));
    }

    private static Attributes markedAttributes(ClassLoader classLoader) {
        Enumeration<URL> manifests;
        try {
            manifests = classLoader.getResources("META-INF/MANIFEST.MF");
        } catch (IOException unreadable) {
            return null;
        }
        while (manifests.hasMoreElements()) {
            try {
                URLConnection connection = manifests.nextElement().openConnection();
                connection.setUseCaches(false);
                try (InputStream in = connection.getInputStream()) {
                    Attributes attributes = new Manifest(in).getMainAttributes();
                    String value = attributes.getValue(ReleaseArtifactProfileGuard.MARKER);
                    if (value != null && "true".equalsIgnoreCase(value.strip())) {
                        return attributes;
                    }
                }
            } catch (IOException malformed) {
                // 依存 library の壊れた MANIFEST。印が無いものとして次を見る
            }
        }
        return null;
    }

    private static String jarSha256(String classPath) {
        if (classPath.isBlank() || classPath.contains(File.pathSeparator) || !classPath.endsWith(".jar")) {
            return null;
        }
        try (InputStream in = Files.newInputStream(Path.of(classPath))) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException unreadable) {
            return null;
        }
    }
}
