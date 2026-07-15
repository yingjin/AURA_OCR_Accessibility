package edu.rice.mea.icr.pdfDoc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Strips the existing text layer from a PDF by rasterizing each page to an image
 * and building a new PDF that contains only those images. The result has no text layer,
 * so when Azure Document Intelligence adds its OCR layer, there is no duplicate text.
 * <p>
 * Use for PDF inputs only; non-PDF files (images) should be sent to Azure as-is.
 */
public final class PdfTextLayerStripper {

    private static final Logger logger = LoggerFactory.getLogger(PdfTextLayerStripper.class);

    /** DPI used when rasterizing pages. Higher = better quality and larger output. */
    private static final float RENDER_DPI = 150f;

    private PdfTextLayerStripper() {}

    /**
     * Produces a new PDF with the same visual content but no text layer.
     * Each page is rendered to an image and written as a single image per page.
     *
     * @param pdfBytes original PDF bytes (may contain a text layer)
     * @return bytes of a new PDF with only rasterized pages (no text layer), or null if input is invalid/empty
     */
    public static byte[] stripTextLayer(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            return null;
        }
        PDDocument sourceDoc = null;
        PDDocument outDoc = null;
        try {
            sourceDoc = PDDocument.load(pdfBytes);
            int numPages = sourceDoc.getNumberOfPages();
            if (numPages == 0) {
                logger.warn("PDF has no pages, returning null");
                return null;
            }
            PDFRenderer renderer = new PDFRenderer(sourceDoc);
            outDoc = new PDDocument();
            for (int i = 0; i < numPages; i++) {
                PDPage sourcePage = sourceDoc.getPage(i);
                PDRectangle mediaBox = sourcePage.getMediaBox();
                BufferedImage image = renderer.renderImageWithDPI(i, RENDER_DPI);
                PDImageXObject pdImage = LosslessFactory.createFromImage(outDoc, image);
                PDPage newPage = new PDPage(mediaBox);
                outDoc.addPage(newPage);
                try (PDPageContentStream cs = new PDPageContentStream(outDoc, newPage)) {
                    cs.drawImage(pdImage, 0, 0, mediaBox.getWidth(), mediaBox.getHeight());
                }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            outDoc.save(baos);
            return baos.toByteArray();
        } catch (IOException e) {
            logger.warn("Failed to strip PDF text layer: {}", e.getMessage());
            return null;
        } finally {
            if (sourceDoc != null) {
                try {
                    sourceDoc.close();
                } catch (IOException e) {
                    logger.debug("Error closing source PDDocument: {}", e.getMessage());
                }
            }
            if (outDoc != null) {
                try {
                    outDoc.close();
                } catch (IOException e) {
                    logger.debug("Error closing output PDDocument: {}", e.getMessage());
                }
            }
        }
    }
}
