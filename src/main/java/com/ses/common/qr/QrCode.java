package com.ses.common.qr;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * QR コードの小さな encoder（ISO/IEC 18004。byte mode・誤り訂正 M・型番 1〜20。ENT-AUTH-D D2）。
 *
 * <p>認証アプリの登録の URI（{@code otpauth://}）を server で SVG にするためだけに使う。外部の library・画像 service・CDN は使わない
 * （secret を外へ出さない。社内 network で外部の host を塞がれていても動く）。</p>
 *
 * <p>処理の順: data codeword（mode 指示子・文字数・本文・終端・埋め草）→ block ごとの誤り訂正（GF(256) の Reed–Solomon）→ 交互配置 →
 * 機能 pattern と data の配置 → 8種の mask の失点を比べて最も低い mask を選ぶ → format 情報（と型番 7 以上の型番情報）。</p>
 */
public final class QrCode {

    static final int MIN_VERSION = 1;
    static final int MAX_VERSION = 20;

    /** 誤り訂正 M の、1 block あたりの誤り訂正 codeword の数（添字は型番 - 1）。 */
    private static final int[] ECC_PER_BLOCK_M = {
            10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26};
    /** 誤り訂正 M の block の数（添字は型番 - 1）。 */
    private static final int[] BLOCKS_M = {
            1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16};
    /** format 情報の誤り訂正 level M の2 bit。 */
    private static final int FORMAT_LEVEL_M = 0b00;

    private final int version;
    private final int size;
    private final int mask;
    private final boolean[][] modules;
    private final boolean[][] function;

    private QrCode(int version, byte[] dataCodewords, int forcedMask) {
        this.version = version;
        this.size = version * 4 + 17;
        this.modules = new boolean[size][size];
        this.function = new boolean[size][size];
        drawFunctionPatterns();
        drawCodewords(interleave(version, dataCodewords));
        this.mask = forcedMask >= 0 ? forcedMask : chooseMask();
        applyMask(this.mask);
        drawFormat(this.mask);
    }

    /** UTF-8 の byte 列として、入る最小の型番で encode する。 */
    public static QrCode encodeUtf8(String text) {
        return encode(text.getBytes(StandardCharsets.UTF_8), -1);
    }

    /** 試験用: mask を指定して encode する（{@code -1} は失点の最も低い mask を選ぶ）。 */
    static QrCode encode(byte[] content, int forcedMask) {
        for (int version = MIN_VERSION; version <= MAX_VERSION; version++) {
            if (bitLength(version, content.length) <= dataCodewords(version) * 8) {
                return new QrCode(version, dataCodewords(version, content), forcedMask);
            }
        }
        throw new IllegalArgumentException("QR コードに入る長さを超えています");
    }

    public int version() {
        return version;
    }

    /** 1辺の module の数（余白を含まない）。 */
    public int size() {
        return size;
    }

    public int mask() {
        return mask;
    }

    /** 黒い module か。 */
    public boolean isDark(int x, int y) {
        return modules[y][x];
    }

    /** 余白（4 module）付きの SVG。大きさは表示側で決める（{@code viewBox} だけを持つ）。本文の文字列は含まない。 */
    public String toSvg() {
        int border = 4;
        int full = size + border * 2;
        StringBuilder path = new StringBuilder();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (modules[y][x]) {
                    path.append('M').append(x + border).append(' ').append(y + border).append("h1v1h-1z");
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + full + " " + full
                + "\" shape-rendering=\"crispEdges\" role=\"img\"><rect width=\"" + full + "\" height=\"" + full
                + "\" fill=\"#ffffff\"/><path d=\"" + path + "\" fill=\"#000000\"/></svg>";
    }

    // ---------------------------------------------------------------- data codeword

    /** 全 module のうち、機能 pattern と予約領域を除いた codeword の総数（data と誤り訂正）。 */
    static int totalCodewords(int version) {
        int result = (16 * version + 128) * version + 64;
        if (version >= 2) {
            int alignments = version / 7 + 2;
            result -= (25 * alignments - 10) * alignments - 55;
            if (version >= 7) {
                result -= 36;
            }
        }
        return result / 8;
    }

    static int dataCodewords(int version) {
        return totalCodewords(version) - ECC_PER_BLOCK_M[version - 1] * BLOCKS_M[version - 1];
    }

    private static int countBits(int version) {
        return version <= 9 ? 8 : 16;
    }

    private static int bitLength(int version, int length) {
        return 4 + countBits(version) + length * 8;
    }

    private static byte[] dataCodewords(int version, byte[] content) {
        BitBuffer bits = new BitBuffer();
        bits.append(0b0100, 4);
        bits.append(content.length, countBits(version));
        for (byte value : content) {
            bits.append(value & 0xff, 8);
        }
        int capacity = dataCodewords(version) * 8;
        bits.append(0, Math.min(4, capacity - bits.length()));
        bits.append(0, (8 - bits.length() % 8) % 8);
        for (int pad = 0xec; bits.length() < capacity; pad ^= 0xec ^ 0x11) {
            bits.append(pad, 8);
        }
        return bits.toBytes();
    }

    // ---------------------------------------------------------------- 誤り訂正と交互配置

    /** data を block に分け、誤り訂正を付けて交互に並べる。 */
    static byte[] interleave(int version, byte[] data) {
        int blocks = BLOCKS_M[version - 1];
        int ecc = ECC_PER_BLOCK_M[version - 1];
        int total = totalCodewords(version);
        int shortBlocks = blocks - total % blocks;
        int shortData = total / blocks - ecc;
        byte[] generator = ReedSolomon.generator(ecc);
        List<byte[]> dataBlocks = new ArrayList<>();
        List<byte[]> eccBlocks = new ArrayList<>();
        int offset = 0;
        for (int i = 0; i < blocks; i++) {
            int length = shortData + (i < shortBlocks ? 0 : 1);
            byte[] block = java.util.Arrays.copyOfRange(data, offset, offset + length);
            offset += length;
            dataBlocks.add(block);
            eccBlocks.add(ReedSolomon.remainder(block, generator));
        }
        byte[] result = new byte[total];
        int index = 0;
        for (int i = 0; i <= shortData; i++) {
            for (byte[] block : dataBlocks) {
                if (i < block.length) {
                    result[index++] = block[i];
                }
            }
        }
        for (int i = 0; i < ecc; i++) {
            for (byte[] block : eccBlocks) {
                result[index++] = block[i];
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- 配置

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            setFunction(6, i, i % 2 == 0);
            setFunction(i, 6, i % 2 == 0);
        }
        drawFinder(3, 3);
        drawFinder(size - 4, 3);
        drawFinder(3, size - 4);
        int[] positions = alignmentPositions(version);
        int last = positions.length - 1;
        for (int i = 0; i <= last; i++) {
            for (int j = 0; j <= last; j++) {
                boolean overlapsFinder = i == 0 && j == 0 || i == 0 && j == last || i == last && j == 0;
                if (!overlapsFinder) {
                    drawAlignment(positions[i], positions[j]);
                }
            }
        }
        drawFormat(0);
        drawVersion();
    }

    static int[] alignmentPositions(int version) {
        if (version == 1) {
            return new int[0];
        }
        int count = version / 7 + 2;
        int step = (version * 8 + count * 3 + 5) / (count * 4 - 4) * 2;
        int[] result = new int[count];
        result[0] = 6;
        for (int i = count - 1, position = version * 4 + 10; i >= 1; i--, position -= step) {
            result[i] = position;
        }
        return result;
    }

    private void drawFinder(int centerX, int centerY) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = centerX + dx;
                int y = centerY + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    int distance = Math.max(Math.abs(dx), Math.abs(dy));
                    setFunction(x, y, distance != 2 && distance != 4);
                }
            }
        }
    }

    private void drawAlignment(int centerX, int centerY) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunction(centerX + dx, centerY + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    /** format 情報の15 bit（BCH(15,5) と固定の mask）。 */
    static int formatBits(int mask) {
        int data = FORMAT_LEVEL_M << 3 | mask;
        int remainder = data;
        for (int i = 0; i < 10; i++) {
            remainder = remainder << 1 ^ (remainder >>> 9) * 0x537;
        }
        return (data << 10 | remainder) ^ 0x5412;
    }

    /** 型番情報の18 bit（BCH(18,6)）。 */
    static int versionBits(int version) {
        int remainder = version;
        for (int i = 0; i < 12; i++) {
            remainder = remainder << 1 ^ (remainder >>> 11) * 0x1f25;
        }
        return version << 12 | remainder;
    }

    private void drawFormat(int mask) {
        int bits = formatBits(mask);
        for (int i = 0; i <= 5; i++) {
            setFunction(8, i, bit(bits, i));
        }
        setFunction(8, 7, bit(bits, 6));
        setFunction(8, 8, bit(bits, 7));
        setFunction(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) {
            setFunction(14 - i, 8, bit(bits, i));
        }
        for (int i = 0; i < 8; i++) {
            setFunction(size - 1 - i, 8, bit(bits, i));
        }
        for (int i = 8; i < 15; i++) {
            setFunction(8, size - 15 + i, bit(bits, i));
        }
        setFunction(8, size - 8, true);
    }

    private void drawVersion() {
        if (version < 7) {
            return;
        }
        int bits = versionBits(version);
        for (int i = 0; i < 18; i++) {
            int a = size - 11 + i % 3;
            int b = i / 3;
            setFunction(a, b, bit(bits, i));
            setFunction(b, a, bit(bits, i));
        }
    }

    private void setFunction(int x, int y, boolean dark) {
        modules[y][x] = dark;
        function[y][x] = true;
    }

    /** 右下から2列ずつ、上下に往復しながら置く（縦の timing pattern の列は飛ばす）。 */
    private void drawCodewords(byte[] codewords) {
        int index = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) {
                right = 5;
            }
            for (int vertical = 0; vertical < size; vertical++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = (right + 1 & 2) == 0;
                    int y = upward ? size - 1 - vertical : vertical;
                    if (!function[y][x] && index < codewords.length * 8) {
                        modules[y][x] = (codewords[index >>> 3] >>> 7 - (index & 7) & 1) != 0;
                        index++;
                    }
                }
            }
        }
    }

    private void applyMask(int candidate) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (!function[y][x] && maskBit(candidate, x, y)) {
                    modules[y][x] = !modules[y][x];
                }
            }
        }
    }

    private static boolean maskBit(int mask, int x, int y) {
        return switch (mask) {
            case 0 -> (x + y) % 2 == 0;
            case 1 -> y % 2 == 0;
            case 2 -> x % 3 == 0;
            case 3 -> (x + y) % 3 == 0;
            case 4 -> (x / 3 + y / 2) % 2 == 0;
            case 5 -> x * y % 2 + x * y % 3 == 0;
            case 6 -> (x * y % 2 + x * y % 3) % 2 == 0;
            case 7 -> ((x + y) % 2 + x * y % 3) % 2 == 0;
            default -> throw new IllegalArgumentException("mask は 0〜7 です");
        };
    }

    private int chooseMask() {
        int best = 0;
        int lowest = Integer.MAX_VALUE;
        for (int candidate = 0; candidate < 8; candidate++) {
            applyMask(candidate);
            drawFormat(candidate);
            int penalty = penalty();
            if (penalty < lowest) {
                lowest = penalty;
                best = candidate;
            }
            applyMask(candidate);
        }
        return best;
    }

    // ---------------------------------------------------------------- mask の失点

    private int penalty() {
        int result = 0;
        for (int i = 0; i < size; i++) {
            result += linePenalty(i, true) + linePenalty(i, false);
        }
        int dark = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (modules[y][x]) {
                    dark++;
                }
                if (x + 1 < size && y + 1 < size && modules[y][x] == modules[y][x + 1]
                        && modules[y][x] == modules[y + 1][x] && modules[y][x] == modules[y + 1][x + 1]) {
                    result += 3;
                }
            }
        }
        int total = size * size;
        // 黒の割合が 50% から 5% 離れるごとに 10 点（規格の「5% 刻みの前後の値のうち 50% に近い方」）
        int steps = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return result + Math.max(0, steps) * 10;
    }

    /** 同じ色が5個以上続く所（3点 + 超えた数）と、finder に似た並び（1:1:3:1:1 の前か後ろに4個以上の白。40点）。 */
    private int linePenalty(int line, boolean row) {
        int result = 0;
        int run = 0;
        boolean color = false;
        for (int i = 0; i < size; i++) {
            boolean dark = at(line, i, row);
            if (i > 0 && dark == color) {
                run++;
            } else {
                color = dark;
                run = 1;
            }
            if (run == 5) {
                result += 3;
            } else if (run > 5) {
                result++;
            }
        }
        for (int i = 0; i + 7 <= size; i++) {
            if (at(line, i, row) && !at(line, i + 1, row) && at(line, i + 2, row) && at(line, i + 3, row)
                    && at(line, i + 4, row) && !at(line, i + 5, row) && at(line, i + 6, row)) {
                if (lightRun(line, i - 4, i, row) || lightRun(line, i + 7, i + 11, row)) {
                    result += 40;
                }
            }
        }
        return result;
    }

    /** {@code from} 以上 {@code to} 未満が全て白か（範囲の外の余白は白とみなす）。 */
    private boolean lightRun(int line, int from, int to, boolean row) {
        for (int i = from; i < to; i++) {
            if (i >= 0 && i < size && at(line, i, row)) {
                return false;
            }
        }
        return true;
    }

    private boolean at(int line, int index, boolean row) {
        return row ? modules[line][index] : modules[index][line];
    }

    private static boolean bit(int value, int index) {
        return (value >>> index & 1) != 0;
    }

    // ---------------------------------------------------------------- 部品

    /** GF(256)（原始多項式 0x11d）の Reed–Solomon。 */
    static final class ReedSolomon {

        private ReedSolomon() {
        }

        /** 生成多項式の係数（最高次の 1 を除き、次数の高い順）。 */
        static byte[] generator(int degree) {
            byte[] result = new byte[degree];
            result[degree - 1] = 1;
            int root = 1;
            for (int i = 0; i < degree; i++) {
                for (int j = 0; j < degree; j++) {
                    result[j] = (byte) multiply(result[j] & 0xff, root);
                    if (j + 1 < degree) {
                        result[j] ^= result[j + 1];
                    }
                }
                root = multiply(root, 2);
            }
            return result;
        }

        /** data を生成多項式で割った余り（誤り訂正 codeword）。 */
        static byte[] remainder(byte[] data, byte[] generator) {
            byte[] result = new byte[generator.length];
            for (byte value : data) {
                int factor = (value ^ result[0]) & 0xff;
                System.arraycopy(result, 1, result, 0, result.length - 1);
                result[result.length - 1] = 0;
                for (int i = 0; i < result.length; i++) {
                    result[i] ^= (byte) multiply(generator[i] & 0xff, factor);
                }
            }
            return result;
        }

        private static int multiply(int left, int right) {
            int result = 0;
            for (int i = 7; i >= 0; i--) {
                result = result << 1 ^ (result >>> 7) * 0x11d;
                result ^= (right >>> i & 1) * left;
            }
            return result;
        }
    }

    private static final class BitBuffer {

        private final List<Boolean> bits = new ArrayList<>();

        int length() {
            return bits.size();
        }

        void append(int value, int count) {
            for (int i = count - 1; i >= 0; i--) {
                bits.add(bit(value, i));
            }
        }

        byte[] toBytes() {
            byte[] result = new byte[bits.size() / 8];
            for (int i = 0; i < bits.size(); i++) {
                if (bits.get(i)) {
                    result[i >>> 3] |= (byte) (1 << 7 - (i & 7));
                }
            }
            return result;
        }
    }
}
