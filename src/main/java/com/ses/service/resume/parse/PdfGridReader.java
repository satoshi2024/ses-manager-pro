package com.ses.service.resume.parse;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * PDF のスキルシートを、セルの罫線から {@link SheetGrid} に復元する。
 *
 * <p>Excel から PDF 化したスキルシートは、セルの枠線が細い矩形や線として描かれ、文字はセルの中に置かれる。
 * 縦線の x 座標を列の境界、横線の y 座標を行の境界とみなして格子を作り、境界線が引かれていない隣接セルは結合セルとして扱う。
 * 文字は中心座標で属するセルに入れる。こうすると Excel 版と同じ {@link ResumeGridParser} がそのまま使える。</p>
 *
 * <p>複数ページは縦に積んで 1 枚のシートにする（経歴表がページをまたいでも表頭が引き継がれるように）。
 * 罫線がほとんど無い PDF（Word 由来など）は格子を作らず空を返し、呼び出し側は従来のテキスト解析に戻る。</p>
 */
public final class PdfGridReader {

    /** 座標を同じ線とみなす誤差（pt）。Excel の二重線・太線の両端を 1 本にまとめる。 */
    private static final float TOLERANCE = 2.0f;
    /** 線とみなす矩形の最大の太さ（pt）。これより太い塗りつぶしはセルの背景色として無視する。 */
    private static final float MAX_LINE_WIDTH = 3.0f;
    /** 格子を作るのに必要な最低限の罫線の本数。 */
    private static final int MIN_SEGMENTS = 8;
    private static final int MAX_PAGES = 30;
    /** 読み込む PDF の上限（スキルシートのアップロード上限 10MB より緩く、際限なく読み込まない）。 */
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    /** 罫線の総数の上限。超えるものは表としてではなく、細工されたファイルとして扱う。 */
    private static final int MAX_SEGMENTS = 200_000;
    /** 文字の総数の上限。 */
    private static final int MAX_GLYPHS = 500_000;
    /** ページを縦に積むときの間隔（pt）。前のページの最後の行と結合しないように空ける。 */
    private static final float PAGE_GAP = 20f;

    private PdfGridReader() {
    }

