package edu.rice.mea.icr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Extracts a compact, semantically-ordered context bundle for each figure in
 * an Azure Document Intelligence layout JSON.
 *
 * For each figure we build:
 *   - the figure's own caption (Azure already groups this),
 *   - the closest preceding section heading,
 *   - paragraphs that explicitly reference the figure ("Figure 2 shows ...", "Fig. 3"),
 *   - the immediately-adjacent paragraphs (above/below, same column).
 *
 * Ranking is a weighted score (caption + reference + heading + distance +
 * column + reading-order) rather than raw nearest-neighbor by coordinates;
 * pure coordinate distance fails on multi-column layouts where the closest
 * geometric block belongs to the wrong column.
 *
 * Output is bounded to ~1500 words so we don't dilute the LLM's attention or
 * invite hallucination.
 */
public final class FigureContextExtractor {

    /** Bundle handed to the alt-text generator. */
    public static final class FigureContext {
        public final int arrayIndex;        // index into analyzeResult.figures[] (stable lookup key)
        public final String figureId;
        public final int pageNumber;
        public final double[] bboxIn;       // [minX, minY, maxX, maxY] in inches (Azure layout coords)
        public final double pageWidthIn;
        public final double pageHeightIn;
        public final String caption;
        public final String sectionHeading;
        public final List<String> referencingParagraphs;
        public final List<String> adjacentParagraphs;

        FigureContext(int arrayIndex, String figureId, int pageNumber, double[] bboxIn,
                      double pageWidthIn, double pageHeightIn,
                      String caption, String sectionHeading,
                      List<String> referencingParagraphs,
                      List<String> adjacentParagraphs) {
            this.arrayIndex = arrayIndex;
            this.figureId = figureId;
            this.pageNumber = pageNumber;
            this.bboxIn = bboxIn;
            this.pageWidthIn = pageWidthIn;
            this.pageHeightIn = pageHeightIn;
            this.caption = caption;
            this.sectionHeading = sectionHeading;
            this.referencingParagraphs = referencingParagraphs;
            this.adjacentParagraphs = adjacentParagraphs;
        }
    }

    /** Matches "Figure 1", "Fig. 2a", "FIGURE 3.1", "Fig 4" inside a paragraph body. */
    private static final Pattern FIG_REF =
            Pattern.compile("\\b(?:figure|fig\\.?)\\s*([0-9]+(?:\\.[0-9]+)?[a-z]?)\\b",
                    Pattern.CASE_INSENSITIVE);

    /** Bound on combined context length (chars) to avoid LLM dilution. */
    private static final int CONTEXT_CHAR_BUDGET = 6000;
    private static final int MAX_REFERENCING = 4;
    private static final int MAX_ADJACENT = 2;

    private FigureContextExtractor() {}

    public static List<FigureContext> extract(File layoutJsonFile) throws IOException {
        ObjectMapper om = new ObjectMapper();
        return extract(om.readTree(layoutJsonFile));
    }

    public static List<FigureContext> extract(JsonNode root) {
        JsonNode analyze = root.has("analyzeResult") ? root.get("analyzeResult") : root;
        JsonNode figuresNode = firstArray(analyze, "figures");
        if (figuresNode == null) return Collections.emptyList();

        List<JsonNode> paragraphs = asList(firstArray(analyze, "paragraphs"));
        List<JsonNode> pages      = asList(firstArray(analyze, "pages"));

        List<FigureContext> result = new ArrayList<>();
        for (int idx = 0; idx < figuresNode.size(); idx++) {
            FigureContext ctx = buildOne(idx, figuresNode.get(idx), paragraphs, pages);
            if (ctx != null) result.add(ctx);
        }
        return result;
    }

