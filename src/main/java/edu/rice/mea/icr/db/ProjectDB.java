package edu.rice.mea.icr.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

public class ProjectDB {
    public static int add(Connection conn, String project_name) throws SQLException {
        var sql = "INSERT INTO project(project_name) "
                + " VALUES(?)";
        try {
            var pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);

            // bind the values
            pstmt.setString(1, project_name);
            // execute the INSERT statement and get the inserted id
            int insertedRow = pstmt.executeUpdate();
            if (insertedRow > 0) {
                var rs = pstmt.getGeneratedKeys();
                if (rs.next()) {
                    return(rs.getInt(1));
                }
                rs.close();
            }

        }catch(SQLException sqlex){
            sqlex.printStackTrace();
        }
        return -1;
    }
    public static Project findProjectByName(Connection conn, String projectName) throws SQLException {
        var sql = "SELECT * from project where project_name=?";
        try (var pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, projectName);
            var rs = pstmt.executeQuery();
            if (rs.next()) {
                System.out.println(rs.getInt("project_id"));
                return new Project(rs.getInt("project_id"), projectName);
            }
            rs.close();
        } catch (SQLException e) {
            e.printStackTrace();
        }

        System.out.println("Could not find project: " + projectName);
        return null;
    }
}