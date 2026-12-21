package com.aies.service;

import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.List;

/** A4 中文报表。长标题按实际字宽换行，跨页时重复当前表头。 */
final class ReportPdf implements AutoCloseable {
    private static final String FONT_COLLECTION_SUFFIX = ".ttc";
    private static final int MIN_SECTION_SPACE = 140;

    private static final Color TEAL = new Color(17, 83, 91);
    private static final Color INK = new Color(33, 50, 63);
    private static final Color LIGHT = new Color(228, 241, 240);
    private final PDDocument document = new PDDocument();
    private TrueTypeCollection collection;
    private PDType0Font font;
    private PDPageContentStream stream;
    private int y;

    ReportPdf() throws IOException {
        String path = System.getenv("AIES_REPORT_FONT");
        if (path == null || path.isBlank()) {
            path = File.separatorChar == '/' ? "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"
                    : System.getenv("WINDIR") + "/Fonts/simsun.ttc";
        }
        try {
            if (path.endsWith(FONT_COLLECTION_SUFFIX)) {
                collection = new TrueTypeCollection(new File(path));
                collection.processAllFonts(face -> {
                    if (font == null) {
                        font = PDType0Font.load(document, face, true);
                    }
                });
            } else {
                font = PDType0Font.load(document, new File(path));
            }
            if (font == null) {
                throw new IOException("未找到中文报表字体，请配置 AIES_REPORT_FONT");
            }
        } catch (IOException | RuntimeException ex) {
            close();
            throw ex;
        }
    }

    void section(String title, String[] headers, List<Object[]> rows) throws IOException {
        if (y < MIN_SECTION_SPACE) {
            newPage();
        }
        header(title, headers);
        if (rows.isEmpty()) {
            text("暂无数据", 48, y, 10, INK);
            y -= 18;
        }
        for (Object[] row : rows) {
            String label = row[0] == null ? "-" : row[0].toString();
            var lines = wrap(label, headers.length == 2 ? 382 : 205);
            for (int line = 0; line < lines.size(); line++) {
                if (y < 52) {
                    newPage();
                    header(title + "（续）", headers);
                }
                text(lines.get(line), 48, y, 10, INK);
                if (line == 0) {
                    for (int i = 1; i < row.length; i++) {
                        String value = row[i] == null ? "-" : row[i].toString();
                        text(value, column(i, headers.length), y, 10, INK);
                    }
                }
                y -= 16;
            }
            y -= 4;
        }
        y -= 12;
    }

    private void newPage() throws IOException {
        if (stream != null) {
            stream.close();
        }
        var page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        stream = new PDPageContentStream(document, page);
        text("实训教学评价报表", 40, 788, 19, TEAL);
        text("AIES    /    " + document.getNumberOfPages(), 465, 790, 10, TEAL);
        y = 752;
    }

    private void header(String title, String[] headers) throws IOException {
        text(title, 40, y, 13, TEAL);
        stream.setNonStrokingColor(LIGHT);
        stream.addRect(40, y - 32, 515, 22);
        stream.fill();
        for (int i = 0; i < headers.length; i++) {
            text(headers[i], column(i, headers.length), y - 25, 10, TEAL);
        }
        y -= 49;
    }

    private int column(int index, int count) {
        return index == 0 ? 48 : count == 2 ? 445 : 264 + (index - 1) * 72;
    }

    private List<String> wrap(String value, int width) throws IOException {
        var lines = new java.util.ArrayList<String>();
        var line = new StringBuilder();
        float used = 0;
        for (int offset = 0; offset < value.length(); ) {
            int code = value.codePointAt(offset);
            offset += Character.charCount(code);
            String glyph = Character.isISOControl(code) ? " " : Character.toString(code);
            float glyphWidth;
            try {
                glyphWidth = font.getStringWidth(glyph) / 100;
            } catch (IllegalArgumentException unavailable) {
                glyph = "?";
                glyphWidth = font.getStringWidth(glyph) / 100;
            }
            if (used + glyphWidth > width) {
                lines.add(line.toString());
                line.setLength(0);
                used = 0;
            }
            line.append(glyph);
            used += glyphWidth;
        }
        lines.add(line.toString());
        return lines;
    }

    private void text(String value, int x, int baseline, int size, Color color) throws IOException {
        stream.beginText();
        stream.setNonStrokingColor(color);
        stream.setFont(font, size);
        stream.newLineAtOffset(x, baseline);
        stream.showText(value);
        stream.endText();
    }

    byte[] finish() throws IOException {
        stream.close();
        stream = null;
        var out = new ByteArrayOutputStream();
        document.save(out);
        return out.toByteArray();
    }

    @Override
    public void close() throws IOException {
        try (var fonts = collection; var pdf = document; var content = stream) {
            // 先关闭页面和文档，最后释放共享字体集合。
        }
    }
}
