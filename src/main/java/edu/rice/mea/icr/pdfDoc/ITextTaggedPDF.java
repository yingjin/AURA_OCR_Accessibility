package edu.rice.mea.icr.pdfDoc;

import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.ai.documentintelligence.models.BoundingRegion;
import com.azure.ai.documentintelligence.models.DocumentFigure;
import com.azure.ai.documentintelligence.models.DocumentFormula;
import com.azure.ai.documentintelligence.models.DocumentPage;
import com.azure.ai.documentintelligence.models.DocumentParagraph;
import com.azure.ai.documentintelligence.models.DocumentSpan;
import com.azure.ai.documentintelligence.models.DocumentTable;
import com.azure.ai.documentintelligence.models.DocumentTableCell;
import com.azure.ai.documentintelligence.models.DocumentTableCellKind;
import com.azure.ai.documentintelligence.models.DocumentWord;
import com.azure.json.JsonProviders;
import com.azure.json.JsonReader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.itextpdf.io.font.FontProgramFactory;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNameTree;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.PdfVersion;
import com.itextpdf.kernel.pdf.PdfViewerPreferences;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.WriterProperties;
import com.itextpdf.kernel.pdf.canvas.CanvasArtifact;
import com.itextpdf.kernel.pdf.canvas.CanvasTag;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.canvas.PdfCanvasConstants;
import com.itextpdf.kernel.pdf.navigation.PdfExplicitDestination;
import com.itextpdf.kernel.pdf.navigation.PdfStringDestination;
import com.itextpdf.kernel.pdf.navigation.PdfStructureDestination;
import com.itextpdf.kernel.pdf.tagging.PdfNamespace;
import com.itextpdf.kernel.pdf.tagging.PdfStructElem;
import com.itextpdf.kernel.pdf.tagging.PdfStructureAttributes;
import com.itextpdf.kernel.pdf.tagging.StandardNamespaces;
import com.itextpdf.kernel.pdf.tagging.StandardRoles;
import com.itextpdf.kernel.pdf.tagutils.TagStructureContext;
import com.itextpdf.kernel.pdf.tagutils.DefaultAccessibilityProperties;
import com.itextpdf.kernel.pdf.tagutils.TagTreePointer;
import com.itextpdf.kernel.xmp.XMPException;
import com.itextpdf.kernel.xmp.XMPMetaFactory;
import java.util.regex.Pattern;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/**
 * Creates a tagged PDF (PDF/UA-2, PDF 2.0) from a source file and an Azure Layout JSON.
 *
 * For each page the original scan is placed as a decorative background artifact
 * (not a tagged Figure — avoids "Page N" alt text masking content figures).
 * Then, using the low-level PdfCanvas + TagTreePointer API, each element from
 * the low-level PdfCanvas + TagTreePointer API, each element from the layout model
 * is written as invisible text at word-level precision inside the correct structure tag:
 *
 *   paragraphs → H1 / H2 / H / P / FENote / Caption / Code / L / LI / TOCI
 *                (role resolved by LayoutStructureClassifier; Aside and BlockQuote
 *                 are intentionally not emitted — both have inconsistent AT support)
 *   formulas   → Formula  (value = Mathpix LaTeX when merged)
 *   tables     → Table    (structural placeholder; no text content)
 *   figures    → Figure   (structural placeholder; no text content)
 *
 * Words are matched to their containing paragraph by spatial containment so that each
 * structure tag wraps the exact words that belong to it, preserving text-selection
 * accuracy while adding the accessibility tag tree.
 */
public final class ITextTaggedPDF {

    private static final Logger log = LoggerFactory.getLogger(ITextTaggedPDF.class);

    private static final float RENDER_DPI   = 150f;
    private static final float PT_PER_IN    = 72f;
    private static final float DEFAULT_W_IN = 8.5f;
    private static final float DEFAULT_H_IN = 11.0f;

    // Single-token patterns used to split the label word from the list body
    private static final Pattern BULLET_WORD =
            Pattern.compile("^[\\u2022\\u2023\\u25E6\\u2043\\u2219\\u25AA\\u25CF\\u25CB•◦▪▸‣\\-\\*]$");
    private static final Pattern ORDERED_WORD =
            Pattern.compile("^(?:\\(\\d+\\)|\\d+[.):\\-]|[a-zA-Z][.):\\-]|[ivxlcdmIVXLCDM]{1,6}[.):]?)$");

    // Finer patterns used only to pick the PDF ListNumbering attribute for L elements
    private static final Pattern LN_DECIMAL     = Pattern.compile("^(?:\\(\\d+\\)|\\d+[.):])");
    private static final Pattern LN_LOWER_ALPHA = Pattern.compile("^[a-z][.):] ");
    private static final Pattern LN_UPPER_ALPHA = Pattern.compile("^[A-Z][.):] ");
    private static final Pattern LN_LOWER_ROMAN = Pattern.compile("^[ivxlcdm]{1,6}[.):] ");
    private static final Pattern LN_UPPER_ROMAN = Pattern.compile("^[IVXLCDM]{1,6}[.):] ");
    // Bullet sub-types for Circle and Square (everything else → Disc)
    private static final String  CIRCLE_CHARS   = "◦\u25E6\u25CB";
    private static final String  SQUARE_CHARS   = "▪\u25AA";

    /** Year or year-range in table col 0 (CV / awards lists). */
    private static final Pattern TABLE_YEAR_CELL = Pattern.compile(
            "^(?:\\(?(?:19|20)\\d{2}\\)?(?:\\s*[-–—]\\s*\\(?(?:19|20)\\d{2}\\)?)?)$");
    /** Label-style row header, e.g. {@code INTERVIEWEE:}. */
    private static final Pattern TABLE_LABEL_CELL = Pattern.compile(
            "^[A-Z][A-Z0-9 ',/-]{0,40}:$");

    private ITextTaggedPDF() {}

    // ── public API ──────────────────────────────────────────────────────────

    /** Generates a tagged PDF using the default language "en-US". */
    public static boolean generate(File sourceFile, File layoutJsonFile, File outputFile) throws IOException {
        return generate(sourceFile, layoutJsonFile, outputFile, "en-US");
    }

