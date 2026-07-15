package edu.rice.mea.icr.pdfDoc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class PDFDocument {

        final PDFont font = PDType1Font.COURIER;

        private PDDocument document;

        public PDFDocument(){
            this.document = new PDDocument();
        }

        public PDFDocument(InputStream inputDocument) throws IOException {
            this.document = PDDocument.load(inputDocument);
        }

        public void addText(int pageIndex, List<TextLine> lines) throws IOException {
            PDPage page = document.getPage(pageIndex);

            float height = page.getMediaBox().getHeight();

            float width = page.getMediaBox().getWidth();

            PDPageContentStream contentStream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, false );
            contentStream.setRenderingMode(RenderingMode.NEITHER);

            for (TextLine cline : lines){
                try {
                    FontInfo fontInfo = OcrFontSizing.calculateFontSize(this.font, cline.text, (float) cline.width * width, (float) cline.height * height);

                    contentStream.beginText();
                    contentStream.setFont(this.font, fontInfo.fontSize);
                    contentStream.newLineAtOffset((float)cline.left*width, (float)(height-height*cline.top-fontInfo.textHeight));
                    // Trailing space ensures PDF text extraction inserts a word separator
                    contentStream.showText(cline.text + " ");
                    contentStream.endText();
                }catch (IllegalArgumentException ex){
                    System.out.println(ex);
                }
            }

            contentStream.close();
        }

        public void addPage(BufferedImage image, ImageType imageType, List<TextLine> lines) throws IOException {

            float width = image.getWidth();
            float height = image.getHeight();

            PDRectangle box = new PDRectangle(width, height);
            PDPage page = new PDPage(box);
            page.setMediaBox(box);
            this.document.addPage(page);

            PDImageXObject pdImage = null;

            if(imageType == ImageType.JPEG){
                pdImage = JPEGFactory.createFromImage(this.document, image);
            }
            else {
                pdImage = LosslessFactory.createFromImage(this.document, image);
            }

            PDPageContentStream contentStream = new PDPageContentStream(document, page);

            contentStream.drawImage(pdImage, 0, 0);

            contentStream.setRenderingMode(RenderingMode.NEITHER);
            if (lines != null) {
                for (TextLine cline : lines) {
                    try {
                        FontInfo fontInfo = OcrFontSizing.calculateFontSize(this.font, cline.text, (float) cline.width * width, (float) cline.height * height);
                        contentStream.beginText();
                        contentStream.setFont(this.font, fontInfo.fontSize);
                        contentStream.newLineAtOffset((float) cline.left * width, (float) (height - height * cline.top - fontInfo.textHeight));
                        // Trailing space ensures PDF text extraction inserts a word separator
                        contentStream.showText(cline.text + " ");
                        contentStream.endText();
                    } catch (IllegalArgumentException ex) {
                        System.out.println(ex);
                    }
                }
            }

            contentStream.close();
        }

    public void addTwoColumnPage(BufferedImage image, ImageType imageType, List<TextLine> lines) throws IOException {

        float width = image.getWidth();
        float height = image.getHeight();

        PDRectangle box = new PDRectangle(width, height);
        PDPage page = new PDPage(box);
        page.setMediaBox(box);
        this.document.addPage(page);

        PDImageXObject pdImage = null;

        if(imageType == ImageType.JPEG){
            pdImage = JPEGFactory.createFromImage(this.document, image);
        }
        else {
            pdImage = LosslessFactory.createFromImage(this.document, image);
        }

        PDPageContentStream contentStream = new PDPageContentStream(document, page);

        contentStream.drawImage(pdImage, 0, 0);

        contentStream.setRenderingMode(RenderingMode.NEITHER);

        //int count = 1;
        List<TextLine> rightLines = new ArrayList<TextLine>();

        if (lines != null) {
            for (TextLine cline : lines) {
                // process left lines first, and save the rightLines later
                if (cline.left < 0.5) {
                    try {
                        FontInfo fontInfo = OcrFontSizing.calculateFontSize(this.font, cline.text, (float) cline.width * width, (float) cline.height * height);
                        contentStream.beginText();
                        contentStream.setFont(this.font, fontInfo.fontSize);
                        contentStream.newLineAtOffset((float) cline.left * width, (float) (height - height * cline.top - fontInfo.textHeight));
                        contentStream.showText(cline.text + " ");
                        contentStream.endText();
                    } catch (IllegalArgumentException ex) {
                        System.out.println(ex);
                    }
                } else {
                    // save right lines later
                    rightLines.add(cline);
                }

            }

            if (rightLines != null) {
                for (TextLine cline : rightLines) {

                    try {
                        FontInfo fontInfo = OcrFontSizing.calculateFontSize(this.font, cline.text, (float) cline.width * width, (float) cline.height * height);
                        contentStream.beginText();
                        contentStream.setFont(this.font, fontInfo.fontSize);
                        contentStream.newLineAtOffset((float) cline.left * width, (float) (height - height * cline.top - fontInfo.textHeight));
                        contentStream.showText(cline.text + " ");
                        contentStream.endText();
                    } catch (IllegalArgumentException ex) {
                        System.out.println(ex);
                    }
                }
            }
        }
        contentStream.close();
    }

        public void save(String path) throws IOException {
            this.document.save(new File(path));
        }

        public void save(OutputStream os) throws IOException {
            this.document.save(os);
        }

        public void close() throws IOException {
            this.document.close();
        }
    }

