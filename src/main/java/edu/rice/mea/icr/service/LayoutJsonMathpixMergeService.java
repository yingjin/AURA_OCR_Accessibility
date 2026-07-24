package edu.rice.mea.icr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.rice.mea.icr.pdfDoc.ExtractFormulaCropsFromLayoutJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * After Azure layout JSON is produced, optionally refines formula fields using Mathpix
 * {@code lines.json} per page (inline / block formulas), then writes the merged JSON back.
 * Original JSON is copied to {@code layoutJson/dump/} before overwrite.
 */
@Service
public class LayoutJsonMathpixMergeService {

    private static final Logger log = LoggerFactory.getLogger(LayoutJsonMathpixMergeService.class);

    private final MathpixService mathpixService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LayoutJsonMathpixMergeService(MathpixService mathpixService) {
        this.mathpixService = Objects.requireNonNull(mathpixService);
    }

    /**
     * If the source is a PDF and layout JSON contains formulas on any page, backs up the
     * current JSON to {@code layoutJsonDirectory/dump/}, runs Mathpix per page that has
     * formulas, merges LaTeX into {@code pages[].formulas[].value}, and overwrites
     * {@code layoutJsonFile}.
     */
    public MathpixMergeReport enhanceLayoutJsonWithMathpixIfPossible(File sourcePdf, File layoutJsonFile, File layoutJsonDirectory)
            throws IOException {
        MathpixMergeReport report = new MathpixMergeReport();
        if (sourcePdf == null || layoutJsonFile == null || !layoutJsonFile.isFile()) {
            return report;
        }
        if (!sourcePdf.getName().toLowerCase().endsWith(".pdf")) {
            return report;
        }

        if (!mathpixService.isMathpixConfigured()) {
            log.info("Mathpix API key not configured; skipping formula merge for {}", layoutJsonFile.getName());
            return report;
        }

        ObjectNode root = (ObjectNode) objectMapper.readTree(layoutJsonFile);
        ObjectNode analyze = analyzeResultObject(root);
        if (analyze == null) {
            return report;
        }

        Set<Integer> pagesWithFormulas = findPageNumbersWithFormulas(analyze);
        if (pagesWithFormulas.isEmpty()) {
            log.debug("No formulas in layout JSON; skip Mathpix merge for {}", layoutJsonFile.getName());
            return report;
        }

        backupOriginalLayoutJson(layoutJsonFile, layoutJsonDirectory);

        List<Integer> sorted = new ArrayList<>(pagesWithFormulas);
        Collections.sort(sorted);
        report.totalFormulaPages = sorted.size();

        for (int pageNum : sorted) {
            try {
                MathpixJsonLoadResult loadResult = loadOrCreateMathpixJsonForPage(sourcePdf, layoutJsonDirectory, pageNum);
                if (loadResult.usedExisting) {
                    report.existingMathpixJsonPages++;
                } else {
                    report.generatedMathpixJsonPages++;
                }
                String mathpixJson = loadResult.jsonContent;
                JsonNode mathpixRoot = objectMapper.readTree(mathpixJson);
                List<MathBlock> mathBlocks = extractMathBlocksForPage(mathpixRoot, pageNum);
                if (mathBlocks.isEmpty()) {
                    log.warn("Mathpix returned no extractable LaTeX for page {} of {} — layout formula fields left unchanged for this page",
                            pageNum, sourcePdf.getName());
                    continue;
                }
                Map<String, Integer> mergeCounts = mergeByCoordinateIou(analyze, pageNum, mathBlocks);
                report.mergedPageFormulaCount += mergeCounts.getOrDefault("pageFormulas", 0);
                report.mergedDocFormulaCount += mergeCounts.getOrDefault("docFormulas", 0);
                report.mergedFormulaBlockCount += mergeCounts.getOrDefault("formulaBlocks", 0);
                log.info("Mathpix page {}: extracted {} block(s), merged pageFormulas={}, docFormulas={}, formulaBlocks={}",
                        pageNum,
                        mathBlocks.size(),
                        mergeCounts.getOrDefault("pageFormulas", 0),
                        mergeCounts.getOrDefault("docFormulas", 0),
                        mergeCounts.getOrDefault("formulaBlocks", 0));
            } catch (Exception e) {
                log.warn("Mathpix merge failed for page {} of {}: {}", pageNum, sourcePdf.getName(), e.getMessage());
            }
        }

        objectMapper.writerWithDefaultPrettyPrinter().writeValue(layoutJsonFile, root);
        report.usedOnlyExistingMathpixJson = report.totalFormulaPages > 0
                && report.generatedMathpixJsonPages == 0
                && report.existingMathpixJsonPages == report.totalFormulaPages;
        log.info("Updated layout JSON with Mathpix formula text: {}", layoutJsonFile.getAbsolutePath());
        return report;
    }

    /**
     * Alternative to {@link #enhanceLayoutJsonWithMathpixIfPossible(File, File, File)}.
     *
     * Generates a cropped-formula PDF from the Azure layout JSON (one output page per source page with formulas,
     * crops stacked vertically), runs Mathpix on that cropped PDF, then merges LaTeX back into the original
     * layout JSON by matching the crop mapping file's {@code layoutFormulaId} to Azure nodes' {@code id}.
     *
     * This method also fills in missing Azure {@code id} values using the same synthetic conventions used by
     * {@link ExtractFormulaCropsFromLayoutJson} so merge-by-id works even when Azure omitted ids.
     */
    public MathpixMergeReport enhanceLayoutJsonWithMathpixViaFormulaCropsIfPossible(
            File sourcePdf,
            File layoutJsonFile,
            File layoutJsonDirectory
    ) throws IOException {
        MathpixMergeReport report = new MathpixMergeReport();
        if (sourcePdf == null || layoutJsonFile == null || !layoutJsonFile.isFile()) {
            return report;
        }
        if (!sourcePdf.getName().toLowerCase().endsWith(".pdf")) {
            return report;
        }
        if (!mathpixService.isMathpixConfigured()) {
            log.info("Mathpix API key not configured; skipping crop-based formula merge for {}", layoutJsonFile.getName());
            return report;
        }

        ObjectNode root = (ObjectNode) objectMapper.readTree(layoutJsonFile);
        ObjectNode analyze = analyzeResultObject(root);
        if (analyze == null) {
            return report;
        }

        Set<Integer> pagesWithFormulas = findPageNumbersWithFormulas(analyze);
        if (pagesWithFormulas.isEmpty()) {
            log.debug("No formulas in layout JSON; skip crop-based Mathpix merge for {}", layoutJsonFile.getName());
            return report;
        }

        backupOriginalLayoutJson(layoutJsonFile, layoutJsonDirectory);

        // Ensure stable ids exist on Azure nodes (same synthetic scheme as crop generator).
        // (Not required for the index-based merge, but helpful for debugging / downstream.)
        buildAndBackfillAzureIdIndex(analyze);

        File cropPdf = ExtractFormulaCropsFromLayoutJson.generate(layoutJsonFile);
        // Cache crop Mathpix JSON next to the crop PDF (formulaCrops/), not in layoutJson/,
        // so Layout Visualization keeps listing only document layout JSON.
        File cropCacheDir = cropPdf.getParentFile() != null ? cropPdf.getParentFile() : layoutJsonDirectory;
        MathpixJsonLoadResult mathpixLoad = loadOrCreateMathpixJsonForAllPages(cropPdf, cropCacheDir);
        if (mathpixLoad.usedExisting) {
            report.existingMathpixJsonPages = 1;
        } else {
            report.generatedMathpixJsonPages = 1;
        }
        report.totalFormulaPages = pagesWithFormulas.size();

        JsonNode mathpixRoot = objectMapper.readTree(mathpixLoad.jsonContent);
        Map<Integer, Map<String, String>> cropRegionIdsByPage = readCropRegionIds(cropPdf);
        int merged = mergeCropMathpixByFormulaIdIndex(analyze, mathpixRoot, cropRegionIdsByPage, report);
        log.info("Crop-based Mathpix merge completed (ID=<index> into pages[].formulas[index]): merged {} formula(s) into {}",
                merged, layoutJsonFile.getName());

        objectMapper.writerWithDefaultPrettyPrinter().writeValue(layoutJsonFile, root);
        report.usedOnlyExistingMathpixJson = report.generatedMathpixJsonPages == 0 && report.existingMathpixJsonPages > 0;
        return report;
    }

    private static final Pattern FORMULA_GLOBAL_INDEX = Pattern.compile("^(\\d+)$");

