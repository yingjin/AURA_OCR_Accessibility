package edu.rice.mea.icr.pdfDoc;

import com.azure.ai.documentintelligence.models.DocumentFormula;
import com.azure.ai.documentintelligence.models.DocumentPage;
import com.azure.ai.documentintelligence.models.DocumentSpan;
import com.azure.ai.documentintelligence.models.DocumentWord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds invisible text overlays from Azure layout pages in {@code content} reading order
 * (span offset ascending), interleaving words and formulas so screen readers and text
 * extraction follow the same sequence as {@code analyzeResult.content}.
 */
public final class LayoutTextOverlay {

    private LayoutTextOverlay() {}

    /**
     * Reads optional {@code altText} written by Mathpix merge (not always present on the SDK model).
     * Keyed by {@code "pageNum:formulaIdx"} (1-based page, 0-based formula index).
     */
    public static Map<String, String> buildFormulaSpokenTextMap(File jsonFile) {
        Map<String, String> map = new HashMap<>();
        if (jsonFile == null || !jsonFile.isFile()) return map;
        try {
            ObjectMapper om = new ObjectMapper();
            JsonNode root = om.readTree(jsonFile);
            JsonNode analyze = root.has("analyzeResult") ? root.get("analyzeResult") : root;
            JsonNode pages = analyze.path("pages");
            if (!pages.isArray()) return map;
            for (JsonNode page : pages) {
                int pageNum = page.path("pageNumber").asInt(page.path("page_number").asInt(-1));
                if (pageNum <= 0) continue;
                JsonNode formulas = page.path("formulas");
                if (!formulas.isArray()) continue;
                for (int i = 0; i < formulas.size(); i++) {
                    JsonNode f = formulas.get(i);
                    String spoken = firstNonBlank(
                            f.path("altText").asText(null),
                            f.path("spokenText").asText(null),
                            f.path("value").asText(null));
                    if (spoken != null) {
                        map.put(pageNum + ":" + i, spoken);
                    }
                }
            }
        } catch (Exception ignored) {
            // Non-fatal — caller falls back to SDK formula.value
        }
        return map;
    }

    /** Spoken text for a formula: altText map entry, then SDK {@code value}, then default. */
    public static String resolveFormulaSpokenText(
            DocumentFormula formula,
            int pageNum,
            int formulaIdx,
            Map<String, String> spokenByKey) {
        String raw = null;
        if (spokenByKey != null) {
            String fromMap = spokenByKey.get(pageNum + ":" + formulaIdx);
            if (fromMap != null && !fromMap.isBlank()) {
                raw = fromMap;
            }
        }
        if (raw == null && formula != null) {
            String value = formula.getValue();
            if (value != null && !value.isBlank()) {
                raw = value;
            }
        }
        if (raw == null || raw.isBlank()) {
            return "Mathematical formula";
        }
        if (needsLatexPlaintextFallback(raw)) {
            raw = latexToAccessiblePlainText(raw);
        }
        return sanitizeOverlayText(raw);
    }

    /** True when raw LaTeX (aligned blocks, arrays, line breaks) is likely unread by AT. */
    static boolean needsLatexPlaintextFallback(String s) {
        return s.contains("\\begin") || s.contains("\\end{aligned}")
                || s.contains("\\begin{array}") || s.contains("\\\\");
    }

    /**
     * Best-effort LaTeX → plain text for screen readers when Mathpix spoken form
     * is missing.  Keeps equation content; strips environments and command syntax.
     */
    static String latexToAccessiblePlainText(String latex) {
        if (latex == null || latex.isBlank()) return latex;
        String s = latex;
        s = s.replaceAll("\\\\\\[|\\\\\\]", " ");
        s = s.replaceAll("\\\\begin\\{[^}]*\\}|\\\\end\\{[^}]*\\}", " ");
        s = s.replace("\\\\", "; ");
        s = s.replaceAll("\\\\(left|right)", " ");
        s = s.replaceAll("\\\\([a-zA-Z]+)", " $1 ");
        s = s.replaceAll("[{}]", " ");
        s = s.replace('_', ' ').replace('^', ' ');
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? latex : s;
    }

