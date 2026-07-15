package edu.rice.mea.icr.db;

public class Rawdata {
    private int rawdata_id;
    private int bitstream_id;

    private int pageNum;
    private String pageText;

    public Rawdata(int rawdata_id, int bitstream_id, int pageNum, String pageText){
        this(bitstream_id, pageNum, pageText);
        this.rawdata_id = rawdata_id;
    }
    public Rawdata(int bitstream_id, int pageNum, String pageText) {
        this.bitstream_id = bitstream_id;
        this.pageNum = pageNum;
        this.pageText = pageText;
    }

    public Rawdata( int pageNum, String pageText) {
        this.pageNum = pageNum;
        this.pageText = pageText;
    }
    public int getPageNum() {
        return pageNum;
    }
    public void setPageNum(int pageNum) {
        this.pageNum = pageNum;
    }
    public String getPageText() {
        return pageText;
    }
    public void setPageText(String pageText) {
        this.pageText = pageText;
    }
    public int getBitstream_id() {
        return bitstream_id;
    }
    public void setBitstream_id(int bitstream_id) {
        this.bitstream_id = bitstream_id;
    }
    public int getId() { return rawdata_id;  }
    public void setId(int rawdata_id) { this.rawdata_id = rawdata_id; }
    @Override
    public String toString() {
        return "Rawdata{" +
                "rawdata_id=" + rawdata_id +
                "bitstream_id=" + bitstream_id +
                ", pageNum='" + pageNum + '\'' +
                ", pageText='" + pageText + '\'' +
                '}';
    }
}
