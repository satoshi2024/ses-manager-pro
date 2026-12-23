package com.ses.common.util;

import com.lowagie.text.pdf.BaseFont;
import com.ses.common.exception.BusinessException;
import com.ses.config.PdfProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPInputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
public class PdfFontUtils {

    /** 既定（ja/en）フォント。同梱 IPAexゴシック。 */
    private static final String DEFAULT_FONT_RESOURCE = "fonts/ipaexg.ttf";

    /**
     * 言語別サブセットフォント（Noto Sans CJK、OFL 1.1）。
     * ipaexg.ttf はハングルを含まず簡体字も一部欠けるため、zh/ko の帳票
     * ラベルが欠字になっていた（PR #961 review 高3）。文字集合と再生成手順は
     * scripts/subset-noto-cjk.py、ライセンスは
     * licenses/NotoSansCJK-OFL-1.1.txt を参照。
     * サブセットは CID=GID を保つ {@code --retain-gids} で生成すること。
     * ずらすと OpenPDF の埋め込みで CJK が空白になる（#996）。
     * 実体は {@code <name>.otf.gz.b64}（gzip+base64 テキスト）で同梱し、
     * 起動時に復号する。通常の {@code .otf} が置かれていればそちらを優先する。
     */
    private static final Map<String, String> LANGUAGE_FONT_RESOURCES = Map.of(
            "zh", "fonts/noto-sans-cjk-sc-subset.otf",
            "ko", "fonts/noto-sans-cjk-kr-subset.otf");

    private final PdfProperties pdfProperties;
    private BaseFont cachedBaseFont;
    /** 言語別フォントのキャッシュ。既定フォントのキャッシュとは分ける。 */
    private final Map<String, BaseFont> cachedLanguageFonts = new ConcurrentHashMap<>();

    public PdfFontUtils(PdfProperties pdfProperties) {
        this.pdfProperties = pdfProperties;
    }

    /**
     * 描画言語に応じたフォントを返す。zh/ko は同梱サブセット
     * （簡体字・ハングル収録）、それ以外は既定フォント。
     * サブセットの読み込みに失敗した場合は既定フォントへフォールバックする
     * （欠字にはなるがPDF生成自体は止めない）。
     */
    public synchronized BaseFont resolveCjkFont(Locale locale) {
        String language = locale != null ? locale.getLanguage() : "";
        String resource = LANGUAGE_FONT_RESOURCES.get(language);
        if (resource == null) {
            return resolveCjkFont();
        }
        BaseFont cached = cachedLanguageFonts.get(language);
        if (cached != null) {
            return cached;
        }
        try {
            byte[] fontBytes = loadFontBytes(resource);
            String fileName = resource.substring(resource.lastIndexOf('/') + 1);
            BaseFont font = BaseFont.createFont(fileName, BaseFont.IDENTITY_H,
                    BaseFont.EMBEDDED, true, fontBytes, null);
            cachedLanguageFonts.put(language, font);
            return font;
        } catch (Exception ex) {
            log.warn("Bundled {} font load failed, falling back to default font", language, ex);
            return resolveCjkFont();
        }
    }

    /** 通常の .otf を優先し、無ければ .otf.gz.b64（gzip+base64）を復号する。 */
    private byte[] loadFontBytes(String resource) throws IOException {
        ClassLoader loader = getClass().getClassLoader();
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in != null) {
                return org.springframework.util.StreamUtils.copyToByteArray(in);
            }
        }
        try (InputStream in = loader.getResourceAsStream(resource + ".gz.b64")) {
            if (in == null) {
                throw new IllegalStateException("bundled font not found: " + resource);
            }
            byte[] decoded = Base64.getMimeDecoder().decode(
                    new String(org.springframework.util.StreamUtils.copyToByteArray(in),
                            StandardCharsets.US_ASCII));
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(decoded))) {
                return gz.readAllBytes();
            }
        }
    }

    public synchronized BaseFont resolveCjkFont() {
        if (cachedBaseFont != null) {
            return cachedBaseFont;
        }
        try {
            // First try the bundled font
            byte[] fontBytes = org.springframework.util.StreamUtils.copyToByteArray(
                getClass().getClassLoader().getResourceAsStream(DEFAULT_FONT_RESOURCE)
            );
            cachedBaseFont = BaseFont.createFont("ipaexg.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, fontBytes, null);
            return cachedBaseFont;
        } catch (Exception ex) {
            log.warn("Bundled font load failed, falling back to system fonts", ex);
        }

        List<String> candidates = new ArrayList<>();
        if (StringUtils.hasText(pdfProperties.getFontPath())) {
            candidates.add(pdfProperties.getFontPath());
        }
        candidates.addAll(pdfProperties.getDefaultFontCandidates());

        for (String candidate : candidates) {
            String filePath = candidate.contains(",") ? candidate.substring(0, candidate.indexOf(',')) : candidate;
            if (!Files.exists(Paths.get(filePath))) {
                continue;
            }
            try {
                cachedBaseFont = BaseFont.createFont(candidate, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                return cachedBaseFont;
            } catch (Exception e) {
                log.warn("CJKフォントの読み込みに失敗しました: {}", candidate, e);
            }
        }
        throw new BusinessException(
                "PDF生成用の日本語フォントが見つかりません。app.pdf.font-path でフォントファイルのパスを指定してください。");
    }
}
