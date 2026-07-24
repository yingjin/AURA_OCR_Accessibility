package edu.rice.mea.icr.pdfDoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Utility: given an Azure layout JSON file (prebuilt-layout output), locate the original PDF next to the
 * {@code layoutJson/} folder and create a PDF containing crops of formula regions under
 * {@code formulaCrops/} (sibling of {@code layoutJson/}).
 *
 * <p>Formula regions are taken from {@code pages[].formulas[].polygon}. For each source page that contains
 * one or more formulas, the output PDF contains one page with all crops stacked vertically.</p>
 *
 * <p>Output filename: {@code formulaCrops/&lt;originalBase&gt;_formula_p&lt;min&gt;-&lt;max&gt;.pdf}
 * (or {@code _pN.pdf} when only one page).</p>
 *
 * <p>A companion mapping file {@code &lt;sameBase&gt;.formula-crops.mapping.json} is written next to the PDF. It lists,
 * for each page of the crop PDF, the layout JSON formula {@code id}s in top-to-bottom row order so results from
 * Mathpix can be merged back into the correct nodes in the layout JSON.</p>
 */
public final class ExtractFormulaCropsFromLayoutJson {

    private static final float RENDER_DPI = 200f;
    public static final String FORMULA_CROPS_DIR = "formulaCrops";
    public static final String MAPPING_FILE_SUFFIX = ".formula-crops.mapping.json";
    private static final String ID_PREFIX = "ID:";

    private ExtractFormulaCropsFromLayoutJson() {}

    /**
     * Directory for formula crop PDFs and mapping sidecars: {@code <parentOfSourcePdf>/formulaCrops/}.
     */
    public static File formulaCropsDirectory(File originalPdf) throws IOException {
        if (originalPdf == null) {
            throw new IllegalArgumentException("originalPdf is null");
        }
        File parent = originalPdf.getParentFile();
        if (parent == null) {
            throw new IllegalStateException("Original PDF has no parent directory: " + originalPdf.getAbsolutePath());
        }
        File dir = new File(parent, FORMULA_CROPS_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create formula crops directory: " + dir.getAbsolutePath());
        }
        return dir;
    }

    public static File generate(File layoutJsonFile) throws IOException {
        if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
            throw new IllegalArgumentException("layoutJsonFile is null or not a file");
        }

        File originalPdf = findOriginalPdf(layoutJsonFile);
        if (originalPdf == null) {
            throw new IllegalStateException("Could not locate original PDF for layout JSON: " + layoutJsonFile.getAbsolutePath());
        }

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = (ObjectNode) mapper.readTree(layoutJsonFile);
        ObjectNode analyze = analyzeResultObject(root);

        Map<Integer, PageInfo> byPage = collectFormulaRegionsByPage(analyze);
        if (byPage.isEmpty()) {
            throw new IllegalStateException("No formulas found in layout JSON (pages[].formulas)");
        }

        int minPage = byPage.keySet().stream().min(Integer::compareTo).orElse(1);
        int maxPage = byPage.keySet().stream().max(Integer::compareTo).orElse(minPage);
        String outName = buildOutputName(originalPdf.getName(), minPage, maxPage);
        File outDir = formulaCropsDirectory(originalPdf);
        File outFile = new File(outDir, outName);

        List<PageCropMapping> pageMappings = new ArrayList<>();

