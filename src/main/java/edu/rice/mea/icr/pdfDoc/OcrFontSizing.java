package edu.rice.mea.icr.pdfDoc;

import org.apache.pdfbox.pdmodel.font.PDFont;

import java.io.IOException;

/**
 * Font size for OCR text in a bounding box — used by {@link PDFDocument} when generating
 * searchable PDFs. Mirrors the algorithm in {@code frontend/src/utils/ocrFontSizing.js} so
 * on-screen layout visualization matches the PDF text layer.
 */
public final class OcrFontSizing {

    private OcrFontSizing() {}

    /**
     * Fits {@link PDFont} text to the bounding box width (same logic as legacy {@link PDFDocument}
     * {@code calculateFontSize}). Starts at 17pt and adjusts until string width matches {@code bbWidth}.
     *
     * @param font    PDF font (searchable PDF uses {@link org.apache.pdfbox.pdmodel.font.PDType1Font#COURIER})
     * @param text    word text
     * @param bbWidth bounding box width in page units (e.g. pixels on rendered page image)
     * @param bbHeight bounding box height (reserved for future height constraints; currently unused)
     */
    public static FontInfo calculateFontSize(PDFont font, String text, float bbWidth, float bbHeight) throws IOException {
        if (text == null || text.isEmpty()) {
            FontInfo fi = new FontInfo();
            fi.fontSize = 1;
            fi.textWidth = 0;
            fi.textHeight = 0;
            return fi;
        }

        int fontSize = 17;
        float textWidth = font.getStringWidth(text) / 1000 * fontSize;
        float textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;

        if (textWidth > bbWidth) {
            while (textWidth > bbWidth && fontSize > 1) {
                fontSize -= 1;
                textWidth = font.getStringWidth(text) / 1000 * fontSize;
                textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;
            }
        } else if (textWidth < bbWidth) {
            while (textWidth < bbWidth && fontSize < 500) {
                fontSize += 1;
                textWidth = font.getStringWidth(text) / 1000 * fontSize;
                textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;
            }
        }

        FontInfo fi = new FontInfo();
        fi.fontSize = fontSize;
        fi.textHeight = textHeight;
        fi.textWidth = textWidth;
        return fi;
    }
}
