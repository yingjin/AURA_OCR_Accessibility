package edu.rice.mea.icr.pdfDoc;

import java.io.File;

public class ExtractFormulaCropsMain {
  public static void main(String[] args) throws Exception {
    if (args.length < 1) {
      System.err.println("Usage: ExtractFormulaCropsMain <layoutJsonPath>");
      System.exit(2);
    }
    File layoutJson = new File(args[0]);
    File out = ExtractFormulaCropsFromLayoutJson.generate(layoutJson);
    System.out.println("Wrote: " + out.getAbsolutePath());
    System.out.println("Mapping: " + ExtractFormulaCropsFromLayoutJson.mappingFileForCropPdf(out).getAbsolutePath());
  }
}