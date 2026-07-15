package edu.rice.mea.icr.pdfDoc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;

/**
 * Renders pages of a PDF and crops figure regions as PNG byte arrays, ready
 * to embed as {@code data:image/png;base64,...} URLs in an OpenAI vision request.
 *
 * Coordinates come from Azure layout JSON in inches; we render at a fixed DPI
 * and convert.
 *
 * For batch use (e.g. one figure-cropping pass over a full document), open a
 * {@link Session} via {@link #open(File)} so the PDF is parsed once and each
 * page is rendered at most once.  The static {@link #cropFigurePng(File, int, double[])}
 * convenience method is for one-off calls and re-opens the PDF every time —
 * fine for tests, wasteful in a loop.
 */
public final class FigureCropExtractor {

    private static final float RENDER_DPI = 200f;
    /** Cap full-page raster size (~48 MB ARGB) to avoid heap exhaustion on large scans. */
    private static final long MAX_PAGE_PIXELS = 12_000_000L;
    /** Cap figure crop sent to vision API (~16 MB ARGB). */
    private static final long MAX_CROP_PIXELS = 4_000_000L;
    /** Padding added to each side so the crop doesn't clip captions or axis labels. */
    private static final double PAD_IN = 0.05;

    private FigureCropExtractor() {}

    /** One-shot crop; for batch use, prefer {@link #open(File)}. */
    public static byte[] cropFigurePng(File sourcePdf, int pageNumber, double[] bboxIn) throws IOException {
        try (Session s = open(sourcePdf)) {
            return s == null ? null : s.cropFigurePng(pageNumber, bboxIn);
        }
    }

    public static Session open(File sourcePdf) throws IOException {
        if (sourcePdf == null || !sourcePdf.isFile()) return null;
        return new Session(sourcePdf);
    }

    /**
     * Holds an open PDDocument and caches at most one rendered page at a time.
     */
    public static final class Session implements Closeable {
        private final PDDocument doc;
        private final PDFRenderer renderer;
        private final int pageCount;
        private int cachedPageIdx = -1;
        private BufferedImage cachedPage;
        private float cachedPageDpi = RENDER_DPI;

        Session(File sourcePdf) throws IOException {
            this.doc = PDDocument.load(sourcePdf);
            this.renderer = new PDFRenderer(doc);
            this.pageCount = doc.getNumberOfPages();
        }

        public byte[] cropFigurePng(int pageNumber, double[] bboxIn) throws IOException {
            if (bboxIn == null || bboxIn.length < 4) return null;
            int pageIdx = pageNumber - 1;
            if (pageIdx < 0 || pageIdx >= pageCount) return null;

            if (cachedPageIdx != pageIdx) {
                evictCachedPage();
                float dpi = computeRenderDpi(doc.getPage(pageIdx), RENDER_DPI);
                cachedPage = renderer.renderImageWithDPI(pageIdx, dpi);
                cachedPageDpi = dpi;
                cachedPageIdx = pageIdx;
            }

            BufferedImage page = cachedPage;
            double scale = cachedPageDpi;
            int x  = (int) Math.max(0, Math.floor((bboxIn[0] - PAD_IN) * scale));
            int y  = (int) Math.max(0, Math.floor((bboxIn[1] - PAD_IN) * scale));
            int x2 = (int) Math.min(page.getWidth(),  Math.ceil((bboxIn[2] + PAD_IN) * scale));
            int y2 = (int) Math.min(page.getHeight(), Math.ceil((bboxIn[3] + PAD_IN) * scale));
            int w = Math.max(1, x2 - x);
            int h = Math.max(1, y2 - y);

            BufferedImage crop = page.getSubimage(x, y, w, h);
            BufferedImage toEncode = downscaleIfNeeded(crop, MAX_CROP_PIXELS);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(toEncode, "PNG", baos);
            if (toEncode != crop) {
                toEncode.flush();
            }
            return baos.toByteArray();
        }

        private void evictCachedPage() {
            if (cachedPage != null) {
                cachedPage.flush();
                cachedPage = null;
            }
            cachedPageIdx = -1;
            cachedPageDpi = RENDER_DPI;
        }

        @Override
        public void close() throws IOException {
            evictCachedPage();
            doc.close();
        }
    }

    /** DPI so the full page stays within {@link #MAX_PAGE_PIXELS}. */
    static float computeRenderDpi(PDPage page, float preferredDpi) {
        PDRectangle box = page.getMediaBox();
        float widthIn = Math.max(0.1f, box.getWidth() / 72f);
        float heightIn = Math.max(0.1f, box.getHeight() / 72f);
        float dpiForCap = (float) Math.sqrt((double) MAX_PAGE_PIXELS / (widthIn * heightIn));
        return Math.min(preferredDpi, dpiForCap);
    }

    static BufferedImage downscaleIfNeeded(BufferedImage image, long maxPixels) {
        long pixels = (long) image.getWidth() * image.getHeight();
        if (pixels <= maxPixels) return image;
        double scale = Math.sqrt((double) maxPixels / pixels);
        int w = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(image.getHeight() * scale));
        BufferedImage scaled = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, w, h, null);
        g.dispose();
        return scaled;
    }
}
