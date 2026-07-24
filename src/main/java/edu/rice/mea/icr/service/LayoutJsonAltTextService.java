package edu.rice.mea.icr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.rice.mea.icr.pdfDoc.FigureCropExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Pipeline that, before tagging:
 *   1. parses figures from the Azure layout JSON,
 *   2. assembles a context bundle for each figure,
 *   3. crops the figure region from the source PDF,
 *   4. asks a configured vision LLM (OpenAI / Gemini / Claude) for alt text,
 *   5. writes the alt text back into the figure node in the layout JSON.
 */
@Service
public class LayoutJsonAltTextService {

    private static final Logger log = LoggerFactory.getLogger(LayoutJsonAltTextService.class);

    private final FigureAltTextService figureAltTextService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LayoutJsonAltTextService(FigureAltTextService figureAltTextService) {
        this.figureAltTextService = Objects.requireNonNull(figureAltTextService);
    }

    public AltTextReport enhanceLayoutJsonWithAltTextIfPossible(File sourcePdf,
                                                                File layoutJsonFile,
                                                                File layoutJsonDirectory) throws IOException {
        return enhanceLayoutJsonWithAltTextIfPossible(
                sourcePdf, layoutJsonFile, layoutJsonDirectory, false, false, null, null);
    }

    public AltTextReport enhanceLayoutJsonWithAltTextIfPossible(File sourcePdf,
                                                                File layoutJsonFile,
                                                                File layoutJsonDirectory,
                                                                boolean forceRefresh) throws IOException {
        // Legacy callers: only run when some provider is configured (previous OpenAI auto-run behavior).
        return enhanceLayoutJsonWithAltTextIfPossible(
                sourcePdf, layoutJsonFile, layoutJsonDirectory, forceRefresh,
                figureAltTextService.anyConfigured(), null, null);
    }

    /**
     * @param enableAltText when false, skips generation entirely
     * @param providerId    openai | gemini | claude (null → configured default)
     * @param modelOverride optional model id override (null → provider default)
     */
    public AltTextReport enhanceLayoutJsonWithAltTextIfPossible(File sourcePdf,
                                                                File layoutJsonFile,
                                                                File layoutJsonDirectory,
                                                                boolean forceRefresh,
                                                                boolean enableAltText,
                                                                String providerId,
                                                                String modelOverride) throws IOException {
        AltTextReport report = new AltTextReport();
        if (!enableAltText) {
            log.debug("Alt-text: skipped (enableAltText=false) for {}",
                    layoutJsonFile != null ? layoutJsonFile.getName() : null);
            return report;
        }
        if (sourcePdf == null || layoutJsonFile == null || !layoutJsonFile.isFile()) return report;
        if (!sourcePdf.getName().toLowerCase().endsWith(".pdf")) return report;

        FigureAltTextProvider provider = figureAltTextService.getProvider(providerId);
        if (provider == null || !provider.isConfigured()) {
            log.info("Alt-text: provider '{}' is not configured; skipping for {}",
                    providerId, layoutJsonFile.getName());
            return report;
        }
        report.provider = provider.id();
        report.model = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim() : provider.defaultModel();

        ObjectNode root = (ObjectNode) objectMapper.readTree(layoutJsonFile);
        ObjectNode analyze = analyzeResultObject(root);
        if (analyze == null) return report;

        JsonNode figuresNode = analyze.get("figures");
        if (figuresNode == null || !figuresNode.isArray() || figuresNode.size() == 0) {
            log.debug("No figures in layout JSON; skip alt-text generation for {}", layoutJsonFile.getName());
            return report;
        }

        if (forceRefresh) {
            for (JsonNode n : figuresNode) {
                if (n instanceof ObjectNode fig) {
                    fig.remove("altText");
                    fig.remove("extendedAltText");
                    fig.remove("figureType");
                    fig.remove("altTextUncertainty");
                    fig.remove("altTextConfidence");
                    fig.remove("altTextProvider");
                    fig.remove("altTextModel");
                }
            }
            log.info("Alt-text: forceRefresh — cleared existing alt annotations for {}",
                    layoutJsonFile.getName());
        }

        List<FigureContextExtractor.FigureContext> contexts = FigureContextExtractor.extract(root);
        if (contexts.isEmpty()) return report;
        report.totalFigures = contexts.size();

        log.info("Alt-text: starting for {} ({} figure(s), provider={}, model={}{})",
                layoutJsonFile.getName(), contexts.size(), report.provider, report.model,
                forceRefresh ? ", forceRefresh" : "");
        long t0 = System.currentTimeMillis();

        backupOriginalLayoutJson(layoutJsonFile, layoutJsonDirectory);
        Path debugDir = provider.isDebug()
                ? layoutJsonDirectory.toPath().resolve("figureAltText")
                : null;

        contexts.sort(Comparator.comparingInt((FigureContextExtractor.FigureContext c) -> c.pageNumber)
                .thenComparingInt(c -> c.arrayIndex));

        try (FigureCropExtractor.Session cropSession = FigureCropExtractor.open(sourcePdf)) {
            if (cropSession == null) {
                log.warn("Alt-text: could not open source PDF {}; aborting alt-text step",
                        sourcePdf.getAbsolutePath());
                return report;
            }
            for (int i = 0; i < contexts.size(); i++) {
                FigureContextExtractor.FigureContext ctx = contexts.get(i);
                int arrIdx = ctx.arrayIndex;
                ObjectNode figNode = (arrIdx >= 0 && arrIdx < figuresNode.size())
                        ? (ObjectNode) figuresNode.get(arrIdx) : null;
                if (figNode == null) {
                    log.warn("Alt-text: figure arrayIndex {} has no matching JSON node; skipping", arrIdx);
                    continue;
                }

                if (hasNonBlankString(figNode, "altText")) {
                    report.skippedExisting++;
                    continue;
                }

                String safeId = sanitizeId(ctx.figureId, ctx.pageNumber, arrIdx);
                long figT0 = System.currentTimeMillis();
                try {
                    byte[] crop = cropSession.cropFigurePng(ctx.pageNumber, ctx.bboxIn);
                    if (crop == null) {
                        report.skippedNoCrop++;
                        log.warn("Alt-text: no crop for figure {} (page={}, bbox={}); skipping",
                                safeId, ctx.pageNumber, java.util.Arrays.toString(ctx.bboxIn));
                        continue;
                    }
                    FigureContextExtractor.FigureContext namedCtx = withId(ctx, safeId);
                    FigureAltTextResult result =
                            provider.generateForFigure(namedCtx, crop, debugDir, modelOverride);
                    if (result == null || result.shortAlt == null || result.shortAlt.isBlank()) {
                        report.failedFigures++;
                        log.warn("Alt-text: no usable shortAlt for figure {} after {} ms",
                                safeId, System.currentTimeMillis() - figT0);
                        continue;
                    }
                    writeAltTextIntoFigureNode(figNode, result);
                    report.generatedFigures++;
                    log.info("Alt-text: figure {} ({}/{}) ok in {} ms — {}",
                            safeId, i + 1, contexts.size(),
                            System.currentTimeMillis() - figT0,
                            truncate(result.shortAlt, 120));
                } catch (Exception e) {
                    report.failedFigures++;
                    log.warn("Alt-text: figure {} (index {}) failed after {} ms",
                            safeId, i, System.currentTimeMillis() - figT0, e);
                }
            }
        }

        objectMapper.writerWithDefaultPrettyPrinter().writeValue(layoutJsonFile, root);
        long elapsed = System.currentTimeMillis() - t0;
        log.info("Alt-text: done for {} in {} ms (total={}, generated={}, skippedExisting={}, skippedNoCrop={}, failed={})",
                layoutJsonFile.getName(), elapsed,
                report.totalFigures, report.generatedFigures, report.skippedExisting,
                report.skippedNoCrop, report.failedFigures);
        return report;
    }

