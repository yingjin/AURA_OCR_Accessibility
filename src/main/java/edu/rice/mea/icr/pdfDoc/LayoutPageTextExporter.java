package edu.rice.mea.icr.pdfDoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Exports one plain-text file per page from Azure layout JSON.
 * Figure regions can include {@code [alternate text: …]} markers or be omitted.
 */
public final class LayoutPageTextExporter {

    public enum FigureTextMode {
        /** Insert {@code [alternate text: …]} at each figure position in reading order. */
        WITH_ALT_TEXT,
        /** Omit figure regions; export paragraph and formula text only. */
        TEXT_ONLY
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LayoutPageTextExporter() {}

    /**
     * Writes {@code <outputDir>/<baseName>_page_NNN.txt} files and returns a zip
     * {@code <outputDir>/<baseName>-page-text.zip} containing them.
     */
    public static File exportZip(File layoutJsonFile, File outputDir, String sourceBaseName,
                                 FigureTextMode figureMode) throws IOException {
        if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
            throw new IOException("Layout JSON file not found");
        }
        if (outputDir == null) {
            throw new IOException("Output directory is required");
        }
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            throw new IOException("Could not create output directory: " + outputDir);
        }
        String base = sanitizeBaseName(sourceBaseName);
        if (base.isBlank()) {
            base = stripExtension(layoutJsonFile.getName());
        }

        JsonNode root = MAPPER.readTree(layoutJsonFile);
        JsonNode analyze = root.has("analyzeResult") ? root.get("analyzeResult") : root;
        if (analyze == null || !analyze.isObject()) {
            throw new IOException("Invalid layout JSON: missing analyzeResult");
        }

        Map<Integer, List<Segment>> byPage = collectSegments(analyze, figureMode);
        if (byPage.isEmpty()) {
            throw new IOException("No page content found in layout JSON");
        }

        List<Integer> pageNumbers = new ArrayList<>(byPage.keySet());
        pageNumbers.sort(Integer::compareTo);

        List<File> pageFiles = new ArrayList<>();
        int pad = Math.max(3, String.valueOf(pageNumbers.get(pageNumbers.size() - 1)).length());
        for (int pageNum : pageNumbers) {
            String pageFileName = String.format(Locale.ROOT, "%s_page_%0" + pad + "d.txt", base, pageNum);
            File pageFile = new File(outputDir, pageFileName);
            writePageFile(pageFile, byPage.get(pageNum));
            pageFiles.add(pageFile);
        }

