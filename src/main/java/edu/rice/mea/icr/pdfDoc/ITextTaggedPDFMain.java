package edu.rice.mea.icr.pdfDoc;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.rice.mea.icr.service.DocIntelligenceProperties;
import edu.rice.mea.icr.service.LayoutJsonAltTextService;
import edu.rice.mea.icr.service.OpenAiAltTextService;

import java.io.File;
import java.util.Properties;

public class ITextTaggedPDFMain {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("Usage: ITextTaggedPDFMain <sourcePdf> <layoutJson> <outputPdf>");
            System.exit(2);
        }
        File source = new File(args[0]);
        File layout = new File(args[1]);
        File output = new File(args[2]);

        System.out.println("Source : " + source.getAbsolutePath());
        System.out.println("Layout : " + layout.getAbsolutePath());
        System.out.println("Output : " + output.getAbsolutePath());

        File reportDir = output.getParentFile() != null ? output.getParentFile() : new File(".");

        // Pre-tagging accessibility report on the untagged source PDF
        System.out.println("\n--- veraPDF: pre-tagging report ---");
        VeraPDFReporter.generateReport(source, reportDir, "before-tagging");

        // Pre-tagging alt-text generation (best-effort; needs doci.openai.api_key
        // in application.properties on the classpath).
        try {
            DocIntelligenceProperties props = loadDocIntelligenceProperties();
            OpenAiAltTextService openAi = new OpenAiAltTextService(props, new ObjectMapper());
            if (openAi.isConfigured()) {
                System.out.println("\n--- OpenAI: generating figure alt text ---");
                LayoutJsonAltTextService altSvc = new LayoutJsonAltTextService(openAi);
                File layoutDir = layout.getParentFile() != null ? layout.getParentFile() : new File(".");
                LayoutJsonAltTextService.AltTextReport rep =
                        altSvc.enhanceLayoutJsonWithAltTextIfPossible(source, layout, layoutDir);
                System.out.printf("Alt text: total=%d generated=%d skippedExisting=%d failed=%d%n",
                        rep.totalFigures, rep.generatedFigures, rep.skippedExisting, rep.failedFigures);
            } else {
                System.out.println("OpenAI key not configured; skipping alt-text generation.");
            }
        } catch (Exception altEx) {
            System.err.println("Alt-text generation skipped: " + altEx.getMessage());
        }

        boolean ok = ITextTaggedPDF.generate(source, layout, output);
        if (!ok) {
            System.err.println("Tagging failed — check that source and layout JSON exist.");
            System.exit(1);
        }
        System.out.println("Done. Tagged PDF written to: " + output.getAbsolutePath());

        // Post-tagging accessibility report on the newly tagged PDF
        System.out.println("\n--- veraPDF: post-tagging report ---");
        VeraPDFReporter.generateReport(output, reportDir, "after-tagging");
    }

    /**
     * Loads {@code application.properties} from the classpath and binds the
     * {@code doci.*} keys onto a {@link DocIntelligenceProperties} instance.
     * This is only used by the standalone CLI; the Spring container handles
     * binding for the regular runtime.
     */
    private static DocIntelligenceProperties loadDocIntelligenceProperties() throws Exception {
        Properties props = new Properties();
        try (var is = ITextTaggedPDFMain.class.getResourceAsStream("/application.properties")) {
            if (is == null) return new DocIntelligenceProperties();
            props.load(is);
        }
        DocIntelligenceProperties out = new DocIntelligenceProperties();
        DocIntelligenceProperties.OpenAi openai = new DocIntelligenceProperties.OpenAi();
        openai.setApiKey(props.getProperty("doci.openai.api_key"));
        if (props.getProperty("doci.openai.model") != null) {
            openai.setModel(props.getProperty("doci.openai.model"));
        }
        if (props.getProperty("doci.openai.api_url") != null) {
            openai.setApiUrl(props.getProperty("doci.openai.api_url"));
        }
        out.setOpenai(openai);
        return out;
    }
}