    private static FigureContext buildOne(int arrayIndex, JsonNode fig, List<JsonNode> paragraphs, List<JsonNode> pages) {
        String id = textOrEmpty(fig, "id");
        JsonNode br = firstRegion(fig);
        if (br == null) return null;
        int pageNum = intField(br, "pageNumber", "page_number");
        if (pageNum <= 0) return null;
        double[] bbox = polygonBbox(br.get("polygon"));
        if (bbox == null) return null;

        double[] pageDims = pageDims(pages, pageNum);

        String caption = "";
        JsonNode capNode = fig.get("caption");
        if (capNode != null && !capNode.isNull()) {
            caption = sanitize(textOrEmpty(capNode, "content"));
        }

        String figureNumber = extractFigureNumber(caption, id);

        // Score each paragraph relative to the figure
        List<Scored> ranked = new ArrayList<>();
        for (JsonNode p : paragraphs) {
            ParaInfo info = paraInfo(p, pageNum, bbox, figureNumber);
            if (info == null) continue;
            if (containedIn(info.bbox, bbox)) continue;     // skip blocks inside the figure
            if (matchesCaption(info.content, caption)) continue;
            ranked.add(new Scored(info, scoreParagraph(info)));
        }
        ranked.sort((a, b) -> Double.compare(b.score, a.score));

        String sectionHeading = pickSectionHeading(paragraphs, pageNum, bbox);

        List<String> referencing = new ArrayList<>();
        List<String> adjacent    = new ArrayList<>();
        int budget = CONTEXT_CHAR_BUDGET;

        for (Scored s : ranked) {
            if (referencing.size() >= MAX_REFERENCING && adjacent.size() >= MAX_ADJACENT) break;
            if (budget <= 0) break;
            String body = s.info.content;
            if (body.length() > budget) body = body.substring(0, Math.max(0, budget)) + "…";
            if (s.info.referencesFigure && referencing.size() < MAX_REFERENCING) {
                referencing.add(body);
                budget -= body.length();
            } else if (s.info.adjacent && adjacent.size() < MAX_ADJACENT) {
                adjacent.add(body);
                budget -= body.length();
            }
        }

        return new FigureContext(arrayIndex, id, pageNum, bbox, pageDims[0], pageDims[1],
                caption, sectionHeading, referencing, adjacent);
    }

    /**
     * Weighted score combining the priority hierarchy from the alt-text
     * extraction guidelines (caption > references > heading > adjacency >
     * geometry).  Each signal is independent and additive so a paragraph
     * scoring high on multiple signals is preferred.
     */
    private static double scoreParagraph(ParaInfo info) {
        double s = 0;
        if (info.referencesFigure) s += 50;             // explicit "Figure X shows..."
        if (info.matchedThisFigure) s += 40;            // same figure number as caption/id
        if (info.adjacent)         s += 20;             // immediately above/below
        if (info.sameColumn)       s += 10;             // multi-column safety
        s += Math.max(0, 12 - info.verticalDistanceIn * 2);  // close-by, decays fast
        if (info.role != null && info.role.toLowerCase().contains("caption")) s += 5;
        return s;
    }