    /** 罫線から格子を作る。罫線が足りない（表として読めない）ときは空の {@link WorkbookGrid} を返す。 */
    public static WorkbookGrid read(InputStream is) throws IOException {
        byte[] bytes = is.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("PDF が大きすぎるため読み取れません（上限 " + (MAX_BYTES / 1024 / 1024) + "MB）");
        }
        // 展開したストリームをメモリに溜めない。入力は 20MB に限っても、圧縮ストリームの
        // 展開量は際限が無いため、一時ファイル側へ逃がしてメモリ使用量を抑える
        // （PDFBox 3 では MemoryUsageSetting の代わりに StreamCache の生成方法で指定する）
        try (PDDocument document = Loader.loadPDF(bytes, null, null, null,
                org.apache.pdfbox.io.IOUtils.createTempFileOnlyStreamCache())) {
            List<Segment> horizontals = new ArrayList<>();
            List<Segment> verticals = new ArrayList<>();
            List<Glyph> glyphs = new ArrayList<>();
            float offset = 0f;
            int pages = Math.min(document.getNumberOfPages(), MAX_PAGES);
            for (int i = 0; i < pages; i++) {
                PDPage page = document.getPage(i);
                PDRectangle box = page.getCropBox();
                LineCollector lines = new LineCollector(page, box, offset);
                lines.processPage(page);
                horizontals.addAll(lines.horizontals);
                verticals.addAll(lines.verticals);
                GlyphCollector text = new GlyphCollector(offset);
                text.setStartPage(i + 1);
                text.setEndPage(i + 1);
                text.getText(document);
                glyphs.addAll(text.glyphs);
                if (horizontals.size() + verticals.size() > MAX_SEGMENTS) {
                    throw new IOException("罫線が多すぎるため読み取れません");
                }
                if (glyphs.size() > MAX_GLYPHS) {
                    throw new IOException("文字が多すぎるため読み取れません");
                }
                offset += box.getHeight() + PAGE_GAP;
            }
            if (horizontals.size() + verticals.size() < MIN_SEGMENTS || glyphs.isEmpty()) {
                return new WorkbookGrid(List.of());
            }
            SheetGrid sheet = buildSheet(horizontals, verticals, glyphs);
            // 格子を作れない（罫線の無い余白が大きく結合範囲の判定が膨らむ等）ときは空を返し、テキスト解析に戻す
            return sheet == null ? new WorkbookGrid(List.of()) : new WorkbookGrid(List.of(sheet));
        }
    }

    /** 罫線と文字から格子を作る。結合範囲の判定量が上限を超えたら null（格子を作らない）を返す。 */
    private static SheetGrid buildSheet(List<Segment> horizontals, List<Segment> verticals, List<Glyph> glyphs) {
        List<Float> xs = new ArrayList<>();
        List<Float> ys = new ArrayList<>();
        for (Segment v : verticals) {
            xs.add(v.at);
        }
        for (Segment h : horizontals) {
            ys.add(h.at);
        }
        // 罫線の外にある文字（表題・更新日など）も入るよう、文字の外接範囲を境界に加える
        float minX = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (Glyph g : glyphs) {
            minX = Math.min(minX, g.x);
            maxX = Math.max(maxX, g.x + g.width);
            minY = Math.min(minY, g.cy - g.size);
            maxY = Math.max(maxY, g.cy + g.size);
        }
        xs.add(minX - 1);
        xs.add(maxX + 1);
        ys.add(minY - 1);
        ys.add(maxY + 1);
        float[] colEdges = cluster(xs);
        float[] rowEdges = cluster(ys);
        int rows = Math.min(rowEdges.length - 1, ExcelGridReader.MAX_ROWS);
        int cols = Math.min(colEdges.length - 1, ExcelGridReader.MAX_COLS);
        if (rows <= 0 || cols <= 0) {
            return SheetGrid.builder("pdf", 0, 0).build();
        }

        // 各セルの右・下に罫線があるか。線分を境界ごとにまとめ、重なる範囲を統合してから引く
        // （セル数 × 線分数の総当たりにすると、細工された PDF で計算が膨らむ）
        java.util.Map<Integer, List<float[]>> verticalByEdge = intervalsByEdge(verticals, colEdges);
        java.util.Map<Integer, List<float[]>> horizontalByEdge = intervalsByEdge(horizontals, rowEdges);
        boolean[][] rightBorder = new boolean[rows][cols];
        boolean[][] bottomBorder = new boolean[rows][cols];
        for (int r = 0; r < rows; r++) {
            float midY = (rowEdges[r] + rowEdges[r + 1]) / 2;
            for (int c = 0; c < cols; c++) {
                float midX = (colEdges[c] + colEdges[c + 1]) / 2;
                rightBorder[r][c] = covered(verticalByEdge.get(c + 1), midY);
                bottomBorder[r][c] = covered(horizontalByEdge.get(r + 1), midX);
            }
        }

        // 文字の振り分けで「列の間に縦罫線があるか」を何度も引くため、行ごとの累積和を作る
        int[][] rightBorderPrefix = new int[rows][cols + 1];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                rightBorderPrefix[r][c + 1] = rightBorderPrefix[r][c] + (rightBorder[r][c] ? 1 : 0);
            }
        }

        // 罫線で区切られていない隣接セルを長方形の結合範囲にまとめる。
        // 枠で囲まれていない余白では、広げてから「囲まれていない」と判定して 1 マスに戻すため、
        // 罫線の位置だけで大きな格子を作られると判定が格子全体の二乗に膨らむ。
        // 正当な表では判定量は格子全体の数倍〜20 倍程度に収まる（横に 2 ページへ分かれた表は、2 ページ目の
        // 罫線の無い余白が広く 20 倍を超えることがある）。格子全体に比例する上限を設け、超えたら格子をやめる
        long workLimit = 32L * rows * cols + 65536;
        long work = 0;
        int[][] owner = new int[rows][cols];
        for (int[] row : owner) {
            java.util.Arrays.fill(row, -1);
        }
        List<int[]> regions = new ArrayList<>();
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                if (owner[r][c] >= 0) {
                    continue;
                }
                int c2 = c;
                while (c2 + 1 < cols && !rightBorder[r][c2] && owner[r][c2 + 1] < 0) {
                    c2++;
                    if (++work > workLimit) {
                        return null;
                    }
                }
                int r2 = r;
                while (r2 + 1 < rows) {
                    work += c2 - c + 1L;
                    if (work > workLimit) {
                        return null;
                    }
                    if (!canExtendDown(bottomBorder, rightBorder, owner, r2, c, c2)) {
                        break;
                    }
                    r2++;
                }
                if (r2 > r || c2 > c) {
                    work += 2L * (r2 - r + c2 - c + 2);
                    if (work > workLimit) {
                        return null;
                    }
                    if (!enclosed(rightBorder, bottomBorder, r, c, r2, c2)) {
                        // 枠で囲まれていない範囲は結合セルではなく、罫線の無い余白。1 マスずつに分ける
                        r2 = r;
                        c2 = c;
                    }
                }
                int id = regions.size();
                regions.add(new int[]{r, c, r2, c2});
                for (int rr = r; rr <= r2; rr++) {
                    for (int cc = c; cc <= c2; cc++) {
                        owner[rr][cc] = id;
                    }
                }
            }
        }

        // 文字を中心座標でセルへ振り分ける。罫線の無い余白では、Excel の「隣の空セルへのはみ出し」と同じく、
        // ひと続きの文字列（語）を書き始めのセルにまとめて入れる
        List<List<Glyph>> cellGlyphs = new ArrayList<>();
        for (int i = 0; i < regions.size(); i++) {
            cellGlyphs.add(new ArrayList<>());
        }
        java.util.Map<Integer, List<Glyph>> byRow = new java.util.TreeMap<>();
        for (Glyph g : glyphs) {
            int r = indexOf(rowEdges, g.cy, rows);
            if (r >= 0 && indexOf(colEdges, g.x + g.width / 2, cols) >= 0) {
                byRow.computeIfAbsent(r, k -> new ArrayList<>()).add(g);
            }
        }
        for (var entry : byRow.entrySet()) {
            int r = entry.getKey();
            for (List<Glyph> line : splitLines(entry.getValue())) {
                line.sort(Comparator.comparingDouble(g -> g.x));
                int runOwner = -1;
                int prevCol = -1;
                Glyph prev = null;
                for (Glyph g : line) {
                    int c = indexOf(colEdges, g.x + g.width / 2, cols);
                    boolean continues = prev != null
                            && !bordered(rightBorderPrefix, r, prevCol, c)
                            && g.x - (prev.x + prev.width) <= Math.max(prev.size, g.size) * 1.2f;
                    if (!continues) {
                        runOwner = owner[r][c];
                    }
                    cellGlyphs.get(runOwner).add(g);
                    prev = g;
                    prevCol = c;
                }
            }
        }

        SheetGrid.Builder builder = SheetGrid.builder("pdf", rows, cols);
        for (int i = 0; i < regions.size(); i++) {
            int[] region = regions.get(i);
            String text = cellText(cellGlyphs.get(i), colEdges[region[3] + 1] - colEdges[region[1]]);
            if (!text.isBlank()) {
                builder.value(region[0], region[1], text);
            }
            builder.merge(region[0], region[1], region[2], region[3]);
        }
        return builder.build();
    }

    /** 1 行下へ結合範囲を広げられるか（範囲の下に罫線が無く、下の行の範囲内に縦の罫線も無い）。 */
    private static boolean canExtendDown(boolean[][] bottom, boolean[][] right, int[][] owner, int r, int c1, int c2) {
        for (int c = c1; c <= c2; c++) {
            if (bottom[r][c] || owner[r + 1][c] >= 0) {
                return false;
            }
            if (c < c2 && right[r + 1][c]) {
                return false;
            }
        }
        return true;
    }

    /** 長方形の外周の大半に罫線があるか（Excel の結合セルは枠で囲まれている）。 */
    private static boolean enclosed(boolean[][] right, boolean[][] bottom, int r1, int c1, int r2, int c2) {
        int edges = 0;
        int bordered = 0;
        for (int c = c1; c <= c2; c++) {
            edges += 2;
            if (r1 > 0 && bottom[r1 - 1][c]) {
                bordered++;
            }
            if (bottom[r2][c]) {
                bordered++;
            }
        }
        for (int r = r1; r <= r2; r++) {
            edges += 2;
            if (c1 > 0 && right[r][c1 - 1]) {
                bordered++;
            }
            if (right[r][c2]) {
                bordered++;
            }
        }
        return bordered * 4 >= edges * 3;
    }

    /** 列 {@code from} と列 {@code to} の間に縦の罫線があるか（行ごとの累積和で引く）。 */
    private static boolean bordered(int[][] rightBorderPrefix, int r, int from, int to) {
        int lo = Math.min(from, to);
        int hi = Math.max(from, to);
        return rightBorderPrefix[r][hi] > rightBorderPrefix[r][lo];
    }

    /** 同じ格子行の文字を、y 座標で文字の行に分ける。 */
    private static List<List<Glyph>> splitLines(List<Glyph> glyphs) {
        List<Glyph> sorted = new ArrayList<>(glyphs);
        sorted.sort(Comparator.comparingDouble(g -> g.cy));
        List<List<Glyph>> lines = new ArrayList<>();
        List<Glyph> current = new ArrayList<>();
        float lineY = Float.NaN;
        for (Glyph g : sorted) {
            if (!current.isEmpty() && Math.abs(g.cy - lineY) > Math.max(1.5f, g.size * 0.4f)) {
                lines.add(current);
                current = new ArrayList<>();
            }
            if (current.isEmpty()) {
                lineY = g.cy;
            }
            current.add(g);
        }
        if (!current.isEmpty()) {
            lines.add(current);
        }
        return lines;
    }

    /**
     * 線分を最も近い境界の番号ごとにまとめ、境界に沿った範囲（重なりは統合）にする。
     * 同じ線が何度も描かれていても、統合後の範囲は増えない。
     */
    private static java.util.Map<Integer, List<float[]>> intervalsByEdge(List<Segment> segments, float[] edges) {
        java.util.Map<Integer, List<float[]>> grouped = new java.util.HashMap<>();
        for (Segment segment : segments) {
            int at = java.util.Arrays.binarySearch(edges, segment.at);
            int insertion = at >= 0 ? at : -at - 1;
            int best = -1;
            float bestDistance = Float.MAX_VALUE;
            for (int i = insertion - 1; i <= insertion; i++) {
                if (i >= 0 && i < edges.length && Math.abs(edges[i] - segment.at) < bestDistance) {
                    bestDistance = Math.abs(edges[i] - segment.at);
                    best = i;
                }
            }
            if (best >= 0 && bestDistance <= TOLERANCE) {
                grouped.computeIfAbsent(best, k -> new ArrayList<>())
                        .add(new float[]{segment.from - TOLERANCE, segment.to + TOLERANCE});
            }
        }
        for (List<float[]> intervals : grouped.values()) {
            intervals.sort(Comparator.comparingDouble(a -> a[0]));
            List<float[]> merged = new ArrayList<>();
            for (float[] interval : intervals) {
                if (!merged.isEmpty() && interval[0] <= merged.get(merged.size() - 1)[1]) {
                    merged.get(merged.size() - 1)[1] = Math.max(merged.get(merged.size() - 1)[1], interval[1]);
                } else {
                    merged.add(interval);
                }
            }
            intervals.clear();
            intervals.addAll(merged);
        }
        return grouped;
    }

    /** 統合済みの範囲のどれかが {@code cross} を覆っているか。 */
    private static boolean covered(List<float[]> intervals, float cross) {
        if (intervals == null) {
            return false;
        }
        int lo = 0;
        int hi = intervals.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            float[] interval = intervals.get(mid);
            if (cross < interval[0]) {
                hi = mid - 1;
            } else if (cross > interval[1]) {
                lo = mid + 1;
            } else {
                return true;
            }
        }
        return false;
    }

    private static int indexOf(float[] edges, float v, int limit) {
        int at = java.util.Arrays.binarySearch(edges, v);
        int index = at >= 0 ? at : -at - 2;
        return index >= 0 && index < limit && index < edges.length - 1 ? index : -1;
    }

    /** 近い座標を 1 本にまとめ、昇順の境界列にする。 */
    private static float[] cluster(List<Float> values) {
        List<Float> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        List<Float> result = new ArrayList<>();
        float sum = 0;
        int n = 0;
        float last = Float.NaN;
        for (float v : sorted) {
            if (n > 0 && v - last > TOLERANCE) {
                result.add(sum / n);
                sum = 0;
                n = 0;
            }
            sum += v;
            n++;
            last = v;
        }
        if (n > 0) {
            result.add(sum / n);
        }
        float[] edges = new float[result.size()];
        for (int i = 0; i < edges.length; i++) {
            edges[i] = result.get(i);
        }
        return edges;
    }

    /**
     * セル内の文字を行ごとにまとめて文字列にする。行が幅いっぱいまで埋まっているときは Excel の折り返しとみなして
     * そのままつなぎ、そうでなければセル内改行として改行を入れる。
     */
    static String cellText(List<Glyph> glyphs, float cellWidth) {
        if (glyphs.isEmpty()) {
            return "";
        }
        List<Glyph> sorted = new ArrayList<>(glyphs);
        sorted.sort(Comparator.comparingDouble((Glyph g) -> g.cy).thenComparingDouble(g -> g.x));
        List<List<Glyph>> lines = new ArrayList<>();
        List<Glyph> current = new ArrayList<>();
        float lineY = Float.NaN;
        for (Glyph g : sorted) {
            if (!current.isEmpty() && Math.abs(g.cy - lineY) > Math.max(1.5f, g.size * 0.4f)) {
                lines.add(current);
                current = new ArrayList<>();
            }
            if (current.isEmpty()) {
                lineY = g.cy;
            }
            current.add(g);
        }
        lines.add(current);

        StringBuilder sb = new StringBuilder();
        boolean previousWrapped = false;
        float previousRight = 0;
        float previousLeft = 0;
        for (int i = 0; i < lines.size(); i++) {
            List<Glyph> line = lines.get(i);
            line.sort(Comparator.comparingDouble(g -> g.x));
            StringBuilder text = new StringBuilder();
            Glyph prev = null;
            for (Glyph g : line) {
                if (prev != null && needsSpace(prev, g)) {
                    text.append(' ');
                }
                text.append(g.text);
                prev = g;
            }
            if (i > 0) {
                if (!previousWrapped) {
                    sb.append('\n');
                }
            }
            sb.append(text.toString().strip());
            float left = line.get(0).x;
            Glyph last = line.get(line.size() - 1);
            float right = last.x + last.width;
            previousLeft = left;
            previousRight = right;
            // 次の行の先頭の 1 文字分を入れる余白が無ければ折り返し
            float nextWidth = i + 1 < lines.size() ? firstWidth(lines.get(i + 1)) : 0;
            previousWrapped = cellWidth - (previousRight - previousLeft) < nextWidth * 2.2f + 3f;
        }
        return dropPageRepeat(sb.toString().replace('\u00A0', ' ').replaceAll(" {2,}", " ").replaceAll(" ?\u3000 ?", "\u3000").strip());
    }

    /**
     * ページ区切りをまたいだセルは、前のページと次のページの両方に同じ文字が描かれる。
     * 改行で区切った前半と後半が全く同じなら 1 回分だけにする。
     */
    static String dropPageRepeat(String text) {
        String[] lines = text.split("\n", -1);
        if (lines.length < 2 || lines.length % 2 != 0) {
            return text;
        }
        int half = lines.length / 2;
        for (int i = 0; i < half; i++) {
            if (!lines[i].equals(lines[half + i])) {
                return text;
            }
        }
        return String.join("\n", java.util.Arrays.copyOf(lines, half));
    }

    private static float firstWidth(List<Glyph> line) {
        Glyph first = line.get(0);
        for (Glyph g : line) {
            if (g.x < first.x) {
                first = g;
            }
        }
        return Math.max(first.width, first.size * 0.5f);
    }

    private static boolean needsSpace(Glyph prev, Glyph g) {
        float gap = g.x - (prev.x + prev.width);
        boolean ascii = isAscii(prev.text) && isAscii(g.text);
        float threshold = ascii ? Math.max(prev.size, g.size) * 0.2f : Math.max(prev.size, g.size) * 0.9f;
        return gap > threshold;
    }

    private static boolean isAscii(String s) {
        return !s.isEmpty() && s.chars().allMatch(ch -> ch < 0x80);
    }

    /** 罫線（1 本の線分）。{@code at} は横線なら y、縦線なら x。{@code from..to} は線の伸びる範囲。 */
    record Segment(float at, float from, float to) {
    }

    /** 1 文字。座標はページ左上を原点にし、ページを積んだ分だけ y をずらしたもの。 */
    record Glyph(String text, float x, float cy, float width, float size) {
    }

    /** 描画命令から罫線を拾う。細い矩形の塗りつぶし・矩形の枠線・直線の描画を線分にする。 */
    private static final class LineCollector extends PDFGraphicsStreamEngine {
        private final List<Segment> horizontals = new ArrayList<>();
        private final List<Segment> verticals = new ArrayList<>();
        private final List<float[]> rectangles = new ArrayList<>();
        private final List<float[]> lines = new ArrayList<>();
        private final float pageTop;
        private final float left;
        private final float offset;
        private Point2D.Float currentPoint = new Point2D.Float();

        LineCollector(PDPage page, PDRectangle box, float offset) {
            super(page);
            this.pageTop = box.getUpperRightY();
            this.left = box.getLowerLeftX();
            this.offset = offset;
        }

        private float x(double x) {
            return (float) x - left;
        }

        private float y(double y) {
            return pageTop - (float) y + offset;
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            // 塗り・線が描かれるまで溜まるため、ここでも上限を見る（addLine の上限だけでは
            // 1 つのパスに矩形を際限なく積んでメモリを使い切れる）
            if (rectangles.size() >= MAX_SEGMENTS) {
                throw new IllegalStateException("罫線が多すぎるため読み取れません");
            }
            float x1 = Math.min(Math.min(x(p0.getX()), x(p1.getX())), Math.min(x(p2.getX()), x(p3.getX())));
            float x2 = Math.max(Math.max(x(p0.getX()), x(p1.getX())), Math.max(x(p2.getX()), x(p3.getX())));
            float y1 = Math.min(Math.min(y(p0.getY()), y(p1.getY())), Math.min(y(p2.getY()), y(p3.getY())));
            float y2 = Math.max(Math.max(y(p0.getY()), y(p1.getY())), Math.max(y(p2.getY()), y(p3.getY())));
            rectangles.add(new float[]{x1, y1, x2, y2});
            currentPoint = new Point2D.Float((float) p0.getX(), (float) p0.getY());
        }

        @Override
        public void moveTo(float x, float y) {
            currentPoint = new Point2D.Float(x, y);
        }

        @Override
        public void lineTo(float x, float y) {
            if (lines.size() >= MAX_SEGMENTS) {
                throw new IllegalStateException("罫線が多すぎるため読み取れません");
            }
            lines.add(new float[]{x(currentPoint.x), y(currentPoint.y), x(x), y(y)});
            currentPoint = new Point2D.Float(x, y);
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            currentPoint = new Point2D.Float(x3, y3);
        }

        @Override
        public Point2D getCurrentPoint() {
            return currentPoint;
        }

        @Override
        public void closePath() {
        }

        @Override
        public void endPath() {
            rectangles.clear();
            lines.clear();
        }

        @Override
        public void strokePath() {
            for (float[] r : rectangles) {
                addLine(r[0], r[1], r[2], r[1]);
                addLine(r[0], r[3], r[2], r[3]);
                addLine(r[0], r[1], r[0], r[3]);
                addLine(r[2], r[1], r[2], r[3]);
            }
            for (float[] l : lines) {
                addLine(l[0], l[1], l[2], l[3]);
            }
            endPath();
        }

        @Override
        public void fillPath(int windingRule) {
            // 細い矩形の塗りつぶしは罫線（Excel の PDF 出力はこの形が多い）。太いものは背景色なので無視
            for (float[] r : rectangles) {
                float w = r[2] - r[0];
                float h = r[3] - r[1];
                if (h <= MAX_LINE_WIDTH && w > h) {
                    addLine(r[0], (r[1] + r[3]) / 2, r[2], (r[1] + r[3]) / 2);
                } else if (w <= MAX_LINE_WIDTH && h > w) {
                    addLine((r[0] + r[2]) / 2, r[1], (r[0] + r[2]) / 2, r[3]);
                }
            }
            endPath();
        }

        @Override
        public void fillAndStrokePath(int windingRule) {
            strokePath();
        }

        private void addLine(float x1, float y1, float x2, float y2) {
            if (horizontals.size() + verticals.size() > MAX_SEGMENTS) {
                throw new IllegalStateException("罫線が多すぎるため読み取れません");
            }
            if (Math.abs(y1 - y2) <= 0.5f && Math.abs(x2 - x1) > 1f) {
                horizontals.add(new Segment((y1 + y2) / 2, Math.min(x1, x2), Math.max(x1, x2)));
            } else if (Math.abs(x1 - x2) <= 0.5f && Math.abs(y2 - y1) > 1f) {
                verticals.add(new Segment((x1 + x2) / 2, Math.min(y1, y2), Math.max(y1, y2)));
            }
        }

        @Override
        public void drawImage(PDImage pdImage) {
        }

        @Override
        public void clip(int windingRule) {
        }

        @Override
        public void shadingFill(COSName shadingName) {
        }
    }

    /** 文字の位置を 1 文字ずつ集める。 */
    private static final class GlyphCollector extends PDFTextStripper {
        private final List<Glyph> glyphs = new ArrayList<>();
        private final float offset;

        GlyphCollector(float offset) {
            this.offset = offset;
            setSortByPosition(false);
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            String unicode = text.getUnicode();
            if (unicode == null || unicode.isEmpty()) {
                return;
            }
            float size = Math.max(text.getFontSizeInPt(), 1f);
            float baseline = text.getYDirAdj();
            float width = Math.max(text.getWidthDirAdj(), 0.1f);
            if (glyphs.size() > MAX_GLYPHS) {
                throw new IllegalStateException("文字が多すぎるため読み取れません");
            }
            glyphs.add(new Glyph(unicode, text.getXDirAdj(), baseline - size * 0.35f + offset, width, size));
        }
    }
}
