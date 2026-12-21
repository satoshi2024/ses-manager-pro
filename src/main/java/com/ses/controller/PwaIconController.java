package com.ses.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PWA用PNGアイコン（#885）の配信。
 *
 * <p>図柄は {@code /favicon.svg}（角丸の濃紺背景＋3本バー）と同一で、PNGは
 * バイナリアセットとして持たずここで生成する。図柄の単一ソースを保ち、
 * サイズ違い（192/512/180、maskable）でも描画がずれないようにするため。</p>
 *
 * <p>{@code /img/**} は SecurityConfig で permitAll のため未認証でも取得できる
 * （ホーム画面追加・インストール判定はログイン前に走る）。</p>
 */
@Controller
public class PwaIconController {

    private static final Color BACKGROUND = new Color(0x0d, 0x15, 0x26);
    private static final Color[] BARS = {
            new Color(0x22, 0xc5, 0x5e),
            new Color(0x38, 0xbd, 0xf8),
            new Color(0xa7, 0x8b, 0xfa),
    };
    // favicon.svg の viewBox 64 に対するバー配置（x, 高さ）。y は全て 16、幅 11、角丸 3。
    private static final double[][] BAR_GEOMETRY = {{12, 32}, {26.5, 24}, {41, 18}};

    private final Map<String, byte[]> cache = new ConcurrentHashMap<>();

    @GetMapping("/img/icon-192.png")
    public ResponseEntity<byte[]> icon192() {
        return png("icon-192", 192, false, false);
    }

    @GetMapping("/img/icon-512.png")
    public ResponseEntity<byte[]> icon512() {
        return png("icon-512", 512, false, false);
    }

    @GetMapping("/img/icon-maskable-192.png")
    public ResponseEntity<byte[]> iconMaskable192() {
        return png("icon-maskable-192", 192, true, true);
    }

    @GetMapping("/img/icon-maskable-512.png")
    public ResponseEntity<byte[]> iconMaskable512() {
        return png("icon-maskable-512", 512, true, true);
    }

    @GetMapping("/img/apple-touch-icon.png")
    public ResponseEntity<byte[]> appleTouchIcon() {
        // iOSは角を自前で丸めるため全面背景・不透明にする。
        return png("apple-touch-icon", 180, true, false);
    }

    private ResponseEntity<byte[]> png(String name, int size, boolean fullBleed, boolean maskable) {
        byte[] body = cache.computeIfAbsent(name, key -> renderPng(size, fullBleed, maskable));
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic())
                .body(body);
    }

    /**
     * favicon.svg と同じ図柄を PNG バイト列に描画する。
     *
     * @param size      一辺のピクセル数
     * @param fullBleed 背景を全面に敷く（maskable / apple-touch-icon）か、角丸＋透明四隅（any）か
     * @param maskable  図柄を80%に縮小して安全領域内に余白を確保するか
     */
    public static byte[] renderPng(int size, boolean fullBleed, boolean maskable) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double scale = size / 64.0;
            g.setColor(BACKGROUND);
            if (fullBleed) {
                g.fillRect(0, 0, size, size);
            } else {
                double radius = 14 * scale;
                g.fill(new RoundRectangle2D.Double(0, 0, size, size, radius * 2, radius * 2));
            }
            // maskable はトリミングで欠けないよう図柄を中央80%へ収める。
            double motifScale = maskable ? 0.8 : 1.0;
            double offset = (1.0 - motifScale) * size / 2.0;
            for (int i = 0; i < BARS.length; i++) {
                double x = offset + BAR_GEOMETRY[i][0] * scale * motifScale;
                double y = offset + 16 * scale * motifScale;
                double w = 11 * scale * motifScale;
                double h = BAR_GEOMETRY[i][1] * scale * motifScale;
                double r = 3 * scale * motifScale;
                g.setColor(BARS[i]);
                g.fill(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
            }
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, "png", out)) {
                throw new IllegalStateException("PNG writer not available");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