        try (PDDocument src = PDDocument.load(originalPdf);
             PDDocument out = new PDDocument()) {
            PDFRenderer renderer = new PDFRenderer(src);

            List<Integer> pagesSorted = new ArrayList<>(byPage.keySet());
            pagesSorted.sort(Integer::compareTo);

            int outputPdfPageIndex = 0;
            for (int pageNum1Based : pagesSorted) {
                int pageIndex = pageNum1Based - 1;
                if (pageIndex < 0 || pageIndex >= src.getNumberOfPages()) {
                    continue;
                }

                BufferedImage pageImage = renderer.renderImageWithDPI(pageIndex, RENDER_DPI);
                if (pageImage == null) continue;

                PageInfo pinfo = byPage.get(pageNum1Based);
                if (pinfo == null || pinfo.formulas.isEmpty()) continue;

                List<Crop> crops = new ArrayList<>();
                for (FormulaRegion fr : pinfo.formulas) {
                    Crop c = cropFormula(pageImage, fr, pinfo.pageWidth, pinfo.pageHeight);
                    if (c != null) crops.add(c);
                }
                if (crops.isEmpty()) continue;

                // Stacked layout: "ID:{n}" label then formula image, one pair per formula.
                // A custom-height page is pre-sized to fit all formulas for this source page
                // without spilling, preserving the 1-crop-page-per-source-page invariant
                // that mergeCropMathpixByFormulaIdIndex relies on.
                // Mathpix will return type:"math" nodes (not table cells) so collectPairsInOrder
                // can extract both LaTeX and spoken descriptions from the text field.
                float margin        = 36f;
                float pxToPt        = 72f / RENDER_DPI;
                float pageW         = PDRectangle.LETTER.getWidth();
                float contentW      = pageW - 2 * margin;
                float labelFontSize = 9f;
                float labelH        = labelFontSize + 4f;  // ~13 pt
                float labelImageGap = 5f;
                float pairGap       = 16f;
                float maxImageH     = 180f;

                // Pre-compute total height so all pairs fit without overflow.
                float totalH = 0f;
                for (Crop c : crops) {
                    if (c == null || c.image == null) continue;
                    float nW    = c.image.getWidth()  * pxToPt;
                    float nH    = c.image.getHeight() * pxToPt;
                    float scale = Math.min(1.0f, Math.min(contentW / Math.max(1f, nW),
                                                          maxImageH  / Math.max(1f, nH)));
                    totalH += labelH + labelImageGap + nH * scale + pairGap;
                }
                float pageHeight = Math.max(PDRectangle.LETTER.getHeight(), 2 * margin + totalH);

                PDPage outPage = new PDPage(new PDRectangle(pageW, pageHeight));
                out.addPage(outPage);
                outputPdfPageIndex++;

                List<RegionMapping> regionsForThisOutPage = new ArrayList<>();
                float cursorY = pageHeight - margin;

                PDPageContentStream cs = new PDPageContentStream(out, outPage);
                try {
                    for (int i = 0; i < crops.size(); i++) {
                        Crop c = crops.get(i);
                        if (c == null || c.image == null) continue;

                        String cropKey = "p" + pageNum1Based + "-c" + i;

                        float nW    = c.image.getWidth()  * pxToPt;
                        float nH    = c.image.getHeight() * pxToPt;
                        float scale = Math.min(1.0f, Math.min(contentW / Math.max(1f, nW),
                                                              maxImageH  / Math.max(1f, nH)));
                        float drawW = nW * scale;
                        float drawH = nH * scale;

                        // ID label
                        String numericId = numericTailOrNull(c.layoutFormulaId);
                        if (numericId == null) numericId = c.layoutFormulaId != null ? c.layoutFormulaId : "";
                        cs.beginText();
                        cs.setFont(PDType1Font.HELVETICA, labelFontSize);
                        cs.newLineAtOffset(margin, cursorY - labelH + 2f);
                        cs.showText(ID_PREFIX + numericId);
                        cs.endText();
                        cursorY -= (labelH + labelImageGap);

                        // Formula image directly below the label
                        PDImageXObject img = LosslessFactory.createFromImage(out, c.image);
                        float drawY = cursorY - drawH;
                        cs.drawImage(img, margin, drawY, drawW, drawH);
                        cursorY = drawY - pairGap;

                        regionsForThisOutPage.add(new RegionMapping(cropKey, c.layoutFormulaId, i));
                    }
                } finally {
                    cs.close();
                }

                if (!regionsForThisOutPage.isEmpty()) {
                    pageMappings.add(new PageCropMapping(pageNum1Based, outputPdfPageIndex, regionsForThisOutPage));
                }
            }

            if (out.getNumberOfPages() == 0) {
                throw new IllegalStateException("No crop pages were generated (check formula polygons / page sizes)");
            }
            out.save(outFile);
        }

