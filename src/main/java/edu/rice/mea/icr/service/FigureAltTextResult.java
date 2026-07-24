package edu.rice.mea.icr.service;

/**
 * Structured figure alt-text result from any vision LLM provider.
 */
public final class FigureAltTextResult {
    public final String shortAlt;
    public final String extendedDescription;
    public final String figureType;
    public final String uncertainty;
    public final double confidence;
    public final String rawResponseJson;
    public final String provider;
    public final String model;

    public FigureAltTextResult(String shortAlt, String extendedDescription, String figureType,
                             String uncertainty, double confidence, String rawResponseJson,
                             String provider, String model) {
        this.shortAlt = shortAlt;
        this.extendedDescription = extendedDescription;
        this.figureType = figureType;
        this.uncertainty = uncertainty;
        this.confidence = confidence;
        this.rawResponseJson = rawResponseJson;
        this.provider = provider;
        this.model = model;
    }
}