        String zipName = base + "-page-text.zip";
        File zipFile = new File(outputDir, zipName);
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            for (File pageFile : pageFiles) {
                ZipEntry entry = new ZipEntry(pageFile.getName());
                entry.setSize(pageFile.length());
                zos.putNextEntry(entry);
                try (FileInputStream fis = new FileInputStream(pageFile)) {
                    fis.transferTo(zos);
                }
                zos.closeEntry();
            }
        }
        return zipFile;
    }

    private static void writePageFile(File pageFile, List<Segment> segments) throws IOException {
        segments.sort(Comparator.comparingLong(s -> s.sortKey));
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(pageFile), StandardCharsets.UTF_8))) {
            boolean first = true;
            for (Segment seg : segments) {
                if (seg.text == null || seg.text.isBlank()) continue;
                if (!first) w.write("\n\n");
                w.write(seg.text.trim());
                first = false;
            }
            if (first) {
                w.write("");
            }
        }
    }

    private static Map<Integer, List<Segment>> collectSegments(JsonNode analyze, FigureTextMode figureMode) {
        Map<Integer, List<Segment>> byPage = new HashMap<>();

        JsonNode paragraphs = analyze.get("paragraphs");
        if (paragraphs != null && paragraphs.isArray()) {
            for (JsonNode p : paragraphs) {
                String role = textField(p, "role");
                if (isSkippableRole(role)) continue;
                String content = textField(p, "content", "text");
                if (content.isBlank()) continue;
                addSegment(byPage, p, content, spanOffset(p));
            }
        }

        if (figureMode == FigureTextMode.WITH_ALT_TEXT) {
            JsonNode figures = analyze.get("figures");
            if (figures != null && figures.isArray()) {
                for (JsonNode fig : figures) {
                    String alt = firstNonBlank(
                            textField(fig, "altText"),
                            textField(fig, "extendedAltText"),
                            captionText(fig));
                    if (alt.isBlank()) {
                        alt = "figure";
                    }
                    String marker = "[alternate text: " + alt + "]";
                    addSegment(byPage, fig, marker, spanOffset(fig));
                }
            }
        }

        JsonNode topFormulas = analyze.get("formulas");
        if (topFormulas != null && topFormulas.isArray()) {
            for (JsonNode f : topFormulas) {
                String val = firstNonBlank(textField(f, "content", "value", "text"));
                if (!val.isBlank()) {
                    addSegment(byPage, f, val, spanOffset(f));
                }
            }
        }

        JsonNode pages = analyze.get("pages");
        if (pages != null && pages.isArray()) {
            for (int i = 0; i < pages.size(); i++) {
                JsonNode page = pages.get(i);
                int pageNum = intField(page, "pageNumber", "page_number", i + 1);
                JsonNode pageFormulas = page.get("formulas");
                if (pageFormulas == null || !pageFormulas.isArray()) continue;
                for (JsonNode f : pageFormulas) {
                    String val = firstNonBlank(
                            textField(f, "value", "content", "text"),
                            textField(f, "altText", "spokenText"));
                    if (val.isBlank()) continue;
                    long sortKey = bboxSortKey(f, pageNum);
                    if (sortKey == Long.MAX_VALUE) {
                        sortKey = spanOffset(f);
                    }
                    byPage.computeIfAbsent(pageNum, k -> new ArrayList<>())
                            .add(new Segment(sortKey, val));
                }
            }
        }

        return byPage;
    }

    private static void addSegment(Map<Integer, List<Segment>> byPage, JsonNode node, String text, long spanSort) {
        JsonNode regions = node.get("boundingRegions");
        if (regions != null && regions.isArray() && regions.size() > 0) {
            for (JsonNode br : regions) {
                int pageNum = intField(br, "pageNumber", "page_number", -1);
                if (pageNum < 1) continue;
                long sortKey = spanSort != Long.MAX_VALUE ? spanSort : bboxSortKey(br, pageNum);
                byPage.computeIfAbsent(pageNum, k -> new ArrayList<>()).add(new Segment(sortKey, text));
            }
            return;
        }
        int pageNum = intField(node, "pageNumber", "page_number", 1);
        long sortKey = spanSort != Long.MAX_VALUE ? spanSort : bboxSortKey(node, pageNum);
        byPage.computeIfAbsent(pageNum, k -> new ArrayList<>()).add(new Segment(sortKey, text));
    }

    private static boolean isSkippableRole(String role) {
        if (role == null || role.isBlank()) return false;
        String r = role.trim().toLowerCase(Locale.ROOT);
        return "pagenumber".equals(r) || "pageheader".equals(r) || "pagefooter".equals(r);
    }

    private static String captionText(JsonNode fig) {
        JsonNode cap = fig.get("caption");
        if (cap == null || cap.isNull()) return "";
        if (cap.isTextual()) return cap.asText("").trim();
        return textField(cap, "content", "text");
    }

    private static long spanOffset(JsonNode node) {
        JsonNode spans = node.get("spans");
        if (spans != null && spans.isArray() && spans.size() > 0) {
            JsonNode first = spans.get(0);
            if (first != null && first.has("offset")) {
                return first.get("offset").asLong(0);
            }
        }
        return Long.MAX_VALUE;
    }

    private static long bboxSortKey(JsonNode node, int pageNum) {
        JsonNode regions = node.get("boundingRegions");
        JsonNode polyNode = node.get("polygon");
        double[] bbox = null;
        if (regions != null && regions.isArray()) {
            for (JsonNode br : regions) {
                int pn = intField(br, "pageNumber", "page_number", pageNum);
                if (pn != pageNum) continue;
                bbox = bboxFromPolygon(br.get("polygon"));
                if (bbox != null) break;
            }
        }
        if (bbox == null && polyNode != null) {
            bbox = bboxFromPolygon(polyNode);
        }
        if (bbox == null) return Long.MAX_VALUE;
        // Sort top-to-bottom, then left-to-right (Azure Y increases downward).
        long top = Math.round(bbox[1] * 1_000_000);
        long left = Math.round(bbox[0] * 1_000_000);
        return top * 10_000_000L + left;
    }

    private static double[] bboxFromPolygon(JsonNode polygon) {
        if (polygon == null || !polygon.isArray() || polygon.size() < 4) return null;
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        int n = polygon.size();
        int step = (n >= 8) ? 2 : 1;
        for (int i = 0; i + 1 < n; i += step) {
            double x = polygon.get(i).asDouble();
            double y = polygon.get(i + 1).asDouble();
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        if (!Double.isFinite(minX)) return null;
        return new double[]{minX, minY, maxX, maxY};
    }

    private static String textField(JsonNode node, String... keys) {
        if (node == null) return "";
        for (String k : keys) {
            JsonNode v = node.get(k);
            if (v != null && !v.isNull() && v.isTextual()) {
                String t = v.asText("").trim();
                if (!t.isEmpty()) return t;
            }
        }
        return "";
    }

    private static int intField(JsonNode node, String k1, String k2, int defaultVal) {
        if (node == null) return defaultVal;
        if (node.has(k1)) return node.get(k1).asInt(defaultVal);
        if (node.has(k2)) return node.get(k2).asInt(defaultVal);
        return defaultVal;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }

    private static String sanitizeBaseName(String name) {
        if (name == null) return "";
        String base = stripExtension(name.trim());
        if (base.startsWith("OCRed-")) base = base.substring(6);
        if (base.startsWith("Tagged-")) base = base.substring(7);
        return base.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static String stripExtension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static final class Segment {
        final long sortKey;
        final String text;

        Segment(long sortKey, String text) {
            this.sortKey = sortKey;
            this.text = text;
        }
    }
}