    private static void writeAltTextIntoFigureNode(ObjectNode figNode, FigureAltTextResult result) {
        figNode.put("altText", result.shortAlt);
        if (result.extendedDescription != null && !result.extendedDescription.isEmpty()) {
            figNode.put("extendedAltText", result.extendedDescription);
        }
        if (result.figureType != null && !result.figureType.isEmpty()) {
            figNode.put("figureType", result.figureType);
        }
        if (result.uncertainty != null && !result.uncertainty.isEmpty()) {
            figNode.put("altTextUncertainty", result.uncertainty);
        }
        figNode.put("altTextConfidence", result.confidence);
        if (result.provider != null) figNode.put("altTextProvider", result.provider);
        if (result.model != null) figNode.put("altTextModel", result.model);
    }

    private static FigureContextExtractor.FigureContext withId(
            FigureContextExtractor.FigureContext src, String newId) {
        try {
            java.lang.reflect.Constructor<FigureContextExtractor.FigureContext> ctor =
                    FigureContextExtractor.FigureContext.class.getDeclaredConstructor(
                            int.class, String.class, int.class, double[].class, double.class, double.class,
                            String.class, String.class, List.class, List.class);
            ctor.setAccessible(true);
            return ctor.newInstance(src.arrayIndex, newId, src.pageNumber, src.bboxIn,
                    src.pageWidthIn, src.pageHeightIn, src.caption, src.sectionHeading,
                    src.referencingParagraphs, src.adjacentParagraphs);
        } catch (Exception e) {
            return src;
        }
    }

    private static String sanitizeId(String rawId, int pageNumber, int index) {
        String base = (rawId == null || rawId.isBlank())
                ? ("p" + pageNumber + "_f" + index)
                : rawId.replaceAll("[^A-Za-z0-9._-]", "_");
        return base;
    }

    private void backupOriginalLayoutJson(File layoutJsonFile, File layoutJsonDirectory) throws IOException {
        File dumpDir = new File(layoutJsonDirectory, "dump");
        if (!dumpDir.isDirectory() && !dumpDir.mkdirs()) {
            throw new IOException("Could not create dump directory: " + dumpDir.getAbsolutePath());
        }
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
                .withZone(ZoneId.systemDefault())
                .format(Instant.now());
        String name = layoutJsonFile.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        File dest = new File(dumpDir, base + "_preAltText_" + stamp + ".json");
        Files.copy(layoutJsonFile.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        log.info("Backed up original layout JSON to {}", dest.getAbsolutePath());
    }

    private ObjectNode analyzeResultObject(ObjectNode root) {
        JsonNode ar = root.get("analyzeResult");
        if (ar instanceof ObjectNode) return (ObjectNode) ar;
        return root;
    }

    private static boolean hasNonBlankString(ObjectNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && !v.isNull() && !v.asText("").isBlank();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public static final class AltTextReport {
        public int totalFigures;
        public int generatedFigures;
        public int skippedExisting;
        public int skippedNoCrop;
        public int failedFigures;
        public String provider;
        public String model;
    }
}
