package edu.rice.mea.icr.service;

import edu.rice.mea.icr.MEAApplication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/**
 * Simple command-line entry point for manually testing MathpixService.
 *
 * Usage:
 *   mvn -q -DskipTests spring-boot:run -Dspring-boot.run.main-class=edu.rice.mea.icr.service.MathpixServiceTestMain -- \
 *     /path/to/file.pdf "1,3-5" /path/to/layoutJson
 *
 * Arguments:
 *   args[0] = path to PDF file
 *   args[1] = comma-separated page specs (e.g. "1", "2-4", "1,3-5")
 *   args[2] = layoutJson directory where *.mathpix.json files will be written
 */
public class MathpixServiceTestMain {

    private static final Logger log = LoggerFactory.getLogger(MathpixServiceTestMain.class);

    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("Usage: MathpixServiceTestMain <pdfPath> <pageSpecs> <layoutJsonDir>");
            System.err.println("  <pdfPath>     : path to PDF file to process");
            System.err.println("  <pageSpecs>   : comma-separated list like \"1\" or \"1,3-5\"");
            System.err.println("  <layoutJsonDir>: directory for output *.mathpix.json files");
            System.exit(1);
        }

        String pdfPathArg = args[0];
        String pageSpecsArg = args[1];
        String layoutJsonDirArg = args[2];

        File pdfFile = new File(pdfPathArg);
        if (!pdfFile.isFile()) {
            System.err.println("PDF file does not exist or is not a file: " + pdfFile.getAbsolutePath());
            System.exit(2);
        }

        Path layoutJsonDir = Paths.get(layoutJsonDirArg);
        List<String> pageSpecs = Arrays.asList(pageSpecsArg.split(","));

        log.info("Starting Spring context to test MathpixService...");
        ConfigurableApplicationContext ctx = SpringApplication.run(MEAApplication.class);

        try {
            MathpixService mathpixService = ctx.getBean(MathpixService.class);
            log.info("Invoking MathpixService.processPdfPages on {} for page specs {} into {}",
                    pdfFile.getAbsolutePath(), pageSpecs, layoutJsonDir.toAbsolutePath());

            mathpixService.processPdfPages(pdfFile, pageSpecs, layoutJsonDir)
                    .forEach(f -> log.info("Generated Mathpix JSON: {}", f.getAbsolutePath()));

            log.info("MathpixService test run completed successfully.");
        } catch (Exception e) {
            log.error("Error while testing MathpixService", e);
            System.exit(3);
        } finally {
            ctx.close();
        }
    }
}

