package edu.rice.mea.icr.service;

import com.azure.ai.documentintelligence.DocumentIntelligenceClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceClientBuilder;
import com.azure.ai.documentintelligence.models.AnalyzeDocumentOptions;
import com.azure.ai.documentintelligence.models.AnalyzeOperationDetails;
import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.core.credential.AzureKeyCredential;
import com.azure.core.util.BinaryData;
import com.azure.core.util.polling.SyncPoller;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.apache.pdfbox.multipdf.Splitter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Analyzes large scanned PDFs in fixed-size page chunks and merges the
 * resulting Azure Document Intelligence JSONs into a single layout JSON
 * indistinguishable from one returned by a whole-file analyze call.
 *
 * Motivation: a single Azure analyze call on a 600+-page scanned PDF was
 * timing out at the Netty HTTP layer (the call body alone is 20 MB+, and
 * Azure holds the connection while it validates / queues the job).  By
 * splitting locally we keep each Azure call below a few hundred MB / a few
 * dozen pages, and we can parallelize or retry per-chunk without losing
 * earlier work.
 *
 * Merge logic:
 *   - {@code content} is concatenated; every {@code spans[].offset} in the
 *     chunk is shifted by the cumulative text-offset before that chunk.
 *   - Every {@code boundingRegions[].pageNumber} is shifted by the cumulative
 *     page-offset before the chunk.
 *   - Every JSON-Pointer in {@code elements} arrays (e.g. {@code /paragraphs/13}
 *     in a figure's {@code elements}) is shifted by the cumulative count of
 *     that collection.
 *   - {@code figures[].id} is renumbered from {@code "P.N"} → {@code "(P+pageOffset).N"}
 *     so the page prefix stays consistent with the merged pageNumber.
 */
@Service
public class LayoutJsonChunkedAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(LayoutJsonChunkedAnalyzer.class);

    /** Default chunk size in pages.  100 keeps each chunk's Azure call well
     *  under the SDK's per-request timeouts even on slow uplinks. */
    public static final int DEFAULT_PAGES_PER_CHUNK = 100;

    /** PDFs at or above this page count are auto-routed through the chunked path.
     *  Below this threshold the cost of splitting outweighs the timeout risk. */
    public static final int AUTO_CHUNK_THRESHOLD_PAGES = 150;

    /** PDFs at or above this size (bytes) are chunked even when page count is low
     *  (e.g. high-resolution scans). */
    public static final long AUTO_CHUNK_THRESHOLD_BYTES = 25L * 1024 * 1024;

    private static final String LAYOUT_MODEL_ID = "prebuilt-layout";

    private final DocIntelligenceProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public LayoutJsonChunkedAnalyzer(DocIntelligenceProperties properties) {
        this.properties = Objects.requireNonNull(properties);
    }

    /** Convenience: page count of a PDF without keeping it open. */
    public static int countPages(File pdfFile) throws IOException {
        try (PDDocument doc = PDDocument.load(pdfFile)) {
            return doc.getNumberOfPages();
        }
    }

    /** True when the PDF should be split before sending to Azure (by page count or file size). */
    public static boolean shouldUseChunkedPath(File pdf, int pageCount) {
        if (pageCount >= AUTO_CHUNK_THRESHOLD_PAGES) return true;
        return pdf != null && pdf.isFile() && pdf.length() >= AUTO_CHUNK_THRESHOLD_BYTES;
    }

    /** Pages per chunk sized to keep each upload under {@link #AUTO_CHUNK_THRESHOLD_BYTES}. */
    public static int pagesPerChunkFor(File pdf, int pageCount) {
        if (pageCount <= 0) return DEFAULT_PAGES_PER_CHUNK;
        if (pdf == null || !pdf.isFile()) return DEFAULT_PAGES_PER_CHUNK;
        long avgBytesPerPage = Math.max(1L, pdf.length() / pageCount);
        int bySize = (int) Math.max(1L, AUTO_CHUNK_THRESHOLD_BYTES / avgBytesPerPage);
        return Math.min(DEFAULT_PAGES_PER_CHUNK, bySize);
    }

    /**
     * Analyzes a large PDF by splitting into chunks of {@code pagesPerChunk},
     * sending each chunk to Azure Document Intelligence layout, and merging
     * the results into {@code outputFile}.
     *
     * Work files (chunk PDFs and per-chunk JSONs) are written under a temp
     * sub-directory next to {@code outputFile} so they can be inspected for
     * debugging.  They are not deleted automatically.
     */
    public File analyzeAndMerge(File sourcePdf, File outputFile, int pagesPerChunk) throws IOException {
        return analyzeAndMerge(sourcePdf, outputFile, pagesPerChunk, false);
    }

    public File analyzeAndMerge(File sourcePdf, File outputFile, int pagesPerChunk, boolean enableFormulas) throws IOException {
        Objects.requireNonNull(sourcePdf, "sourcePdf");
        Objects.requireNonNull(outputFile, "outputFile");
        if (pagesPerChunk < 1) pagesPerChunk = DEFAULT_PAGES_PER_CHUNK;

        File workDir = new File(outputFile.getParentFile(),
                stripExt(outputFile.getName()) + ".chunks");
        Files.createDirectories(workDir.toPath());

        long t0 = System.currentTimeMillis();
        List<File> chunks = splitPdf(sourcePdf, pagesPerChunk, workDir.toPath());
        log.info("ChunkedAnalyze: split {} into {} chunk(s) of {} pages ({}ms)",
                sourcePdf.getName(), chunks.size(), pagesPerChunk,
                System.currentTimeMillis() - t0);

        DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                .credential(new AzureKeyCredential(properties.getKey()))
                .endpoint(properties.getEndpoint())
                .httpClient(AzureClients.longTimeoutHttpClient())
                .buildClient();

        List<JsonNode> chunkRoots = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            File chunkPdf = chunks.get(i);
            long ct0 = System.currentTimeMillis();
            log.info("ChunkedAnalyze: submitting chunk {}/{} ({} bytes) to Azure",
                    i + 1, chunks.size(), chunkPdf.length());
            try {
                AnalyzeResult result = analyzeOneChunk(client, chunkPdf, enableFormulas);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                result.toJson(baos);
                byte[] jsonBytes = baos.toByteArray();
                // Persist raw chunk JSON next to the chunk PDF for debugging / re-merge
                Files.write(new File(workDir, stripExt(chunkPdf.getName()) + ".json").toPath(),
                        jsonBytes);
                chunkRoots.add(objectMapper.readTree(jsonBytes));
                log.info("ChunkedAnalyze: chunk {}/{} ok in {}ms",
                        i + 1, chunks.size(), System.currentTimeMillis() - ct0);
            } catch (Exception e) {
                log.warn("ChunkedAnalyze: chunk {} failed ({}); skipping that range",
                        i + 1, e.getMessage(), e);
            }
        }

        if (chunkRoots.isEmpty()) {
            throw new IOException("All chunks failed to analyze for " + sourcePdf.getName());
        }

        ObjectNode merged = mergeChunks(chunkRoots, pagesPerChunk);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(outputFile, merged);
        log.info("ChunkedAnalyze: wrote merged layout JSON to {} ({} chunks, total {}ms)",
                outputFile.getAbsolutePath(), chunkRoots.size(),
                System.currentTimeMillis() - t0);
        return outputFile;
    }

    /** Splits {@code pdf} into pages-per-chunk-sized child PDFs in {@code workDir}. */
    private List<File> splitPdf(File pdf, int pagesPerChunk, Path workDir) throws IOException {
        List<File> out = new ArrayList<>();
        try (PDDocument doc = PDDocument.load(pdf)) {
            Splitter splitter = new Splitter();
            splitter.setSplitAtPage(pagesPerChunk);
            List<PDDocument> parts = splitter.split(doc);
            try {
                for (int i = 0; i < parts.size(); i++) {
                    File chunkFile = workDir.resolve(
                            String.format("chunk_%03d.pdf", i + 1)).toFile();
                    parts.get(i).save(chunkFile);
                    out.add(chunkFile);
                }
            } finally {
                for (PDDocument part : parts) try { part.close(); } catch (Exception ignored) {}
            }
        }
        return out;
    }

    /** Runs the Azure layout pipeline against a single chunk PDF. */
    private AnalyzeResult analyzeOneChunk(DocumentIntelligenceClient client, File chunkPdf, boolean enableFormulas) {
        BinaryData body = BinaryData.fromFile(chunkPdf.toPath(), (int) chunkPdf.length());
        AnalyzeDocumentOptions opts = new AnalyzeDocumentOptions(body);
        DocLayoutService.applyLayoutFeatures(opts, enableFormulas);
        SyncPoller<AnalyzeOperationDetails, AnalyzeResult> poller =
                client.beginAnalyzeDocument(LAYOUT_MODEL_ID, opts);
        return poller.getFinalResult();
    }

    // ── merge ───────────────────────────────────────────────────────────────

    /**
     * Combines per-chunk JSONs into one document-level JSON with offsets and
     * cross-references rewritten so it can be consumed by the rest of the
     * pipeline as if it had come from a single analyze call.
     */
    ObjectNode mergeChunks(List<JsonNode> chunkRoots, int pagesPerChunk) {
        ObjectNode merged = objectMapper.createObjectNode();
        // Carry forward top-level metadata from the first chunk
        JsonNode first = chunkRoots.get(0);
        for (String key : new String[]{ "apiVersion", "modelId", "stringIndexType" }) {
            if (first.has(key)) merged.set(key, first.get(key).deepCopy());
        }
        StringBuilder content = new StringBuilder();
        ArrayNode pages       = merged.putArray("pages");
        ArrayNode paragraphs  = merged.putArray("paragraphs");
        ArrayNode tables      = merged.putArray("tables");
        ArrayNode figures     = merged.putArray("figures");
        ArrayNode sections    = merged.putArray("sections");
        ArrayNode styles      = merged.putArray("styles");

        int pageOffset = 0;
        int textOffset = 0;
        int paragraphOffset = 0;
        int figureOffset = 0;
        int tableOffset = 0;
        int sectionOffset = 0;

        for (int chunkIdx = 0; chunkIdx < chunkRoots.size(); chunkIdx++) {
            JsonNode chunk = chunkRoots.get(chunkIdx);
            String chunkContent = chunk.path("content").asText("");

            Offsets offsets = new Offsets(pageOffset, textOffset,
                    paragraphOffset, figureOffset, tableOffset, sectionOffset);

            // Deep-copy then walk-and-shift so the original chunk JSON stays clean
            // (useful when this code is run multiple times on the same chunk set).
            ObjectNode chunkCopy = chunk.deepCopy();
            shift(chunkCopy, offsets);
            renumberFigureIds(chunkCopy, pageOffset);

            content.append(chunkContent);

            appendArray(chunkCopy, "pages",      pages);
            appendArray(chunkCopy, "paragraphs", paragraphs);
            appendArray(chunkCopy, "tables",     tables);
            appendArray(chunkCopy, "figures",    figures);
            appendArray(chunkCopy, "sections",   sections);
            appendArray(chunkCopy, "styles",     styles);

            // Advance running offsets for the NEXT chunk
            int chunkPageCount = chunk.path("pages").isArray() ? chunk.path("pages").size() : pagesPerChunk;
            pageOffset      += chunkPageCount;
            textOffset      += chunkContent.length();
            paragraphOffset += sizeOf(chunk, "paragraphs");
            figureOffset    += sizeOf(chunk, "figures");
            tableOffset     += sizeOf(chunk, "tables");
            sectionOffset   += sizeOf(chunk, "sections");
        }

        merged.put("content", content.toString());
        return merged;
    }

    private static void appendArray(JsonNode chunkCopy, String key, ArrayNode dest) {
        JsonNode src = chunkCopy.get(key);
        if (src == null || !src.isArray()) return;
        for (JsonNode n : src) dest.add(n);
    }

    private static int sizeOf(JsonNode root, String key) {
        JsonNode n = root.get(key);
        return (n != null && n.isArray()) ? n.size() : 0;
    }

    /** Holder for the cumulative offsets that a single chunk needs. */
    private static final class Offsets {
        final int page, text, paragraph, figure, table, section;
        Offsets(int p, int t, int pp, int f, int tb, int sc) {
            page = p; text = t; paragraph = pp; figure = f; table = tb; section = sc;
        }
    }

    /**
     * Recursively rewrites {@code spans[].offset}, {@code boundingRegions[].pageNumber},
     * and JSON-Pointer elements inside the chunk JSON by the cumulative offsets.
     */
    private void shift(JsonNode node, Offsets offsets) {
        if (node.isObject()) {
            ObjectNode obj = (ObjectNode) node;

            // A DocumentSpan always has both offset(int) and length(int) and nothing else
            // shifty.  Adjust offset in-place.
            JsonNode off = obj.get("offset");
            JsonNode len = obj.get("length");
            if (off != null && len != null && off.isInt() && len.isInt()) {
                obj.set("offset", new IntNode(off.asInt() + offsets.text));
            }

            // pageNumber appears only inside boundingRegions[] (and pages[] itself).
            JsonNode pn = obj.get("pageNumber");
            if (pn != null && pn.isInt()) {
                obj.set("pageNumber", new IntNode(pn.asInt() + offsets.page));
            }

            // JSON-Pointer references like "/paragraphs/13"
            JsonNode elements = obj.get("elements");
            if (elements != null && elements.isArray()) {
                ArrayNode arr = (ArrayNode) elements;
                for (int i = 0; i < arr.size(); i++) {
                    JsonNode n = arr.get(i);
                    if (n.isTextual()) {
                        String shifted = shiftJsonPointer(n.asText(), offsets);
                        if (shifted != null) arr.set(i, new TextNode(shifted));
                    }
                }
            }

            // Recurse into all fields
            obj.fields().forEachRemaining(e -> shift(e.getValue(), offsets));
        } else if (node.isArray()) {
            for (JsonNode child : node) shift(child, offsets);
        }
    }

    /** Returns the rewritten pointer, or null if {@code ref} is not one we know how to shift. */
    private static String shiftJsonPointer(String ref, Offsets offsets) {
        int delta;
        String prefix;
        if (ref.startsWith("/paragraphs/"))      { prefix = "/paragraphs/"; delta = offsets.paragraph; }
        else if (ref.startsWith("/figures/"))    { prefix = "/figures/";    delta = offsets.figure;    }
        else if (ref.startsWith("/tables/"))     { prefix = "/tables/";     delta = offsets.table;     }
        else if (ref.startsWith("/sections/"))   { prefix = "/sections/";   delta = offsets.section;   }
        else return null;
        try {
            int idx = Integer.parseInt(ref.substring(prefix.length()));
            return prefix + (idx + delta);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Renumbers {@code figures[].id} from {@code "P.N"} → {@code "(P+pageOffset).N"}. */
    private static void renumberFigureIds(ObjectNode chunkCopy, int pageOffset) {
        JsonNode figs = chunkCopy.get("figures");
        if (figs == null || !figs.isArray()) return;
        for (JsonNode fig : figs) {
            if (!(fig instanceof ObjectNode)) continue;
            JsonNode idNode = fig.get("id");
            if (idNode == null || !idNode.isTextual()) continue;
            String id = idNode.asText();
            int dot = id.indexOf('.');
            if (dot <= 0) continue;
            try {
                int page = Integer.parseInt(id.substring(0, dot));
                String tail = id.substring(dot);
                ((ObjectNode) fig).put("id", (page + pageOffset) + tail);
            } catch (NumberFormatException ignored) { /* leave id untouched */ }
        }
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