    private static String pickSectionHeading(List<JsonNode> paragraphs, int pageNum, double[] figBbox) {
        // Walk paragraphs in document reading order; remember the most recent
        // heading at or above the figure's top edge.
        String latestHeading = "";
        for (JsonNode p : paragraphs) {
            String role = textOrEmpty(p, "role").toLowerCase();
            boolean isHeading = role.contains("title")
                    || role.contains("section")
                    || role.contains("heading");
            if (!isHeading) continue;
            String content = sanitize(textOrEmpty(p, "content"));
            if (content.isEmpty()) continue;

            ParaInfo info = paraInfo(p, pageNum, figBbox, null);
            if (info == null) {
                // earlier-page heading still counts as a candidate
                latestHeading = content;
                continue;
            }
            if (info.bbox[1] <= figBbox[1] + 0.05) {       // at or above figure top
                latestHeading = content;
            }
        }
        return latestHeading;
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static final class ParaInfo {
        String content;
        String role;
        double[] bbox;
        double verticalDistanceIn;
        boolean referencesFigure;
        boolean matchedThisFigure;
        boolean adjacent;
        boolean sameColumn;
    }

    private static final class Scored {
        final ParaInfo info;
        final double score;
        Scored(ParaInfo info, double score) { this.info = info; this.score = score; }
    }

    /**
     * Returns positional info for a paragraph relative to a figure on the same
     * page, or null if the paragraph isn't on that page or has no usable bbox.
     */
    private static ParaInfo paraInfo(JsonNode p, int targetPage, double[] figBbox,
                                     String figureNumber) {
        JsonNode regions = firstArray(p, "boundingRegions");
        if (regions == null) return null;
        for (JsonNode br : regions) {
            int pn = intField(br, "pageNumber", "page_number");
            if (pn != targetPage) continue;
            double[] bbox = polygonBbox(br.get("polygon"));
            if (bbox == null) continue;

            ParaInfo info = new ParaInfo();
            info.content = sanitize(textOrEmpty(p, "content"));
            info.role = textOrEmpty(p, "role");
            info.bbox = bbox;

            if (bbox[3] < figBbox[1])      info.verticalDistanceIn = figBbox[1] - bbox[3];
            else if (bbox[1] > figBbox[3]) info.verticalDistanceIn = bbox[1] - figBbox[3];
            else                            info.verticalDistanceIn = 0;
            info.adjacent = info.verticalDistanceIn <= 1.0;

            double overlap = Math.max(0,
                    Math.min(bbox[2], figBbox[2]) - Math.max(bbox[0], figBbox[0]));
            double width = Math.max(0.001, bbox[2] - bbox[0]);
            info.sameColumn = overlap / width >= 0.3;

            java.util.regex.Matcher m = FIG_REF.matcher(info.content);
            info.referencesFigure = m.find();
            if (info.referencesFigure && figureNumber != null && !figureNumber.isEmpty()) {
                m.reset();
                while (m.find()) {
                    if (normalizeFigNum(m.group(1)).equals(normalizeFigNum(figureNumber))) {
                        info.matchedThisFigure = true;
                        break;
                    }
                }
                // A "Figure N" citation for a *different* figure is not useful
                // surrounding context for this crop — demote it.
                if (!info.matchedThisFigure) info.referencesFigure = false;
            }
            return info;
        }
        return null;
    }

    /** Pulls "2", "3.1", "4a" from caption / Azure id when present. */
    private static String extractFigureNumber(String caption, String figureId) {
        if (caption != null && !caption.isEmpty()) {
            java.util.regex.Matcher m = FIG_REF.matcher(caption);
            if (m.find()) return normalizeFigNum(m.group(1));
            // Common caption lead-in without the word "Figure": "2. Overview of …"
            java.util.regex.Matcher lead = Pattern.compile(
                    "^\\s*([0-9]+(?:\\.[0-9]+)?[a-z]?)\\s*[.:) \\-—]").matcher(caption);
            if (lead.find()) return normalizeFigNum(lead.group(1));
        }
        if (figureId != null && !figureId.isEmpty()) {
            java.util.regex.Matcher m = Pattern.compile(
                    "([0-9]+(?:\\.[0-9]+)?[a-z]?)", Pattern.CASE_INSENSITIVE).matcher(figureId);
            if (m.find()) return normalizeFigNum(m.group(1));
        }
        return null;
    }

    private static String normalizeFigNum(String n) {
        return n == null ? "" : n.trim().toLowerCase();
    }

    private static boolean containedIn(double[] inner, double[] outer) {
        return inner[0] >= outer[0] - 0.02 && inner[2] <= outer[2] + 0.02
            && inner[1] >= outer[1] - 0.02 && inner[3] <= outer[3] + 0.02;
    }

    private static boolean matchesCaption(String paragraph, String caption) {
        if (caption == null || caption.isEmpty()) return false;
        if (paragraph == null) return false;
        String a = paragraph.trim(), b = caption.trim();
        if (a.length() < 10 || b.length() < 10) return false;
        return a.equals(b) || a.startsWith(b) || b.startsWith(a);
    }

    private static double[] pageDims(List<JsonNode> pages, int pageNum) {
        for (JsonNode p : pages) {
            int pn = intField(p, "pageNumber", "page_number");
            if (pn == pageNum) {
                double w = doubleField(p, "width");
                double h = doubleField(p, "height");
                if (w > 0 && h > 0) return new double[]{w, h};
            }
        }
        return new double[]{8.5, 11.0};
    }

    private static JsonNode firstRegion(JsonNode fig) {
        JsonNode regions = firstArray(fig, "boundingRegions");
        if (regions == null || regions.size() == 0) return null;
        return regions.get(0);
    }

    private static JsonNode firstArray(JsonNode parent, String name) {
        if (parent == null) return null;
        // Several common case variants used by Azure SDK / raw REST output
        String lower = name.toLowerCase();
        for (String n : new String[]{ name, lower, camelToSnake(name) }) {
            JsonNode v = parent.get(n);
            if (v != null && v.isArray()) return v;
        }
        return null;
    }

    private static String camelToSnake(String camel) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < camel.length(); i++) {
            char c = camel.charAt(i);
            if (Character.isUpperCase(c) && i > 0) b.append('_');
            b.append(Character.toLowerCase(c));
        }
        return b.toString();
    }

    private static List<JsonNode> asList(JsonNode arr) {
        if (arr == null || !arr.isArray()) return Collections.emptyList();
        List<JsonNode> out = new ArrayList<>(arr.size());
        for (JsonNode n : arr) out.add(n);
        return out;
    }

    private static int intField(JsonNode n, String... candidates) {
        if (n == null) return -1;
        for (String c : candidates) {
            JsonNode v = n.get(c);
            if (v != null && v.canConvertToInt()) return v.asInt();
        }
        return -1;
    }

    private static double doubleField(JsonNode n, String name) {
        JsonNode v = n.get(name);
        return v != null && v.isNumber() ? v.asDouble() : 0;
    }

    private static String textOrEmpty(JsonNode n, String name) {
        if (n == null) return "";
        JsonNode v = n.get(name);
        if (v == null || v.isNull()) return "";
        return v.asText("");
    }

    private static double[] polygonBbox(JsonNode poly) {
        if (poly == null || !poly.isArray() || poly.size() < 4) return null;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int i = 0; i + 1 < poly.size(); i += 2) {
            double x = poly.get(i).asDouble();
            double y = poly.get(i + 1).asDouble();
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    /** Strips control characters and collapses whitespace; keeps content human-readable. */
    private static String sanitize(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\p{Cntrl}&&[^\n\r\t]]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
