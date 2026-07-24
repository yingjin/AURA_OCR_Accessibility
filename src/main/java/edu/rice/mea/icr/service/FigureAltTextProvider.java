package edu.rice.mea.icr.service;

import java.nio.file.Path;
import java.util.List;

/**
 * Vision LLM backend that generates accessible figure alt text.
 */
public interface FigureAltTextProvider {

    String id();

    String displayName();

    boolean isConfigured();

    boolean isDebug();

    String defaultModel();

    /** Suggested model ids for the UI dropdown (may be empty). */
    List<String> suggestedModels();

    /**
     * @param modelOverride optional model id; blank uses {@link #defaultModel()}
     */
    FigureAltTextResult generateForFigure(FigureContextExtractor.FigureContext ctx,
                                         byte[] pngBytes,
                                         Path debugDir,
                                         String modelOverride);
}
