package com.ses.common.qr;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENT-AUTH-D D2: 自前の QR encoder。規格の例（誤り訂正・format 情報・型番情報）と、encoder と独立に書いた復号（この試験の中）で読み戻した
 * 内容の一致・全 block の誤り訂正の検査・mask の選択で確かめる。
 */
class QrCodeTest {

    /** ISO/IEC 18004 の例（型番1・M、内容 01234567）の data codeword と誤り訂正 codeword。 */
    @Test
    void 誤り訂正は規格の例と一致する() {
        byte[] data = bytes(0x10, 0x20, 0x0c, 0x56, 0x61, 0x80, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11);
        byte[] ecc = QrCode.ReedSolomon.remainder(data, QrCode.ReedSolomon.generator(10));
        assertThat(ecc).containsExactly(bytes(0xa5, 0x24, 0xd4, 0xc1, 0xed, 0x36, 0xc7, 0x87, 0x2c, 0x55));
    }

    /** 規格の例: level M・mask 101 の format 情報は 100000011001110。型番7の型番情報は 000111110010010100。 */
    @Test
    void format情報と型番情報は規格の例と一致する() {
        assertThat(Integer.toBinaryString(QrCode.formatBits(5) | 1 << 15).substring(1)).isEqualTo("100000011001110");
        assertThat(Integer.toBinaryString(QrCode.versionBits(7) | 1 << 18).substring(1)).isEqualTo("000111110010010100");
        // level M の8つの format 情報は、互いに5 bit 以上離れている（BCH(15,5) の性質）
        for (int left = 0; left < 8; left++) {
            for (int right = left + 1; right < 8; right++) {
                assertThat(Integer.bitCount(QrCode.formatBits(left) ^ QrCode.formatBits(right))).isGreaterThanOrEqualTo(5);
            }
        }
    }

    /** 規格の表（型番ごとの codeword の総数・誤り訂正 M の data codeword・位置合わせの中心）。 */
    @Test
    void 容量と位置合わせの中心は規格の表と一致する() {
        int[] totals = {26, 44, 70, 100, 134, 172, 196, 242, 292, 346, 404, 466, 532, 581, 655, 733, 815, 901, 991, 1085};
        int[] dataM = {16, 28, 44, 64, 86, 108, 124, 154, 182, 216, 254, 290, 334, 365, 415, 453, 507, 563, 627, 669};
        for (int version = QrCode.MIN_VERSION; version <= QrCode.MAX_VERSION; version++) {
            assertThat(QrCode.totalCodewords(version)).as("型番 %d の総数", version).isEqualTo(totals[version - 1]);
            assertThat(QrCode.dataCodewords(version)).as("型番 %d の data", version).isEqualTo(dataM[version - 1]);
        }
        assertThat(QrCode.alignmentPositions(1)).isEmpty();
        assertThat(QrCode.alignmentPositions(2)).containsExactly(6, 18);
        assertThat(QrCode.alignmentPositions(7)).containsExactly(6, 22, 38);
        assertThat(QrCode.alignmentPositions(14)).containsExactly(6, 26, 46, 66);
        assertThat(QrCode.alignmentPositions(20)).containsExactly(6, 34, 62, 90);
    }

    @Test
    void otpauthのURIを独立の復号で読み戻すと一致する() {
        String uri = "otpauth://totp/SES%20Manager%20Pro%3Abg-operator?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
                + "&issuer=SES%20Manager%20Pro&algorithm=SHA1&digits=6&period=30";
        QrCode code = QrCode.encodeUtf8(uri);
        assertThat(new Reader(code).decode()).isEqualTo(uri);
        // 日本語の利用者名（百分率の表記で長くなる）も入る
        String japanese = "otpauth://totp/SES%20Manager%20Pro%3A" + "%E5%B1%B1".repeat(50)
                + "?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=SES%20Manager%20Pro&algorithm=SHA1&digits=6&period=30";
        assertThat(new Reader(QrCode.encodeUtf8(japanese)).decode()).isEqualTo(japanese);
        assertThat(new Reader(QrCode.encodeUtf8("安全の設定")).decode()).isEqualTo("安全の設定");
    }

