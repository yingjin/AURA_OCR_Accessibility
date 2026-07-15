package edu.rice.mea.icr.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

public class DBManager {

//    public static void main(final String[] args) throws IOException, SQLException {
//
//        try {
//            String baseDIR = "/Users/yingjin/Projects/Baker-Kenny/assetstore/";
//            String projectName = "";
//
//            if (args.length == 0) {
//                System.out.println("please provide project name.");
//                return;
//            }
//            for (String arg : args) {
//                projectName = arg;
//            }
//            Connection conn = getConnection();
//            String projectPath = baseDIR + projectName;
//            // find or save project first
//            Project project = DBManager.findOrSaveProject(conn, projectName);
//            int project_id = project.getId();
//
//            // make sure there is a json folder under the project folder;
//            String jsonPath = projectPath + "/json/";
//            File jd = new File(jsonPath);
//            if (!jd.isDirectory()) {
//                System.out.println("Can't find " + jsonPath);
//                return;
//            }
//            List<File> jsonFiles = LoadJsonFiles(jsonPath);
//            for (File file : jsonFiles) {
//
//                String jsonFileName = file.getName();
//                // Path to JSON file from Azure Document Intelligence
//                String jsonFilePath = jsonPath + jsonFileName;
//                System.out.println(jsonFilePath);
//                FileInputStream jsonInputStream = new FileInputStream(jsonFilePath);
//                JsonReader jsonReader = JsonProviders.createReader(jsonInputStream);
//
//                AnalyzeResult analyzeOcrResult = AnalyzeResult.fromJson(jsonReader);
//                String fileName = jsonFileName.substring(0, (jsonFileName.length()-5));
//                System.out.println("File Name: " + fileName);
//                Bitstream bitstream = DBManager.findOrSaveBitstream(conn, project_id, fileName);
//                int bitstream_id = bitstream.getId();
//
//                List<Rawdata> rawdataList = new ArrayList<Rawdata>();
//                analyzeOcrResult.getPages().forEach(documentPage -> {
//                    int pageNum = documentPage.getPageNumber();
//                    System.out.println("Page: " + pageNum);
//                    StringBuffer pageText = new StringBuffer();
//
//                    documentPage.getWords().forEach(documentWord ->
//                            pageText.append(documentWord.getContent() + " "));
//                    System.out.println("Text: " + pageText);
//                    rawdataList.add(new Rawdata(bitstream_id, pageNum, pageText.toString()));
//                });
//                int count = DBManager.saveRawData(conn, rawdataList);
//            }
//
//            conn.close();
//        } catch(SQLException e){
//            e.printStackTrace();
//        }
//    }


    public static Connection getConnection(String url, String username, String password) throws SQLException  {
//        Properties props = new Properties();
//        String url = "jdbc:postgresql://localhost:5432/pcast";
//        String username = "pcast";
//        String password = "p1c2A3s4t!5";
    // Try resource will close it after the block is done. Don't use it since you
    // want to keep it open
        //        try (FileInputStream inputStream = new FileInputStream("dbconfig.properties")) {
    //            props.load(inputStream);
    //            url = props.getProperty("db.url");
    //            username = props.getProperty("db.username");
    //            password = props.getProperty("db.password");
    //        } catch (IOException e) {
    //            System.out.println("Error loading configuration file: " + e.getMessage());
    //            return null;
    //        }

        Connection connection = DriverManager.getConnection(url, username, password);
        if (connection != null) {
            System.out.println("Connected to the PostgreSQL database!");
        }
        return connection;
    }

    public static Project findOrSaveProject(Connection conn, String projectName) throws SQLException {
        // get the connection
        try {

            // check if projectName is in DB
            Project project = ProjectDB.findProjectByName(conn, projectName);

            if (project == null) {
                int project_id = ProjectDB.add(conn, projectName);
                if (project_id == -1) {
                    System.out.println("Insert project " + projectName + " failed.");
                    return null;
                }
                project = new Project(project_id, projectName);
            }
            return project;
        } catch (SQLException e) {
            e.printStackTrace();
        }

        return null;
    }

    public static Bitstream findOrSaveBitstream(Connection conn, int project_id, String fileName) throws SQLException {
        // get the connection
        try {
            // check if fileName is in DB
            Bitstream bitstream = BitstreamDB.findBitstreamByName(conn, fileName);
            if (bitstream == null){
                // insert file
                int bitstream_id = BitstreamDB.add(conn, new Bitstream(project_id,fileName));
                if (bitstream_id == -1){
                    System.out.println("Insert bitstream " + fileName + " failed.");
                    return null;
                }
                bitstream = new Bitstream(bitstream_id, project_id, fileName);
            }
            return bitstream;

        }catch (SQLException e){
            e.printStackTrace();
        }
        return null;
    }
    public static int saveRawData(Connection conn, List<Rawdata> rawdataList) throws SQLException {
        // get the connection
        int count = 0;
        try {
//            Connection conn = getConnection();

            // go through rawdataList to add
            for(Rawdata rawdata: rawdataList) {
                // Making sure bitstream_id and pagenum are not in the DB
                if(RawdataDB.findRawdataByBitstreamIDAndPageNum(conn, rawdata.getBitstream_id(), rawdata.getPageNum()) == null){
                    RawdataDB.add(conn, rawdata);
                    count++;
                };
            }
            System.out.println(count + " number of rawdata are ingested!");
            return count;
        }catch (SQLException e){
            e.printStackTrace();
        }
        return 0;

    }


}
