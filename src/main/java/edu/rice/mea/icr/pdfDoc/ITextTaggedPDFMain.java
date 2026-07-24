package edu.rice.mea.icr.pdfDoc;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.rice.mea.icr.service.ClaudeAltTextService;
import edu.rice.mea.icr.service.DocIntelligenceProperties;
import edu.rice.mea.icr.service.FigureAltTextService;
import edu.rice.mea.icr.service.GeminiAltTextService;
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

        // Pre-tagging alt-text generation (best-effort; needs a configured vision
        // provider key in application.properties on the classpath).
        try {
            DocIntelligenceProperties props = loadDocIntelligenceProperties();
            ObjectMapper mapper = new ObjectMapper();
            FigureAltTextService routers = new FigureAltTextService(
                    props,
                    new OpenAiAltTextService(props, mapper),
                    new GeminiAltTextService(props, mapper),
                    new ClaudeAltTextService(props, mapper));
            if (routers.anyConfigured()) {
                String provider = routers.defaultProviderId();
                System.out.println("\n--- " + provider + ": generating figure alt text ---");
                LayoutJsonAltTextService altSvc = new LayoutJsonAltTextService(routers);
                File layoutDir = layout.getParentFile() != null ? layout.getParentFile() : new File(".");
                LayoutJsonAltTextService.AltTextReport rep =
                        altSvc.enhanceLayoutJsonWithAltTextIfPossible(
                                source, layout, layoutDir, false, true, provider, null);
                System.out.printf("Alt text: provider=%s model=%s total=%d generated=%d skippedExisting=%d failed=%d%n",
                        rep.provider, rep.model, rep.totalFigures, rep.generatedFigures,
                        rep.skippedExisting, rep.failedFigures);
            } else {
                System.out.println("No vision LLM key configured (openai/gemini/claude); skipping alt-text.");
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

        DocIntelligenceProperties.Gemini gemini = new DocIntelligenceProperties.Gemini();
        gemini.setApiKey(props.getProperty("doci.gemini.api_key"));
        if (props.getProperty("doci.gemini.model") != null) {
            gemini.setModel(props.getProperty("doci.gemini.model"));
        }
        if (props.getProperty("doci.gemini.api_url") != null) {
            gemini.setApiUrl(props.getProperty("doci.gemini.api_url"));
        }
        out.setGemini(gemini);

        DocIntelligenceProperties.Claude claude = new DocIntelligenceProperties.Claude();
        claude.setApiKey(props.getProperty("doci.claude.api_key"));
        if (props.getProperty("doci.claude.model") != null) {
            claude.setModel(props.getProperty("doci.claude.model"));
        }
        if (props.getProperty("doci.claude.api_url") != null) {
            claude.setApiUrl(props.getProperty("doci.claude.api_url"));
        }
        out.setClaude(claude);

        DocIntelligenceProperties.AltText alt = new DocIntelligenceProperties.AltText();
        if (props.getProperty("doci.alttext.default-provider") != null) {
            alt.setDefaultProvider(props.getProperty("doci.alttext.default-provider"));
        }
        if ("true".equalsIgnoreCase(props.getProperty("doci.alttext.debug"))) {
            alt.setDebug(true);
        }
        out.setAlttext(alt);
        return out;
    }
}