    /**
     * Reads the crop mapping JSON written by {@link ExtractFormulaCropsFromLayoutJson}
     * and returns, per crop-PDF page, a map of stamped label id (the numeric tail
     * that appears as "ID:&lt;n&gt;" in the crop PDF) → full {@code layoutFormulaId}.
     * This is what disambiguates a pages[].formulas[] index from a formulaBlock
     * paragraph index: without it, a formulaBlock crop labeled "ID:1" silently
     * overwrites pages[].formulas[1] on pages where that index happens to exist.
     */
    private Map<Integer, Map<String, String>> readCropRegionIds(File cropPdf) {
        Map<Integer, Map<String, String>> out = new HashMap<>();
        try {
            File mappingFile = ExtractFormulaCropsFromLayoutJson.mappingFileForCropPdf(cropPdf);
            if (!mappingFile.isFile()) return out;
            JsonNode root = objectMapper.readTree(mappingFile);
            for (JsonNode p : root.path("pages")) {
                int cropPage = p.path("cropPdfPageNumber").asInt(-1);
                if (cropPage <= 0) continue;
                Map<String, String> ids = out.computeIfAbsent(cropPage, k -> new HashMap<>());
                for (JsonNode r : p.path("regions")) {
                    String full = r.path("layoutFormulaId").asText("").trim();
                    if (full.isEmpty()) continue;
                    String tail = full.replaceAll(".*?(\\d+)$", "$1");
                    ids.put(normalizeFormulaId(tail.isEmpty() ? full : tail), full);
                }
            }
        } catch (Exception e) {
            log.warn("Could not read crop mapping for {}: {}", cropPdf.getName(), e.getMessage());
        }
        return out;
    }

    private int mergeCropMathpixByFormulaIdIndex(ObjectNode analyze, JsonNode mathpixRoot,
            Map<Integer, Map<String, String>> cropRegionIdsByPage, MathpixMergeReport report) {
        if (analyze == null || mathpixRoot == null) return 0;
        int merged = 0;

        // Map crop-PDF page number -> Azure source page number.
        // Crop generator outputs pages in ascending Azure pageNumber order for pages that have formulas.
        List<Integer> azurePagesWithFormulas = new ArrayList<>(findPageNumbersWithFormulas(analyze));
        Collections.sort(azurePagesWithFormulas);

        JsonNode pages = mathpixRoot.path("pages");
        int mathpixPageCount = (pages != null && pages.isArray()) ? pages.size() : 0;
        if (mathpixPageCount == 0) {
            // Fallback for unusual Mathpix output without pages[].
            IdKeyLatexMatch pairs = matchByIdKeyThenNextMath(mathpixRoot, 1);
            int sourcePage = azurePagesWithFormulas.isEmpty() ? 1 : azurePagesWithFormulas.get(0);
            merged += applyFormulaPairsByIndex(1, sourcePage, analyze, pairs.latexById, pairs.spokenById,
                    cropRegionIdsByPage != null ? cropRegionIdsByPage.get(1) : null, report);
            return merged;
        }

        for (int pageNum = 1; pageNum <= mathpixPageCount; pageNum++) {
            IdKeyLatexMatch pairs = matchByIdKeyThenNextMath(mathpixRoot, pageNum);
            if (pairs.latexById.isEmpty()) {
                log.info("Mathpix crop page {}: extracted 0 ID→latex pair(s) (nothing to merge)", pageNum);
            } else {
                log.info("Mathpix crop page {}: extracted {} ID→latex pair(s)", pageNum, pairs.latexById.size());
            }
            int idx = pageNum - 1;
            int sourcePage = (idx >= 0 && idx < azurePagesWithFormulas.size()) ? azurePagesWithFormulas.get(idx) : -1;
            if (sourcePage <= 0) {
                log.warn("Cannot map cropPdfPage={} to Azure source page (pagesWithFormulas={})", pageNum, azurePagesWithFormulas);
                continue;
            }
            merged += applyFormulaPairsByIndex(pageNum, sourcePage, analyze, pairs.latexById, pairs.spokenById,
                    cropRegionIdsByPage != null ? cropRegionIdsByPage.get(pageNum) : null, report);
        }
        return merged;
    }

    private int applyFormulaPairsByIndex(int cropPdfPageNumber, int azureSourcePageNumber, ObjectNode analyze, Map<String, String> latexById, Map<String, String> spokenById, Map<String, String> cropRegionIds, MathpixMergeReport report) {
        if (latexById == null || latexById.isEmpty()) {
            log.info("Mathpix merge: cropPdfPage={} has 0 ID→latex pair(s) to apply", cropPdfPageNumber);
            return 0;
        }
        int applied = 0;
        int formulasCount = -1;
        JsonNode pages = analyze.path("pages");
        if (pages.isArray()) {
            for (JsonNode p : pages) {
                int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(-1));
                if (pn != azureSourcePageNumber) continue;
                JsonNode pf = p.path("formulas");
                if (pf.isArray()) formulasCount = pf.size();
                break;
            }
        }
        log.info("Azure layout pages[{}].formulas[] count={} (cropPdfPage={})", azureSourcePageNumber, formulasCount, cropPdfPageNumber);

        for (Map.Entry<String, String> e : latexById.entrySet()) {
            String rawId = e.getKey();
            String latex = e.getValue();
            if (rawId == null || rawId.isBlank() || latex == null || latex.isBlank()) continue;

            FormulaIdParts parts = parseFormulaIdParts(rawId);
            if (parts == null) {
                log.info("Mathpix pair skip: cropPdfPage={} id='{}' (expected <index>)", cropPdfPageNumber, rawId);
                continue;
            }

            // The crop mapping tells us which id space this label belongs to.
            // formulaBlock labels carry a PARAGRAPH index — resolving one as a
            // pages[].formulas[] index would overwrite an unrelated formula
            // whenever that index happens to be valid on the page.
            String layoutFormulaId = cropRegionIds != null ? cropRegionIds.get(normalizeFormulaId(rawId)) : null;
            if (layoutFormulaId != null && layoutFormulaId.startsWith("formulaBlock-")) {
                applied += distributeBlockLatexToParagraphFormulas(
                        analyze, azureSourcePageNumber, parts.formulaIndex, latex, report, cropPdfPageNumber, rawId);
                continue;
            }

            // For this Azure format, formulas are stored per page: analyzeResult.pages[page].formulas[index].
            ObjectNode node = findAzurePageFormulaNode(analyze, azureSourcePageNumber, parts.formulaIndex);
            String targetKind = "pageFormulas";
            if (node == null) {
                // Crops generated from formulaBlock paragraphs are labeled with the
                // paragraph index ("ID:3" from "formulaBlock-1-3"), not a
                // pages[].formulas[] index.  Resolve through the paragraph's span:
                // the page formula whose span falls inside that paragraph is the
                // display formula the crop shows.
                node = findPageFormulaByFormulaBlockParagraph(analyze, azureSourcePageNumber, parts.formulaIndex);
                targetKind = "formulaBlockPageFormula";
            }
            if (node == null) {
                log.info("Mathpix pair miss: cropPdfPage={} azurePage={} id='{}' idx={} (no pages[].formulas[idx]; formulasCount={})",
                        cropPdfPageNumber, azureSourcePageNumber, rawId, parts.formulaIndex, formulasCount);
                continue;
            }

            putFormulaText(node, latex);
            if (spokenById != null) putFormulaAltText(node, spokenById.get(rawId));
            report.mergedPageFormulaCount++;
            applied++;
            log.info("Mathpix pair apply: cropPdfPage={} id='{}' globalIdx={} kind={} latexLen={}",
                    cropPdfPageNumber, rawId, parts.formulaIndex, targetKind, latex.length());
        }

