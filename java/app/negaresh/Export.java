package app.negaresh;

import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.*;

final class Export {
    static final String[] TYPES = {"TXT", "Word", "PDF", "SRT", "VTT", "پروژهٔ قابل انتقال"};
    static final String[] EXTENSIONS = {"txt", "docx", "pdf", "srt", "vtt", "zip"};
    static final String[] MIME = {"text/plain", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/pdf", "application/x-subrip", "text/vtt", "application/zip"};

    static void write(Projects projects, Projects.Entry project, OutputStream output, int format,
                      Typeface face) throws IOException {
        switch (format) {
            case 0: output.write(project.transcript().getBytes(StandardCharsets.UTF_8)); break;
            case 1: docx(project, output); break;
            case 2: pdf(project, output, face); break;
            case 3:
            case 4: output.write(subtitles(project, format == 4).getBytes(StandardCharsets.UTF_8)); break;
            case 5: projects.pack(project, output); break;
            default: throw new IOException("Unknown format");
        }
    }

    static String clock(double seconds, char separator) {
        long ms = Math.max(0, Math.round(seconds * 1000));
        return String.format(Locale.ROOT, "%02d:%02d:%02d%c%03d",
                ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, separator, ms % 1000);
    }

    private static String subtitles(Projects.Entry project, boolean web) {
        StringBuilder text = new StringBuilder(web ? "WEBVTT\n\n" : "");
        int index = 0;
        for (Projects.Segment part : project.segments) {
            if (part.text.trim().isEmpty()) continue;
            char separator = web ? '.' : ',';
            if (!web) text.append(++index).append('\n');
            text.append(clock(part.start, separator)).append(" --> ")
                    .append(clock(Math.max(part.start + 0.4, part.end), separator)).append('\n');
            if (!part.speaker.isEmpty()) text.append(part.speaker).append(" — ");
            text.append(part.text.replace("-->", "→").replaceAll("\\n{2,}", "\n")).append("\n\n");
        }
        return text.toString();
    }

    private static String xml(String value) {
        String clean = value.replaceAll("[\\p{Cc}&&[^\\n\\t\\r]]", "");
        return clean.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }

    private static void docx(Projects.Entry project, OutputStream output) throws IOException {
        StringBuilder page = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        paragraph(page, project.title);
        for (String line : project.transcript().split("\\R")) paragraph(page, line);
        page.append("</w:body></w:document>");
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            add(zip, "[Content_Types].xml", "<?xml version=\"1.0\"?>"
                    + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                    + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>");
            add(zip, "_rels/.rels", "<?xml version=\"1.0\"?>"
                    + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>");
            add(zip, "word/document.xml", page.toString());
        }
    }

    private static void paragraph(StringBuilder page, String text) {
        boolean rtl = TextDirectionHeuristics.FIRSTSTRONG_RTL.isRtl(text, 0, text.length());
        page.append("<w:p>").append(rtl ? "<w:pPr><w:bidi/><w:jc w:val=\"right\"/></w:pPr>" : "")
                .append("<w:r><w:t xml:space=\"preserve\">").append(xml(text)).append("</w:t></w:r></w:p>");
    }

    private static void add(ZipOutputStream zip, String name, String body) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(body.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void pdf(Projects.Entry project, OutputStream output, Typeface face) throws IOException {
        TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        paint.setTypeface(face);
        paint.setTextSize(13);
        String body = project.title + "\n\n" + project.transcript();
        StaticLayout layout = StaticLayout.Builder.obtain(body, 0, body.length(), paint, 515)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(5, 1.1f).build();
        PdfDocument document = new PdfDocument();
        try {
            int pageNumber = 0;
            for (int line = 0; line < layout.getLineCount();) {
                int start = layout.getLineTop(line);
                int next = line + 1;
                while (next < layout.getLineCount() && layout.getLineBottom(next) - start <= 754) next++;
                int end = layout.getLineBottom(next - 1);
                PdfDocument.Page page = document.startPage(
                        new PdfDocument.PageInfo.Builder(595, 842, ++pageNumber).create());
                Canvas canvas = page.getCanvas();
                canvas.translate(40, 44);
                canvas.clipRect(0, 0, 515, end - start);
                canvas.translate(0, -start);
                layout.draw(canvas);
                document.finishPage(page);
                line = next;
            }
            document.writeTo(output);
        } finally {
            document.close();
        }
    }
}
