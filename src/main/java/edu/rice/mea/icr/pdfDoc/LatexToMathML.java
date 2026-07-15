package edu.rice.mea.icr.pdfDoc;

import uk.ac.ed.ph.snuggletex.SnuggleEngine;
import uk.ac.ed.ph.snuggletex.SnuggleInput;
import uk.ac.ed.ph.snuggletex.SnuggleSession;

/**
 * Converts formula LaTeX (Azure spaced style like {@code x ^ { m }} or Mathpix
 * style like {@code \(\sigma_{l}\)}) to presentation MathML via SnuggleTeX.
 *
 * PDF/UA-2 (ISO 14289-2:2024, 8.2.5.29.1) requires mathematical expressions to
 * be represented in presentation MathML — either as {@code math} structure
 * elements or as an associated file on the {@code <Formula>} structure element
 * with {@code AFRelationship = Supplement}.  {@link ITextTaggedPDF} uses the
 * associated-file route with the output of this converter.
 */
public final class LatexToMathML {

    /** Engine is reusable and thread-safe; sessions are per-conversion. */
    private static final SnuggleEngine ENGINE = new SnuggleEngine();

    private LatexToMathML() {}

    /**
     * Returns presentation MathML ({@code <math xmlns=...>...</math>}) for the
     * given LaTeX, or {@code null} when the LaTeX cannot be converted cleanly
     * (the caller then falls back to Alt-text-only tagging).
     */
    public static String convert(String latex) {
        if (latex == null) return null;
        String tex = latex.trim();
        if (tex.startsWith("\\(") && tex.endsWith("\\)")) {
            tex = tex.substring(2, tex.length() - 2).trim();
        } else if (tex.startsWith("\\[") && tex.endsWith("\\]")) {
            tex = tex.substring(2, tex.length() - 2).trim();
        }
        // SnuggleTeX doesn't support alignment environments (Mathpix wraps
        // display math in \begin{aligned}...\end{aligned}); strip them and
        // their alignment markers / line breaks so the math itself converts.
        tex = tex.replaceAll("\\\\begin\\{(aligned|align\\*?|gathered|gather\\*?|split)\\}", " ")
                 .replaceAll("\\\\end\\{(aligned|align\\*?|gathered|gather\\*?|split)\\}", " ");
        // Map amsmath commands SnuggleTeX doesn't know to supported equivalents.
        tex = tex.replace("\\boldsymbol", "\\mathbf");
        // SnuggleTeX has no array/matrix support: render a matrix as a fenced
        // row-by-row list — "(a, b; c, d)" — which still converts and reads
        // sensibly, rather than failing and losing the MathML entirely.
        tex = tex.replaceAll("\\\\begin\\{array\\}\\{[^}]*\\}", " ")
                 .replaceAll("\\\\end\\{array\\}", " ");
        tex = tex.replace("&", " ")
                 .replaceAll("\\\\\\\\", " ;\\\\; ");
        // Stray dollar signs would terminate the math-mode wrapper early.
        tex = tex.replace("$", "").trim();
        if (tex.isEmpty()) return null;
        try {
            SnuggleSession session = ENGINE.createSession();
            if (!session.parseInput(new SnuggleInput("$" + tex + "$"))) return null;
            if (!session.getErrors().isEmpty()) return null;
            String xml = session.buildXMLString();
            return (xml != null && xml.contains("<math")) ? xml : null;
        } catch (Exception e) {
            return null;
        }
    }
}