    /**
     * @param lang  BCP-47 language tag for the document (e.g. "en-US", "fr-FR").
     *              Used for screen-reader language announcements and PDF/UA compliance.
     */
    public static boolean generate(File sourceFile, File layoutJsonFile, File outputFile,
                                   String lang) throws IOException {
        AnalyzeResult result = loadAnalyzeResult(layoutJsonFile);
        if (result == null || result.getPages() == null || result.getPages().isEmpty()) return false;

        Map<String, String> formulaAltText = LayoutTextOverlay.buildFormulaSpokenTextMap(layoutJsonFile);
        // Figure alt text written by LayoutJsonAltTextService.  Keyed by figure index
        // (0-based) within analyzeResult.figures[].
        Map<Integer, FigureAltText> figureAltText = buildFigureAltTextMap(layoutJsonFile);

        List<DocumentPage>      pages      = result.getPages();
        List<DocumentParagraph> paragraphs = result.getParagraphs();
        List<DocumentTable>     tables     = result.getTables();
        List<DocumentFigure>    figures    = result.getFigures();
        // Render pages lazily one at a time.  Eagerly building a List<BufferedImage>
        // OOMs on documents with large MediaBoxes (a 45-page doc at 2480×1753 PDF
        // units / 150 DPI is ~3 GB of ARGB).  The renderer is closed in the finally
        // block at the end of the page loop.
        PageImageRenderer pageRenderer = PageImageRenderer.open(sourceFile);

        Map<Integer, List<DocumentParagraph>> parasByPage   = groupByFirstPage(paragraphs);
        Map<Integer, List<DocumentTable>>     tablesByPage  = groupTablesByPage(tables);
        Map<Integer, List<IndexedFigure>>     figuresByPage = groupIndexedFiguresByPage(figures);

        PdfWriter   writer = new PdfWriter(outputFile.getAbsolutePath(),
                new WriterProperties().setPdfVersion(PdfVersion.PDF_2_0));
        PdfDocument pdfDoc = new PdfDocument(writer);
        pdfDoc.setTagged();
        registerPdf2NamespaceRoleMappings(pdfDoc);

        String title = sourceFile.getName().replaceAll("(?i)\\.[a-z]{2,5}$", "");
        pdfDoc.getDocumentInfo().setTitle(title);
        pdfDoc.getCatalog().setLang(new PdfString(lang != null && !lang.isBlank() ? lang : "en-US"));
        pdfDoc.getCatalog().setViewerPreferences(new PdfViewerPreferences().setDisplayDocTitle(true));

        // PDF/UA-2 conformance marker — set via iText's XMP API (no PDFBox post-processing).
        // Default SerializeOptions has no USE_COMPACT_FORMAT, so xmpcore writes pdfuaid:part
        // as an XML element (<pdfuaid:part>2</pdfuaid:part>), which veraPDF/PAC require.
        try {
            pdfDoc.setXmpMetadata(XMPMetaFactory.parseFromString(
                "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n" +
                "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n" +
                "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n" +
                "    <rdf:Description rdf:about=\"\"\n" +
                "        xmlns:pdfuaid=\"http://www.aiim.org/pdfua/ns/id/\">\n" +
                "      <pdfuaid:part>2</pdfuaid:part>\n" +
                "      <pdfuaid:rev>2024</pdfuaid:rev>\n" +
                "    </rdf:Description>\n" +
                "  </rdf:RDF>\n" +
                "</x:xmpmeta>\n" +
                "<?xpacket end=\"w\"?>"));
        } catch (XMPException e) {
            // Non-fatal: proceed without explicit PDF/UA-2 marker
        }

        for (DocumentPage page : pages) {
            pdfDoc.addNewPage(new PageSize(pageWidthPt(page), pageHeightPt(page)));
        }

        PdfFont font = createEmbeddedFont();

        Map<DocumentParagraph, Integer> globalParaIdxByObj = new HashMap<>();
        for (int idx = 0; idx < paragraphs.size(); idx++) {
            globalParaIdxByObj.put(paragraphs.get(idx), idx);
        }
        Map<Integer, HeadingBookmark> headingBookmarks = new HashMap<>();

        try {
            for (int i = 0; i < pages.size(); i++) {
                DocumentPage docPage = pages.get(i);
                float  pageW   = pageWidthPt(docPage);
                float  pageH   = pageHeightPt(docPage);
                double pageWIn = pageWidthIn(docPage);
                double pageHIn = pageHeightIn(docPage);
                int    pageNum = i + 1;

                // Everything goes through PdfCanvas to avoid high-level/low-level mixing
                PdfPage        pdfPage = pdfDoc.getPage(pageNum);
                pdfPage.put(PdfName.Tabs, PdfName.S);   // tab order follows structure tree (WCAG 2.4.3)
                PdfCanvas      canvas  = new PdfCanvas(pdfPage);
                TagTreePointer tagPtr  = pdfDoc.getTagStructureContext().getAutoTaggingPointer();
                tagPtr.setPageForTagging(pdfPage);

                // ── background scan (untagged backdrop — not in structure tree) ──
                // The full-page image is only a visual carrier; real content lives in
                // the structure tree.  Tagging it as Figure alt="Page N" makes Adobe
                // report that generic alt for photos embedded in the scan (e.g. Augustine
                // portrait on page 2) instead of the OpenAI alt on the content Figure.
                BufferedImage pageImage = pageRenderer.render(i);
                byte[] pageScanPng = null;
                if (pageImage != null) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    ImageIO.write(pageImage, "PNG", baos);
                    pageScanPng = baos.toByteArray();
                    // Decorative full-page scan: marked as Artifact on a stream behind
                    // tagged content.  Must NOT be left untagged (Acrobat "Tagged content")
                    // and must NOT become a structure-tree <Figure alt="Page N"> (wrong alt
                    // for embedded photos and skipped equations on formula pages).
                    PdfCanvas bgCanvas = new PdfCanvas(
                            pdfPage.newContentStreamBefore(), pdfPage.getResources(), pdfDoc);
                    bgCanvas.openTag(decorativeBackgroundArtifact());
                    bgCanvas.addImageWithTransformationMatrix(
                            ImageDataFactory.create(pageScanPng),
                            pageW, 0f, 0f, pageH, 0f, 0f);
                    bgCanvas.closeTag();
                    bgCanvas.release();
                    pageImage = null;
                }

                // Classify paragraphs for richer role resolution
                List<DocumentParagraph> pageParas = parasByPage.getOrDefault(pageNum, Collections.emptyList());
                List<LayoutStructureClassifier.ClassifiedParagraph> classified =
                        LayoutStructureClassifier.classify(pageParas, pageNum, pageWIn);

                // Assign each page word to the smallest enclosing paragraph
                List<DocumentWord> pageWords = docPage.getWords() != null
                        ? docPage.getWords() : Collections.emptyList();
                Map<Integer, List<DocumentWord>> paraWords =
                        assignWordsToParagraphs(pageWords, classified, pageNum, pageWIn, pageHIn);

                // Build a map of paragraphs that belong to a figure on this page.
                // Azure's figure.getElements() returns JSON-Pointer strings like
                // "/paragraphs/13"; those paragraphs are visible *inside* the figure
                // (e.g. text inside a logo or chart) and should be wrapped by the
                // <Figure> tag, NOT emitted as separate <P> tags.  Skip them in the
                // paragraph loop and re-emit their words inside the Figure block below.
                Set<Integer> figureOwnedPageParaIdxs = new HashSet<>();
                Map<Integer, List<Integer>> ownedParasByFigureGlobalIdx = new HashMap<>();
                {
                    Map<DocumentParagraph, Integer> pageParaIdxByObj = new HashMap<>();
                    for (int j = 0; j < pageParas.size(); j++) pageParaIdxByObj.put(pageParas.get(j), j);
                    for (IndexedFigure idxFig : figuresByPage.getOrDefault(pageNum, Collections.emptyList())) {
                        List<String> elements = idxFig.figure.getElements();
                        if (elements == null || elements.isEmpty()) continue;
                        List<Integer> owned = new ArrayList<>();
                        for (String ref : elements) {
                            if (ref == null || !ref.startsWith("/paragraphs/")) continue;
                            try {
                                int globalIdx = Integer.parseInt(ref.substring("/paragraphs/".length()));
                                if (globalIdx < 0 || paragraphs == null || globalIdx >= paragraphs.size()) continue;
                                Integer pageParaIdx = pageParaIdxByObj.get(paragraphs.get(globalIdx));
                                if (pageParaIdx != null) {
                                    owned.add(pageParaIdx);
                                    figureOwnedPageParaIdxs.add(pageParaIdx);
                                }
                            } catch (NumberFormatException ignored) { /* skip malformed ref */ }
                        }
                        if (!owned.isEmpty()) {
                            ownedParasByFigureGlobalIdx.put(idxFig.globalIndex, owned);
                        }
                    }
                }

                // Map each formula to the paragraph whose span contains it (Azure
                // gives every formula a span pointing at a ":formula:" placeholder
                // inside its host paragraph's text).  Owned formulas are emitted
                // inline inside <P> via the merge below — preserving reading order
                // — instead of being dumped after the paragraph list.
                List<DocumentFormula> pageFormulas = docPage.getFormulas() != null
                        ? docPage.getFormulas() : Collections.emptyList();
                Map<Integer, List<OwnedFormula>> paraToFormulas =
                        mapFormulasToParagraphs(classified, pageFormulas);
                Set<Integer> ownedFormulaIdxs = new HashSet<>();
                for (List<OwnedFormula> fs : paraToFormulas.values()) {
                    for (OwnedFormula of : fs) ownedFormulaIdxs.add(of.pageFormulaIndex);
                }

                // Position content figures in reading order.  A figure whose
                // Azure elements link to paragraph N is emitted at N's position
                // in the structure tree (N itself is skipped because its words
                // become the figure's interior content).  Figures with no
                // elements link fall back to end-of-page emission.
                Map<Integer, List<IndexedFigure>> figuresBeforeParaIdx = new HashMap<>();
                List<IndexedFigure> figuresAtEndOfPage = new ArrayList<>();
                for (IndexedFigure idxFig : figuresByPage.getOrDefault(pageNum, Collections.emptyList())) {
                    List<Integer> ownedParas = ownedParasByFigureGlobalIdx.get(idxFig.globalIndex);
                    if (ownedParas == null || ownedParas.isEmpty()) {
                        figuresAtEndOfPage.add(idxFig);
                    } else {
                        // Sort owned paras by first-span offset so the "first" one
                        // really is the earliest in reading order.
                        int firstOwned = Integer.MAX_VALUE;
                        for (Integer pi : ownedParas) {
                            List<DocumentSpan> ss = classified.get(pi).paragraph.getSpans();
                            int off = (ss != null && !ss.isEmpty())
                                    ? ss.get(0).getOffset() : Integer.MAX_VALUE;
                            if (off < firstOwned) firstOwned = off;
                        }
                        // Find the page-paragraph index whose span offset is the smallest among owned.
                        int anchorIdx = ownedParas.get(0);
                        int anchorOff = Integer.MAX_VALUE;
                        for (Integer pi : ownedParas) {
                            List<DocumentSpan> ss = classified.get(pi).paragraph.getSpans();
                            int off = (ss != null && !ss.isEmpty())
                                    ? ss.get(0).getOffset() : Integer.MAX_VALUE;
                            if (off < anchorOff) { anchorOff = off; anchorIdx = pi; }
                        }
                        figuresBeforeParaIdx.computeIfAbsent(anchorIdx, k -> new ArrayList<>()).add(idxFig);
                    }
                }

                // Azure tables duplicate their cell text as separate paragraphs.
                // Emit each table once at the reading-order position of its first
                // overlapping paragraph and skip those paragraphs in the <P> loop.
                List<DocumentTable> pageTables =
                        tablesByPage.getOrDefault(pageNum, Collections.emptyList());
                Set<Integer> tableOwnedPageParaIdxs = new HashSet<>();
                Map<Integer, List<DocumentTable>> tablesBeforeParaIdx = new HashMap<>();
                Set<DocumentTable> emittedTables =
                        Collections.newSetFromMap(new IdentityHashMap<>());
                for (DocumentTable table : pageTables) {
                    int anchorIdx = -1;
                    int anchorOff = Integer.MAX_VALUE;
                    for (int j = 0; j < classified.size(); j++) {
                        DocumentParagraph para = classified.get(j).paragraph;
                        if (!paragraphOverlapsTable(para, table)) continue;
                        tableOwnedPageParaIdxs.add(j);
                        int off = firstSpanOffset(para);
                        if (off < anchorOff) {
                            anchorOff = off;
                            anchorIdx = j;
                        }
                    }
                    if (anchorIdx >= 0) {
                        tablesBeforeParaIdx
                                .computeIfAbsent(anchorIdx, k -> new ArrayList<>())
                                .add(table);
                    }
                }

                // Emit paragraphs in reading order (top→bottom, left→right)
                // LI must be children of L; TOCI must be children of TOC.
                List<Integer> order = readingOrder(classified, pageNum, pageWIn, pageHIn);
                boolean inList = false;
                boolean inTOC  = false;

                for (int j : order) {
                    // Emit any content figures anchored to this paragraph BEFORE
                    // the paragraph itself.  This puts the figure in the structure
                    // tree at the reading-order position of its first owned
                    // paragraph (which is then skipped because its words now live
                    // inside the figure's marked-content sequence).
                    List<IndexedFigure> figsHere = figuresBeforeParaIdx.get(j);
                    if (figsHere != null) {
                        // Close any list/TOC container before emitting a figure
                        // so the figure doesn't accidentally land inside <L> / <TOC>.
                        if (inTOC) { tagPtr.moveToParent(); inTOC = false; }
                        if (inList) { tagPtr.moveToParent(); inList = false; }
                        for (IndexedFigure idxFig : figsHere) {
                            emitContentFigure(canvas, font, tagPtr, idxFig,
                                    pageNum, pageWIn, pageHIn, figureAltText,
                                    ownedParasByFigureGlobalIdx, paraWords,
                                    pageScanPng, pageW, pageH);
                        }
                    }
                    // Emit tables anchored to this paragraph in reading order.
                    List<DocumentTable> tablesHere = tablesBeforeParaIdx.get(j);
                    if (tablesHere != null) {
                        if (inTOC) { tagPtr.moveToParent(); inTOC = false; }
                        if (inList) { tagPtr.moveToParent(); inList = false; }
                        for (DocumentTable table : tablesHere) {
                            emitTable(canvas, font, tagPtr, table, pageWords,
                                    pageNum, pageWIn, pageHIn);
                            emittedTables.add(table);
                        }
                    }
                    // Skip paragraphs whose text already lives inside a <Table>.
                    if (tableOwnedPageParaIdxs.contains(j)) continue;
                    // Skip paragraphs that are owned by a figure — they will be
                    // emitted as marked content inside their <Figure> tag below.
                    if (figureOwnedPageParaIdxs.contains(j)) continue;
                    LayoutStructureClassifier.ClassifiedParagraph cp = classified.get(j);
                    List<DocumentWord> words = paraWords.getOrDefault(j, Collections.emptyList());
                    List<OwnedFormula> ownedF =
                            paraToFormulas.getOrDefault(j, Collections.emptyList());

                    // Display-equation unwrap: a paragraph whose only content is
                    // owned formulas (no meaningful words) is a block equation.
                    // Emit each owned formula as a standalone <Formula> at the
                    // parent level, in this paragraph's reading-order position.
                    // Skip wrapping in <P> / Artifact so the structure tree
                    // reflects the equation as a block element, not "paragraph
                    // with one formula inside."  Restricted to role P and null
                    // so we don't accidentally unwrap a heading / list-item /
                    // caption that happens to consist entirely of math.  Azure
                    // artifact roles (pageNumber/pageHeader/pageFooter) are
                    // excluded: a roman-numeral page number like "i" is often
                    // OCR'd as a formula, and it must stay an artifact rather
                    // than be read aloud as an equation at the end of the page.
                    String azureRole = cp.paragraph.getRole() != null
                            ? cp.paragraph.getRole().toString() : null;
                    boolean artifactAzureRole = "pageNumber".equals(azureRole)
                            || "pageHeader".equals(azureRole)
                            || "pageFooter".equals(azureRole);
                    boolean displayWrapper =
                            !artifactAzureRole
                            && (cp.role == null || StandardRoles.P.equals(cp.role))
                            && !ownedF.isEmpty()
                            && !hasMeaningfulWord(words);
                    if (displayWrapper) {
                        if (inList) {
                            // ISO 32005 Table 5 (L-Formula): <L> must not contain <Formula>
                            // directly.  Display equations between list items are often
                            // misclassified as P; wrap them in LI > LBody instead of
                            // emitting a block <Formula> while tagPtr still sits on <L>.
                            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.LI));
                            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.LBODY));
                            for (OwnedFormula of : ownedF) {
                                emitFormulaTag(canvas, font, tagPtr, of.formula,
                                        of.pageFormulaIndex, pageNum, pageWIn, pageHIn,
                                        formulaAltText);
                            }
                            tagPtr.moveToParent(); // back to LI
                            tagPtr.moveToParent(); // back to L
                            continue;
                        }
                        if (inTOC) { tagPtr.moveToParent(); inTOC = false; }
                        // Wrap block equations in <P> so screen readers traverse them.
                        // Standalone <Formula> direct children of <Document> are often
                        // skipped by Acrobat/NVDA even when Alt text is present.
                        tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.P));
                        for (OwnedFormula of : ownedF) {
                            emitFormulaTag(canvas, font, tagPtr, of.formula,
                                    of.pageFormulaIndex, pageNum, pageWIn, pageHIn,
                                    formulaAltText);
                        }
                        tagPtr.moveToParent();
                        continue;
                    }

                    if (cp.role == null) {
                        // Artifact content (page headers/footers/page numbers) — write invisible
                        // text as Pagination artifacts with Header/Footer subtypes (PDF/UA §7.8).
                        if (!words.isEmpty()) {
                            canvas.openTag(paginationArtifact(azureRole));
                            writeWords(canvas, font, words, pageWIn, pageHIn);
                            canvas.closeTag();
                        }
                        continue;
                    }
                    if (words.isEmpty() && ownedF.isEmpty()) continue;

                    boolean isLI   = StandardRoles.LI.equals(cp.role);
                    boolean isTOCI = StandardRoles.TOCI.equals(cp.role);

                    // Close open containers when leaving their sequence
                    if (!isTOCI && inTOC) { tagPtr.moveToParent(); inTOC = false; }
                    if (!isLI  && inList) { tagPtr.moveToParent(); inList = false; }

                    if (isLI) {
                        if (!inList) {
                            // ISO 14289-2 §8.2.5.25: L must carry ListNumbering when Lbl children exist.
                            String content = cp.paragraph.getContent() != null
                                    ? cp.paragraph.getContent().trim() : "";
                            DefaultAccessibilityProperties lProps =
                                    new DefaultAccessibilityProperties(StandardRoles.L);
                            PdfStructureAttributes lAttrs = new PdfStructureAttributes("List");
                            lAttrs.addEnumAttribute("ListNumbering", detectListNumbering(content));
                            lProps.addAttributes(lAttrs);
                            tagPtr.addTag(lProps);
                            inList = true;
                        }
                        // LI → Lbl + LBody
                        tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.LI));

                        int labelEnd = findLabelEnd(words);
                        List<DocumentWord> lblWords  = words.subList(0, labelEnd);
                        List<DocumentWord> bodyWords = words.subList(labelEnd, words.size());

                        // Partition owned formulas between Lbl and LBody by character
                        // offset.  Split point preference:
                        //   1. first body word's offset (normal case: "(a) text...")
                        //   2. end of last label word's span (when body is empty,
                        //      e.g. paragraph is "(1) :formula:" — single label
                        //      word followed by a display formula).  Anything at or
                        //      after the split goes to LBody, so the formula isn't
                        //      shoved into Lbl alongside the label.
                        int splitOffset;
                        if (!bodyWords.isEmpty() && bodyWords.get(0).getSpan() != null) {
                            splitOffset = bodyWords.get(0).getSpan().getOffset();
                        } else if (!lblWords.isEmpty()
                                && lblWords.get(lblWords.size() - 1).getSpan() != null) {
                            DocumentSpan last = lblWords.get(lblWords.size() - 1).getSpan();
                            splitOffset = last.getOffset() + last.getLength();
                        } else {
                            splitOffset = Integer.MAX_VALUE;
                        }
                        List<OwnedFormula> lblFormulas = new ArrayList<>();
                        List<OwnedFormula> bodyFormulas = new ArrayList<>();
                        for (OwnedFormula of : ownedF) {
                            if (of.spanOffset < splitOffset) lblFormulas.add(of);
                            else                              bodyFormulas.add(of);
                        }

                        if (!lblWords.isEmpty() || !lblFormulas.isEmpty()) {
                            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.LBL));
                            canvas.openTag(tagPtr.getTagReference());
                            if (lblFormulas.isEmpty()) {
                                writeWords(canvas, font, lblWords, pageWIn, pageHIn);
                            } else {
                                writeWordsInterleavingFormulas(canvas, font, tagPtr,
                                        lblWords, lblFormulas, pageNum, pageWIn, pageHIn, formulaAltText);
                            }
                            canvas.closeTag();
                            tagPtr.moveToParent(); // back to LI
                        }

                        // Emit LBody only when it actually has content.  When the
                        // entire paragraph is a single label word with no body
                        // (e.g. a numbered display equation "(1) :formula:" whose
                        // formula was moved to bodyFormulas above), LBody owns the
                        // formula but no extra words — no duplication of the label.
                        if (!bodyWords.isEmpty() || !bodyFormulas.isEmpty()) {
                            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.LBODY));
                            canvas.openTag(tagPtr.getTagReference());
                            if (bodyFormulas.isEmpty()) {
                                writeWords(canvas, font, bodyWords, pageWIn, pageHIn);
                            } else {
                                writeWordsInterleavingFormulas(canvas, font, tagPtr,
                                        bodyWords, bodyFormulas,
                                        pageNum, pageWIn, pageHIn, formulaAltText);
                            }
                            canvas.closeTag();
                            tagPtr.moveToParent(); // back to LI
                        }

                        tagPtr.moveToParent(); // back to L

                    } else if (isTOCI) {
                        if (!inTOC) {
                            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TOC));
                            inTOC = true;
                        }
                        tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TOCI));
                        canvas.openTag(tagPtr.getTagReference());
                        if (ownedF.isEmpty()) {
                            writeWords(canvas, font, words, pageWIn, pageHIn);
                        } else {
                            writeWordsInterleavingFormulas(canvas, font, tagPtr,
                                    words, ownedF, pageNum, pageWIn, pageHIn, formulaAltText);
                        }
                        canvas.closeTag();
                        tagPtr.moveToParent(); // back to TOC

                    } else {
                        tagPtr.addTag(new DefaultAccessibilityProperties(cp.role));
                        int globalIdx = globalParaIdxByObj.getOrDefault(cp.paragraph, -1);
                        if (globalIdx >= 0 && isHeadingRole(cp.role)) {
                            PdfStructElem structElem =
                                    pdfDoc.getTagStructureContext().getPointerStructElem(tagPtr);
                            float[] bb = bboxFromBoundingRegions(
                                    cp.paragraph.getBoundingRegions(), pageNum, pageWIn, pageHIn);
                            // FitH top = top edge of heading box (PDF bottom-left coords).
                            float topPt = bb != null ? bb[1] + bb[3] + 2f : pageH;
                            headingBookmarks.put(globalIdx,
                                    new HeadingBookmark(structElem, cp.role, pageNum, topPt));
                        }
                        canvas.openTag(tagPtr.getTagReference());
                        if (ownedF.isEmpty()) {
                            writeWords(canvas, font, words, pageWIn, pageHIn);
                        } else {
                            writeWordsInterleavingFormulas(canvas, font, tagPtr,
                                    words, ownedF, pageNum, pageWIn, pageHIn, formulaAltText);
                        }
                        canvas.closeTag();
                        tagPtr.moveToParent();
                    }
                }

                // Close any containers still open at page end
                if (inList) { tagPtr.moveToParent(); }
                if (inTOC)  { tagPtr.moveToParent(); }

                // ── orphan formulas (not owned by any paragraph) ──────────
                // Formulas whose span fell inside a paragraph have already been
                // emitted inline via writeWordsInterleavingFormulas above.  Only
                // formulas Azure couldn't tie back to a paragraph end up here.
                for (int fi = 0; fi < pageFormulas.size(); fi++) {
                    if (ownedFormulaIdxs.contains(fi)) continue;
                    tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.P));
                    emitFormulaTag(canvas, font, tagPtr, pageFormulas.get(fi),
                            fi, pageNum, pageWIn, pageHIn, formulaAltText);
                    tagPtr.moveToParent();
                }

                // ── tables not yet emitted (no overlapping paragraph anchor) ──
                for (DocumentTable table : pageTables) {
                    if (emittedTables.contains(table)) continue;
                    emitTable(canvas, font, tagPtr, table, pageWords, pageNum, pageWIn, pageHIn);
                }

                // ── orphan content figures (no owned paragraphs to anchor against) ──
                // Figures with at least one owned paragraph are emitted INLINE in
                // reading order via figuresBeforeParaIdx inside the paragraph loop
                // above.  This loop only catches figures that have no Azure
                // elements link, so we have no better position than end-of-page.
                for (IndexedFigure indexed : figuresAtEndOfPage) {
                    emitContentFigure(canvas, font, tagPtr, indexed,
                            pageNum, pageWIn, pageHIn, figureAltText,
                            ownedParasByFigureGlobalIdx, paraWords,
                            pageScanPng, pageW, pageH);
                }

                canvas.release();
            }

            // Build PDF outline from heading paragraphs so Acrobat's "Bookmarks"
            // accessibility check passes (mandatory for >20-page documents).
            // Named destinations carry /D (page FitH, navigable) + /SD (structure,
            // PDF/UA-2 §8.8) so bookmarks jump and veraPDF stays happy.
            try {
                int outlineCount = buildOutlineFromHeadings(pdfDoc, paragraphs, headingBookmarks);
                if (outlineCount > 0) {
                    log.info("Tagged PDF: wrote {} bookmark(s) from headings", outlineCount);
                } else if (pdfDoc.getNumberOfPages() > 20) {
                    log.warn("Tagged PDF: no bookmarks written for {}-page document (no heading structure elems)",
                            pdfDoc.getNumberOfPages());
                }
            } catch (Exception outlineEx) {
                log.warn("Tagged PDF: bookmark generation failed", outlineEx);
            }
        } finally {
            try { pageRenderer.close(); } catch (Exception ignored) {}
            pdfDoc.close();
        }
        return true;
    }

    /**
     * Renders source-file pages on demand and caches nothing.  Eager rendering of
     * a 45-page PDF at 150 DPI ARGB into a List&lt;BufferedImage&gt; OOMs at
     * default heap; this lets one page be GC'd before the next is rendered.
     */
    private static final class PageImageRenderer implements AutoCloseable {
        private final PDDocument pdDoc;          // null for non-PDF sources
        private final PDFRenderer renderer;
        private final BufferedImage singleImage; // used for image sources (PNG, JPG…)
        private final int pageCount;

        private PageImageRenderer(PDDocument pdDoc, PDFRenderer renderer,
                                  BufferedImage singleImage, int pageCount) {
            this.pdDoc = pdDoc;
            this.renderer = renderer;
            this.singleImage = singleImage;
            this.pageCount = pageCount;
        }

        static PageImageRenderer open(File sourceFile) throws IOException {
            String name = sourceFile.getName().toLowerCase();
            if (name.endsWith(".pdf")) {
                byte[] raw      = Files.readAllBytes(sourceFile.toPath());
                byte[] stripped = PdfTextLayerStripper.stripTextLayer(raw);
                byte[] bytes    = stripped != null ? stripped : raw;
                PDDocument doc  = PDDocument.load(bytes);
                return new PageImageRenderer(doc, new PDFRenderer(doc), null,
                        doc.getNumberOfPages());
            }
            BufferedImage img = ImageIO.read(sourceFile);
            return new PageImageRenderer(null, null, img, img != null ? 1 : 0);
        }

        BufferedImage render(int pageIdx) throws IOException {
            if (pageIdx < 0 || pageIdx >= pageCount) return null;
            if (renderer != null) {
                return renderer.renderImageWithDPI(pageIdx, RENDER_DPI);
            }
            return singleImage;
        }

        @Override
        public void close() throws IOException {
            if (pdDoc != null) pdDoc.close();
        }
    }

    /**
     * Heading captured while tagging — enough to build a nested, clickable outline.
     * {@code topPt} is the FitH Y in PDF user space (bottom-left origin).
     */
    private static final class HeadingBookmark {
        final PdfStructElem structElem;
        final String role;
        final int pageNumber;
        final float topPt;

        HeadingBookmark(PdfStructElem structElem, String role, int pageNumber, float topPt) {
            this.structElem = structElem;
            this.role = role;
            this.pageNumber = pageNumber;
            this.topPt = topPt;
        }

        int level() {
            if (StandardRoles.H1.equals(role)) return 1;
            if (StandardRoles.H2.equals(role)) return 2;
            if (StandardRoles.H3.equals(role)) return 3;
            return 1;
        }
    }

    /**
     * Walks {@code paragraphs} in reading order and emits a nested PDF outline
     * for headings that were tagged during structure-tree construction.
     * <p>
     * Each bookmark uses a <strong>named destination</strong> whose dictionary
     * contains both:
     * <ul>
     *   <li>{@code /D} — page {@code FitH} (Acrobat / Preview navigation)</li>
     *   <li>{@code /SD} — structure destination (ISO 14289-2:2024 §8.8 / veraPDF)</li>
     * </ul>
     * Outline {@code /Dest} is the destination name only — not a raw page array —
     * so Clause 8.8 passes while clicks still jump to the heading.
     */
    private static int buildOutlineFromHeadings(PdfDocument pdfDoc,
                                                List<DocumentParagraph> paragraphs,
                                                Map<Integer, HeadingBookmark> headingBookmarks) {
        if (paragraphs == null || paragraphs.isEmpty()) return 0;
        if (headingBookmarks == null || headingBookmarks.isEmpty()) return 0;
        // createNew=true — otherwise getOutlines(false) is null and no outline is ever written.
        com.itextpdf.kernel.pdf.PdfOutline rootOutline = pdfDoc.getOutlines(true);
        PdfNameTree namedDests = pdfDoc.getCatalog().getNameTree(PdfName.Dests);
        // Nest H2 under H1, H3 under H2, etc.
        Deque<Integer> levelStack = new ArrayDeque<>();
        Deque<com.itextpdf.kernel.pdf.PdfOutline> nodeStack = new ArrayDeque<>();
        int count = 0;
        for (int i = 0; i < paragraphs.size(); i++) {
            HeadingBookmark hb = headingBookmarks.get(i);
            if (hb == null || hb.structElem == null) continue;
            DocumentParagraph p = paragraphs.get(i);
            String content = p.getContent() != null ? p.getContent().trim() : "";
            if (content.isEmpty()) continue;
            String title = sanitize(content);
            if (title.length() > 200) title = title.substring(0, 200);

            int level = hb.level();
            while (!levelStack.isEmpty() && levelStack.peekLast() >= level) {
                levelStack.removeLast();
                nodeStack.removeLast();
            }
            com.itextpdf.kernel.pdf.PdfOutline parent =
                    nodeStack.isEmpty() ? rootOutline : nodeStack.peekLast();
            com.itextpdf.kernel.pdf.PdfOutline child = parent.addOutline(title);

            String destName = "aura_heading_" + (count + 1);
            PdfDictionary destDict = new PdfDictionary();
            // /SD — required by PDF/UA-2 Clause 8.8
            destDict.put(PdfName.SD,
                    PdfStructureDestination.createFitH(hb.structElem, hb.topPt).getPdfObject());
            // /D — page FitH so viewers that ignore structure destinations still navigate
            if (hb.pageNumber >= 1 && hb.pageNumber <= pdfDoc.getNumberOfPages()) {
                PdfPage destPage = pdfDoc.getPage(hb.pageNumber);
                destDict.put(PdfName.D,
                        PdfExplicitDestination.createFitH(destPage, hb.topPt).getPdfObject());
            }
            namedDests.addEntry(destName, destDict);
            child.addDestination(new PdfStringDestination(destName));

            levelStack.addLast(level);
            nodeStack.addLast(child);
            count++;
        }
        return count;
    }

    /** Full-page scan backdrop — decorative artifact, excluded from the structure tree. */
    private static CanvasTag decorativeBackgroundArtifact() {
        CanvasArtifact tag = new CanvasArtifact();
        tag.addProperty(PdfName.Type, new PdfName("Background"));
        return tag;
    }

    /** Pagination artifact with Header/Footer subtype for PDF/UA Matterhorn checkpoint 18. */
    private static CanvasTag paginationArtifact(String azureRole) {
        CanvasArtifact tag = new CanvasArtifact();
        tag.addProperty(PdfName.Type, PdfName.Pagination);
        if ("pageHeader".equals(azureRole)) {
            tag.addProperty(PdfName.Subtype, PdfName.Header);
        } else {
            // pageFooter, pageNumber, and other margin artifacts default to Footer placement.
            tag.addProperty(PdfName.Subtype, PdfName.Footer);
        }
        return tag;
    }

    /**
     * iText 9 treats several PDF 1.7 standard roles (BibEntry, TOC, TOCI, …)
     * as non-standard in the PDF 2.0 namespace.  Map them to their PDF 1.7 equivalents
     * so tagging does not fail with "Role … is not mapped to any standard role".
     * Legacy Note is mapped to PDF 2.0 FENote (PDF/UA-2 §8.2.5.14); new footnotes
     * are emitted as FENote directly.
     */
    private static void registerPdf2NamespaceRoleMappings(PdfDocument pdfDoc) {
        TagStructureContext ctx = pdfDoc.getTagStructureContext();
        PdfNamespace pdf2 = ctx.fetchNamespace(StandardNamespaces.PDF_2_0);
        PdfNamespace pdf17 = ctx.fetchNamespace(StandardNamespaces.PDF_1_7);
        String[] pdf17OnlyRoles = {
                StandardRoles.ART, StandardRoles.BIBENTRY, StandardRoles.BLOCKQUOTE,
                StandardRoles.CODE, StandardRoles.INDEX,
                StandardRoles.PRIVATE, StandardRoles.QUOTE, StandardRoles.REFERENCE,
                StandardRoles.TOC, StandardRoles.TOCI,
        };
        for (String role : pdf17OnlyRoles) {
            if (!StandardNamespaces.roleBelongsToStandardNamespace(role, StandardNamespaces.PDF_2_0)
                    && StandardNamespaces.roleBelongsToStandardNamespace(role, StandardNamespaces.PDF_1_7)) {
                pdf2.addNamespaceRoleMapping(role, role, pdf17);
            }
        }
        // PDF/UA-2: Note is not permitted unless role-mapped into the PDF 2.0 namespace.
        pdf2.addNamespaceRoleMapping(StandardRoles.NOTE, StandardRoles.FENOTE, pdf2);
    }

    private static boolean isHeadingRole(String role) {
        return StandardRoles.H1.equals(role)
                || StandardRoles.H2.equals(role)
                || StandardRoles.H3.equals(role);
    }

    // ── font helper ──────────────────────────────────────────────────────────

    /** Loads LiberationSans from PDFBox's bundled resource and forces embedding.
     *  PDF/UA-2 requires all fonts in real content to be embedded (ISO 14289-2). */
    private static PdfFont createEmbeddedFont() throws IOException {
        try (InputStream is = ITextTaggedPDF.class.getResourceAsStream(
                "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            if (is != null) {
                byte[] bytes = is.readAllBytes();
                return PdfFontFactory.createFont(
                        FontProgramFactory.createFont(bytes),
                        PdfEncodings.WINANSI,
                        PdfFontFactory.EmbeddingStrategy.FORCE_EMBEDDED);
            }
        }
        // Fallback: non-embedded Helvetica (still functional, just not PDF/UA-compliant)
        return PdfFontFactory.createFont(com.itextpdf.io.font.constants.StandardFonts.HELVETICA);
    }

    // ── table structure emitter ──────────────────────────────────────────────

    private static int firstSpanOffset(DocumentParagraph para) {
        List<DocumentSpan> spans = para.getSpans();
        if (spans == null || spans.isEmpty()) return Integer.MAX_VALUE;
        return spans.get(0).getOffset();
    }

    private static boolean spansOverlap(int aStart, int aEnd, int bStart, int bEnd) {
        return aStart < bEnd && bStart < aEnd;
    }

    /** True when any paragraph span overlaps a table cell span in {@code content}. */
    private static boolean paragraphOverlapsTable(DocumentParagraph para, DocumentTable table) {
        List<DocumentSpan> pSpans = para.getSpans();
        List<DocumentTableCell> cells = table.getCells();
        if (pSpans == null || pSpans.isEmpty() || cells == null || cells.isEmpty()) {
            return false;
        }
        for (DocumentSpan ps : pSpans) {
            int po = ps.getOffset();
            int pe = po + ps.getLength();
            for (DocumentTableCell cell : cells) {
                List<DocumentSpan> cSpans = cell.getSpans();
                if (cSpans == null) continue;
                for (DocumentSpan cs : cSpans) {
                    int co = cs.getOffset();
                    int ce = co + cs.getLength();
                    if (spansOverlap(po, pe, co, ce)) return true;
                }
            }
        }
        return false;
    }

    /** Resolved header/body role for one table cell after Azure kind cleanup. */
    private static final class NormalizedTableCell {
        final DocumentTableCell cell;
        final boolean scopeColumn;
        final boolean scopeRow;

        NormalizedTableCell(DocumentTableCell cell, boolean scopeColumn, boolean scopeRow) {
            this.cell = cell;
            this.scopeColumn = scopeColumn;
            this.scopeRow = scopeRow;
        }

        boolean isHeader() { return scopeColumn || scopeRow; }

        boolean isPlaceholder() { return cell == null; }

        static NormalizedTableCell paddingPlaceholder() {
            return new NormalizedTableCell(null, false, false);
        }
    }

    /**
     * Emits a Table → (THead →) TR → TH/TD tag tree with word-level text content.
     * Column-header cells get Scope="Column", row-header cells get Scope="Row".
     *
     * Azure often mis-tags the first data row of CV-style tables as column headers
     * (e.g. {@code 1992-2001 | American Red Cross …}). Those rows are demoted to
     * body rows; when no real column headers remain, column 0 is inferred as row
     * headers (years, {@code INTERVIEWEE:}, etc.).
     */
    private static void emitTable(PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
            DocumentTable table, List<DocumentWord> pageWords,
            int pageNum, double pageWIn, double pageHIn) throws IOException {

        List<DocumentTableCell> cells = table.getCells();
        if (cells == null || cells.isEmpty()) {
            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TABLE));
            tagPtr.moveToParent();
            return;
        }

        TreeMap<Integer, List<NormalizedTableCell>> byRow = normalizeTableRows(table);
        int columnCount = table.getColumnCount() > 0
                ? table.getColumnCount() : maxColumnIndex(cells) + 1;

        Set<Integer> theadRowIndices = new TreeSet<>();
        for (Map.Entry<Integer, List<NormalizedTableCell>> e : byRow.entrySet()) {
            if (e.getValue().stream().anyMatch(nc -> nc.scopeColumn)) {
                theadRowIndices.add(e.getKey());
            }
        }

        tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TABLE));

        if (!theadRowIndices.isEmpty()) {
            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.THEAD));
            for (int rowIdx : theadRowIndices) {
                emitNormalizedRow(canvas, font, tagPtr,
                        padRowToColumnCount(byRow.get(rowIdx), columnCount),
                        pageWords, pageNum, pageWIn, pageHIn);
            }
            tagPtr.moveToParent();
        }

        Set<Integer> bodyRowIndices = new TreeSet<>(byRow.keySet());
        bodyRowIndices.removeAll(theadRowIndices);
        if (!bodyRowIndices.isEmpty()) {
            tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TBODY));
            for (int rowIdx : bodyRowIndices) {
                emitNormalizedRow(canvas, font, tagPtr,
                        padRowToColumnCount(byRow.get(rowIdx), columnCount),
                        pageWords, pageNum, pageWIn, pageHIn);
            }
            tagPtr.moveToParent();
        }

        tagPtr.moveToParent();
    }

    private static TreeMap<Integer, List<NormalizedTableCell>> normalizeTableRows(DocumentTable table) {
        List<DocumentTableCell> cells = table.getCells();
        TreeMap<Integer, List<DocumentTableCell>> rawByRow = new TreeMap<>();
        for (DocumentTableCell cell : cells) {
            rawByRow.computeIfAbsent(cell.getRowIndex(), k -> new ArrayList<>()).add(cell);
        }
        for (List<DocumentTableCell> row : rawByRow.values()) {
            row.sort(Comparator.comparingInt(DocumentTableCell::getColumnIndex));
        }

        Set<Integer> theadRows = new TreeSet<>();
        for (Map.Entry<Integer, List<DocumentTableCell>> e : rawByRow.entrySet()) {
            if (isAzureColumnHeaderRow(e.getValue()) && !isMisclassifiedColumnHeaderRow(e.getValue())) {
                theadRows.add(e.getKey());
            }
        }
        boolean hasColumnHeaders = !theadRows.isEmpty();
        int columnCount = table.getColumnCount() > 0 ? table.getColumnCount() : maxColumnIndex(cells) + 1;

        TreeMap<Integer, List<NormalizedTableCell>> out = new TreeMap<>();
        for (Map.Entry<Integer, List<DocumentTableCell>> e : rawByRow.entrySet()) {
            int rowIdx = e.getKey();
            boolean inThead = theadRows.contains(rowIdx);
            List<NormalizedTableCell> normRow = new ArrayList<>();
            for (DocumentTableCell cell : e.getValue()) {
                boolean scopeCol = false;
                boolean scopeRow = false;
                if (inThead) {
                    if (DocumentTableCellKind.ROW_HEADER.equals(cell.getKind())) {
                        scopeRow = true;
                    } else {
                        scopeCol = true;
                    }
                } else if (DocumentTableCellKind.ROW_HEADER.equals(cell.getKind())
                        || DocumentTableCellKind.STUB_HEAD.equals(cell.getKind())) {
                    scopeRow = true;
                } else if (!hasColumnHeaders && inferRowHeaderCell(cell, columnCount)) {
                    scopeRow = true;
                }
                normRow.add(new NormalizedTableCell(cell, scopeCol, scopeRow));
            }
            out.put(rowIdx, normRow);
        }
        return out;
    }

    private static boolean isAzureColumnHeaderRow(List<DocumentTableCell> row) {
        if (row.isEmpty()) return false;
        return row.stream().allMatch(c ->
                DocumentTableCellKind.COLUMN_HEADER.equals(c.getKind())
                        || DocumentTableCellKind.STUB_HEAD.equals(c.getKind()));
    }

    /** Azure CV tables often mark the first data row as column headers. */
    private static boolean isMisclassifiedColumnHeaderRow(List<DocumentTableCell> row) {
        for (DocumentTableCell c : row) {
            String t = cellContent(c);
            if (t.isEmpty()) continue;
            if (TABLE_YEAR_CELL.matcher(t.trim()).matches()) return true;
            if (t.length() > 40) return true;
        }
        return false;
    }

    private static boolean inferRowHeaderCell(DocumentTableCell cell, int columnCount) {
        if (cell.getColumnIndex() != 0 || columnCount != 2) return false;
        String t = cellContent(cell).trim();
        if (t.isEmpty()) return false;
        if (TABLE_YEAR_CELL.matcher(t).matches()) return true;
        if (TABLE_LABEL_CELL.matcher(t).matches()) return true;
        if (t.endsWith(":") && t.length() <= 40) return true;
        return t.matches("^(?:19|20)\\d{2}\\b.*");
    }

    private static int maxColumnIndex(List<DocumentTableCell> cells) {
        int max = 0;
        for (DocumentTableCell c : cells) {
            max = Math.max(max, c.getColumnIndex());
        }
        return max;
    }

    private static String cellContent(DocumentTableCell cell) {
        return cell.getContent() != null ? cell.getContent().trim() : "";
    }

    private static List<NormalizedTableCell> padRowToColumnCount(
            List<NormalizedTableCell> row, int columnCount) {
        if (row == null || row.isEmpty() || columnCount <= 0) return row;
        Map<Integer, NormalizedTableCell> byCol = new HashMap<>();
        for (NormalizedTableCell nc : row) {
            if (nc.cell != null) {
                byCol.put(nc.cell.getColumnIndex(), nc);
            }
        }
        List<NormalizedTableCell> padded = new ArrayList<>(columnCount);
        for (int c = 0; c < columnCount; c++) {
            NormalizedTableCell nc = byCol.get(c);
            padded.add(nc != null ? nc : NormalizedTableCell.paddingPlaceholder());
        }
        return padded;
    }

    private static void emitNormalizedRow(PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
            List<NormalizedTableCell> rowCells, List<DocumentWord> pageWords,
            int pageNum, double pageWIn, double pageHIn) throws IOException {

        tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TR));

        for (NormalizedTableCell nc : rowCells) {
            if (nc.isPlaceholder()) {
                tagPtr.addTag(new DefaultAccessibilityProperties(StandardRoles.TD));
                canvas.openTag(tagPtr.getTagReference());
                canvas.moveTo(0f, 0f);
                canvas.endPath();
                canvas.closeTag();
                tagPtr.moveToParent();
                continue;
            }

            String cellRole = nc.isHeader() ? StandardRoles.TH : StandardRoles.TD;
            DefaultAccessibilityProperties cellProps = new DefaultAccessibilityProperties(cellRole);
            if (nc.isHeader()) {
                PdfStructureAttributes attrs = new PdfStructureAttributes("Table");
                attrs.addEnumAttribute("Scope", nc.scopeRow ? "Row" : "Column");
                cellProps.addAttributes(attrs);
            }
            tagPtr.addTag(cellProps);

            List<DocumentWord> cellWords = wordsInCellBySpan(nc.cell, pageWords);
            if (cellWords.isEmpty()) {
                cellWords = wordsInCell(nc.cell, pageWords, pageNum, pageWIn, pageHIn);
            }
            String text = cellContent(nc.cell);
            if (!cellWords.isEmpty()) {
                canvas.openTag(tagPtr.getTagReference());
                writeWords(canvas, font, cellWords, pageWIn, pageHIn);
                canvas.closeTag();
            } else if (!text.isEmpty()) {
                canvas.openTag(tagPtr.getTagReference());
                writeCellContentText(canvas, font, nc.cell, text, pageNum, pageWIn, pageHIn);
                canvas.closeTag();
            } else {
                // PDF/UA / Acrobat: every TH/TD needs associated marked content.
                float[] cb = bboxFromBoundingRegions(
                        nc.cell.getBoundingRegions(), pageNum, pageWIn, pageHIn);
                canvas.openTag(tagPtr.getTagReference());
                if (cb != null) {
                    canvas.moveTo(cb[0], cb[1]);
                } else {
                    canvas.moveTo(0f, 0f);
                }
                canvas.endPath();
                canvas.closeTag();
            }

            tagPtr.moveToParent();
        }

        tagPtr.moveToParent();
    }

    /** Assigns words to a table cell by span overlap (preferred over bbox). */
    private static List<DocumentWord> wordsInCellBySpan(
            DocumentTableCell cell, List<DocumentWord> pageWords) {
        List<DocumentSpan> cSpans = cell.getSpans();
        if (cSpans == null || cSpans.isEmpty() || pageWords == null) {
            return Collections.emptyList();
        }
        List<DocumentWord> result = new ArrayList<>();
        for (DocumentWord word : pageWords) {
            DocumentSpan ws = word.getSpan();
            if (ws == null) continue;
            int wo = ws.getOffset();
            int we = wo + ws.getLength();
            boolean hit = false;
            for (DocumentSpan cs : cSpans) {
                int co = cs.getOffset();
                int ce = co + cs.getLength();
                if (spansOverlap(wo, we, co, ce)) {
                    hit = true;
                    break;
                }
            }
            if (hit) result.add(word);
        }
        result.sort(Comparator.comparingInt(w -> w.getSpan().getOffset()));
        return result;
    }

    /** Invisible text from Azure cell content when word assignment missed the cell. */
    private static void writeCellContentText(PdfCanvas canvas, PdfFont font,
            DocumentTableCell cell, String text,
            int pageNum, double pageWIn, double pageHIn) throws IOException {
        float[] cb = bboxFromBoundingRegions(cell.getBoundingRegions(), pageNum, pageWIn, pageHIn);
        String sanitized = sanitize(text);
        if (cb == null || sanitized.isEmpty()) {
            canvas.moveTo(0f, 0f);
            canvas.endPath();
            return;
        }
        float fontSize = Math.max(4f, Math.min(cb[3] * 0.7f, 14f));
        canvas.beginText()
                .setFontAndSize(font, fontSize)
                .setTextRenderingMode(PdfCanvasConstants.TextRenderingMode.INVISIBLE)
                .setHorizontalScaling(fitScaling(font, sanitized, fontSize, cb[2]))
                .setTextMatrix(1f, 0f, 0f, 1f, cb[0], cb[1])
                .showText(sanitized)
                .endText();
    }


    private static List<DocumentWord> wordsInCell(DocumentTableCell cell,
            List<DocumentWord> pageWords, int pageNum, double pageWIn, double pageHIn) {
        float[] cb = bboxFromBoundingRegions(cell.getBoundingRegions(), pageNum, pageWIn, pageHIn);
        if (cb == null) return Collections.emptyList();
        List<DocumentWord> result = new ArrayList<>();
        for (DocumentWord word : pageWords) {
            float[] wb = wordBbox(word, pageWIn, pageHIn);
            if (wb == null) continue;
            float cx = wb[0] + wb[2] / 2f, cy = wb[1] + wb[3] / 2f;
            final float tol = 3f;
            if (cx >= cb[0] - tol && cx <= cb[0] + cb[2] + tol
                    && cy >= cb[1] - tol && cy <= cb[1] + cb[3] + tol) {
                result.add(word);
            }
        }
        return result;
    }

    // ── word writing helper ──────────────────────────────────────────────────

    private static void writeWords(PdfCanvas canvas, PdfFont font,
            List<DocumentWord> words, double pageWIn, double pageHIn) throws IOException {
        for (List<DocumentWord> line : clusterWordsIntoVisualLines(words, pageWIn, pageHIn)) {
            // Draw every word of a visual line on a common baseline at a common
            // font size (medians of the line's word boxes).  Per-word baselines
            // on skewed scans drift a few points across one line and per-word
            // sizes fluctuate; screen readers that rebuild lines from geometry
            // (Acrobat Read Out Loud ignores the structure tree) then split the
            // line into fragments and interleave them with neighboring lines.
            // A level, uniform line reads straight through in order.
            //
            // Words are placed sequentially along the baseline in Azure span
            // order (not at each OCR box's x).  Roster entries that wrap to a
            // second line often restart at the same left margin as the name
            // (e.g. "NORMAN BORLAUG, … Sciences," then "Texas A&M University");
            // leaving each word at its OCR x makes Adobe sort by column and read
            // "NORMAN Texas A&M BORLAUG …".
            //
            // Each glyph run is horizontally scaled (Tz) to the OCR box width and
            // the cursor advances by that width (+ OCR gap to the next word).
            // Without Tz, LiberationSans metrics are often ~1/5 as wide as the
            // scanned glyphs, so selection highlights look compressed.
            List<Float> bottoms = new ArrayList<>(line.size());
            List<Float> heights = new ArrayList<>(line.size());
            List<float[]> boxes = new ArrayList<>(line.size());
            float lineStartX = Float.MAX_VALUE;
            for (DocumentWord word : line) {
                float[] wb = wordBbox(word, pageWIn, pageHIn);
                if (wb == null) {
                    boxes.add(null);
                    continue;
                }
                lineStartX = Math.min(lineStartX, wb[0]);
                bottoms.add(wb[1]);
                heights.add(wb[3]);
                boxes.add(wb);
            }
            if (bottoms.isEmpty()) continue;
            float baseline = median(bottoms);
            float fontSize = Math.max(4f, median(heights) * 0.85f);
            float cursorX = lineStartX;
            for (int i = 0; i < line.size(); i++) {
                float[] wb = boxes.get(i);
                if (wb == null) continue;
                String text = sanitize(line.get(i).getContent());
                if (text.isEmpty()) continue;
                String run = text + " ";
                float targetW = Math.max(0.01f, wb[2]);
                float tz = fitScaling(font, run, fontSize, targetW);
                canvas.beginText()
                        .setFontAndSize(font, fontSize)
                        .setTextRenderingMode(PdfCanvasConstants.TextRenderingMode.INVISIBLE)
                        .setHorizontalScaling(tz)
                        .setTextMatrix(1f, 0f, 0f, 1f, cursorX, baseline)
                        .showText(run)
                        .endText();
                // Advance by the OCR target width (Tz-scaled), not unscaled metrics.
                cursorX += targetW;
                // Preserve OCR inter-word gaps so the invisible line spans the
                // visual line instead of packing left.
                for (int j = i + 1; j < line.size(); j++) {
                    float[] nextWb = boxes.get(j);
                    if (nextWb == null) continue;
                    float gap = nextWb[0] - (wb[0] + wb[2]);
                    if (gap > 0f) cursorX += gap;
                    break;
                }
            }
        }
    }

    private static float median(List<Float> values) {
        List<Float> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int n = sorted.size();
        return (n % 2 == 1) ? sorted.get(n / 2)
                            : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2f;
    }

    /**
     * Horizontal scaling (Tz, percent) that makes {@code text} at {@code fontSize}
     * span exactly {@code boxWidth}, clamped to a sane range.  Without this a long
     * string in a small box (formula spoken text, LaTeX) renders far wider than
     * the region it tags, so selection/read-aloud highlights don't match the page.
     */
    private static float fitScaling(PdfFont font, String text, float fontSize, float boxWidth) {
        float natural = font.getWidth(text, fontSize);
        if (natural <= 0f || boxWidth <= 0f) return 100f;
        float pct = boxWidth / natural * 100f;
        // Fit the box as closely as possible; heavy squeeze is fine for Acrobat
        // (formula skipping was an ActualText defect, not a geometry one).
        return Math.max(10f, Math.min(300f, pct));
    }

    /**
     * Clusters a paragraph's words into visual lines in reading order.
     *
     * Walks words in Azure span order and starts a new line when (a) the next
     * word wraps back to the left margin ({@code x} drops by {@value #WRAP_RESET_PT}
     * pt or more) or (b) vertical bbox overlap with the current line is small.
     * Roster entries that wrap ("…Sciences," then "Texas A&M University") share
     * a slight vertical overlap between lines but reset {@code x} to the margin;
     * pure y-clustering merges them onto one baseline, pushing the continuation
     * past the page edge so screen readers clip "University".
     */
    private static final float WRAP_RESET_PT = 36f;

    private static List<List<DocumentWord>> clusterWordsIntoVisualLines(
            List<DocumentWord> words, double pageWIn, double pageHIn) {
        List<DocumentWord> in = new ArrayList<>(words.size());
        for (DocumentWord w : words) {
            if (w != null && w.getSpan() != null) in.add(w);
        }
        in.sort(Comparator.comparingInt(w -> w.getSpan().getOffset()));
        if (in.isEmpty()) return Collections.emptyList();

        List<List<DocumentWord>> out = new ArrayList<>();
        List<DocumentWord> cur = new ArrayList<>();
        float[] band = null;
        float prevEndX = -1f;

        for (DocumentWord w : in) {
            float[] wb = wordBbox(w, pageWIn, pageHIn);
            if (wb == null) continue;
            float y0 = wb[1], y1 = y0 + wb[3], x = wb[0];

            boolean newLine = cur.isEmpty();
            if (!newLine && band != null && prevEndX >= 0f) {
                boolean xWrap = x < prevEndX - WRAP_RESET_PT;
                float overlap = Math.min(band[1], y1) - Math.max(band[0], y0);
                float minH = Math.min(y1 - y0, band[1] - band[0]);
                boolean ySeparate = overlap < minH * 0.25f;
                newLine = xWrap || ySeparate;
            }
            if (newLine && !cur.isEmpty()) {
                out.add(cur);
                cur = new ArrayList<>();
                band = null;
            }
            cur.add(w);
            if (band == null) {
                band = new float[]{y0, y1};
            } else {
                band[0] = Math.min(band[0], y0);
                band[1] = Math.max(band[1], y1);
            }
            prevEndX = x + wb[2];
        }
        if (!cur.isEmpty()) out.add(cur);
        return out.isEmpty() ? Collections.emptyList() : out;
    }

    /** True if any word in {@code words} has non-empty content after sanitization.
     *  Used to detect "paragraph whose only content is a formula" (display
     *  equation), which we unwrap from the surrounding {@code <P>} tag. */
    private static boolean hasMeaningfulWord(List<DocumentWord> words) {
        if (words == null) return false;
        for (DocumentWord w : words) {
            if (w == null) continue;
            String c = w.getContent();
            if (c != null && !sanitize(c).isEmpty()) return true;
        }
        return false;
    }

    // ── inline-formula helpers ───────────────────────────────────────────────

    /** A formula paired with the page-formula index it had in {@code docPage.getFormulas()}
     *  (needed to look up its spoken alt text in {@code formulaAltText}). */
    private static final class OwnedFormula {
        final DocumentFormula formula;
        final int pageFormulaIndex;
        final int spanOffset;
        OwnedFormula(DocumentFormula formula, int pageFormulaIndex, int spanOffset) {
            this.formula = formula;
            this.pageFormulaIndex = pageFormulaIndex;
            this.spanOffset = spanOffset;
        }
    }

    /**
     * Maps each formula on the page to the paragraph (by classified-index) whose
     * span contains the formula's character offset.  Same span-based scheme used
     * for word→paragraph assignment, so a formula appearing inside a paragraph's
     * text ({@code ":formula:"} marker) lands in that paragraph regardless of
     * where the formula's bounding box happens to sit on the page.
     */
    private static Map<Integer, List<OwnedFormula>> mapFormulasToParagraphs(
            List<LayoutStructureClassifier.ClassifiedParagraph> classified,
            List<DocumentFormula> formulas) {
        Map<Integer, List<OwnedFormula>> result = new HashMap<>();
        if (formulas == null || formulas.isEmpty() || classified.isEmpty()) return result;

        int spanCount = 0;
        for (LayoutStructureClassifier.ClassifiedParagraph cp : classified) {
            List<DocumentSpan> ss = cp.paragraph.getSpans();
            if (ss != null) spanCount += ss.size();
        }
        int[] starts = new int[spanCount];
        int[] ends = new int[spanCount];
        int[] paraIdxs = new int[spanCount];
        int k = 0;
        for (int i = 0; i < classified.size(); i++) {
            List<DocumentSpan> ss = classified.get(i).paragraph.getSpans();
            if (ss == null) continue;
            for (DocumentSpan s : ss) {
                starts[k] = s.getOffset();
                ends[k]   = s.getOffset() + s.getLength();
                paraIdxs[k] = i;
                k++;
            }
        }
        Integer[] perm = new Integer[spanCount];
        for (int i = 0; i < spanCount; i++) perm[i] = i;
        Arrays.sort(perm, Comparator.comparingInt(a -> starts[a]));
        int[] sortedStarts = new int[spanCount];
        int[] sortedEnds = new int[spanCount];
        int[] sortedPara = new int[spanCount];
        for (int i = 0; i < spanCount; i++) {
            sortedStarts[i] = starts[perm[i]];
            sortedEnds[i]   = ends[perm[i]];
            sortedPara[i]   = paraIdxs[perm[i]];
        }

        for (int fi = 0; fi < formulas.size(); fi++) {
            DocumentFormula f = formulas.get(fi);
            DocumentSpan fs = f.getSpan();
            if (fs == null) continue;
            int fo = fs.getOffset();
            int fe = fo + fs.getLength();
            int lo = 0, hi = spanCount;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (sortedStarts[mid] <= fo) lo = mid + 1;
                else                          hi = mid;
            }
            int cand = lo - 1;
            if (cand < 0 || fe > sortedEnds[cand]) continue;
            result.computeIfAbsent(sortedPara[cand], x -> new ArrayList<>())
                    .add(new OwnedFormula(f, fi, fo));
        }
        for (List<OwnedFormula> list : result.values()) {
            list.sort(Comparator.comparingInt(of -> of.spanOffset));
        }
        return result;
    }

    /**
     * Emits a single content {@code <Figure>} tag with alt text + any words
     * owned by that figure (paragraphs listed in {@code figure.elements}).
     * Used both inline (when anchored to a first-owned-paragraph position) and
     * at end-of-page (for figures with no Azure elements link).
     */
    private static void emitContentFigure(
            PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
            IndexedFigure indexed, int pageNum, double pageWIn, double pageHIn,
            Map<Integer, FigureAltText> figureAltText,
            Map<Integer, List<Integer>> ownedParasByFigureGlobalIdx,
            Map<Integer, List<DocumentWord>> paraWords,
            byte[] pageScanPng, float pageWPt, float pageHPt) throws IOException {

        DocumentFigure figure = indexed.figure;
        float[] fb = bboxFromBoundingRegions(figure.getBoundingRegions(), pageNum, pageWIn, pageHIn);

        List<Integer> ownedPageParaIdxs =
                ownedParasByFigureGlobalIdx.getOrDefault(indexed.globalIndex, Collections.emptyList());
        String caption = (figure.getCaption() != null
                && figure.getCaption().getContent() != null)
                ? figure.getCaption().getContent().trim() : "";

        // Azure occasionally marks the whole page scan as a figure.  Emitting it
        // as a content <Figure> duplicates the decorative background and steals
        // screen-reader focus with a weak/generic alt.  Skip those detections.
        if (fb != null && pageWPt > 0f && pageHPt > 0f) {
            float cover = (fb[2] * fb[3]) / (pageWPt * pageHPt);
            if (cover >= 0.90f && caption.isEmpty() && ownedPageParaIdxs.isEmpty()) {
                log.debug("Skipping near-full-page figure #{} on page {} (coverage={})",
                        indexed.globalIndex, pageNum, String.format("%.0f%%", cover * 100f));
                return;
            }
        }

        DefaultAccessibilityProperties figProps =
                new DefaultAccessibilityProperties(StandardRoles.FIGURE);
        FigureAltText alt = figureAltText.get(indexed.globalIndex);
        String chosenAlt;
        if (alt != null && alt.shortAlt != null && !alt.shortAlt.isBlank()) {
            chosenAlt = alt.shortAlt;
        } else if (!caption.isEmpty()) {
            chosenAlt = caption;
        } else if (alt != null && alt.figureType != null && !alt.figureType.isBlank()
                && !"other".equalsIgnoreCase(alt.figureType)) {
            chosenAlt = "Illustration (" + alt.figureType + ")";
        } else {
            chosenAlt = "Illustration";
        }
        // /Alt is Unicode metadata — do not force WinAnsi sanitize (that replaced
        // accents and smart punctuation with '?', producing plain/broken alts).
        figProps.setAlternateDescription(sanitizeAlt(chosenAlt));
        String actualText = (alt != null && alt.extendedDescription != null
                && !alt.extendedDescription.isBlank())
                ? alt.extendedDescription : null;
        if (actualText != null && !actualText.isBlank()
                && !actualText.trim().equalsIgnoreCase(chosenAlt.trim())) {
            figProps.setActualText(sanitizeAlt(actualText));
        }

        // PDF/UA-2: a Figure structure element must be associated with content.
        // Acrobat's "Alternate text → Associated with content" check expects an
        // MCID under the Figure's /K that references real page content (image or
        // text), not only a no-op path operator.
        if (fb != null) {
            PdfStructureAttributes layoutAttrs = new PdfStructureAttributes("Layout");
            layoutAttrs.getPdfObject().put(PdfName.BBox, new PdfArray(new float[]{
                    fb[0], fb[1], fb[0] + fb[2], fb[1] + fb[3]
            }));
            figProps.addAttributes(layoutAttrs);
        }
        tagPtr.addTag(figProps);
        canvas.openTag(tagPtr.getTagReference());

        boolean wroteFigureContent = false;
        for (int ownedJ : ownedPageParaIdxs) {
            List<DocumentWord> ownedWords =
                    paraWords.getOrDefault(ownedJ, Collections.emptyList());
            if (!ownedWords.isEmpty()) {
                writeWords(canvas, font, ownedWords, pageWIn, pageHIn);
                wroteFigureContent = true;
            }
        }
        // Photos / diagrams with no OCR words still need real content under the
        // Figure MCID.  Crop the page scan to the figure BBox — never re-embed
        // the full page (that made Acrobat treat the figure as the whole page).
        if (!wroteFigureContent && pageScanPng != null && pageScanPng.length > 0
                && fb != null && fb[2] > 1f && fb[3] > 1f) {
            byte[] cropPng = cropPageScanToBBox(pageScanPng, pageWPt, pageHPt, fb);
            if (cropPng != null && cropPng.length > 0) {
                canvas.addImageWithTransformationMatrix(
                        ImageDataFactory.create(cropPng),
                        fb[2], 0f, 0f, fb[3], fb[0], fb[1]);
                wroteFigureContent = true;
            }
        }
        if (!wroteFigureContent && fb != null) {
            canvas.moveTo(fb[0], fb[1]);
            canvas.endPath();
        }
        canvas.closeTag();
        tagPtr.moveToParent();
    }

    /**
     * Crops {@code pageScanPng} to the figure bbox ({@code fb} = [x,y,w,h] in
     * PDF points, bottom-left origin).  Returns PNG bytes, or null on failure.
     */
    private static byte[] cropPageScanToBBox(byte[] pageScanPng,
            float pageWPt, float pageHPt, float[] fb) {
        try {
            BufferedImage page = ImageIO.read(new ByteArrayInputStream(pageScanPng));
            if (page == null || pageWPt <= 0f || pageHPt <= 0f) return null;
            int imgW = page.getWidth();
            int imgH = page.getHeight();
            float sx = imgW / pageWPt;
            float sy = imgH / pageHPt;
            int x = Math.max(0, Math.min(imgW - 1, Math.round(fb[0] * sx)));
            int yTop = Math.max(0, Math.min(imgH - 1,
                    Math.round((pageHPt - fb[1] - fb[3]) * sy)));
            int w = Math.max(1, Math.min(imgW - x, Math.round(fb[2] * sx)));
            int h = Math.max(1, Math.min(imgH - yTop, Math.round(fb[3] * sy)));
            if (w <= 0 || h <= 0) return null;
            BufferedImage crop = page.getSubimage(x, yTop, w, h);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!ImageIO.write(crop, "png", baos)) return null;
            return baos.toByteArray();
        } catch (Exception e) {
            log.warn("cropPageScanToBBox failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Emits a single {@code <Formula>} tag (alt-text on the structure element +
     * invisible spoken-form text inside its marked-content sequence).  Used both
     * inline (as a child of a {@code <P>}) and standalone (for orphan formulas
     * that Azure couldn't tie back to any paragraph).
     */
    private static void emitFormulaTag(PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
                                       DocumentFormula formula, int fi, int pageNum,
                                       double pageWIn, double pageHIn,
                                       Map<String, String> formulaAltText) throws IOException {
        emitFormulaTag(canvas, font, tagPtr, formula, fi, pageNum, pageWIn, pageHIn, formulaAltText, null);
    }

    private static void emitFormulaTag(PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
                                       DocumentFormula formula, int fi, int pageNum,
                                       double pageWIn, double pageHIn,
                                       Map<String, String> formulaAltText,
                                       float[] lineRef) throws IOException {
        float[] bbox = bboxFromPolygon(formula.getPolygon(), pageWIn, pageHIn);
        if (bbox == null) return;
        String spoken = LayoutTextOverlay.resolveFormulaSpokenText(
                formula, pageNum, fi, formulaAltText);
        DefaultAccessibilityProperties formulaProps =
                new DefaultAccessibilityProperties(StandardRoles.FORMULA);
        String altForAt = sanitize(spoken);
        formulaProps.setAlternateDescription(altForAt);
        // Deliberately NO ActualText here: ActualText tells a conforming reader
        // to replace the tag's content with the string, and Acrobat Read Out
        // Loud honors the replacement (suppresses the content) but then fails
        // to speak the string — formulas end up skipped entirely.  /Alt is the
        // channel Acrobat and AT read reliably for Formula; the MathML
        // associated file carries the machine-readable math.
        // BBox layout attribute — ISO 14289-2:2024 Annex B: "current-generation
        // assistive technology often relies on this attribute"; when present it
        // shall enclose all of the element's visible content.
        PdfStructureAttributes layout = new PdfStructureAttributes("Layout");
        layout.getPdfObject().put(PdfName.BBox, new PdfArray(new float[]{
                bbox[0], bbox[1], bbox[0] + bbox[2], bbox[1] + bbox[3]}));
        formulaProps.addAttributes(layout);
        tagPtr.addTag(formulaProps);
        attachMathMLToFormula(canvas, tagPtr, formula, pageNum, fi);
        canvas.openTag(tagPtr.getTagReference());
        // The run's glyph extent is what read-aloud highlighting and selection
        // show, so it should cover the visible formula: font size comes from
        // the host line (inline) or the box height (display blocks), and the
        // width is fitted to the box purely with horizontal scaling.  Acrobat
        // reads heavily squeezed runs fine — formula skipping was caused by
        // ActualText, not geometry — so coverage wins over squeeze avoidance.
        float baseline = lineRef != null ? lineRef[0] : bbox[1];
        float fontSize = lineRef != null ? lineRef[1]
                : Math.max(4f, Math.min(bbox[3] * 0.9f, 40f));
        float tz = 100f;
        float natural = font.getWidth(spoken, fontSize);
        if (natural > 0f && bbox[2] > 0f) {
            tz = Math.max(10f, Math.min(200f, bbox[2] / natural * 100f));
        }
        canvas.beginText()
                .setFontAndSize(font, fontSize)
                .setTextRenderingMode(PdfCanvasConstants.TextRenderingMode.INVISIBLE)
                .setHorizontalScaling(tz)
                .setTextMatrix(1f, 0f, 0f, 1f, bbox[0], baseline)
                .showText(spoken)
                .endText();
        canvas.closeTag();
        tagPtr.moveToParent();
    }

    /**
     * Attaches a presentation-MathML associated file to the {@code <Formula>}
     * structure element the pointer currently sits on.  ISO 14289-2:2024,
     * 8.2.5.29.1 requires mathematical expressions to be represented as
     * presentation MathML; the associated-file route requires
     * {@code AFRelationship = Supplement} on the file specification, a
     * {@code Desc} entry (8.14.1) and a {@code Subtype} on the embedded file
     * stream (8.14.2).  Best-effort: when the LaTeX cannot be converted, the
     * formula keeps its Alt-text-only tagging.
     */
    private static void attachMathMLToFormula(PdfCanvas canvas, TagTreePointer tagPtr,
                                              DocumentFormula formula, int pageNum, int fi) {
        String mathml = LatexToMathML.convert(formula.getValue());
        if (mathml == null) return;
        try {
            com.itextpdf.kernel.pdf.filespec.PdfFileSpec fs =
                    com.itextpdf.kernel.pdf.filespec.PdfFileSpec.createEmbeddedFileSpec(
                            canvas.getDocument(),
                            mathml.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            "Presentation MathML representation of the formula",
                            "formula-p" + pageNum + "-" + fi + ".mml",
                            new PdfName("application/mathml+xml"),
                            null,
                            new PdfName("Supplement"));
            canvas.getDocument().getTagStructureContext()
                    .getPointerStructElem(tagPtr)
                    .addAssociatedFile(fs);
        } catch (Exception e) {
            System.err.println("attachMathMLToFormula: failed for formula p" + pageNum
                    + " #" + fi + ": " + e.getMessage());
        }
    }

    /**
     * Writes words and formulas inside a paragraph's already-open marked-content
     * sequence, interleaved by span offset so that {@code <Formula>} child tags
     * appear at the exact reading-order position where they occur in the host
     * paragraph's text.  Each time a formula appears, the paragraph's marked
     * content is briefly closed, a {@code <Formula>} child is emitted, and the
     * paragraph's marked content is reopened — the paragraph ends up with
     * multiple MCID ranges in its {@code /K}, which PDF allows for inline
     * structural children.
     */
    private static void writeWordsInterleavingFormulas(
            PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
            List<DocumentWord> words, List<OwnedFormula> formulas,
            int pageNum, double pageWIn, double pageHIn,
            Map<String, String> formulaAltText) throws IOException {

        // Sort words by span offset; formulas already sorted by the mapper.
        List<DocumentWord> sortedWords = new ArrayList<>(words.size());
        for (DocumentWord w : words) if (w.getSpan() != null) sortedWords.add(w);
        sortedWords.sort(Comparator.comparingInt(w -> w.getSpan().getOffset()));

        // Visual lines of the whole paragraph: an inline formula's invisible
        // text is drawn on its host line's baseline at the line's font size so
        // geometry-based readers keep it in the line instead of dropping it.
        List<List<DocumentWord>> paraLines = clusterWordsIntoVisualLines(sortedWords, pageWIn, pageHIn);

        int wi = 0, fi = 0;
        List<DocumentWord> buffer = new ArrayList<>();
        while (wi < sortedWords.size() || fi < formulas.size()) {
            int wOff = wi < sortedWords.size() ? sortedWords.get(wi).getSpan().getOffset() : Integer.MAX_VALUE;
            int fOff = fi < formulas.size() ? formulas.get(fi).spanOffset : Integer.MAX_VALUE;
            if (wOff <= fOff) {
                buffer.add(sortedWords.get(wi));
                wi++;
            } else {
                if (!buffer.isEmpty()) {
                    writeWords(canvas, font, buffer, pageWIn, pageHIn);
                    buffer.clear();
                }
                OwnedFormula of = formulas.get(fi);
                canvas.closeTag();
                emitFormulaTagInline(canvas, font, tagPtr, of, paraLines,
                        pageNum, pageWIn, pageHIn, formulaAltText);
                canvas.openTag(tagPtr.getTagReference());
                fi++;
            }
        }
        if (!buffer.isEmpty()) {
            writeWords(canvas, font, buffer, pageWIn, pageHIn);
        }
    }

    /**
     * Emits an inline formula using the baseline and font size of the visual
     * line it sits on, so its invisible text matches the geometry of the words
     * around it.  Falls back to box-derived geometry when the formula doesn't
     * overlap any word line (e.g. a display equation owned by a text paragraph).
     */
    private static void emitFormulaTagInline(PdfCanvas canvas, PdfFont font, TagTreePointer tagPtr,
                                             OwnedFormula of, List<List<DocumentWord>> paraLines,
                                             int pageNum, double pageWIn, double pageHIn,
                                             Map<String, String> formulaAltText) throws IOException {
        float[] fbox = bboxFromPolygon(of.formula.getPolygon(), pageWIn, pageHIn);
        float[] lineRef = null;
        if (fbox != null && paraLines != null) {
            float cy = fbox[1] + fbox[3] / 2f;
            float bestDist = Float.MAX_VALUE;
            for (List<DocumentWord> line : paraLines) {
                List<Float> bottoms = new ArrayList<>(line.size());
                List<Float> heights = new ArrayList<>(line.size());
                float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                for (DocumentWord w : line) {
                    float[] wb = wordBbox(w, pageWIn, pageHIn);
                    if (wb == null) continue;
                    bottoms.add(wb[1]);
                    heights.add(wb[3]);
                    minY = Math.min(minY, wb[1]);
                    maxY = Math.max(maxY, wb[1] + wb[3]);
                }
                if (bottoms.isEmpty()) continue;
                float dist = (cy >= minY && cy <= maxY) ? 0f
                        : Math.min(Math.abs(cy - minY), Math.abs(cy - maxY));
                if (dist < bestDist) {
                    bestDist = dist;
                    lineRef = new float[]{median(bottoms), Math.max(4f, median(heights) * 0.85f)};
                }
            }
            // Only adopt the line's geometry when the formula really sits on it.
            if (bestDist > 6f) lineRef = null;
        }
        emitFormulaTag(canvas, font, tagPtr, of.formula, of.pageFormulaIndex,
                pageNum, pageWIn, pageHIn, formulaAltText, lineRef);
    }

    /** Returns the index (exclusive) of the last label word.
     *  0 means no label token found; 1 means the first word is the label. */
    /**
     * Returns the PDF/UA ListNumbering attribute value for an L element based on
     * the content of its first LI paragraph (ISO 14289-2 §8.2.5.25).
     */
    private static String detectListNumbering(String content) {
        if (content == null || content.isEmpty()) return "Disc";
        char first = content.charAt(0);
        // Bullet sub-types
        if (CIRCLE_CHARS.indexOf(first) >= 0) return "Circle";
        if (SQUARE_CHARS.indexOf(first) >= 0) return "Square";
        if (BULLET_WORD.matcher(String.valueOf(first)).matches()) return "Disc";
        // Ordered sub-types — test from most specific to least
        if (LN_LOWER_ROMAN.matcher(content).find()) return "LowerRoman";
        if (LN_UPPER_ROMAN.matcher(content).find()) return "UpperRoman";
        if (LN_LOWER_ALPHA.matcher(content).find()) return "LowerAlpha";
        if (LN_UPPER_ALPHA.matcher(content).find()) return "UpperAlpha";
        if (LN_DECIMAL.matcher(content).find())     return "Decimal";
        return "Disc"; // fallback
    }

    private static int findLabelEnd(List<DocumentWord> words) {
        if (words.isEmpty()) return 0;
        String first = words.get(0).getContent();
        if (first == null) return 0;
        first = first.trim();
        if (BULLET_WORD.matcher(first).matches())  return 1;
        if (ORDERED_WORD.matcher(first).matches()) return 1;
        return 0;
    }

    // ── word → paragraph assignment ─────────────────────────────────────────

    /**
     * Returns a map from paragraph index → words contained in it.
     *
     * Assignment is done by character-span overlap (Azure's {@code DocumentSpan
     * {offset, length}} model), not by spatial containment.  Azure guarantees
     * that paragraph spans are non-overlapping and cover all words on the page,
     * so each word maps to exactly one paragraph.  This eliminates the
     * column-cross-bleed seen with the old smallest-area-bbox heuristic: when
     * two paragraphs in adjacent columns had overlapping axis-aligned bboxes,
     * words from one column could be misassigned to the other.  Spans don't
     * have that problem — they reflect Azure's own reading-order decision.
     *
     * {@code pageNum} / {@code pageWIn} / {@code pageHIn} are kept on the
     * signature for back-compat with existing callers but no longer used.
     */
    private static Map<Integer, List<DocumentWord>> assignWordsToParagraphs(
            List<DocumentWord> words,
            List<LayoutStructureClassifier.ClassifiedParagraph> classified,
            int pageNum, double pageWIn, double pageHIn) {

        // Flatten paragraph spans into three parallel arrays sorted by start offset.
        // A paragraph can have multiple spans (rare in practice), so the array
        // length is the sum of spans across all paragraphs.
        int spanCount = 0;
        for (LayoutStructureClassifier.ClassifiedParagraph cp : classified) {
            List<DocumentSpan> ss = cp.paragraph.getSpans();
            if (ss != null) spanCount += ss.size();
        }
        int[] starts   = new int[spanCount];
        int[] ends     = new int[spanCount];
        int[] paraIdxs = new int[spanCount];
        int k = 0;
        for (int i = 0; i < classified.size(); i++) {
            List<DocumentSpan> ss = classified.get(i).paragraph.getSpans();
            if (ss == null) continue;
            for (DocumentSpan s : ss) {
                starts[k]   = s.getOffset();
                ends[k]     = s.getOffset() + s.getLength();
                paraIdxs[k] = i;
                k++;
            }
        }
        // Sort the three arrays jointly by start offset using an index permutation.
        Integer[] perm = new Integer[spanCount];
        for (int i = 0; i < spanCount; i++) perm[i] = i;
        Arrays.sort(perm, Comparator.comparingInt(a -> starts[a]));
        int[] sortedStarts = new int[spanCount];
        int[] sortedEnds   = new int[spanCount];
        int[] sortedParaIdxs = new int[spanCount];
        for (int i = 0; i < spanCount; i++) {
            sortedStarts[i]   = starts[perm[i]];
            sortedEnds[i]     = ends[perm[i]];
            sortedParaIdxs[i] = paraIdxs[perm[i]];
        }

        Map<Integer, List<DocumentWord>> result = new HashMap<>();
        for (DocumentWord word : words) {
            DocumentSpan ws = word.getSpan();
            if (ws == null) continue;
            int wo = ws.getOffset();
            int we = wo + ws.getLength();

            // Binary search for the rightmost span whose start <= wo.
            int lo = 0, hi = spanCount;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (sortedStarts[mid] <= wo) lo = mid + 1;
                else                          hi = mid;
            }
            int candidate = lo - 1;
            if (candidate < 0) continue;
            // Word's span must fit entirely within the paragraph's span.
            if (we > sortedEnds[candidate]) continue;
            result.computeIfAbsent(sortedParaIdxs[candidate], x -> new ArrayList<>()).add(word);
        }
        return result;
    }

    // ── reading order ────────────────────────────────────────────────────────

    private static List<Integer> readingOrder(
            List<LayoutStructureClassifier.ClassifiedParagraph> classified,
            int pageNum, double pageWIn, double pageHIn) {

        // Sort by the first span's character offset.  Azure produces its
        // `content` string by walking the document in reading order and each
        // paragraph's spans point at consecutive ranges, so span-offset
        // ascending == Azure's reading order.  This handles multi-column
        // layouts correctly (where bbox top→left scrambles columns) and
        // avoids reordering relative to Azure's already-correct decision.
        // Falls back to bbox top→left only when a paragraph has no spans.
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < classified.size(); i++) indices.add(i);

        int[]     spanOffsets = new int[classified.size()];
        float[][] bboxes      = new float[classified.size()][];
        for (int i = 0; i < classified.size(); i++) {
            DocumentParagraph p = classified.get(i).paragraph;
            List<DocumentSpan> ss = p.getSpans();
            spanOffsets[i] = (ss != null && !ss.isEmpty())
                    ? ss.get(0).getOffset()
                    : Integer.MAX_VALUE;
            bboxes[i] = bboxFromBoundingRegions(p.getBoundingRegions(), pageNum, pageWIn, pageHIn);
        }

        indices.sort((a, b) -> {
            int ao = spanOffsets[a], bo = spanOffsets[b];
            if (ao != Integer.MAX_VALUE && bo != Integer.MAX_VALUE) {
                return Integer.compare(ao, bo);
            }
            float[] ab = bboxes[a], bb = bboxes[b];
            if (ab == null || bb == null) return 0;
            float aTop = ab[1] + ab[3], bTop = bb[1] + bb[3];
            if (Math.abs(aTop - bTop) > 3f) return Float.compare(bTop, aTop);
            return Float.compare(ab[0], bb[0]);
        });
        return indices;
    }

    // ── grouping helpers ─────────────────────────────────────────────────────

    private static Map<Integer, List<DocumentParagraph>> groupByFirstPage(List<DocumentParagraph> list) {
        Map<Integer, List<DocumentParagraph>> map = new HashMap<>();
        if (list == null) return map;
        for (DocumentParagraph p : list) {
            int pg = firstPage(p.getBoundingRegions());
            if (pg > 0) map.computeIfAbsent(pg, k -> new ArrayList<>()).add(p);
        }
        return map;
    }

    private static Map<Integer, List<DocumentTable>> groupTablesByPage(List<DocumentTable> list) {
        Map<Integer, List<DocumentTable>> map = new HashMap<>();
        if (list == null) return map;
        for (DocumentTable t : list) {
            int pg = firstPage(t.getBoundingRegions());
            if (pg > 0) map.computeIfAbsent(pg, k -> new ArrayList<>()).add(t);
        }
        return map;
    }

    /** Pairs a DocumentFigure with its index in {@code AnalyzeResult.figures[]}.
     *  The global index is the lookup key into the alt-text map written by
     *  {@code LayoutJsonAltTextService}. */
    private static final class IndexedFigure {
        final int globalIndex;
        final DocumentFigure figure;
        IndexedFigure(int globalIndex, DocumentFigure figure) {
            this.globalIndex = globalIndex;
            this.figure = figure;
        }
    }

    private static Map<Integer, List<IndexedFigure>> groupIndexedFiguresByPage(List<DocumentFigure> list) {
        Map<Integer, List<IndexedFigure>> map = new HashMap<>();
        if (list == null) return map;
        for (int i = 0; i < list.size(); i++) {
            DocumentFigure f = list.get(i);
            int pg = firstPage(f.getBoundingRegions());
            if (pg > 0) map.computeIfAbsent(pg, k -> new ArrayList<>()).add(new IndexedFigure(i, f));
        }
        return map;
    }

    /** Alt-text annotation written into a figure node by {@code LayoutJsonAltTextService}. */
    private static final class FigureAltText {
        final String shortAlt;
        final String extendedDescription;
        final String figureType;
        FigureAltText(String shortAlt, String extendedDescription, String figureType) {
            this.shortAlt = shortAlt;
            this.extendedDescription = extendedDescription;
            this.figureType = figureType;
        }
    }

    /**
     * Reads {@code analyzeResult.figures[].altText} (and related fields) written
     * by {@code LayoutJsonAltTextService}.  Returns a map keyed by 0-based figure
     * index — the same key used to look up figures during emission.
     */
    private static Map<Integer, FigureAltText> buildFigureAltTextMap(File jsonFile) {
        Map<Integer, FigureAltText> map = new HashMap<>();
        try {
            ObjectMapper om = new ObjectMapper();
            JsonNode root = om.readTree(jsonFile);
            JsonNode analyze = root.has("analyzeResult") ? root.get("analyzeResult") : root;
            JsonNode figures = analyze.path("figures");
            if (!figures.isArray()) return map;
            for (int i = 0; i < figures.size(); i++) {
                JsonNode f = figures.get(i);
                String shortAlt = f.path("altText").asText("");
                if (shortAlt.isBlank()) continue;
                String extended = f.path("extendedAltText").asText("");
                String type     = f.path("figureType").asText("");
                map.put(i, new FigureAltText(shortAlt, extended, type));
            }
        } catch (Exception e) {
            // Non-fatal: alt text is optional; proceed with caption fallback
        }
        return map;
    }

    private static int firstPage(List<BoundingRegion> regions) {
        if (regions == null || regions.isEmpty()) return -1;
        return regions.get(0).getPageNumber();
    }

    // ── bounding-box conversion ──────────────────────────────────────────────

    private static float[] bboxFromBoundingRegions(
            List<BoundingRegion> regions, int pageNum, double pageWIn, double pageHIn) {
        if (regions == null) return null;
        for (BoundingRegion region : regions) {
            if (region.getPageNumber() != pageNum) continue;
            return bboxFromPolygon(region.getPolygon(), pageWIn, pageHIn);
        }
        return null;
    }

    /** Returns [xPt, yPt, wPt, hPt] in PDF coords (bottom-left origin). */
    private static float[] bboxFromPolygon(Iterable<Double> polygon, double pageWIn, double pageHIn) {
        if (polygon == null) return null;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        int idx = 0; double px = 0;
        for (Double v : polygon) {
            if (v == null) { idx++; continue; }
            if (idx % 2 == 0) { px = v; }
            else {
                minX = Math.min(minX, px); maxX = Math.max(maxX, px);
                minY = Math.min(minY, v);  maxY = Math.max(maxY, v);
            }
            idx++;
        }
        if (minX == Double.MAX_VALUE) return null;
        float xPt = (float)(minX * PT_PER_IN);
        float yPt = (float)((pageHIn - maxY) * PT_PER_IN);
        float wPt = (float)((maxX - minX) * PT_PER_IN);
        float hPt = (float)((maxY - minY) * PT_PER_IN);
        return new float[]{xPt, yPt, wPt, hPt};
    }

    private static float[] wordBbox(DocumentWord word, double pageWIn, double pageHIn) {
        return bboxFromPolygon(word.getPolygon(), pageWIn, pageHIn);
    }

    // ── page dimension helpers ────────────────────────────────────────────────

    private static double pageWidthIn(DocumentPage p) {
        Double w = p.getWidth();
        return (w != null && w > 0) ? w : DEFAULT_W_IN;
    }

    private static double pageHeightIn(DocumentPage p) {
        Double h = p.getHeight();
        return (h != null && h > 0) ? h : DEFAULT_H_IN;
    }

    private static float pageWidthPt(DocumentPage p)  { return (float)(pageWidthIn(p)  * PT_PER_IN); }
    private static float pageHeightPt(DocumentPage p) { return (float)(pageHeightIn(p) * PT_PER_IN); }

    // ── source rendering ──────────────────────────────────────────────────────

    private static AnalyzeResult loadAnalyzeResult(File jsonFile) throws IOException {
        try (FileInputStream fis = new FileInputStream(jsonFile);
             JsonReader reader = JsonProviders.createReader(fis)) {
            return AnalyzeResult.fromJson(reader);
        }
    }

    /**
     * Reads the raw layout JSON to extract {@code altText} fields written by
     * {@link edu.rice.mea.icr.service.LayoutJsonMathpixMergeService} into formula nodes.
     * Returns a map keyed by {@code "pageNum:formulaIdx"} (1-based page, 0-based formula index).
     * This is separate from the Azure SDK parse which ignores unknown fields.
     */
    // Formula spoken text: {@link LayoutTextOverlay#buildFormulaSpokenTextMap}

    // ── text sanitization ─────────────────────────────────────────────────────

    /** Keeps only printable ASCII for embedded WinAnsi fonts. */
    private static String sanitize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            if (c >= 32 && c <= 126) sb.append(c);
            else if (c > 126)        sb.append('?');
        }
        return sb.toString();
    }

    /**
     * Sanitizes structure {@code /Alt} / {@code /ActualText} without stripping
     * Unicode.  WinAnsi {@link #sanitize} was mangling accented captions and
     * LLM alts into strings of {@code ?}.
     */
    private static String sanitizeAlt(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\p{Cntrl}&&[^\n\t]]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
