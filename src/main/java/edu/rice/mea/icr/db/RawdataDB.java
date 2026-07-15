package edu.rice.mea.icr.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public class RawdataDB {
    public static int add(Connection conn, Rawdata rawdata) throws SQLException {
        var sql = "INSERT INTO rawdata(bitstream_id, page_num, page_text) "
                + "VALUES(?, ?, ?)";

        var pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
        // bind the values
        pstmt.setInt(1, rawdata.getBitstream_id());
        pstmt.setInt(2, rawdata.getPageNum());
        pstmt.setString(3, rawdata.getPageText());
        // execute the INSERT statement and get the inserted id
        int insertedRow = pstmt.executeUpdate();
        if (insertedRow > 0) {
            var rs = pstmt.getGeneratedKeys();
            if (rs.next()) {
                return rs.getInt(1);
            }
            rs.close();
        }

        return -1;
    }

    public static int[] add(Connection conn, List<Rawdata> rawdatas) throws SQLException {
        try {

            var sql = "INSERT INTO rawdata(bitstream_id, page_num, page_text) "
                    + "VALUES(?, ?, ?)";

            var pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            // bind the values
            for (var rawdata : rawdatas) {
                pstmt.setInt(1, rawdata.getBitstream_id());
                pstmt.setInt(2, rawdata.getPageNum());
                pstmt.setString(3, rawdata.getPageText());
                pstmt.addBatch();
            }
            pstmt.executeBatch();
            // now retrieve the generated keys
            ResultSet rs = pstmt.getGeneratedKeys();
            int[] rawdataIDs = new int[rawdatas.toArray().length];
            int count = 0;
            while (rs.next()) {
                int id = rs.getInt(1);
                rawdataIDs[count++] = id;
            }
            rs.close();
            return rawdataIDs;
        }catch (SQLException e){
            e.printStackTrace();
        }
        return null;
    }
    public static List<Rawdata> findRawdataByBitstreamID(Connection conn, int bitstreamID) throws SQLException {

        List<Rawdata> rawdataList = new ArrayList<Rawdata>();
        var sql = "SELECT * from rawdata where bitstream_id=?";
        try (var pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, bitstreamID);
            var rs = pstmt.executeQuery();

            if (rs != null) {
                while (rs.next()) {
                    int rawdata_id = rs.getInt("rawdata_id");
                    int bitstream_id = rs.getInt("bitstream_id");
                    int page_num = rs.getInt("page_num");
                    String page_text = rs.getString("page_text");
                    rawdataList.add(new Rawdata(rawdata_id, bitstream_id, page_num, page_text));

                }
                return rawdataList;
            }
            rs.close();
        }catch (SQLException e){
            e.printStackTrace();
        }
        return null;
    }

    public static Rawdata findRawdataByBitstreamIDAndPageNum(Connection conn, int bitstreamID, int pageNum) throws SQLException {

            var sql = "SELECT * from rawdata where bitstream_id=? and page_num=?";
            try (var pstmt = conn.prepareStatement(sql)) {
                pstmt.setInt(1, bitstreamID);
                pstmt.setInt(2, pageNum);
                var rs = pstmt.executeQuery();

                if (rs != null) {
                    while (rs.next()) {
                        int rawdata_id = rs.getInt("rawdata_id");
                        int bitstream_id = rs.getInt("bitstream_id");
                        int page_num = rs.getInt("page_num");
                        String page_text = rs.getString("page_text");
                        return new Rawdata(rawdata_id, bitstream_id, page_num, page_text);

                    }
                }
                rs.close();
            } catch (SQLException e) {
                e.printStackTrace();
            }
            return null;
        }
}