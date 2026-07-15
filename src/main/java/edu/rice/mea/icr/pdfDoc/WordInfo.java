package edu.rice.mea.icr.pdfDoc;

public class WordInfo {
    public double left;
    public double top;
    public double width;
    public double height;
    public String text;

    public WordInfo(double left, double top, double width, double height, String text) {
        this.left = left;
        this.top = top;
        this.width = width;
        this.height = height;
        this.text = text;
    }
}
