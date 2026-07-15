package edu.rice.mea.icr.pdfDoc;

import org.verapdf.gf.foundry.VeraGreenfieldFoundryProvider;
import org.verapdf.pdfa.flavours.PDFAFlavour;
import org.verapdf.pdfa.validation.validators.ValidatorConfig;
import org.verapdf.pdfa.validation.validators.ValidatorConfigBuilder;
import org.verapdf.processor.FormatOption;
import org.verapdf.processor.ItemProcessor;
import org.verapdf.processor.ProcessorConfig;
import org.verapdf.processor.ProcessorFactory;
import org.verapdf.processor.ProcessorResult;
import org.verapdf.processor.BatchProcessingHandler;
import org.verapdf.processor.TaskType;
import org.verapdf.processor.reports.ItemDetails;
import org.verapdf.metadata.fixer.FixerFactory;
import org.verapdf.core.VeraPDFException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.EnumSet;
import java.util.logging.Level;

/**
 * Runs veraPDF PDF/UA-2 validation on a PDF file and writes an HTML report
 * to the same directory as the file being reported on.
 */
public final class VeraPDFReporter {

    private static volatile boolean initialised = false;

    private VeraPDFReporter() {}

    /** Lazily initialise the veraPDF greenfield foundry (once per JVM). */
    private static synchronized void ensureInit() {
        if (!initialised) {
            VeraGreenfieldFoundryProvider.initialise();
            initialised = true;
        }
    }

    /**
     * Validates {@code pdfFile} against PDF/UA-2 using veraPDF and writes an
     * HTML report alongside the file.
     *
     * @param pdfFile   the PDF to check
     * @param reportDir directory where the report file should be written
     *                  (typically the tagged-PDF output directory)
     * @param suffix    filename suffix, e.g. {@code "before-tagging"} or
     *                  {@code "after-tagging"}
     * @return the written report file, or {@code null} if validation could not run
     */
    public static File generateReport(File pdfFile, File reportDir, String suffix) {
        if (pdfFile == null || !pdfFile.exists()) return null;

        ensureInit();

        String stem = pdfFile.getName().replaceAll("(?i)\\.pdf$", "");
        File reportFile = new File(reportDir, stem + "-" + suffix + ".html");

        try {
            ValidatorConfig valConfig = new ValidatorConfigBuilder()
                    .flavour(PDFAFlavour.PDFUA_2)
                    .maxNumberOfDisplayedFailedChecks(-1)
                    .recordPasses(false)
                    .isLogsEnabled(false)
                    .loggingLevel(Level.OFF)
                    .build();

            ProcessorConfig procConfig = ProcessorFactory.fromValues(
                    valConfig, null, null, FixerFactory.defaultConfig(),
                    EnumSet.of(TaskType.VALIDATE));

            ItemProcessor processor = ProcessorFactory.createProcessor(procConfig);
            ProcessorResult result = processor.process(pdfFile);

            try (OutputStream os = new FileOutputStream(reportFile)) {
                BatchProcessingHandler handler =
                        ProcessorFactory.getHandler(FormatOption.HTML, false, os, false);
                ProcessorFactory.writeSingleResultReport(result, handler, procConfig);
            }

            java.util.List<org.verapdf.pdfa.results.ValidationResult> vrs = result.getValidationResults();
            boolean compliant = !vrs.isEmpty() && vrs.get(0).isCompliant();
            System.out.println("veraPDF report (" + suffix + "): "
                    + reportFile.getAbsolutePath()
                    + "  [" + (compliant ? "PASS" : "FAIL") + "]");
            return reportFile;

        } catch (VeraPDFException | IOException e) {
            System.err.println("veraPDF report failed (" + suffix + "): " + e.getMessage());
            return null;
        }
    }
}
