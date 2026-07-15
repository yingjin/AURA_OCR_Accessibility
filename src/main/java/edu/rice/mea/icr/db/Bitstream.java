package edu.rice.mea.icr.db;

public class Bitstream {
    private int bitstream_id;
    private int project_id;
    private String bitstream_name;

    public Bitstream(int bitstream_id, int project_id, String bitstream_name){
        this.project_id = project_id;
        this.bitstream_id = bitstream_id;
        this.bitstream_name = bitstream_name;
    }
    public Bitstream(int project_id, String bitstream_name){
        this.project_id = project_id;
        this.bitstream_name = bitstream_name;
    }
    public String getName() {
        return bitstream_name;
    }
    public void setName(String name) {
        this.bitstream_name = bitstream_name;
    }
    public int getProject_id() {
        return project_id;
    }
    public void setProject_id(int project_id) {
        this.project_id = project_id;
    }
    public int getId() { return bitstream_id;  }
    public void setId(int id) { this.bitstream_id = bitstream_id; }
    @Override
    public String toString() {
        return "Bitstream{" +
                "bitstream_id=" + bitstream_id +
                "project_id=" + project_id +
                ", bitstream_name='" + bitstream_name + '\'' +
                '}';
    }
}
