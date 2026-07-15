package edu.rice.mea.icr.pdfDoc;

/*
One - get searchable PDF from document intelligence

The model will generate searchable PDF from the analyzed result saved in json using
microsoft document intelligence. Will load json to analyzeresult and then extract
position and text information to generate searchable PDF. The rest of the code in this
model are referenced the amazon textract.

Author: Ying Jin
Date: Jan 10, 2025
 */

import com.azure.ai.documentintelligence.DocumentIntelligenceClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceClientBuilder;
import com.azure.ai.documentintelligence.models.AnalyzeDocumentOptions;
import com.azure.ai.documentintelligence.models.AnalyzeOperationDetails;
import com.azure.ai.documentintelligence.models.AnalyzeOutputFormat;
import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.core.credential.AzureKeyCredential;
import com.azure.core.util.BinaryData;
import com.azure.core.util.polling.PollResponse;
import com.azure.core.util.polling.SyncPoller;
import edu.rice.mea.icr.service.AzureClients;
import edu.rice.mea.icr.vision.DocIntelligence;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;

// get searchable PDF from Document Intelligence

public class AzureSearchablePDF {

    public static void main (String[] args) throws IOException {
        // Usage: AzureSearchablePDF <path-to-application.properties> <project-name>
        if (args.length < 2) {
            System.out.println("Usage: AzureSearchablePDF <path-to-application.properties> <project-name>");
            return;
        }
        String configFile = args[0];
        String projectName = args[1];

        Properties props = new Properties();
        try (FileInputStream in = new FileInputStream(configFile)) {
            props.load(in);
        }
        String key = props.getProperty("doci.key");
        String endpoint = props.getProperty("doci.endpoint");
        String baseDIR = props.getProperty("doci.baseDIR");
        if (key == null || endpoint == null || baseDIR == null) {
            throw new IllegalArgumentException("Config file must contain doci.key, doci.endpoint, doci.baseDIR");
        }

        DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                .credential(new AzureKeyCredential(key))
                .endpoint(endpoint)
                .httpClient(AzureClients.longTimeoutHttpClient())
                .buildClient();

        String projectPath = baseDIR + projectName;

        // make sure there is an AzureSearchablePDF folder under the project folder;
        String spdfDir = projectPath + "/AzureSearchablePDF/";
        File spdf = new File(spdfDir);
        if (!spdf.isDirectory()) {
            spdf.mkdir();
        }

        List<File> files = DocIntelligence.LoadProjectFiles(projectPath);
        String modelId = "prebuilt-read";

        for (File file : files) {
            // save the result as json file first
            String fileName = file.getName();
            Path filePath = file.toPath();
            //Get the binary form of data
            BinaryData ocrDocumentData = BinaryData.fromFile(filePath, (int) file.length());
            // prepare AnalyzeDocumentOptions, to set output format as PDF
            AnalyzeDocumentOptions analyzeDocumentOptions = new AnalyzeDocumentOptions(ocrDocumentData);
            List<AnalyzeOutputFormat> analyzeOutputFormats = new ArrayList<AnalyzeOutputFormat>();
            analyzeOutputFormats.add(AnalyzeOutputFormat.PDF);
            analyzeDocumentOptions.setOutput(analyzeOutputFormats);

            // build client and analyze result
            SyncPoller<AnalyzeOperationDetails, AnalyzeResult> analyzeOcrResultPoller =
                    client.beginAnalyzeDocument(modelId, analyzeDocumentOptions);
            // get result id
            analyzeOcrResultPoller.waitForCompletion();
            PollResponse<AnalyzeOperationDetails> pollResponse = analyzeOcrResultPoller.poll();
            String resultId = pollResponse.getValue().getResultId();


//            AnalyzeResult analyzeOcrResult = analyzeOcrResultPoller.getFinalResult();

            // make sure there is a json folder under the project folder;
//            String jsonDir = projectPath + "/json/";
//            File jd = new File(jsonDir);
//            if (!jd.isDirectory()) {
//                jd.mkdir();
//            }
//            String jsonfile = jsonDir + fileName +".json";
//            System.out.println("Json file path: " + jsonfile);
//            FileOutputStream jsonOS = new FileOutputStream(jsonfile);
//            analyzeOcrResult.toJson(jsonOS);

            // get PDF output
            BinaryData searchablePDF = client.getAnalyzeResultPdf(modelId, resultId);

            String spdfFile = spdfDir + "Azured-" + fileName;
            FileOutputStream spdfOS = new FileOutputStream(spdfFile);
            spdfOS.write(searchablePDF.toBytes());
            spdfOS.close();
        }


//        TODO: do your own searchable PDF code
//        for (File file : jsonFiles) {
//            // save the result as json file first
//            String fileName = file.getName();
//            // Path to JSON file from Azure Document Intelligence
//            String jsonFilePath = jsonPath + fileName;
//            System.out.println(jsonFilePath);
//            FileInputStream jsonInputStream = new FileInputStream(jsonFilePath);
//            JsonReader jsonReader = JsonProviders.createReader(jsonInputStream);
//
//            AnalyzeResult analyzeResult = AnalyzeResult.fromJson(jsonReader);
//            analyzeResult.getPages().forEach(documentPage -> {
//                int pageNum = documentPage.getPageNumber();
//                System.out.println("Page: " + pageNum);
//                StringBuffer pageText = new StringBuffer();
//                double pageHeight = documentPage.getHeight();
//                double pageWidth = documentPage.getWidth();
//                double pageAngle = documentPage.getAngle();
//
//                List<WordInfo> wordInfos = new ArrayList<WordInfo>();
//                documentPage.getWords().forEach(documentWord -> {
//                    Double[] wordArray = (Double[]) documentWord.getPolygon().toArray();
//                    wordArray[0]
//                });
//                System.out.println("Text: " + pageText);
//
//                // Reads text and bounding box positions for each word
//
//                for ( DocumentLine docLine: documentPage.getLines()) {
//                    String text = docLine.getContent();
//                    int size = docLine.getPolygon().size();
//                    // build textlines
//
//
//                    );
//                    double pageWidth = pageResult.width();
//
//                double leftXtop = line.boundingBox().get(0);
//                double leftYtop = line.boundingBox().get(1);
//                double rightXtop = line.boundingBox().get(2);
////                double rightYtop = line.boundingBox().get(3);
////                double rightXbottom= line.boundingBox().get(4);
////                double rightYbottom = line.boundingBox().get(5);
////                double leftXbottom = line.boundingBox().get(6);
//                double leftYbottom = line.boundingBox().get(7);
//
//                double width = (rightXtop - leftXtop)/pageWidth;
//                double height = (leftYbottom - leftYtop)/pageHeight;
//
//                double left = leftXtop/pageWidth;
//                double top = leftYtop/pageHeight;
//
//                TextLine textLine = new TextLine(left, top, width, height, text);
//
//                textLines.add(textLine);
//
//                linesMap.put(pageResult.page(), textLines);
//                }
//            });
//        }
    }

    public static List<File> LoadJsonFiles(String jsonPath){
        List<File> allFiles = new ArrayList<File>();
        Path projectLocationPath = Paths.get(jsonPath).toAbsolutePath().normalize();

        try {
            List<Path> filePaths = Files.walk(projectLocationPath, 1)
                    .filter(file -> !Files.isDirectory(file))
                    .filter(path -> !path.equals(projectLocationPath))
                    .filter(f -> validJsonFile(f.getFileName().toString()))
                    .map(projectLocationPath::relativize).collect(Collectors.toList());;
            // go through each path and get File
            for (Path filePath : filePaths) {
                File file = new File(projectLocationPath+ "/" + filePath.toString());
                allFiles.add(file);
            }
        } catch (IOException e) {
            throw new RuntimeException("Could not load files!");
        }
        return allFiles;
    }

    public static boolean validJsonFile(String fileName){
        if (fileName.contains("..")) {
            return false;
        }
        if (!fileName.toLowerCase().endsWith("json")){
            return false;
        }
        return true;

    }
}
