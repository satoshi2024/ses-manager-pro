package com.ses.common.enums;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 証憑（領収書 #474・資格証憑 #586・検収書 #595）の実体検証 {@link FileKind#isEvidenceContentAllowed}。
 * PHOTO 等の完全デコード＋末尾一致（{@link FileKind#isMagicBytesAllowed}）を証憑に課すと、末尾に
 * 付加データを持つスマホの JPEG（Samsung のトレーラ、Pixel の Motion Photo）や末尾に余分なバイトが
 * ある PDF まで拒否してしまうため、証憑は先頭シグネチャ＋PDF の %%EOF 有無＋画像 header の寸法で見る。
 * ここではその許容と、偽装・壊れた header・寸法超過の拒否、および PHOTO の基線が緩んでいないことを確かめる。
 */
class FileKindEvidenceContentTest {

    @Test
    void 末尾に付加データがあるJPEGとPNGを通す() throws Exception {
        // Motion Photo のように画像の後ろへ別データ（動画の断片を模したバイト列）が続く形。
        byte[] trailer = "....ftypmp42-motion-photo-trailer".getBytes(StandardCharsets.US_ASCII);
        byte[] jpeg = concat(image("jpeg"), trailer);
        byte[] png = concat(image("png"), trailer);

        assertThat(FileKind.isEvidenceContentAllowed("jpg", jpeg)).isTrue();
        assertThat(FileKind.isEvidenceContentAllowed("jpeg", jpeg)).isTrue();
        assertThat(FileKind.isEvidenceContentAllowed("png", png)).isTrue();
        // 顔写真（PHOTO）の基線は従来どおり末尾一致を求める。証憑のために緩めていない。
        assertThat(FileKind.PHOTO.isMagicBytesAllowed("jpg", jpeg)).isFalse();
        assertThat(FileKind.PHOTO.isMagicBytesAllowed("png", png)).isFalse();
    }

    @Test
    void 末尾に余分なバイトがあるPDFを通しheaderだけの偽PDFは拒否する() {
        byte[] pdf = ("%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n"
                + "extra bytes after the end of file\n".repeat(80)).getBytes(StandardCharsets.US_ASCII);
        assertThat(FileKind.isEvidenceContentAllowed("pdf", pdf)).isTrue();
        // 末尾 1024 バイトの外に %%EOF があっても通す（上の file は %%EOF の後ろに 1000 バイト超ある）。
        assertThat(FileKind.CONTRACT_PDF.isMagicBytesAllowed("pdf", pdf)).isFalse();

        // %%EOF の無い header だけ・切り捨ては証憑でも拒否する。
        assertThat(FileKind.isEvidenceContentAllowed("pdf",
                "%PDF-1.4 browser demo receipt".getBytes(StandardCharsets.US_ASCII))).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("pdf",
                "%PDF-1.4\n1 0 obj\n<<>>\n".getBytes(StandardCharsets.US_ASCII))).isFalse();
    }

    @Test
    void 寸法上限を超える宣言の画像はデコードせずに拒否する() throws Exception {
        // 1辺の上限（16384）超過と、1辺は以内でも総画素の上限（1億）超過の両方。
        // 実画像は作らず IHDR の宣言寸法だけを書き換えるため、通れば header しか読んでいないことも分かる。
        assertThat(FileKind.isEvidenceContentAllowed("png", pngWithDeclaredSize(16_385, 1))).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("png", pngWithDeclaredSize(16_000, 7_000))).isFalse();
        // スマホの高画素撮影（8160×6120、約5000万画素）と A3 600dpi scan（7016×9920）は通す。
        assertThat(FileKind.isEvidenceContentAllowed("png", pngWithDeclaredSize(8_160, 6_120))).isTrue();
        assertThat(FileKind.isEvidenceContentAllowed("png", pngWithDeclaredSize(7_016, 9_920))).isTrue();
    }

    @Test
    void 実行fileとscriptとHTMLの改名はどの拡張子でも拒否する() {
        byte[] exe = concat(new byte[]{0x4D, 0x5A}, "this program cannot be run".getBytes(StandardCharsets.US_ASCII));
        byte[] elf = concat(new byte[]{0x7F, 0x45, 0x4C, 0x46}, new byte[64]);
        byte[] script = "#!/bin/sh\nid\n".getBytes(StandardCharsets.US_ASCII);
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.US_ASCII);
        for (String extension : new String[]{"pdf", "png", "jpg", "jpeg"}) {
            assertThat(FileKind.isEvidenceContentAllowed(extension, exe)).as(extension).isFalse();
            assertThat(FileKind.isEvidenceContentAllowed(extension, elf)).as(extension).isFalse();
            assertThat(FileKind.isEvidenceContentAllowed(extension, script)).as(extension).isFalse();
            assertThat(FileKind.isEvidenceContentAllowed(extension, html)).as(extension).isFalse();
        }
    }

    @Test
    void シグネチャと拡張子が合わないものと壊れたheaderは拒否する() throws Exception {
        byte[] jpeg = image("jpeg");
        byte[] png = image("png");
        byte[] pdf = "%PDF-1.4\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        assertThat(FileKind.isEvidenceContentAllowed("png", jpeg)).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("jpg", png)).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("jpg", pdf)).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("pdf", jpeg)).isFalse();

        // シグネチャだけ合っていて header が壊れている・途中で切れているもの。
        byte[] brokenPng = concat(
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}, new byte[32]);
        byte[] truncatedJpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10,
                0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00};
        assertThat(FileKind.isEvidenceContentAllowed("png", brokenPng)).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("jpg", truncatedJpeg)).isFalse();

        assertThat(FileKind.isEvidenceContentAllowed("txt", pdf)).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("pdf", new byte[0])).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed(null, pdf)).isFalse();
        assertThat(FileKind.isEvidenceContentAllowed("pdf", null)).isFalse();
    }

    private static byte[] image(String format) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), format, out)).isTrue();
        return out.toByteArray();
    }

    /**
     * 1×1 の PNG の IHDR が宣言する寸法だけを書き換え、CRC も合わせ直したもの。
     * 画素データは 1×1 のままなので、寸法を読むだけの検証でなければ結果が変わる。
     */
    private static byte[] pngWithDeclaredSize(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", out)).isTrue();
        byte[] png = out.toByteArray();
        // 8: シグネチャ、4: IHDR の長さ、4: "IHDR"、13: 寸法等、4: CRC。幅は 16、高さは 20 から。
        putInt(png, 16, width);
        putInt(png, 20, height);
        CRC32 crc = new CRC32();
        crc.update(png, 12, 17);
        putInt(png, 29, (int) crc.getValue());
        return png;
    }

    private static void putInt(byte[] data, int offset, int value) {
        data[offset] = (byte) (value >>> 24);
        data[offset + 1] = (byte) (value >>> 16);
        data[offset + 2] = (byte) (value >>> 8);
        data[offset + 3] = (byte) value;
    }

    private static byte[] concat(byte[] head, byte[] tail) {
        byte[] joined = Arrays.copyOf(head, head.length + tail.length);
        System.arraycopy(tail, 0, joined, head.length, tail.length);
        return joined;
    }
}
