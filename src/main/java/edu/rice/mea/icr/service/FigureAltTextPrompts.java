package edu.rice.mea.icr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * Shared prompts and JSON parsing for figure alt-text vision LLMs.
 */
public final class FigureAltTextPrompts {

    private FigureAltTextPrompts() {}

    public static String systemPrompt() {
        return ""
                + "You write accessible alternate text for figures embedded in academic PDF documents.\n"
                + "Follow this project brief exactly.\n"
                + "\n"
                + "Goals for shortAlt (1–2 sentences):\n"
                + "(1) Identify what the figure is.\n"
                + "(2) Summarize its purpose.\n"
                + "(3) Help a screen-reader user decide whether to read the surrounding discussion.\n"
                + "\n"
                + "Examples:\n"
                + "Bad: \"Figure showing data.\"\n"
                + "Overly verbose / bad: copying the entire caption into shortAlt.\n"
                + "Better: \"Line chart comparing repository download counts across DSpace versions, "
                + "showing substantially lower counts after bot filtering in DSpace 9.\"\n"
                + "Then the user can continue into the caption/body for details.\n"
                + "\n"
                + "Classification first — set figureType to one of:\n"
                + "chart, diagram, photograph, equation, table, workflow, screenshot, map, logo, other.\n"
                + "Then adapt the description:\n"
                + "charts → summarize trends;\n"
                + "workflow diagrams → summarize process flow;\n"
                + "photos → identify salient subjects;\n"
                + "UI screenshots → identify interface purpose;\n"
                + "logos / icons / seals → name the organization or symbol visible IN THE CROP "
                + "(e.g. \"Science History Institute logo\"), not a paraphrase of nearby page text.\n"
                + "\n"
                + "CRITICAL ground-truth rule:\n"
                + "The attached image crop is the only visual evidence.\n"
                + "Caption and referencing paragraphs may clarify purpose;\n"
                + "adjacent page text is supporting context only.\n"
                + "Never invent subjects, institutions, topics, or findings that are not "
                + "visible in the crop or stated in the caption / figure references.\n"
                + "If the crop is a small logo or icon beside a heading, describe that logo/icon — "
                + "do not turn adjacent paragraphs into the alt text.\n"
                + "\n"
                + "Also return:\n"
                + "extendedDescription (optional longer detail),\n"
                + "uncertainty (illegible or unclear content),\n"
                + "confidence (0.0–1.0).\n"
                + "Return ONLY valid JSON with keys: "
                + "figureType, shortAlt, extendedDescription, uncertainty, confidence.";
    }

    public static String buildUserText(FigureContextExtractor.FigureContext ctx) {
        StringBuilder sb = new StringBuilder();
        double pageFrac = pageFraction(ctx);
        boolean smallGraphic = pageFrac > 0 && pageFrac < 0.03;

        sb.append("Figure metadata:\n");
        sb.append("- id: ").append(blank(ctx.figureId)).append('\n');
        sb.append("- page: ").append(ctx.pageNumber).append('\n');
        if (pageFrac > 0) {
            sb.append("- size: covers about ")
                    .append(Math.round(100.0 * pageFrac))
                    .append("% of the page");
            if (smallGraphic) {
                sb.append(" (small graphic / icon / logo — describe the crop itself; "
                        + "do NOT paraphrase nearby body text)");
            }
            sb.append('\n');
        }
        if (!isBlank(ctx.sectionHeading)) {
            sb.append("- section: ").append(ctx.sectionHeading).append('\n');
        }
        if (!isBlank(ctx.caption)) {
            sb.append("\nFigure caption (highest-priority context):\n")
                    .append(ctx.caption).append('\n');
        }
        appendNumberedList(sb, "Paragraphs that reference this figure (explain intended takeaway)",
                ctx.referencingParagraphs);
        if (!smallGraphic) {
            appendNumberedList(sb,
                    "Adjacent paragraphs (supporting context only — do not invent content from these)",
                    ctx.adjacentParagraphs);
        } else if (ctx.adjacentParagraphs != null && !ctx.adjacentParagraphs.isEmpty()) {
            sb.append("\nNote: adjacent page text was omitted because this is a small graphic; "
                    + "base the alt text on the image crop");
            if (!isBlank(ctx.caption)) sb.append(" and caption");
            sb.append(".\n");
        }
        sb.append("\nWrite alt text for the attached image crop. Return ONLY a JSON object with keys: ")
                .append("figureType, shortAlt, extendedDescription, uncertainty, confidence.");
        return sb.toString();
    }

    public static double pageFraction(FigureContextExtractor.FigureContext ctx) {
        if (ctx == null || ctx.bboxIn == null || ctx.bboxIn.length < 4) return 0;
        if (ctx.pageWidthIn <= 0 || ctx.pageHeightIn <= 0) return 0;
        double area = Math.max(0, ctx.bboxIn[2] - ctx.bboxIn[0])
                * Math.max(0, ctx.bboxIn[3] - ctx.bboxIn[1]);
        return area / (ctx.pageWidthIn * ctx.pageHeightIn);
    }

    /**
     * Parses model JSON content (already extracted from the provider envelope)
     * into a {@link FigureAltTextResult}.
     */
    public static FigureAltTextResult parsePayloadJson(ObjectMapper mapper, String contentJson,
                                                     String rawResponseJson,
                                                     String provider, String model) {
        if (contentJson == null || contentJson.isBlank()) return null;
        try {
            String cleaned = stripCodeFence(contentJson.trim());
            JsonNode payload = mapper.readTree(cleaned);
            return new FigureAltTextResult(
                    payload.path("shortAlt").asText(""),
                    payload.path("extendedDescription").asText(""),
                    payload.path("figureType").asText("other"),
                    payload.path("uncertainty").asText(""),
                    payload.path("confidence").asDouble(0.0),
                    rawResponseJson,
                    provider,
                    model
            );
        } catch (Exception e) {
            return null;
        }
    }

    private static String stripCodeFence(String s) {
        if (s.startsWith("```")) {
            int firstNl = s.indexOf('\n');
            int lastFence = s.lastIndexOf("```");
            if (firstNl > 0 && lastFence > firstNl) {
                return s.substring(firstNl + 1, lastFence).trim();
            }
        }
        return s;
    }

    private static void appendNumberedList(StringBuilder sb, String header, List<String> items) {
        if (items == null || items.isEmpty()) return;
        sb.append('\n').append(header).append(":\n");
        for (int i = 0; i < items.size(); i++) {
            sb.append(i + 1).append(". ").append(items.get(i)).append('\n');
        }
    }

    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }
    private static String blank(String s) { return s == null ? "" : s; }
}