    @Test
    void 全ての型番と全てのmaskで読み戻せ誤り訂正の検査も通る() {
        Random random = new Random(20261129);
        for (int version = QrCode.MIN_VERSION; version <= QrCode.MAX_VERSION; version++) {
            int capacity = QrCode.dataCodewords(version) - (version <= 9 ? 2 : 3);
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < capacity; i++) {
                text.append((char) (' ' + random.nextInt(95)));
            }
            for (int mask = 0; mask < 8; mask++) {
                QrCode code = QrCode.encode(text.toString().getBytes(StandardCharsets.UTF_8), mask);
                assertThat(code.version()).isEqualTo(version);
                assertThat(code.mask()).isEqualTo(mask);
                assertThat(new Reader(code).decode()).as("型番 %d・mask %d", version, mask).isEqualTo(text.toString());
            }
        }
    }

    @Test
    void 長さは型番の境目まで入り超えたら拒否する() {
        assertThat(QrCode.encodeUtf8("a".repeat(14)).version()).isEqualTo(1);
        assertThat(QrCode.encodeUtf8("a".repeat(15)).version()).isEqualTo(2);
        assertThat(QrCode.encodeUtf8("a".repeat(666)).version()).isEqualTo(20);
        assertThatThrownBy(() -> QrCode.encodeUtf8("a".repeat(667))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("aaa");
        assertThat(new Reader(QrCode.encodeUtf8("")).decode()).isEmpty();
    }

    /** 選んだ mask の失点は、独立に計算した8種の失点の最小である。 */
    @Test
    void 失点の最も低いmaskを選ぶ() {
        for (String text : List.of("otpauth://totp/a?secret=JBSWY3DPEHPK3PXP", "0".repeat(60), "安全の設定", "A")) {
            byte[] content = text.getBytes(StandardCharsets.UTF_8);
            int[] penalties = new int[8];
            int lowest = Integer.MAX_VALUE;
            for (int mask = 0; mask < 8; mask++) {
                penalties[mask] = Penalty.of(QrCode.encode(content, mask));
                lowest = Math.min(lowest, penalties[mask]);
            }
            assertThat(penalties[QrCode.encodeUtf8(text).mask()]).as(text).isEqualTo(lowest);
        }
    }

    @Test
    void svgは余白つきの図形だけで本文の文字列を含まない() {
        QrCode code = QrCode.encodeUtf8("otpauth://totp/a?secret=JBSWY3DPEHPK3PXP");
        String svg = code.toSvg();
        int full = code.size() + 8;
        assertThat(svg).startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + full + " " + full + "\"")
                .doesNotContain("JBSWY3DPEHPK3PXP").doesNotContain("otpauth").doesNotContain("<text").doesNotContain("<script")
                .doesNotContain("href");
        int dark = 0;
        for (int y = 0; y < code.size(); y++) {
            for (int x = 0; x < code.size(); x++) {
                if (code.isDark(x, y)) {
                    dark++;
                    assertThat(svg).contains("M" + (x + 4) + " " + (y + 4) + "h1v1h-1z");
                }
            }
        }
        assertThat(svg.split("h1v1h-1z", -1)).hasSize(dark + 1);
    }

    private static byte[] bytes(int... values) {
        byte[] result = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = (byte) values[i];
        }
        return result;
    }

    /** encoder と独立に書いた復号（行列 → format 情報 → mask を外す → codeword → block → 誤り訂正の検査 → byte mode）。 */
    private static final class Reader {

        private final boolean[][] grid;
        private final int size;
        private final int version;

        Reader(QrCode code) {
            size = code.size();
            version = (size - 17) / 4;
            grid = new boolean[size][size];
            for (int row = 0; row < size; row++) {
                for (int column = 0; column < size; column++) {
                    grid[row][column] = code.isDark(column, row);
                }
            }
        }

        String decode() {
            checkFinders();
            int mask = readFormat();
            if (version >= 7) {
                checkVersion();
            }
            List<Integer> codewords = readCodewords(mask);
            List<Integer> data = deinterleave(codewords);
            StringBuilder bits = new StringBuilder();
            data.forEach(value -> bits.append(Integer.toBinaryString(value | 0x100).substring(1)));
            assertThat(bits.substring(0, 4)).as("byte mode").isEqualTo("0100");
            int countBits = version < 10 ? 8 : 16;
            int length = Integer.parseInt(bits.substring(4, 4 + countBits), 2);
            byte[] content = new byte[length];
            for (int i = 0; i < length; i++) {
                int from = 4 + countBits + i * 8;
                content[i] = (byte) Integer.parseInt(bits.substring(from, from + 8), 2);
            }
            int end = 4 + countBits + length * 8;
            int terminator = Math.min(4, bits.length() - end);
            assertThat(bits.substring(end, end + terminator)).as("終端").matches("0*");
            int padding = (end + terminator + 7) / 8;
            assertThat(bits.substring(end + terminator, Math.min(padding * 8, bits.length()))).as("byte の境までの 0").matches("0*");
            for (int i = padding, turn = 0; i < data.size(); i++, turn++) {
                assertThat(data.get(i)).as("埋め草").isEqualTo(turn % 2 == 0 ? 0b11101100 : 0b00010001);
            }
            return new String(content, StandardCharsets.UTF_8);
        }

        private void checkFinders() {
            String[] pattern = {"1111111", "1000001", "1011101", "1011101", "1011101", "1000001", "1111111"};
            int[][] corners = {{0, 0}, {0, size - 7}, {size - 7, 0}};
            for (int[] corner : corners) {
                for (int row = 0; row < 7; row++) {
                    for (int column = 0; column < 7; column++) {
                        assertThat(grid[corner[0] + row][corner[1] + column]).isEqualTo(pattern[row].charAt(column) == '1');
                    }
                }
            }
            for (int i = 8; i < size - 8; i++) {
                assertThat(grid[6][i]).as("横の timing").isEqualTo(i % 2 == 0);
                assertThat(grid[i][6]).as("縦の timing").isEqualTo(i % 2 == 0);
            }
            assertThat(grid[size - 8][8]).as("常に黒の module").isTrue();
        }

        /** 左上の周りと、左下・右上に分かれた2つの写しの両方を読み、一致と BCH の検査を確かめて mask を返す。 */
        private int readFormat() {
            StringBuilder first = new StringBuilder();
            int[] line = {0, 1, 2, 3, 4, 5, 7, 8};
            for (int column : line) {
                first.append(grid[8][column] ? '1' : '0');
            }
            for (int index = 6; index >= 0; index--) {
                first.append(grid[line[index]][8] ? '1' : '0');
            }
            StringBuilder second = new StringBuilder();
            for (int row = size - 1; row >= size - 7; row--) {
                second.append(grid[row][8] ? '1' : '0');
            }
            for (int column = size - 8; column < size; column++) {
                second.append(grid[8][column] ? '1' : '0');
            }
            assertThat(second.toString()).as("format 情報の2つの写し").isEqualTo(first.toString());
            int value = Integer.parseInt(first.toString(), 2) ^ 0b101010000010010;
            int check = value;
            for (int bit = 14; bit >= 10; bit--) {
                if ((check >> bit & 1) == 1) {
                    check ^= 0b10100110111 << bit - 10;
                }
            }
            assertThat(check).as("format 情報の BCH の余り").isZero();
            assertThat(value >> 13).as("誤り訂正の level M").isZero();
            return value >> 10 & 0b111;
        }

        private void checkVersion() {
            int upper = 0;
            int lower = 0;
            for (int bit = 17; bit >= 0; bit--) {
                upper = upper << 1 | (grid[bit / 3][size - 11 + bit % 3] ? 1 : 0);
                lower = lower << 1 | (grid[size - 11 + bit % 3][bit / 3] ? 1 : 0);
            }
            assertThat(upper).as("型番情報の2つの写し").isEqualTo(lower);
            assertThat(upper >> 12).as("型番").isEqualTo(version);
            int check = upper;
            for (int bit = 17; bit >= 12; bit--) {
                if ((check >> bit & 1) == 1) {
                    check ^= 0b1111100100101 << bit - 12;
                }
            }
            assertThat(check).as("型番情報の BCH の余り").isZero();
        }

        private boolean reserved(int row, int column) {
            if (row < 9 && column < 9 || row < 9 && column >= size - 8 || row >= size - 8 && column < 9) {
                return true;
            }
            if (row == 6 || column == 6) {
                return true;
            }
            if (version >= 7 && (row < 6 && column >= size - 11 || column < 6 && row >= size - 11)) {
                return true;
            }
            int[] centers = QrCode.alignmentPositions(version);
            for (int centerRow : centers) {
                for (int centerColumn : centers) {
                    boolean corner = centerRow == 6 && centerColumn == 6 || centerRow == 6 && centerColumn == size - 7
                            || centerRow == size - 7 && centerColumn == 6;
                    if (!corner && Math.abs(row - centerRow) <= 2 && Math.abs(column - centerColumn) <= 2) {
                        return true;
                    }
                }
            }
            return false;
        }

        private static boolean masked(int mask, int row, int column) {
            int product = row * column;
            return switch (mask) {
                case 0b000 -> (row + column) % 2 == 0;
                case 0b001 -> row % 2 == 0;
                case 0b010 -> column % 3 == 0;
                case 0b011 -> (row + column) % 3 == 0;
                case 0b100 -> (Math.floorDiv(row, 2) + Math.floorDiv(column, 3)) % 2 == 0;
                case 0b101 -> product % 6 == 0;
                case 0b110 -> product % 6 < 3 && (product % 2 + product % 3) % 2 == 0 || product % 6 >= 3
                        && (product % 2 + product % 3) % 2 == 0;
                default -> ((row + column) % 2 + product % 3) % 2 == 0;
            };
        }

        private List<Integer> readCodewords(int mask) {
            List<Integer> result = new ArrayList<>();
            int current = 0;
            int count = 0;
            boolean up = true;
            int column = size - 1;
            while (column > 0) {
                if (column == 6) {
                    column--;
                }
                for (int step = 0; step < size; step++) {
                    int row = up ? size - 1 - step : step;
                    for (int c = column; c >= column - 1; c--) {
                        if (reserved(row, c)) {
                            continue;
                        }
                        current = current << 1 | (grid[row][c] ^ masked(mask, row, c) ? 1 : 0);
                        if (++count == 8) {
                            result.add(current);
                            current = 0;
                            count = 0;
                        }
                    }
                }
                up = !up;
                column -= 2;
            }
            assertThat(result).as("codeword の総数").hasSize(QrCode.totalCodewords(version));
            return result;
        }

        /** 交互配置を block に戻し、全 block の誤り訂正を検査（syndrome が全て 0）して data を返す。 */
        private List<Integer> deinterleave(List<Integer> codewords) {
            int[][] layout = { // 型番ごとの {block の数, 1 block の誤り訂正 codeword}（規格の表。誤り訂正 M）
                    {1, 10}, {1, 16}, {1, 26}, {2, 18}, {2, 24}, {4, 16}, {4, 18}, {4, 22}, {5, 22}, {5, 26},
                    {5, 30}, {8, 22}, {9, 22}, {9, 24}, {10, 24}, {10, 28}, {11, 28}, {13, 26}, {14, 26}, {16, 26}};
            int blocks = layout[version - 1][0];
            int ecc = layout[version - 1][1];
            int dataTotal = codewords.size() - blocks * ecc;
            List<List<Integer>> parts = new ArrayList<>();
            for (int i = 0; i < blocks; i++) {
                parts.add(new ArrayList<>());
            }
            int shortLength = dataTotal / blocks;
            int longBlocks = dataTotal % blocks;
            int position = 0;
            for (int i = 0; i <= shortLength; i++) {
                for (int block = 0; block < blocks; block++) {
                    boolean isLong = block >= blocks - longBlocks;
                    if (i < shortLength || isLong) {
                        parts.get(block).add(codewords.get(position++));
                    }
                }
            }
            List<Integer> data = new ArrayList<>();
            parts.forEach(data::addAll);
            for (int i = 0; i < ecc; i++) {
                for (int block = 0; block < blocks; block++) {
                    parts.get(block).add(codewords.get(position++));
                }
            }
            for (List<Integer> block : parts) {
                for (int power = 0; power < ecc; power++) {
                    assertThat(evaluate(block, power)).as("誤り訂正の syndrome").isZero();
                }
            }
            return data;
        }

        private static final int[] EXP = new int[255];
        private static final int[] LOG = new int[256];

        static {
            int value = 1;
            for (int i = 0; i < 255; i++) {
                EXP[i] = value;
                LOG[value] = i;
                value *= 2;
                if (value > 255) {
                    value ^= 285;
                }
            }
        }

        /** 多項式の値（対数表による積。encoder の積とは別の書き方）。 */
        private static int evaluate(List<Integer> coefficients, int power) {
            int result = 0;
            for (int coefficient : coefficients) {
                int product = result == 0 ? 0 : EXP[(LOG[result] + power) % 255];
                result = product ^ coefficient;
            }
            return result;
        }
    }

    /** encoder と独立に書いた失点の計算（文字列と正規表現）。 */
    private static final class Penalty {

        static int of(QrCode code) {
            int size = code.size();
            List<String> lines = new ArrayList<>();
            int dark = 0;
            for (int i = 0; i < size; i++) {
                StringBuilder row = new StringBuilder();
                StringBuilder column = new StringBuilder();
                for (int j = 0; j < size; j++) {
                    row.append(code.isDark(j, i) ? '1' : '0');
                    column.append(code.isDark(i, j) ? '1' : '0');
                    dark += code.isDark(j, i) ? 1 : 0;
                }
                lines.add(row.toString());
                lines.add(column.toString());
            }
            int result = 0;
            for (String line : lines) {
                var runs = java.util.regex.Pattern.compile("0{5,}|1{5,}").matcher(line);
                while (runs.find()) {
                    result += runs.group().length() - 2;
                }
                String padded = "0000" + line + "0000";
                for (int at = padded.indexOf("1011101"); at >= 0; at = padded.indexOf("1011101", at + 1)) {
                    if (padded.startsWith("0000", at - 4) || padded.startsWith("0000", at + 7)) {
                        result += 40;
                    }
                }
            }
            for (int y = 1; y < size; y++) {
                for (int x = 1; x < size; x++) {
                    long same = java.util.stream.Stream.of(code.isDark(x, y), code.isDark(x - 1, y), code.isDark(x, y - 1),
                            code.isDark(x - 1, y - 1)).distinct().count();
                    result += same == 1 ? 3 : 0;
                }
            }
            double percent = dark * 100.0 / (size * size);
            int previous = (int) (Math.floor(percent / 5) * 5);
            int distance = Math.min(Math.abs(previous - 50), Math.abs(previous + 5 - 50)) / 5;
            return result + distance * 10;
        }
    }
}