        File mappingFile = mappingFileForCropPdf(outFile);
        writeMappingJson(mapper, mappingFile, layoutJsonFile, originalPdf, outFile, pageMappings);

        return outFile;
    }

    /**
     * Sidecar path for {@link #generate(File)}: same directory and basename as the crop PDF, with
     * {@link #MAPPING_FILE_SUFFIX}.
     */
    public static File mappingFileForCropPdf(File formulaCropPdf) {
        String n = formulaCropPdf.getName();
        if (n.toLowerCase().endsWith(".pdf")) {
            n = n.substring(0, n.length() - 4);
        }
        return new File(formulaCropPdf.getParentFile(), n + MAPPING_FILE_SUFFIX);
    }

    private static void writeMappingJson(
            ObjectMapper mapper,
            File mappingFile,
            File layoutJsonFile,
            File sourcePdf,
            File cropPdf,
            List<PageCropMapping> pageMappings
    ) throws IOException {
        ObjectNode root = mapper.createObjectNode();
        root.put("version", 1);
        root.put("renderDpi", RENDER_DPI);
        root.put("layoutJson", layoutJsonFile.getAbsolutePath());
        root.put("sourcePdf", sourcePdf.getAbsolutePath());
        root.put("formulaCropPdf", cropPdf.getAbsolutePath());

        ArrayNode pages = mapper.createArrayNode();
        for (PageCropMapping pm : pageMappings) {
            ObjectNode p = mapper.createObjectNode();
            p.put("sourcePageNumber", pm.sourcePageNumber);
            p.put("cropPdfPageNumber", pm.cropPdfPageNumber);
            ArrayNode regions = mapper.createArrayNode();
            for (RegionMapping r : pm.regions) {
                ObjectNode rn = mapper.createObjectNode();
                rn.put("cropKey", r.cropKey);
                rn.put("stackOrder", r.stackOrder);
                rn.put("layoutFormulaId", r.layoutFormulaId != null ? r.layoutFormulaId : "");
                regions.add(rn);
            }
            p.set("regions", regions);
            pages.add(p);
        }
        root.set("pages", pages);

        mapper.writerWithDefaultPrettyPrinter().writeValue(mappingFile, root);
    }

    private static final class PageCropMapping {
        final int sourcePageNumber;
        final int cropPdfPageNumber;
        final List<RegionMapping> regions;

        PageCropMapping(int sourcePageNumber, int cropPdfPageNumber, List<RegionMapping> regions) {
            this.sourcePageNumber = sourcePageNumber;
            this.cropPdfPageNumber = cropPdfPageNumber;
            this.regions = regions;
        }
    }

    private static final class RegionMapping {
        final String cropKey;
        final String layoutFormulaId;
        final int stackOrder;

        RegionMapping(String cropKey, String layoutFormulaId, int stackOrder) {
            this.cropKey = cropKey;
            this.layoutFormulaId = layoutFormulaId;
            this.stackOrder = stackOrder;
        }
    }

    private static ObjectNode analyzeResultObject(ObjectNode root) {
        JsonNode ar = root.get("analyzeResult");
        if (ar != null && ar.isObject()) {
            return (ObjectNode) ar;
        }
        return root;
    }

    private static Map<Integer, PageInfo> collectFormulaRegionsByPage(ObjectNode analyze) {
        Map<Integer, PageInfo> out = new HashMap<>();
        JsonNode pages = analyze.path("pages");

        // First collect page sizes from analyzeResult.pages[]
        if (pages.isArray()) {
            for (JsonNode p : pages) {
                int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(0));
                if (pn <= 0) continue;
                double pageW = p.path("width").asDouble(0d);
                double pageH = p.path("height").asDouble(0d);
                if (pageW <= 0 || pageH <= 0) continue;
                out.putIfAbsent(pn, new PageInfo(pageW, pageH));
            }
        }

        // 1) Preferred source: analyzeResult.formulas[] with boundingRegions (used by prebuilt-layout)
        JsonNode docFormulas = analyze.path("formulas");
        if (docFormulas.isArray()) {
            // Use per-page counter so "ID:{n}" in the crop PDF matches
            // pages[sourcePage].formulas[n] in the merge step, not the global array index.
            Map<Integer, Integer> perPageCounter = new HashMap<>();
            for (int i = 0; i < docFormulas.size(); i++) {
                JsonNode f = docFormulas.get(i);
                if (f == null || f.isNull() || !f.isObject()) continue;
                JsonNode regions = f.path("boundingRegions");
                if (!regions.isArray()) continue;
                for (int r = 0; r < regions.size(); r++) {
                    JsonNode br = regions.get(r);
                    if (br == null || br.isNull() || !br.isObject()) continue;
                    int pn = br.path("pageNumber").asInt(br.path("page_number").asInt(0));
                    if (pn <= 0) continue;
                    JsonNode poly = br.path("polygon");
                    if (!poly.isArray() || poly.size() < 8) continue;
                    PageInfo pinfo = out.get(pn);
                    if (pinfo == null) continue;
                    int perPageIdx = perPageCounter.getOrDefault(pn, 0);
                    perPageCounter.put(pn, perPageIdx + 1);
                    pinfo.formulas.add(new FormulaRegion(Integer.toString(perPageIdx), poly));
                }
            }
        }

        // 2) Optional fallback: paragraphs[] role=formulaBlock
        JsonNode paragraphs = analyze.path("paragraphs");
        if (paragraphs.isArray()) {
            for (int pIdx = 0; pIdx < paragraphs.size(); pIdx++) {
                JsonNode para = paragraphs.get(pIdx);
                if (para == null || para.isNull() || !para.isObject()) continue;
                String role = para.path("role").asText("");
                if (!"formulaBlock".equalsIgnoreCase(role)) continue;

                String id = firstNonEmptyText(para, "id");
                JsonNode regions = para.path("boundingRegions");
                if (!regions.isArray()) continue;
                for (int r = 0; r < regions.size(); r++) {
                    JsonNode br = regions.get(r);
                    if (br == null || br.isNull() || !br.isObject()) continue;
                    int pn = br.path("pageNumber").asInt(br.path("page_number").asInt(0));
                    if (pn <= 0) continue;
                    JsonNode poly = br.path("polygon");
                    if (!poly.isArray() || poly.size() < 8) continue;

                    PageInfo pinfo = out.get(pn);
                    if (pinfo == null) continue;
                    String useId = id != null ? id : ("formulaBlock-" + pn + "-" + pIdx);
                    pinfo.formulas.add(new FormulaRegion(useId, poly));
                }
            }
        }

        // 3) Last resort: pages[].formulas[].polygon (if present)
        if (out.values().stream().allMatch(pi -> pi.formulas.isEmpty())) {
            if (pages.isArray()) {
                for (JsonNode p : pages) {
                    int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(0));
                    if (pn <= 0) continue;
                    PageInfo pinfo = out.get(pn);
                    if (pinfo == null) continue;
                    JsonNode formulas = p.path("formulas");
                    if (!formulas.isArray() || formulas.size() == 0) continue;
                    for (int i = 0; i < formulas.size(); i++) {
                        JsonNode f = formulas.get(i);
                        JsonNode poly = f.path("polygon");
                        if (!poly.isArray() || poly.size() < 8) continue;
                        String id = firstNonEmptyText(f, "id");
                        if (id == null) id = "formula-" + pn + "-" + i;
                        pinfo.formulas.add(new FormulaRegion(id, poly));
                    }
                }
            }
        }

        // Expand display-equation blocks upward across OCR-empty gaps: Azure
        // sometimes misses an entire middle line of a multi-line handwritten
        // equation (no words/lines/formulas cover it), leaving its pixels in a
        // gap between the previous detected content and the formulaBlock below.
        // Include that gap in the crop so Mathpix sees the whole equation.
        for (Map.Entry<Integer, PageInfo> e : out.entrySet()) {
            expandFormulaBlockGapsUpward(analyze, e.getKey(), e.getValue());
        }

        // Keep stable order: top-to-bottom then left-to-right (based on bbox in page units)
        for (Map.Entry<Integer, PageInfo> e : out.entrySet()) {
            PageInfo pinfo = e.getValue();
            pinfo.formulas.sort(Comparator
                    .comparingDouble((FormulaRegion fr) -> bboxFromPolygon(fr.polygon)[1])
                    .thenComparingDouble(fr -> bboxFromPolygon(fr.polygon)[0]));
        }
        return out;
    }

    private static void expandFormulaBlockGapsUpward(ObjectNode analyze, int pageNum, PageInfo pinfo) {
        // OCR-occupied boxes on this page: recognized lines plus formula regions.
        List<double[]> occupied = new ArrayList<>();
        JsonNode pages = analyze.path("pages");
        if (pages.isArray()) {
            for (JsonNode p : pages) {
                int pn = p.path("pageNumber").asInt(p.path("page_number").asInt(0));
                if (pn != pageNum) continue;
                for (String field : new String[]{"lines", "formulas"}) {
                    JsonNode arr = p.path(field);
                    if (!arr.isArray()) continue;
                    for (JsonNode n : arr) {
                        JsonNode poly = n.path("polygon");
                        if (poly.isArray() && poly.size() >= 8) {
                            occupied.add(bboxFromPolygon(poly));
                        }
                    }
                }
            }
        }
        if (occupied.isEmpty()) return;

        final double MIN_WORTHWHILE = 0.12; // in — smaller gaps are normal line spacing
        final double MAX_EXPAND     = 1.5;  // in — don't swallow unrelated page regions
        final double MARGIN         = 0.03; // in — stay clear of the content above

        for (int i = 0; i < pinfo.formulas.size(); i++) {
            FormulaRegion fr = pinfo.formulas.get(i);
            if (fr.id == null || !fr.id.startsWith("formulaBlock")) continue;
            double[] bb = bboxFromPolygon(fr.polygon);
            double minX = bb[0], minY = bb[1], maxX = bb[2], maxY = bb[3];
            double nearestBottomAbove = 0d;
            for (double[] o : occupied) {
                if (o[3] > minY + 0.02) continue;                       // not strictly above
                double xOverlap = Math.min(maxX, o[2]) - Math.max(minX, o[0]);
                if (xOverlap <= 0.05) continue;                         // no horizontal overlap
                nearestBottomAbove = Math.max(nearestBottomAbove, o[3]);
            }
            double newMinY = Math.max(minY - MAX_EXPAND, nearestBottomAbove + MARGIN);
            if (minY - newMinY < MIN_WORTHWHILE) continue;
            ArrayNode poly = new ObjectMapper().createArrayNode();
            poly.add(minX).add(newMinY).add(maxX).add(newMinY)
                .add(maxX).add(maxY).add(minX).add(maxY);
            pinfo.formulas.set(i, new FormulaRegion(fr.id, poly));
        }
    }

    private static Crop cropFormula(BufferedImage pageImage, FormulaRegion fr, double pageW, double pageH) {
        double[] bb = bboxFromPolygon(fr.polygon); // in page units
        double minX = bb[0], minY = bb[1], maxX = bb[2], maxY = bb[3];
        if (!(minX < maxX && minY < maxY) || pageW <= 0 || pageH <= 0) return null;

        // Convert to pixels
        int x0 = (int) Math.floor((minX / pageW) * pageImage.getWidth());
        int y0 = (int) Math.floor((minY / pageH) * pageImage.getHeight());
        int x1 = (int) Math.ceil((maxX / pageW) * pageImage.getWidth());
        int y1 = (int) Math.ceil((maxY / pageH) * pageImage.getHeight());

        // Add small padding
        int pad = 6;
        x0 = x0 - pad;
        y0 = y0 - pad;
        x1 = x1 + pad;
        y1 = y1 + pad;

        // Clamp
        x0 = Math.max(0, Math.min(x0, pageImage.getWidth() - 1));
        y0 = Math.max(0, Math.min(y0, pageImage.getHeight() - 1));
        x1 = Math.max(1, Math.min(x1, pageImage.getWidth()));
        y1 = Math.max(1, Math.min(y1, pageImage.getHeight()));

        int w = x1 - x0;
        int h = y1 - y0;
        if (w <= 2 || h <= 2) return null;

        BufferedImage crop = pageImage.getSubimage(x0, y0, w, h);
        // Copy to avoid keeping reference to the large backing raster
        BufferedImage copy = new BufferedImage(crop.getWidth(), crop.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = copy.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, copy.getWidth(), copy.getHeight());
            g.drawImage(crop, 0, 0, null);
        } finally {
            g.dispose();
        }
        return new Crop(fr.id, copy);
    }

    private static double[] bboxFromPolygon(JsonNode polygon) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i + 1 < polygon.size(); i += 2) {
            JsonNode xn = polygon.get(i);
            JsonNode yn = polygon.get(i + 1);
            if (xn == null || yn == null || !xn.isNumber() || !yn.isNumber()) continue;
            double x = xn.asDouble();
            double y = yn.asDouble();
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(maxX) || !Double.isFinite(maxY)) {
            return new double[]{0, 0, 0, 0};
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    private static File findOriginalPdf(File layoutJsonFile) {
        // layoutJsonFile is typically: <project>/layoutJson/<original>.pdf.json
        File layoutDir = layoutJsonFile.getParentFile();
        if (layoutDir == null) return null;
        File parent = layoutDir.getParentFile();
        if (parent == null) return null;

        String name = layoutJsonFile.getName();
        if (!name.toLowerCase().endsWith(".json")) {
            return null;
        }
        String withoutJson = name.substring(0, name.length() - 5);

        // If we're given an "enhanced" layout JSON (e.g. <doc>.pdf.mathpix-layout.json),
        // map it back to the original PDF (<doc>.pdf) for crop rendering.
        String base = withoutJson;
        String lower = base.toLowerCase();
        if (lower.endsWith(".mathpix-layout")) {
            base = base.substring(0, base.length() - ".mathpix-layout".length());
        }

        File candidate = new File(parent, base);
        if (candidate.isFile() && candidate.getName().toLowerCase().endsWith(".pdf")) {
            return candidate;
        }
        if (!base.toLowerCase().endsWith(".pdf")) {
            File c2 = new File(parent, base + ".pdf");
            if (c2.isFile()) return c2;
        }
        return null;
    }

    private static String buildOutputName(String originalPdfName, int minPage, int maxPage) {
        String base = stripExtension(originalPdfName);
        String range = (minPage == maxPage) ? ("p" + minPage) : ("p" + minPage + "-" + maxPage);
        return base + "_formula_" + range + ".pdf";
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) return fileName;
        return fileName.substring(0, dot);
    }

    private static String firstNonEmptyText(JsonNode n, String... fields) {
        if (n == null || n.isNull()) return null;
        for (String f : fields) {
            JsonNode v = n.get(f);
            if (v != null && !v.isNull()) {
                String s = v.asText("");
                if (s != null && !s.trim().isEmpty()) return s.trim();
            }
        }
        return null;
    }

    /**
     * Returns the last numeric segment from an id like "formula-1-12" -> "12".
     * If the id is already numeric (e.g. "12") it is returned as-is.
     */
    private static String numericTailOrNull(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (s.matches("^\\d+$")) return s;
        int dash = s.lastIndexOf('-');
        if (dash < 0 || dash >= s.length() - 1) return null;
        String tail = s.substring(dash + 1).trim();
        return tail.matches("^\\d+$") ? tail : null;
    }

    private static final class PageInfo {
        final double pageWidth;
        final double pageHeight;
        final List<FormulaRegion> formulas = new ArrayList<>();
        PageInfo(double pageWidth, double pageHeight) {
            this.pageWidth = pageWidth;
            this.pageHeight = pageHeight;
        }
    }

    private static final class FormulaRegion {
        final String id;
        final JsonNode polygon;
        FormulaRegion(String id, JsonNode polygon) {
            this.id = id;
            this.polygon = polygon;
        }
    }

    private static final class Crop {
        /** Id from layout JSON (Azure {@code id} or synthetic fallback). */
        final String layoutFormulaId;
        final BufferedImage image;
        Crop(String layoutFormulaId, BufferedImage image) {
            this.layoutFormulaId = layoutFormulaId;
            this.image = image;
        }
    }
}

