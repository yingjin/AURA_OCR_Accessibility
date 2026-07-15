package edu.rice.mea.icr.db;

public class Project {
    private int project_id;
    private String project_name;
    private double price;
    public Project(int project_id, String project_name){
        this.project_id = project_id;
        this.project_name = project_name;
    }
    public Project(String project_name) {
        this.project_name = project_name;
    }
    public String getName() {
        return project_name;
    }
    public void setName(String name) {
        this.project_name = project_name;
    }
    public int getId() { return project_id;  }
    public void setId(int id) { this.project_id = project_id; }
    @Override
    public String toString() {
        return "Project{" +
                "project_id=" + project_id +
                ", project_name='" + project_name + '\'' +
                '}';
    }
}
