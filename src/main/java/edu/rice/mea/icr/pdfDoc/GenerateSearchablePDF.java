package edu.rice.mea.icr.pdfDoc;

import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.ai.documentintelligence.models.DocumentPage;
import com.azure.json.JsonProviders;
import com.azure.json.JsonReader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Generates searchable PDF from Azure Document Intelligence layout JSON.
 * Uses {@link TextLine}, {@link WordInfo}, and {@link FontInfo} (via {@link PDFDocument})
 * to build the output. For PDF inputs: strips the existing text layer if possible
 * (via {@link PdfTextLayerStripper}), otherwise uses the original; each page is rendered
 * to an image and combined with overlay text. For image inputs: builds a PDF from the
 * image and overlay text.
 * <p>
 * Layout JSON is supplied by the caller (e.g. from {@link edu.rice.mea.icr.service.DocLayoutService#getOrCreateLayoutJsonForFile}).
 * Word overlay font size in the output PDF uses {@link OcrFontSizing} (Courier), mirrored in the
 * frontend layout viewer via {@code frontend/src/utils/ocrFontSizing.js}.
 */
public final class GenerateSearchablePDF {

    /** DPI used when rendering PDF pages to images. Match {@link PdfTextLayerStripper} for consistency. */
    private static final float RENDER_DPI = 150f;

    private GenerateSearchablePDF() {}

    /**
     * Generates a searchable PDF from a source file and an existing layout JSON file.
     *
     * @param sourceFile     Original PDF or image file
     * @param layoutJsonFile Layout JSON file (e.g. filename.json from layoutJson/)
     * @param outputFile     Output PDF path
     * @return true if successful
     */
    public static boolean generate(File sourceFile, File layoutJsonFile, File outputFile) throws IOException {
        if (sourceFile == null || !sourceFile.exists() || layoutJsonFile == null || !layoutJsonFile.exists()) {
            return false;
        }

        AnalyzeResult analyzeResult;
        try (FileInputStream fis = new FileInputStream(layoutJsonFile);
             JsonReader jsonReader = JsonProviders.createReader(fis)) {
            analyzeResult = AnalyzeResult.fromJson(jsonReader);
        }
        if (analyzeResult == null || analyzeResult.getPages() == null || analyzeResult.getPages().isEmpty()) {
            return false;
        }

        String name = sourceFile.getName().toLowerCase();
        boolean isPdf = name.endsWith(".pdf");

        List<List<TextLine>> pagesTextLines = documentPagesToTextLines(analyzeResult, layoutJsonFile);

        if (isPdf) {
            return generateFromPdfSource(sourceFile, pagesTextLines, outputFile);
        } else {
            return generateFromImageSource(sourceFile, pagesTextLines, outputFile);
        }
    }

    /**
     * Converts Azure AnalyzeResult pages into per-page lists of {@link TextLine}
     * in layout {@code content} reading order (span offset), with formulas interleaved.
     */
    private static List<List<TextLine>> documentPagesToTextLines(
            AnalyzeResult analyzeResult, File layoutJsonFile) {
        List<List<TextLine>> out = new ArrayList<>();
        List<DocumentPage> pages = analyzeResult.getPages();
        if (pages == null) return out;

        Map<String, String> formulaSpokenByKey = LayoutTextOverlay.buildFormulaSpokenTextMap(layoutJsonFile);

        for (DocumentPage docPage : pages) {
            out.add(LayoutTextOverlay.pageToTextLinesInReadingOrder(docPage, formulaSpokenByKey));
        }
        return out;
    }

    private static boolean generateFromPdfSource(File sourceFile, List<List<TextLine>> pagesTextLines, File outputFile) throws IOException {
        byte[] rawBytes = Files.readAllBytes(sourceFile.toPath());
        byte[] strippedBytes = PdfTextLayerStripper.stripTextLayer(rawBytes);
        byte[] bytesToUse = (strippedBytes != null) ? strippedBytes : rawBytes;

        PDDocument sourceDoc = null;
        try {
            sourceDoc = PDDocument.load(bytesToUse);
            int numPages = sourceDoc.getNumberOfPages();
            if (numPages == 0) return false;

            PDFRenderer renderer = new PDFRenderer(sourceDoc);
            PDFDocument pdfDoc = new PDFDocument();

            try {
                for (int i = 0; i < numPages; i++) {
                    BufferedImage pageImage = renderer.renderImageWithDPI(i, RENDER_DPI);
                    List<TextLine> lines = i < pagesTextLines.size() ? pagesTextLines.get(i) : new ArrayList<>();
                    pdfDoc.addPage(pageImage, ImageType.PNG, lines);
                }
                pdfDoc.save(outputFile.getAbsolutePath());
                return true;
            } finally {
                pdfDoc.close();
            }
        } finally {
            if (sourceDoc != null) {
                sourceDoc.close();
            }
        }
    }

    private static boolean generateFromImageSource(File sourceFile, List<List<TextLine>> pagesTextLines, File outputFile) throws IOException {
        BufferedImage image = ImageIO.read(sourceFile);
        if (image == null) return false;

        ImageType imageType = imageTypeFromFileName(sourceFile.getName());
        List<TextLine> lines = pagesTextLines.isEmpty() ? new ArrayList<>() : pagesTextLines.get(0);

        PDFDocument pdfDoc = new PDFDocument();
        try {
            pdfDoc.addPage(image, imageType, lines);
            pdfDoc.save(outputFile.getAbsolutePath());
            return true;
        } finally {
            pdfDoc.close();
        }
    }

    private static ImageType imageTypeFromFileName(String fileName) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return ImageType.JPEG;
        if (lower.endsWith(".tif") || lower.endsWith(".tiff")) return ImageType.TIF;
        if (lower.endsWith(".bmp")) return ImageType.BMP;
        return ImageType.PNG;
    }
}
