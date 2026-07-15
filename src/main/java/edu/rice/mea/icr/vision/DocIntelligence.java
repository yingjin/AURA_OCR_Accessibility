package edu.rice.mea.icr.vision;

import com.azure.ai.documentintelligence.DocumentIntelligenceClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceAsyncClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceClientBuilder;
import com.azure.ai.documentintelligence.models.AnalyzeDocumentOptions;
import com.azure.ai.documentintelligence.models.AnalyzeOperationDetails;
import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.core.credential.AzureKeyCredential;
import com.azure.core.util.BinaryData;
import com.azure.core.util.polling.SyncPoller;
import edu.rice.mea.icr.service.AzureClients;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
/**
 * This is a replacement of computer vision; for OCR, we use documentintelligence READ model
 * The model id is prebuilt-read: https://learn.microsoft.com/en-us/azure/ai-services/document-intelligence/prebuilt/read?view=doc-intel-4.0.0&tabs=sample-code
 * https://learn.microsoft.com/en-us/java/api/overview/azure/ai-documentintelligence-readme?view=azure-java-stable
 * Azure Document Intelligence Java API document -
 * https://learn.microsoft.com/en-us/java/api/com.azure.ai.documentintelligence.documentintelligenceclient?view=azure-java-stable
 */
/*
Side note on splitting searchable PDF:
If PDFTK doesn't fully meet your needs for preserving all the searchability features (like annotations or form fields), you could try the following:

qpdf: Another tool that can split PDFs without altering the content. It works similarly to PDFTK, but may handle some PDF structures more efficiently.

bash
Copy code
qpdf input.pdf --split-pages output.pdf
PyPDF2 (Python): If you’re comfortable with scripting, you can use PyPDF2, which allows for fine-grained control over PDF operations while preserving the text and structure.

Adobe Acrobat: The professional desktop version of Adobe Acrobat allows splitting PDFs while keeping text, searchability, and forms intact.

PDF Studio / PDF-XChange Editor: These offer more robust splitting features, especially for PDFs that include forms, annotations, and other interactive elements.

In conclusion, while PDFTK can split searchable PDFs, the level of preservation of interactive or searchability elements may depend on the specifics of the PDF file and the method used. For optimal results with interactive or searchable PDFs, you may want to try one of the more feature-rich tools.
 */
public class DocIntelligence {

    public static void main(final String[] args) throws IOException, SQLException {

          // receive the project name
        if (args.length <= 1) {
            System.out.println("Usage: DocIntelligence <path-to-application.properties> <project-name>");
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

        System.out.println("Base dir: " + baseDIR);
        // load project files to process
        String projectPath = baseDIR + projectName;
        List<File> files = LoadProjectFiles(projectPath);
        String modelId = "prebuilt-read";

        // make sure there is a json folder under the project folder;
        String jsonDir = projectPath + "/json/";
        File jd = new File(jsonDir);
        if (!jd.isDirectory()) {
            jd.mkdir();
        }

        // for url access
        //String documentUrl = "https://raw.githubusercontent.com/Azure-Samples/cognitive-services-REST-api-samples/master/curl/form-recognizer/rest-api/read.png";
        // for local access
        for (File file : files) {
            // save the result as json file first
            String fileName = file.getName();
            Path filePath = file.toPath();
            BinaryData ocrDocumentData = BinaryData.fromFile(filePath, (int) file.length());

            SyncPoller<AnalyzeOperationDetails, AnalyzeResult> analyzeOcrResultPoller =
                    client.beginAnalyzeDocument(modelId, new AnalyzeDocumentOptions(ocrDocumentData));

            AnalyzeResult analyzeOcrResult = analyzeOcrResultPoller.getFinalResult();

            String jsonfile = jsonDir + fileName +".json";
            System.out.println("Json file path: " + jsonfile);
            FileOutputStream outputStream = new FileOutputStream(jsonfile);
            analyzeOcrResult.toJson(outputStream);
        };
    }

    public static List<File> LoadProjectFiles(String projectPath){
        List<File> allFiles = new ArrayList<File>();
        Path projectLocationPath = Paths.get(projectPath).toAbsolutePath().normalize();

        try {
            List<Path> filePaths = Files.walk(projectLocationPath, 1)
                    .filter(file -> !Files.isDirectory(file))
                    .filter(path -> !path.equals(projectLocationPath))
                    .filter(f -> validFile(f.getFileName().toString()))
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

    public static boolean validFile(String fileName){
        if (fileName.contains("..")) {
            return false;
        }
        if (!fileName.toLowerCase().endsWith("pdf")
                && !fileName.toLowerCase().endsWith("png")
                && !fileName.toLowerCase().endsWith("tif")
                && !fileName.toLowerCase().endsWith("jpg")
                && !fileName.toLowerCase().endsWith("bmp")
                && !fileName.toLowerCase().endsWith("jpeg")
                && !fileName.toLowerCase().endsWith("tiff")){
            return false;
        }
        return true;

    }
}