    /**
     * Converts one layout page into {@link TextLine}s sorted by span offset, with formulas
     * interleaved at their {@code :formula:} positions in the document content string.
     */
    public static List<TextLine> pageToTextLinesInReadingOrder(
            DocumentPage docPage,
            Map<String, String> formulaSpokenByKey) {
        List<TextLine> out = new ArrayList<>();
        if (docPage == null) return out;

        Double pageWidth = docPage.getWidth();
        Double pageHeight = docPage.getHeight();
        if (pageWidth == null || pageHeight == null || pageWidth <= 0 || pageHeight <= 0) {
            return out;
        }
        double w = pageWidth;
        double h = pageHeight;
        int pageNum = docPage.getPageNumber() > 0 ? docPage.getPageNumber() : 1;

        List<OrderedOverlay> overlays = new ArrayList<>();

        List<DocumentWord> words = docPage.getWords();
        if (words != null) {
            for (DocumentWord word : words) {
                TextLine line = wordToTextLine(word, w, h);
                if (line == null) continue;
                overlays.add(new OrderedOverlay(spanOffset(word.getSpan()), 0, line));
            }
        }

        List<DocumentFormula> formulas = docPage.getFormulas();
        if (formulas != null) {
            for (int fi = 0; fi < formulas.size(); fi++) {
                DocumentFormula formula = formulas.get(fi);
                String spoken = resolveFormulaSpokenText(formula, pageNum, fi, formulaSpokenByKey);
                TextLine line = formulaToTextLine(formula, w, h, spoken);
                if (line == null) continue;
                overlays.add(new OrderedOverlay(spanOffset(formula.getSpan()), 1, line));
            }
        }

        overlays.sort(Comparator
                .comparingInt((OrderedOverlay o) -> o.offset)
                .thenComparingInt(o -> o.kind));
        for (OrderedOverlay o : overlays) {
            out.add(o.line);
        }
        return out;
    }

    /** Keeps printable ASCII for PDF font encoding (Courier / WinAnsi). */
    public static String sanitizeOverlayText(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            if (c >= 32 && c <= 126) sb.append(c);
            else if (c > 126) sb.append('?');
        }
        return sb.toString().trim();
    }

    private static TextLine wordToTextLine(DocumentWord word, double pageWidth, double pageHeight) {
        String content = word != null ? word.getContent() : null;
        if (content == null || content.isEmpty()) return null;
        if (":formula:".equals(content.trim())) return null;
        float[] bbox = bboxFromPolygon(word.getPolygon(), pageWidth, pageHeight);
        if (bbox == null) return null;
        String text = sanitizeOverlayText(content);
        if (text.isEmpty()) return null;
        return new TextLine(bbox[0], bbox[1], bbox[2], bbox[3], text);
    }

    private static TextLine formulaToTextLine(
            DocumentFormula formula, double pageWidth, double pageHeight, String spoken) {
        if (spoken == null || spoken.isEmpty()) return null;
        float[] bbox = bboxFromPolygon(formula.getPolygon(), pageWidth, pageHeight);
        if (bbox == null) return null;
        return new TextLine(bbox[0], bbox[1], bbox[2], bbox[3], spoken);
    }

    private static float[] bboxFromPolygon(List<Double> polygon, double pageWidth, double pageHeight) {
        if (polygon == null || polygon.isEmpty()) return null;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int i = 0; i + 1 < polygon.size(); i += 2) {
            Double px = polygon.get(i);
            Double py = polygon.get(i + 1);
            if (px == null || py == null) continue;
            minX = Math.min(minX, px);
            maxX = Math.max(maxX, px);
            minY = Math.min(minY, py);
            maxY = Math.max(maxY, py);
        }
        if (minX == Double.MAX_VALUE) return null;
        return new float[] {
                (float) (minX / pageWidth),
                (float) (minY / pageHeight),
                (float) Math.max(0, (maxX - minX) / pageWidth),
                (float) Math.max(0, (maxY - minY) / pageHeight),
        };
    }

    private static float[] bboxFromPolygon(Iterable<Double> polygon, double pageWidth, double pageHeight) {
        if (polygon == null) return null;
        List<Double> list = new ArrayList<>();
        for (Double d : polygon) list.add(d);
        return bboxFromPolygon(list, pageWidth, pageHeight);
    }

    private static int spanOffset(DocumentSpan span) {
        return span != null ? span.getOffset() : Integer.MAX_VALUE;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    private static final class OrderedOverlay {
        final int offset;
        /** 0 = word, 1 = formula (formula after word at same offset). */
        final int kind;
        final TextLine line;

        OrderedOverlay(int offset, int kind, TextLine line) {
            this.offset = offset;
            this.kind = kind;
            this.line = line;
        }
    }
}
