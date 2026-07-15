package edu.rice.mea.icr.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public class BitstreamDB {
    public static int add(Connection conn, Bitstream bitstream) throws SQLException {
        try {
            var sql = "INSERT INTO bitstream(bitstream_name, project_id) "
                    + "VALUES(?, ?)";

            var pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            // bind the values
            pstmt.setString(1, bitstream.getName());
            pstmt.setInt(2, bitstream.getProject_id());
            // execute the INSERT statement and get the inserted id
            int insertedRow = pstmt.executeUpdate();
            if (insertedRow > 0) {
                var rs = pstmt.getGeneratedKeys();
                if (rs.next()) {
                    return rs.getInt(1);
                }
                rs.close();
            }

        }catch (SQLException e){
            e.printStackTrace();
        }

        return -1;
    }
    public static Bitstream findBitstreamByName(Connection conn, String bitstreamName) throws SQLException {
        var sql = "SELECT * from bitstream where bitstream_name= ?";
        try (var pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, bitstreamName);
            var rs = pstmt.executeQuery();

            if (rs != null) {
                while (rs.next()) {
                    int bitstream_id = rs.getInt("bitstream_id");
                    int project_id = rs.getInt("project_id");
                    String bitstream_name = rs.getString("bitstream_name");
                    return new Bitstream(bitstream_id, project_id, bitstream_name);
                }
            }
            rs.close();
        }catch (SQLException e){
            e.printStackTrace();
        }
        return null;
    }

    public static List<Bitstream> findBistreamByProjectID(Connection conn, int projectID) throws SQLException {
        var sql = "SELECT * from bitstream where project_id==?";
        List<Bitstream> bitstreamList = new ArrayList<Bitstream>();
        try (var pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, projectID);
            var rs = pstmt.executeQuery();
            if (rs.next()) {
                System.out.println(rs.getInt("project_id"));
                bitstreamList.add(new Bitstream(rs.getInt("bitstream_id"), projectID, rs.getString("bitstream_name")));
            }
            rs.close();
            return bitstreamList;
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }
}