        return applied;
    }

    /**
     * Resolves a formulaBlock crop label to the page formula it shows.  The crop
     * generator labels paragraph-sourced crops with the paragraph's index
     * (numeric tail of "formulaBlock-&lt;page&gt;-&lt;paraIdx&gt;"); the page formula whose
     * span starts inside that paragraph's span is the corresponding display
     * formula in {@code pages[].formulas[]} — the node the tagger reads values from.
     */
    private ObjectNode findPageFormulaByFormulaBlockParagraph(ObjectNode analyze, int pageNumber, int paragraphIndex) {
        List<ObjectNode> all = pageFormulasInFormulaBlockParagraph(analyze, pageNumber, paragraphIndex);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * All {@code pages[].formulas[]} nodes whose span starts inside the given
     * formulaBlock paragraph's span, in span order — the individual equation
     * lines of a display-equation block.
     */
    private List<ObjectNode> pageFormulasInFormulaBlockParagraph(ObjectNode analyze, int pageNumber, int paragraphIndex) {
        List<ObjectNode> out = new ArrayList<>();
        JsonNode paragraphs = analyze.path("paragraphs");
        if (!paragraphs.isArray() || paragraphIndex < 0 || paragraphIndex >= paragraphs.size()) return out;
        JsonNode para = paragraphs.get(paragraphIndex);
        if (para == null || !para.isObject()) return out;
        if (!"formulaBlock".equalsIgnoreCase(para.path("role").asText(""))) return out;
        JsonNode spans = para.path("spans");
        if (!spans.isArray() || spans.size() == 0) return out;
        long pStart = spans.get(0).path("offset").asLong(-1);
        long pEnd = pStart + spans.get(0).path("length").asLong(0);
        if (pStart < 0) return out;
        JsonNode pages = analyze.path("pages");
        if (!pages.isArray()) return out;
        for (JsonNode p : pages) {
            int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(-1));
            if (pn != pageNumber) continue;
            JsonNode formulas = p.path("formulas");
            if (!formulas.isArray()) break;
            for (JsonNode f : formulas) {
                long fo = f.path("span").path("offset").asLong(-1);
                if (fo >= pStart && fo < pEnd && f.isObject()) out.add((ObjectNode) f);
            }
            break;
        }
        out.sort(Comparator.comparingLong(n -> n.path("span").path("offset").asLong(Long.MAX_VALUE)));
        return out;
    }

    /**
     * Merges a formulaBlock crop's Mathpix result into the block's individual
     * formulas.  Mathpix returns the whole block as one {@code aligned} LaTeX
     * blob; when its top-level line count matches the paragraph's formula count,
     * each line goes to the corresponding formula (span order).  A single-formula
     * block receives the whole (joined) result — that's the expanded-crop case
     * where Azure missed part of a multi-line equation.  Anything else is left
     * untouched: the Azure values are better than a misassigned overwrite.
     */
    private int distributeBlockLatexToParagraphFormulas(ObjectNode analyze, int pageNumber, int paragraphIndex,
            String blockLatex, MathpixMergeReport report, int cropPdfPageNumber, String rawId) {
        List<ObjectNode> targets = pageFormulasInFormulaBlockParagraph(analyze, pageNumber, paragraphIndex);
        if (targets.isEmpty()) {
            log.info("Mathpix block miss: cropPdfPage={} id='{}' (formulaBlock paragraph {} has no page formulas)",
                    cropPdfPageNumber, rawId, paragraphIndex);
            return 0;
        }
        List<String> lines = splitLatexBlockIntoLines(blockLatex);
        if (lines.size() == targets.size()) {
            for (int i = 0; i < targets.size(); i++) {
                putFormulaText(targets.get(i), lines.get(i));
                report.mergedPageFormulaCount++;
            }
            log.info("Mathpix block apply: cropPdfPage={} id='{}' → {} formula line(s) in paragraph {}",
                    cropPdfPageNumber, rawId, targets.size(), paragraphIndex);
            return targets.size();
        }
        if (targets.size() == 1) {
            putFormulaText(targets.get(0), String.join(" \\\\ ", lines));
            report.mergedPageFormulaCount++;
            log.info("Mathpix block apply: cropPdfPage={} id='{}' → single formula in paragraph {} ({} line(s) joined)",
                    cropPdfPageNumber, rawId, paragraphIndex, lines.size());
            return 1;
        }
        log.warn("Mathpix block skip: cropPdfPage={} id='{}' paragraph {} — {} latex line(s) vs {} formulas; keeping Azure values",
                cropPdfPageNumber, rawId, paragraphIndex, lines.size(), targets.size());
        return 0;
    }

    /**
     * Splits a display-math block into its top-level equation lines: strips
     * {@code \[..\]} delimiters and alignment environments, then splits at
     * {@code \\} line breaks that are NOT inside a nested environment (a matrix
     * {@code array} uses {@code \\} for its own rows).  Depth-0 alignment
     * markers ({@code &}) are dropped; markers inside environments are kept.
     */
    static List<String> splitLatexBlockIntoLines(String latex) {
        String s = stripMathDelimiters(latex);
        if (s == null) return List.of();
        s = s.replaceAll("\\\\begin\\{(aligned|align\\*?|gathered|gather\\*?|split)\\}", " ")
             .replaceAll("\\\\end\\{(aligned|align\\*?|gathered|gather\\*?|split)\\}", " ");
        List<String> lines = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.startsWith("\\begin{", i)) { depth++; cur.append("\\begin{"); i += 6; continue; }
            if (s.startsWith("\\end{", i))   { depth--; cur.append("\\end{");   i += 4; continue; }
            if (depth <= 0 && s.startsWith("\\\\", i)) { lines.add(cur.toString().trim()); cur.setLength(0); i++; continue; }
            if (depth <= 0 && s.charAt(i) == '&') continue;
            cur.append(s.charAt(i));
        }
        if (!cur.toString().trim().isEmpty()) lines.add(cur.toString().trim());
        lines.removeIf(String::isBlank);
        return lines;
    }

    private FormulaIdParts parseFormulaIdParts(String id) {
        String norm = normalizeFormulaId(id);
        Matcher mg = FORMULA_GLOBAL_INDEX.matcher(norm);
        if (mg.matches()) {
            try {
                int idx = Integer.parseInt(mg.group(1));
                if (idx < 0) return null;
                return new FormulaIdParts(0, idx);
            } catch (Exception ex) {
                return null;
            }
        }
        return null;
    }

    private ObjectNode findAzurePageFormulaNode(ObjectNode analyze, int pageNumber, int formulaIndex) {
        JsonNode pages = analyze.path("pages");
        if (!pages.isArray()) return null;
        for (JsonNode p : pages) {
            if (!(p instanceof ObjectNode)) continue;
            int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(-1));
            if (pn != pageNumber) continue;
            JsonNode formulas = p.path("formulas");
            if (!formulas.isArray()) return null;
            if (formulaIndex < 0 || formulaIndex >= formulas.size()) return null;
            JsonNode fm = formulas.get(formulaIndex);
            return (fm instanceof ObjectNode) ? (ObjectNode) fm : null;
        }
        return null;
    }

    private ObjectNode findAzureDocumentFormulaNode(ObjectNode analyze, int formulaIndex) {
        JsonNode formulas = analyze.path("formulas");
        if (!formulas.isArray()) return null;
        if (formulaIndex < 0 || formulaIndex >= formulas.size()) return null;
        JsonNode fm = formulas.get(formulaIndex);
        return (fm instanceof ObjectNode) ? (ObjectNode) fm : null;
    }

    // Note: we intentionally do NOT match by formula.id field here; ID is the array index.

    private static final class FormulaIdParts {
        final int pageNumber;
        final int formulaIndex;
        FormulaIdParts(int pageNumber, int formulaIndex) { this.pageNumber = pageNumber; this.formulaIndex = formulaIndex; }
    }

    private MathpixJsonLoadResult loadOrCreateMathpixJsonForPage(File sourcePdf, File layoutJsonDirectory, int pageNum) throws IOException {
        File cacheFile = new File(layoutJsonDirectory, buildMathpixJsonFileName(sourcePdf.getName(), pageNum));
        if (cacheFile.isFile() && cacheFile.length() > 0) {
            String existing = Files.readString(cacheFile.toPath());
            log.info("Using existing Mathpix JSON for page {}: {}", pageNum, cacheFile.getName());
            return new MathpixJsonLoadResult(existing, true);
        }
        String json = mathpixService.fetchLinesJsonForPdfPages(sourcePdf, String.valueOf(pageNum));
        Files.writeString(cacheFile.toPath(), json == null ? "" : json);
        log.info("Saved Mathpix JSON for page {}: {}", pageNum, cacheFile.getName());
        return new MathpixJsonLoadResult(json, false);
    }

    private MathpixJsonLoadResult loadOrCreateMathpixJsonForAllPages(File pdf, File layoutJsonDirectory) throws IOException {
        String baseName = stripExtension(pdf.getName());
        File cacheFile = new File(layoutJsonDirectory, baseName + "_all.mathpix.json");
        // Reuse cache only if it's not older than the current PDF. This prevents stale Mathpix JSON
        // when the crop-PDF layout changes (e.g., switching to an ID|crop table).
        if (cacheFile.isFile() && cacheFile.length() > 0 && cacheFile.lastModified() >= pdf.lastModified()) {
            String existing = Files.readString(cacheFile.toPath());
            log.info("Using existing Mathpix JSON for crop PDF (all pages): {}", cacheFile.getName());
            return new MathpixJsonLoadResult(existing, true);
        }

        List<File> generated = mathpixService.processPdfPages(pdf, Collections.emptyList(), layoutJsonDirectory.toPath());
        File out = (generated != null && !generated.isEmpty()) ? generated.get(0) : cacheFile;
        String json = out.isFile() ? Files.readString(out.toPath()) : "";
        return new MathpixJsonLoadResult(json, false);
    }

    private String buildMathpixJsonFileName(String sourceFileName, int pageNum) {
        int dot = sourceFileName.lastIndexOf('.');
        String base = dot > 0 ? sourceFileName.substring(0, dot) : sourceFileName;
        return base + "_" + pageNum + ".mathpix.json";
    }

    private String stripExtension(String fileName) {
        int dotIdx = fileName.lastIndexOf('.');
        if (dotIdx <= 0) {
            return fileName;
        }
        return fileName.substring(0, dotIdx);
    }

    private ObjectNode analyzeResultObject(ObjectNode root) {
        JsonNode ar = root.get("analyzeResult");
        if (ar != null && ar.isObject()) {
            return (ObjectNode) ar;
        }
        return root;
    }

    private Set<Integer> findPageNumbersWithFormulas(ObjectNode analyze) {
        Set<Integer> out = new LinkedHashSet<>();
        JsonNode pages = analyze.path("pages");
        if (pages.isArray()) {
            for (JsonNode p : pages) {
                JsonNode formulas = p.path("formulas");
                if (formulas.isArray() && formulas.size() > 0) {
                    int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(0));
                    if (pn > 0) {
                        out.add(pn);
                    }
                }
            }
        }
        JsonNode paragraphs = analyze.path("paragraphs");
        if (paragraphs.isArray()) {
            for (JsonNode para : paragraphs) {
                if (!"formulaBlock".equalsIgnoreCase(para.path("role").asText(""))) {
                    continue;
                }
                JsonNode regions = para.path("boundingRegions");
                if (!regions.isArray()) {
                    continue;
                }
                for (JsonNode br : regions) {
                    int pn = br.path("pageNumber").asInt(br.path("page_number").asInt(0));
                    if (pn > 0) {
                        out.add(pn);
                    }
                }
            }
        }
        JsonNode docFormulas = analyze.path("formulas");
        if (docFormulas.isArray()) {
            for (JsonNode fm : docFormulas) {
                JsonNode regions = fm.path("boundingRegions");
                if (!regions.isArray()) {
                    continue;
                }
                for (JsonNode br : regions) {
                    int pn = br.path("pageNumber").asInt(br.path("page_number").asInt(0));
                    if (pn > 0) {
                        out.add(pn);
                    }
                }
            }
        }
        return out;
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
        File dest = new File(dumpDir, base + "_preMathpix_" + stamp + ".json");
        Files.copy(layoutJsonFile.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        log.info("Backed up original layout JSON to {}", dest.getAbsolutePath());
    }

    /**
     * Collect Mathpix math blocks (latex + bounding box) for the requested Azure page.
     */
    private List<MathBlock> extractMathBlocksForPage(JsonNode mathpixDoc, int requestedPageNumber) {
        List<MathBlock> out = new ArrayList<>();
        int[] blockCounter = new int[]{0};
        JsonNode pages = mathpixDoc.path("pages");
        if (!pages.isArray() || pages.size() == 0) {
            collectMathBlocksRecursive(mathpixDoc, out, blockCounter);
            return out;
        }

        JsonNode targetPage = findMathpixPage(pages, requestedPageNumber);
        if (targetPage == null) {
            log.debug("Mathpix JSON has no matching page for Azure page {} (pages array size={})",
                    requestedPageNumber, pages.size());
            return out;
        }

        // Same as frontend MathpixJsonViewer: lines and/or content arrays
        extractMathBlocksFromLineOrContentArray(targetPage.path("lines"), out, blockCounter);
        extractMathBlocksFromLineOrContentArray(targetPage.path("content"), out, blockCounter);

        if (out.isEmpty()) {
            collectMathBlocksRecursive(targetPage, out, blockCounter);
        }
        normalizeMathpixBoxes(out);
        return out;
    }

    /**
     * Resolves the Mathpix page object for an Azure 1-based page index.
     * Tries 1-based page_number first, then 0-based; if {@code page_ranges} is a single page,
     * Mathpix may return one entry with a renumbered index — use that as last resort.
     */
    private JsonNode findMathpixPage(JsonNode pages, int requestedPageNumber) {
        for (JsonNode p : pages) {
            int pn = readMathpixPageNumber(p);
            if (pn == requestedPageNumber) {
                return p;
            }
        }
        for (JsonNode p : pages) {
            int pn = readMathpixPageNumber(p);
            if (pn == requestedPageNumber - 1) {
                return p;
            }
        }
        if (pages.size() == 1) {
            return pages.get(0);
        }
        return null;
    }

    private static int readMathpixPageNumber(JsonNode p) {
        if (p == null || !p.isObject()) {
            return -1;
        }
        if (p.has("page_number")) {
            return p.get("page_number").asInt(-1);
        }
        if (p.has("pageNumber")) {
            return p.get("pageNumber").asInt(-1);
        }
        if (p.has("page")) {
            return p.get("page").asInt(-1);
        }
        return -1;
    }

    private void extractMathBlocksFromLineOrContentArray(JsonNode arr, List<MathBlock> out, int[] blockCounter) {
        if (arr == null || !arr.isArray()) {
            return;
        }
        for (JsonNode line : arr) {
            extractMathBlockFromNode(line, out, blockCounter);
        }
    }

    private void extractMathBlockFromNode(JsonNode line, List<MathBlock> out, int[] blockCounter) {
        if (line == null || line.isNull()) {
            return;
        }
        String type = line.path("type").asText("");
        boolean mathLine = !"equation_number".equalsIgnoreCase(type)
                && ("math".equalsIgnoreCase(type)
                || type.toLowerCase().startsWith("math")
                || line.has("latex")
                || line.has("latex_styled")
                || line.has("tex")
                // Mathpix often returns formula crops as type:"text" lines with the
                // LaTeX embedded in the text field (e.g. "\(X\left(...\right)\)").
                // collectPairsInOrder already accepts these; without the same rule
                // here, mathBlocks comes back empty and the whole crop page is
                // skipped before pairing ever runs.
                || looksLikeLatexInText(firstNonEmptyText(line, "latex", "latex_styled", "tex", "text")));

        if (mathLine) {
            String lx = firstNonEmptyText(line, "latex", "latex_styled", "tex", "text");
            if (lx != null) {
                String spoken = textOrNull(line, "text");
                out.add(new MathBlock(blockCounter[0]++, type, lx, spoken, extractMathpixBBox(line)));
            }
        }

        JsonNode cnt = line.path("cnt");
        if (cnt.isArray()) {
            for (JsonNode c : cnt) {
                extractMathBlockFromNode(c, out, blockCounter);
            }
        }
    }

    private static String firstNonEmptyText(JsonNode n, String... fields) {
        for (String f : fields) {
            String s = textOrNull(n, f);
            if (s != null) {
                return s;
            }
        }
        return null;
    }

    /** True when a Mathpix text field carries embedded LaTeX math delimiters. */
    private static boolean looksLikeLatexInText(String text) {
        return text != null
                && (text.contains("\\(") || text.contains("\\[") || text.contains("\\begin{"));
    }

    private void collectMathBlocksRecursive(JsonNode node, List<MathBlock> out, int[] blockCounter) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isObject()) {
            String type = node.path("type").asText("");
            boolean mathLine = !"equation_number".equalsIgnoreCase(type)
                    && ("math".equalsIgnoreCase(type)
                    || type.toLowerCase().startsWith("math")
                    || node.has("latex")
                    || node.has("latex_styled")
                    || node.has("tex")
                    || looksLikeLatexInText(firstNonEmptyText(node, "latex", "latex_styled", "tex", "text")));
            if (mathLine) {
                String lx = firstNonEmptyText(node, "latex", "latex_styled", "tex", "text");
                if (lx != null) {
                    String spoken = textOrNull(node, "text");
                    out.add(new MathBlock(blockCounter[0]++, type, lx, spoken, extractMathpixBBox(node)));
                }
            }
            var fields = node.fields();
            while (fields.hasNext()) {
                collectMathBlocksRecursive(fields.next().getValue(), out, blockCounter);
            }
        } else if (node.isArray()) {
            for (JsonNode el : node) {
                collectMathBlocksRecursive(el, out, blockCounter);
            }
        }
    }

    private static String textOrNull(JsonNode n, String field) {
        if (!n.has(field) || n.get(field).isNull()) {
            return null;
        }
        String s = n.get(field).asText("");
        return s.isEmpty() ? null : s;
    }

    // Strips Mathpix Markdown delimiters (\[...\] or \(...\)) from LaTeX text fields.
    private static String stripMathDelimiters(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.startsWith("\\[") && s.endsWith("\\]"))
            s = s.substring(2, s.length() - 2).trim();
        else if (s.startsWith("\\(") && s.endsWith("\\)"))
            s = s.substring(2, s.length() - 2).trim();
        return s.isEmpty() ? null : s;
    }

    private Map<String, Integer> mergeByCoordinateIou(ObjectNode analyze, int pageNumber, List<MathBlock> mathBlocks) {
        Map<String, Integer> counts = new HashMap<>();
        counts.put("pageFormulas", 0);
        counts.put("docFormulas", 0);
        counts.put("formulaBlocks", 0);
        if (mathBlocks == null || mathBlocks.isEmpty()) return counts;

        double[] pageSize = readAzurePageSize(analyze, pageNumber);
        double pageW = pageSize[0];
        double pageH = pageSize[1];

        List<AzureTarget> targets = new ArrayList<>();
        collectPageFormulaTargets(analyze, pageNumber, pageW, pageH, targets);
        collectDocumentFormulaTargets(analyze, pageNumber, pageW, pageH, targets);
        collectFormulaBlockTargets(analyze, pageNumber, pageW, pageH, targets);
        if (targets.isEmpty()) return counts;
        log.info("Mathpix/Azure match page {}: {} math block(s), {} Azure target(s)", pageNumber, mathBlocks.size(), targets.size());

        boolean[] usedMath = new boolean[mathBlocks.size()];
        boolean[] usedTarget = new boolean[targets.size()];
        final double iouThreshold = 0.05d;

        while (true) {
            int bestMi = -1;
            int bestTi = -1;
            double bestIou = 0d;
            for (int mi = 0; mi < mathBlocks.size(); mi++) {
                if (usedMath[mi]) continue;
                BBox mb = mathBlocks.get(mi).bbox;
                if (mb == null || !mb.valid()) continue;
                for (int ti = 0; ti < targets.size(); ti++) {
                    if (usedTarget[ti]) continue;
                    BBox tb = targets.get(ti).bbox;
                    if (tb == null || !tb.valid()) continue;
                    double iou = iou(mb, tb);
                    if (iou > bestIou) {
                        bestIou = iou;
                        bestMi = mi;
                        bestTi = ti;
                    }
                }
            }
            if (bestMi < 0 || bestTi < 0 || bestIou < iouThreshold) break;
            applyLatexToTarget(targets.get(bestTi), mathBlocks.get(bestMi), counts);
            logMatch(pageNumber, mathBlocks.get(bestMi), targets.get(bestTi), bestIou, false);
            usedMath[bestMi] = true;
            usedTarget[bestTi] = true;
        }

        int nextMath = 0;
        for (int ti = 0; ti < targets.size(); ti++) {
            if (usedTarget[ti]) continue;
            while (nextMath < mathBlocks.size() && usedMath[nextMath]) nextMath++;
            if (nextMath >= mathBlocks.size()) break;
            applyLatexToTarget(targets.get(ti), mathBlocks.get(nextMath), counts);
            logMatch(pageNumber, mathBlocks.get(nextMath), targets.get(ti), 0d, true);
            usedMath[nextMath] = true;
            usedTarget[ti] = true;
        }
        return counts;
    }

    private void collectPageFormulaTargets(ObjectNode analyze, int pageNumber, double pageW, double pageH, List<AzureTarget> out) {
        JsonNode pagesNode = analyze.path("pages");
        if (!pagesNode.isArray()) return;
        for (JsonNode pageNode : pagesNode) {
            if (!(pageNode instanceof ObjectNode)) continue;
            int pn = pageNode.path("pageNumber").asInt(pageNode.path("page_number").asInt(-1));
            if (pn != pageNumber) continue;
            JsonNode formulasNode = pageNode.path("formulas");
            if (!formulasNode.isArray()) return;
            for (JsonNode fm : formulasNode) {
                if (!(fm instanceof ObjectNode)) continue;
                out.add(new AzureTarget((ObjectNode) fm, bboxFromPolygonArray(fm.path("polygon"), pageW, pageH), "pageFormulas"));
            }
            return;
        }
    }

    private void collectDocumentFormulaTargets(ObjectNode analyze, int pageNumber, double pageW, double pageH, List<AzureTarget> out) {
        JsonNode docFormulas = analyze.path("formulas");
        if (!docFormulas.isArray()) return;
        for (JsonNode fm : docFormulas) {
            if (!(fm instanceof ObjectNode)) continue;
            JsonNode regions = fm.path("boundingRegions");
            if (!regions.isArray()) continue;
            for (JsonNode br : regions) {
                int pn = br.path("pageNumber").asInt(br.path("page_number").asInt(-1));
                if (pn != pageNumber) continue;
                out.add(new AzureTarget((ObjectNode) fm, bboxFromPolygonArray(br.path("polygon"), pageW, pageH), "docFormulas"));
                break;
            }
        }
    }

    private void collectFormulaBlockTargets(ObjectNode analyze, int pageNumber, double pageW, double pageH, List<AzureTarget> out) {
        JsonNode paragraphsNode = analyze.path("paragraphs");
        if (!paragraphsNode.isArray()) return;
        for (JsonNode p : paragraphsNode) {
            if (!(p instanceof ObjectNode)) continue;
            if (!"formulaBlock".equalsIgnoreCase(p.path("role").asText(""))) continue;
            JsonNode regions = p.path("boundingRegions");
            if (!regions.isArray()) continue;
            for (JsonNode br : regions) {
                int pn = br.path("pageNumber").asInt(br.path("page_number").asInt(-1));
                if (pn != pageNumber) continue;
                out.add(new AzureTarget((ObjectNode) p, bboxFromPolygonArray(br.path("polygon"), pageW, pageH), "formulaBlocks"));
                break;
            }
        }
    }

    private Map<String, AzureTarget> buildAndBackfillAzureIdIndex(ObjectNode analyze) {
        Map<String, AzureTarget> index = new HashMap<>();

        // pages[].formulas[]
        JsonNode pagesNode = analyze.path("pages");
        if (pagesNode.isArray()) {
            for (JsonNode pageNode : pagesNode) {
                if (!(pageNode instanceof ObjectNode)) continue;
                int pn = pageNode.path("pageNumber").asInt(pageNode.path("page_number").asInt(-1));
                JsonNode formulasNode = pageNode.path("formulas");
                if (!formulasNode.isArray()) continue;
                for (int i = 0; i < formulasNode.size(); i++) {
                    JsonNode fm = formulasNode.get(i);
                    if (!(fm instanceof ObjectNode)) continue;
                    ObjectNode fmo = (ObjectNode) fm;
                    String id = textOrNull(fmo, "id");
                    if (id == null) {
                        id = "formula-" + pn + "-" + i;
                        fmo.put("id", id);
                    }
                    index.putIfAbsent(id, new AzureTarget(fmo, null, "pageFormulas"));
                }
            }
        }

        // analyzeResult.formulas[] (document-level)
        JsonNode docFormulas = analyze.path("formulas");
        if (docFormulas.isArray()) {
            for (int i = 0; i < docFormulas.size(); i++) {
                JsonNode fm = docFormulas.get(i);
                if (!(fm instanceof ObjectNode)) continue;
                ObjectNode fmo = (ObjectNode) fm;
                String id = textOrNull(fmo, "id");
                if (id == null) {
                    int firstPn = -1;
                    JsonNode regions = fmo.path("boundingRegions");
                    if (regions.isArray() && regions.size() > 0) {
                        JsonNode br0 = regions.get(0);
                        firstPn = br0.path("pageNumber").asInt(br0.path("page_number").asInt(-1));
                    }
                    if (firstPn <= 0) firstPn = 0;
                    id = "formula-" + firstPn + "-" + i;
                    fmo.put("id", id);
                }
                index.putIfAbsent(id, new AzureTarget(fmo, null, "docFormulas"));
            }
        }

        // analyzeResult.paragraphs[] role=formulaBlock
        JsonNode paragraphs = analyze.path("paragraphs");
        if (paragraphs.isArray()) {
            for (int pIdx = 0; pIdx < paragraphs.size(); pIdx++) {
                JsonNode para = paragraphs.get(pIdx);
                if (!(para instanceof ObjectNode)) continue;
                ObjectNode po = (ObjectNode) para;
                if (!"formulaBlock".equalsIgnoreCase(po.path("role").asText(""))) continue;
                String id = textOrNull(po, "id");
                if (id == null) {
                    int firstPn = -1;
                    JsonNode regions = po.path("boundingRegions");
                    if (regions.isArray() && regions.size() > 0) {
                        JsonNode br0 = regions.get(0);
                        firstPn = br0.path("pageNumber").asInt(br0.path("page_number").asInt(-1));
                    }
                    if (firstPn <= 0) firstPn = 0;
                    id = "formulaBlock-" + firstPn + "-" + pIdx;
                    po.put("id", id);
                }
                index.putIfAbsent(id, new AzureTarget(po, null, "formulaBlocks"));
            }
        }

        return index;
    }

    private int mergeCropMathpixById(
            Map<String, AzureTarget> azureIdIndex,
            JsonNode cropMappingRoot,
            JsonNode mathpixRoot,
            MathpixMergeReport report
    ) {
        if (cropMappingRoot == null || !cropMappingRoot.isObject()) return 0;
        JsonNode pages = cropMappingRoot.path("pages");
        if (!pages.isArray() || pages.size() == 0) return 0;

        int merged = 0;

        for (JsonNode p : pages) {
            int sourcePageNumber = p.path("sourcePageNumber").asInt(p.path("source_page_number").asInt(-1));
            int cropPdfPageNumber = p.path("cropPdfPageNumber").asInt(p.path("crop_pdf_page_number").asInt(-1));
            if (cropPdfPageNumber <= 0) continue;

            List<MathBlock> mathBlocks = extractMathBlocksForPage(mathpixRoot, cropPdfPageNumber);
            if (mathBlocks.isEmpty()) {
                log.warn("Crop-based Mathpix: no math blocks for cropPdfPageNumber={} (sourcePageNumber={})",
                        cropPdfPageNumber, sourcePageNumber);
                continue;
            }

            // Primary strategy: read table labels ("ID:<layoutFormulaId> KEY:<cropKey>") from Mathpix text blocks
            // and pair each to the subsequent math block in reading order.
            IdKeyLatexMatch match = matchIdAndKeyLabelsToMath(mathpixRoot, cropPdfPageNumber, mathBlocks);
            Map<String, String> latexById = match.latexById;
            Map<String, String> latexByKey = match.latexByKey;
            log.info("Mathpix crop page {}: labels matched by-sequence: ids={}, keys={}, mathBlocks={}",
                    cropPdfPageNumber,
                    latexById != null ? latexById.size() : 0,
                    latexByKey != null ? latexByKey.size() : 0,
                    mathBlocks.size());

            JsonNode regions = p.path("regions");
            if (!regions.isArray() || regions.size() == 0) continue;

            for (int i = 0; i < regions.size(); i++) {
                JsonNode r = regions.get(i);
                String rawId = r.path("layoutFormulaId").asText(r.path("layout_formula_id").asText("")).trim();
                String rawKey = r.path("cropKey").asText(r.path("crop_key").asText("")).trim();
                String id = normalizeFormulaId(rawId);
                String key = normalizeFormulaId(rawKey);
                int stackOrder = r.path("stackOrder").asInt(r.path("stack_order").asInt(i));
                if (id.isEmpty() && key.isEmpty()) continue;

                AzureTarget target = id.isEmpty() ? null : azureIdIndex.get(id);
                if (target == null || target.node == null) {
                    log.warn("Crop-based Mathpix: no Azure node found for layoutFormulaId='{}' rawId='{}' (sourcePageNumber={}, cropPdfPageNumber={}, cropKey={})",
                            id, rawId, sourcePageNumber, cropPdfPageNumber, rawKey);
                    continue;
                }

                String latex = null;
                if (key != null && !key.isBlank() && latexByKey != null) {
                    latex = latexByKey.get(key);
                }
                if ((latex == null || latex.isBlank()) && latexById != null && !id.isBlank()) {
                    latex = latexById.get(id);
                    if (latex == null || latex.isBlank()) {
                        // Crop-PDF labels are stamped with the numeric tail of the
                        // layout formula id ("ID:3" for "formulaBlock-1-3"), so the
                        // by-sequence map is keyed by that tail — match on it too.
                        String tail = id.replaceAll(".*?(\\d+)$", "$1");
                        if (!tail.isEmpty() && !tail.equals(id)) {
                            latex = latexById.get(tail);
                        }
                    }
                }
                if (latex == null || latex.isBlank()) {
                    // Fallback strategy: preserve previous behavior (row order).
                    if (stackOrder >= 0 && stackOrder < mathBlocks.size()) {
                        latex = mathBlocks.get(stackOrder).latex;
                    }
                }
                if (latex == null || latex.isBlank()) {
                    log.info("Mathpix merge miss: cropPdfPage={} sourcePage={} id='{}' key='{}' stackOrder={} (no latex found)",
                            cropPdfPageNumber, sourcePageNumber, id, key, stackOrder);
                    continue;
                }

                if ("formulaBlocks".equals(target.kind)) {
                    // Match putFormulaText behavior: set all fields for consistency.
                    target.node.put("value", latex);
                    target.node.put("content", latex);
                    target.node.put("text", latex);
                    report.mergedFormulaBlockCount++;
                } else if ("docFormulas".equals(target.kind)) {
                    putFormulaText(target.node, latex);
                    report.mergedDocFormulaCount++;
                } else {
                    putFormulaText(target.node, latex);
                    report.mergedPageFormulaCount++;
                }
                log.info("Mathpix merge apply: cropPdfPage={} sourcePage={} id='{}' key='{}' kind={} latexLen={}",
                        cropPdfPageNumber, sourcePageNumber, id, key, target.kind, latex.length());
                merged++;
            }
        }

        return merged;
    }

    private static final Pattern ID_LABEL_PATTERN = Pattern.compile("^\\s*ID\\s*:\\s*(.+?)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ID_KEY_LABEL_PATTERN = Pattern.compile("^\\s*ID\\s*:\\s*(.+?)\\s+KEY\\s*:\\s*(.+?)\\s*$", Pattern.CASE_INSENSITIVE);

    private static String normalizeFormulaId(String raw) {
        if (raw == null) return "";
        // Mathpix OCR may insert whitespace around punctuation; strip all whitespace.
        return raw.replaceAll("\\s+", "").trim();
    }

    private IdKeyLatexMatch matchIdAndKeyLabelsToMath(JsonNode mathpixRoot, int cropPdfPageNumber, List<MathBlock> mathBlocks) {
        IdKeyLatexMatch out = new IdKeyLatexMatch();
        if (mathBlocks == null || mathBlocks.isEmpty()) return out;

        // Best strategy when Mathpix recognizes the table:
        // as we walk Mathpix nodes in reading order, when we hit "ID:<id> KEY:<key>" the next math block is that formula.
        IdKeyLatexMatch bySequence = matchByIdKeyThenNextMath(mathpixRoot, cropPdfPageNumber);
        if (!bySequence.isEmpty()) {
            return bySequence;
        }

        // Fallback strategy: geometry-based pairing.
        List<IdLabel> labels = extractIdLabelsForPage(mathpixRoot, cropPdfPageNumber);
        if (labels.isEmpty()) return out;

        // Normalize label boxes if needed (Mathpix can emit pixel-ish coords).
        normalizeIdLabelBoxes(labels);

        for (IdLabel lab : labels) {
            if (lab == null || lab.id == null || lab.id.isBlank() || lab.bbox == null || !lab.bbox.valid()) continue;
            int bestMi = -1;
            double bestScore = Double.POSITIVE_INFINITY;

            for (int mi = 0; mi < mathBlocks.size(); mi++) {
                MathBlock mb = mathBlocks.get(mi);
                if (mb == null || mb.latex == null || mb.latex.isBlank()) continue;
                BBox bb = mb.bbox;
                if (bb == null || !bb.valid()) continue;

                // Table layout heuristic: math block should be to the right of the ID label.
                if (bb.x0 <= lab.bbox.x1) continue;

                double overlapY = overlap1d(lab.bbox.y0, lab.bbox.y1, bb.y0, bb.y1);
                double minH = Math.min(lab.bbox.y1 - lab.bbox.y0, bb.y1 - bb.y0);
                double overlapFrac = minH > 0 ? (overlapY / minH) : 0d;
                if (overlapFrac < 0.10d) continue;

                double dx = bb.x0 - lab.bbox.x1;
                double cyLab = (lab.bbox.y0 + lab.bbox.y1) / 2d;
                double cyMb = (bb.y0 + bb.y1) / 2d;
                double dy = Math.abs(cyMb - cyLab);
                double score = dx + dy * 0.25d;
                if (score < bestScore) {
                    bestScore = score;
                    bestMi = mi;
                }
            }

            if (bestMi >= 0) {
                out.latexById.put(normalizeFormulaId(lab.id), mathBlocks.get(bestMi).latex);
            }
        }

        return out;
    }

    private IdKeyLatexMatch matchByIdKeyThenNextMath(JsonNode mathpixDoc, int requestedPageNumber) {
        IdKeyLatexMatch out = new IdKeyLatexMatch();
        JsonNode pages = mathpixDoc.path("pages");
        JsonNode targetPage = null;
        if (pages.isArray() && pages.size() > 0) {
            targetPage = findMathpixPage(pages, requestedPageNumber);
        } else {
            targetPage = mathpixDoc;
        }
        if (targetPage == null) return out;

        // Best strategy when Mathpix recognizes the table: use simple_cell row/column pairing.
        // This handles both LaTeX-looking formulas and plain symbols like "v" / "i".
        IdKeyLatexMatch byTable = extractPairsFromTableCells(targetPage);
        if (!byTable.isEmpty()) {
            log.info("Mathpix table-cell pairing: page {} pairsMade={}", requestedPageNumber, byTable.latexById.size());
            return byTable;
        }

        PairingState state = new PairingState(out);
        // Prefer the ordered "lines" array when present; also scan "content" as some Mathpix outputs use that.
        collectPairsInOrder(targetPage.path("lines"), state);
        collectPairsInOrder(targetPage.path("content"), state);
        if (out.isEmpty()) {
            collectPairsInOrder(targetPage, state);
        }
        // Always report pairing stats to debug "0 merges" cases.
        if (state.pendingId != null && !state.pendingId.isBlank() && !state.pairedForPending) {
            state.danglingIdLabels++;
        }
        log.info("Mathpix id→math pairing summary: page {} idLabelsSeen={} mathBlocksSeen={} pairsMade={} danglingIdLabels={}",
                requestedPageNumber,
                state.idLabelsSeen,
                state.mathBlocksSeen,
                state.pairsMade,
                state.danglingIdLabels
        );
        return out;
    }

    private IdKeyLatexMatch extractPairsFromTableCells(JsonNode targetPage) {
        IdKeyLatexMatch out = new IdKeyLatexMatch();
        if (targetPage == null || targetPage.isNull()) return out;

        Map<Integer, String> rowToId = new HashMap<>();
        Map<Integer, String> rowToVal = new HashMap<>();

        JsonNode lines = targetPage.path("lines");
        if (lines.isArray()) {
            for (JsonNode n : lines) {
                collectTableCells(n, rowToId, rowToVal);
            }
        }
        JsonNode content = targetPage.path("content");
        if (content.isArray()) {
            for (JsonNode n : content) {
                collectTableCells(n, rowToId, rowToVal);
            }
        }
        if (rowToId.isEmpty() && rowToVal.isEmpty()) {
            collectTableCells(targetPage, rowToId, rowToVal);
        }

        for (Map.Entry<Integer, String> e : rowToId.entrySet()) {
            Integer row = e.getKey();
            String id = e.getValue();
            String val = rowToVal.get(row);
            if (id == null || id.isBlank() || val == null || val.isBlank()) continue;
            out.latexById.putIfAbsent(id, val);
        }
        return out;
    }

    private void collectTableCells(JsonNode node, Map<Integer, String> rowToId, Map<Integer, String> rowToVal) {
        if (node == null || node.isNull()) return;
        if (node.isArray()) {
            for (JsonNode el : node) collectTableCells(el, rowToId, rowToVal);
            return;
        }
        if (!node.isObject()) return;

        String type = node.path("type").asText("");
        if ("simple_cell".equalsIgnoreCase(type)) {
            int row = node.path("cell_row").asInt(-1);
            int col = node.path("cell_column").asInt(-1);
            if (row >= 0 && col >= 0) {
                String txt = firstNonEmptyText(node, "text", "text_display");
                if (txt != null) {
                    if (col == 0) {
                        Matcher m = ID_LABEL_PATTERN.matcher(txt);
                        if (m.matches()) {
                            String id = m.group(1) != null ? normalizeFormulaId(m.group(1)) : "";
                            if (!id.isEmpty()) rowToId.putIfAbsent(row, id);
                        }
                    } else if (col == 1) {
                        rowToVal.putIfAbsent(row, txt.trim());
                    }
                }
            }
        }

        JsonNode cnt = node.path("cnt");
        if (cnt.isArray()) {
            for (JsonNode c : cnt) collectTableCells(c, rowToId, rowToVal);
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            collectTableCells(fields.next().getValue(), rowToId, rowToVal);
        }
    }

    private void collectPairsInOrder(JsonNode node, PairingState state) {
        if (node == null || node.isNull() || state == null) return;
        if (node.isArray()) {
            for (JsonNode el : node) {
                collectPairsInOrder(el, state);
            }
            return;
        }
        if (!node.isObject()) return;

        // 1) If this node is an ID label, set pending id.
        String txt = firstNonEmptyText(node, "text", "raw_text");
        if (txt != null) {
            Matcher mk = ID_KEY_LABEL_PATTERN.matcher(txt);
            if (mk.matches()) {
                String id = mk.group(1) != null ? normalizeFormulaId(mk.group(1)) : "";
                String key = mk.group(2) != null ? normalizeFormulaId(mk.group(2)) : "";
                if (!id.isEmpty()) {
                    state.idLabelsSeen++;
                    if (state.pendingId != null && !state.pendingId.isBlank() && !state.pairedForPending) {
                        state.danglingIdLabels++;
                    }
                    state.pendingId = id;
                    state.pendingKey = null;
                    state.pairedForPending = false;
                }
                if (!key.isEmpty()) state.pendingKey = key;
            } else {
            Matcher m = ID_LABEL_PATTERN.matcher(txt);
            if (m.matches()) {
                String id = m.group(1) != null ? normalizeFormulaId(m.group(1)) : "";
                if (!id.isEmpty()) {
                    state.idLabelsSeen++;
                    if (state.pendingId != null && !state.pendingId.isBlank() && !state.pairedForPending) {
                        state.danglingIdLabels++;
                    }
                    state.pendingId = id;
                    state.pendingKey = null;
                    state.pairedForPending = false;
                }
            }
            }
        }

        // 2) If this node is a math block and we have a pending id, pair them.
        String type = node.path("type").asText("");
        String txtForMath = firstNonEmptyText(node, "latex", "latex_styled", "tex", "text", "text_display");
        boolean looksLikeLatexInText = txtForMath != null && (txtForMath.contains("\\(") || txtForMath.contains("\\[") || txtForMath.contains("\\begin{"));
        // Equation-number lines ("(2.8)") are labels, not math — pairing or
        // accumulating them would append the number to the formula's LaTeX.
        boolean mathLine = !"equation_number".equalsIgnoreCase(type)
                && ("math".equalsIgnoreCase(type)
                || type.toLowerCase().startsWith("math")
                || node.has("latex")
                || node.has("latex_styled")
                || node.has("tex")
                // Mathpix table cells often come back as type "simple_cell" with LaTeX embedded in text.
                || looksLikeLatexInText);
        if (mathLine) {
            state.mathBlocksSeen++;
            String latex = firstNonEmptyText(node, "latex", "latex_styled", "tex", "text", "text_display");
            if (latex != null && ((state.pendingId != null && !state.pendingId.isBlank()) || (state.pendingKey != null && !state.pendingKey.isBlank()))) {
                // Accumulate every math block up to the next ID label into the
                // same formula: a crop of a multi-line equation comes back from
                // Mathpix as several lines, all belonging to one layout formula.
                if (state.pendingKey != null && !state.pendingKey.isBlank()) {
                    state.out.latexByKey.merge(state.pendingKey, latex,
                            LayoutJsonMathpixMergeService::joinLatexLines);
                }
                if (state.pendingId != null && !state.pendingId.isBlank()) {
                    state.out.latexById.merge(state.pendingId, latex,
                            LayoutJsonMathpixMergeService::joinLatexLines);
                    String spoken = stripMathDelimiters(textOrNull(node, "text"));
                    if (spoken != null && !spoken.isBlank()) {
                        state.out.spokenById.merge(state.pendingId, spoken, (a, b) -> a + " " + b);
                    }
                }
                if (!state.pairedForPending) {
                    state.pairsMade++;
                    state.pairedForPending = true;
                }
            }
        }

        // Preserve Mathpix reading order by walking cnt array next (if present).
        JsonNode cnt = node.path("cnt");
        if (cnt.isArray()) {
            for (JsonNode c : cnt) {
                collectPairsInOrder(c, state);
            }
        }
    }

    private static final class PairingState {
        final IdKeyLatexMatch out;
        String pendingId;
        String pendingKey;
        boolean pairedForPending;
        int idLabelsSeen;
        int mathBlocksSeen;
        int pairsMade;
        int danglingIdLabels;
        PairingState(IdKeyLatexMatch out) { this.out = out; }
    }

    /**
     * Joins two LaTeX fragments as consecutive equation lines.  Each fragment's
     * own {@code \(..\)} / {@code \[..\]} delimiters are stripped so the result
     * is one plain math-mode expression with a LaTeX line break.
     */
    private static String joinLatexLines(String a, String b) {
        String left = stripMathDelimiters(a);
        String right = stripMathDelimiters(b);
        if (left == null) return b;
        if (right == null) return a;
        return left + " \\\\ " + right;
    }

    private static final class IdKeyLatexMatch {
        final Map<String, String> latexById = new HashMap<>();
        final Map<String, String> latexByKey = new HashMap<>();
        final Map<String, String> spokenById = new HashMap<>();
        boolean isEmpty() { return latexById.isEmpty() && latexByKey.isEmpty(); }
    }

    private double overlap1d(double a0, double a1, double b0, double b1) {
        double x0 = Math.max(Math.min(a0, a1), Math.min(b0, b1));
        double x1 = Math.min(Math.max(a0, a1), Math.max(b0, b1));
        return Math.max(0d, x1 - x0);
    }

    private List<IdLabel> extractIdLabelsForPage(JsonNode mathpixDoc, int requestedPageNumber) {
        List<IdLabel> out = new ArrayList<>();
        JsonNode pages = mathpixDoc.path("pages");
        JsonNode targetPage = null;
        if (pages.isArray() && pages.size() > 0) {
            targetPage = findMathpixPage(pages, requestedPageNumber);
        } else {
            targetPage = mathpixDoc;
        }
        if (targetPage == null) return out;

        collectIdLabelsRecursive(targetPage.path("lines"), out);
        collectIdLabelsRecursive(targetPage.path("content"), out);
        if (out.isEmpty()) {
            collectIdLabelsRecursive(targetPage, out);
        }
        return out;
    }

    private void collectIdLabelsRecursive(JsonNode node, List<IdLabel> out) {
        if (node == null || node.isNull()) return;
        if (node.isArray()) {
            for (JsonNode el : node) collectIdLabelsRecursive(el, out);
            return;
        }
        if (!node.isObject()) return;

        // Avoid treating math nodes as labels.
        String type = node.path("type").asText("");
        boolean isMath = "math".equalsIgnoreCase(type)
                || type.toLowerCase().startsWith("math")
                || node.has("latex")
                || node.has("latex_styled")
                || node.has("tex");
        if (!isMath) {
            String txt = firstNonEmptyText(node, "text", "raw_text");
            if (txt != null) {
                Matcher m = ID_LABEL_PATTERN.matcher(txt);
                if (m.matches()) {
                    String id = m.group(1) != null ? normalizeFormulaId(m.group(1)) : "";
                    if (!id.isEmpty()) {
                        BBox bb = extractMathpixBBox(node);
                        out.add(new IdLabel(id, bb));
                    }
                }
            }
        }

        JsonNode cnt = node.path("cnt");
        if (cnt.isArray()) {
            for (JsonNode c : cnt) collectIdLabelsRecursive(c, out);
        }
        var fields = node.fields();
        while (fields.hasNext()) {
            collectIdLabelsRecursive(fields.next().getValue(), out);
        }
    }

    private void normalizeIdLabelBoxes(List<IdLabel> labels) {
        double maxX = 0d, maxY = 0d;
        for (IdLabel l : labels) {
            if (l == null || l.bbox == null || !l.bbox.valid()) continue;
            maxX = Math.max(maxX, l.bbox.x1);
            maxY = Math.max(maxY, l.bbox.y1);
        }
        boolean alreadyNormalized = maxX <= 1.5d && maxY <= 1.5d;
        if (alreadyNormalized || maxX <= 0d || maxY <= 0d) return;
        for (IdLabel l : labels) {
            if (l == null || l.bbox == null || !l.bbox.valid()) continue;
            l.bbox = new BBox(l.bbox.x0 / maxX, l.bbox.y0 / maxY, l.bbox.x1 / maxX, l.bbox.y1 / maxY);
        }
    }

    private static final class IdLabel {
        final String id;
        BBox bbox;
        IdLabel(String id, BBox bbox) { this.id = id; this.bbox = bbox; }
    }

    /**
     * Sets Azure formula fields so both the SDK and the frontend resolve the Mathpix string.
     * Document-level formulas prefer {@code content} in the UI; per-page formulas prefer {@code value}.
     */
    private void putFormulaText(ObjectNode formula, String latex) {
        if (latex == null) {
            return;
        }
        formula.put("value", latex);
        formula.put("content", latex);
        formula.put("text", latex);
    }

    /**
     * Writes the Mathpix spoken-form description to {@code altText} — a dedicated field
     * used only for PDF/UA-2 Formula structure element alternate descriptions.
     * Never touches {@code value}/{@code content}/{@code text}, which feed the searchable text layer.
     */
    private void putFormulaAltText(ObjectNode formula, String altText) {
        if (altText == null || altText.isBlank()) return;
        formula.put("altText", altText);
    }

    private void applyLatexToTarget(AzureTarget target, MathBlock mathBlock, Map<String, Integer> counts) {
        if (target == null || target.node == null || mathBlock == null || mathBlock.latex == null) return;
        if ("formulaBlocks".equals(target.kind)) {
            target.node.put("content", mathBlock.latex);
            target.node.put("text", mathBlock.latex);
        } else {
            putFormulaText(target.node, mathBlock.latex);
        }
        putFormulaAltText(target.node, mathBlock.spokenForm);
        counts.put(target.kind, counts.getOrDefault(target.kind, 0) + 1);
    }

    private void logMatch(int pageNumber, MathBlock mathBlock, AzureTarget target, double iou, boolean fallback) {
        String strategy = fallback ? "fallback-order" : "iou";
        String mathRaw = formatBox(mathBlock.rawBBox);
        String mathNormalized = formatBox(mathBlock.bbox);
        String azureBox = formatBox(target.bbox);
        log.info(
                "Match page {} [{}] Mathpix block #{} type={} | mathpix_raw={} | to_azure_norm={} | azure_target={} kind={} | iou={}",
                pageNumber,
                strategy,
                mathBlock.index,
                mathBlock.type,
                mathRaw,
                mathNormalized,
                azureBox,
                target.kind,
                String.format("%.4f", iou)
        );
    }

    private String formatBox(BBox b) {
        if (b == null || !b.valid()) return "n/a";
        double w = b.x1 - b.x0;
        double h = b.y1 - b.y0;
        return String.format("x=%.4f,y=%.4f,w=%.4f,h=%.4f", b.x0, b.y0, w, h);
    }

    private double[] readAzurePageSize(ObjectNode analyze, int pageNumber) {
        JsonNode pages = analyze.path("pages");
        if (pages.isArray()) {
            for (JsonNode p : pages) {
                int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(-1));
                if (pn != pageNumber) continue;
                double w = p.path("width").asDouble(1d);
                double h = p.path("height").asDouble(1d);
                if (w > 0 && h > 0) return new double[]{w, h};
            }
        }
        return new double[]{1d, 1d};
    }

    private BBox extractMathpixBBox(JsonNode node) {
        BBox fromRegion = bboxFromRegion(node.path("region"));
        if (fromRegion != null && fromRegion.valid()) return fromRegion;
        BBox fromCnt = bboxFromPolygonArray(node.path("cnt"), 1d, 1d);
        if (fromCnt != null && fromCnt.valid()) return fromCnt;
        return null;
    }

    private BBox bboxFromRegion(JsonNode region) {
        if (region == null || region.isNull() || !region.isObject()) return null;
        double left = region.path("left").asDouble(Double.NaN);
        double top = region.path("top").asDouble(Double.NaN);
        double width = region.path("width").asDouble(Double.NaN);
        double height = region.path("height").asDouble(Double.NaN);
        if (Double.isNaN(left) || Double.isNaN(top) || Double.isNaN(width) || Double.isNaN(height)) return null;
        return new BBox(left, top, left + Math.max(0d, width), top + Math.max(0d, height));
    }

    private BBox bboxFromPolygonArray(JsonNode polygonNode, double pageW, double pageH) {
        if (polygonNode == null || !polygonNode.isArray() || polygonNode.size() < 4) return null;
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

        boolean flatNumeric = polygonNode.size() >= 8 && polygonNode.get(0).isNumber();
        if (flatNumeric) {
            for (int i = 0; i + 1 < polygonNode.size(); i += 2) {
                double x = polygonNode.get(i).asDouble(Double.NaN);
                double y = polygonNode.get(i + 1).asDouble(Double.NaN);
                if (Double.isNaN(x) || Double.isNaN(y)) continue;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            }
        } else {
            for (JsonNode pt : polygonNode) {
                double x = pt.path("x").asDouble(Double.NaN);
                double y = pt.path("y").asDouble(Double.NaN);
                if (Double.isNaN(x) || Double.isNaN(y)) continue;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            }
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(maxX) || !Double.isFinite(maxY)) return null;
        boolean normalized = (maxX <= 1.5d && maxY <= 1.5d);
        if (!normalized && pageW > 0d && pageH > 0d) {
            minX /= pageW; maxX /= pageW;
            minY /= pageH; maxY /= pageH;
        }
        return new BBox(minX, minY, maxX, maxY);
    }

    private void normalizeMathpixBoxes(List<MathBlock> blocks) {
        double maxX = 0d, maxY = 0d;
        for (MathBlock b : blocks) {
            if (b.bbox == null || !b.bbox.valid()) continue;
            maxX = Math.max(maxX, b.bbox.x1);
            maxY = Math.max(maxY, b.bbox.y1);
        }
        boolean alreadyNormalized = maxX <= 1.5d && maxY <= 1.5d;
        if (alreadyNormalized || maxX <= 0d || maxY <= 0d) return;
        for (MathBlock b : blocks) {
            if (b.bbox == null || !b.bbox.valid()) continue;
            b.bbox = new BBox(b.bbox.x0 / maxX, b.bbox.y0 / maxY, b.bbox.x1 / maxX, b.bbox.y1 / maxY);
        }
    }

    private double iou(BBox a, BBox b) {
        double ix0 = Math.max(a.x0, b.x0), iy0 = Math.max(a.y0, b.y0);
        double ix1 = Math.min(a.x1, b.x1), iy1 = Math.min(a.y1, b.y1);
        double iw = Math.max(0d, ix1 - ix0), ih = Math.max(0d, iy1 - iy0);
        double inter = iw * ih;
        if (inter <= 0d) return 0d;
        double areaA = Math.max(0d, (a.x1 - a.x0) * (a.y1 - a.y0));
        double areaB = Math.max(0d, (b.x1 - b.x0) * (b.y1 - b.y0));
        double union = areaA + areaB - inter;
        return union <= 0d ? 0d : (inter / union);
    }

    private static final class MathBlock {
        final int index;
        final String type;
        final String latex;
        final String spokenForm;
        final BBox rawBBox;
        BBox bbox;
        MathBlock(int index, String type, String latex, String spokenForm, BBox bbox) {
            this.index = index;
            this.type = type;
            this.latex = latex;
            this.spokenForm = spokenForm;
            this.rawBBox = bbox;
            this.bbox = bbox;
        }
    }

    private static final class AzureTarget {
        final ObjectNode node;
        final BBox bbox;
        final String kind;
        AzureTarget(ObjectNode node, BBox bbox, String kind) { this.node = node; this.bbox = bbox; this.kind = kind; }
    }

    private static final class BBox {
        final double x0, y0, x1, y1;
        BBox(double x0, double y0, double x1, double y1) { this.x0 = Math.min(x0, x1); this.y0 = Math.min(y0, y1); this.x1 = Math.max(x0, x1); this.y1 = Math.max(y0, y1); }
        boolean valid() { return Double.isFinite(x0) && Double.isFinite(y0) && Double.isFinite(x1) && Double.isFinite(y1) && x1 > x0 && y1 > y0; }
    }

    private static final class MathpixJsonLoadResult {
        final String jsonContent;
        final boolean usedExisting;
        MathpixJsonLoadResult(String jsonContent, boolean usedExisting) {
            this.jsonContent = jsonContent;
            this.usedExisting = usedExisting;
        }
    }

    public static final class MathpixMergeReport {
        public int totalFormulaPages;
        public int existingMathpixJsonPages;
        public int generatedMathpixJsonPages;
        public boolean usedOnlyExistingMathpixJson;
        public int mergedPageFormulaCount;
        public int mergedDocFormulaCount;
        public int mergedFormulaBlockCount;
    }
}
