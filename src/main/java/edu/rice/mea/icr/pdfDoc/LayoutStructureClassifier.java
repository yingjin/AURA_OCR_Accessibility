package edu.rice.mea.icr.pdfDoc;

import com.azure.ai.documentintelligence.models.DocumentParagraph;
import com.itextpdf.kernel.pdf.tagging.StandardRoles;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Post-processes Azure Layout paragraph list to detect richer PDF structure roles
 * that Azure always returns as plain "P":
 *
 *   Lists      : L / LI / Lbl / LBody   (bullet or ordered prefixes)
 *   TOC entry  : TOCI  (wrapped by TOC) (leader-dot + trailing page number)
 *   Reference  : P (bibliography / citations; BibEntry deferred — ISO 32005 parents)
 *   Footnote   : FENote                 (PDF/UA-2 §8.2.5.14; replaces legacy Note)
 *
 * We intentionally do NOT emit ASIDE or BlockQuote.  Both have inconsistent
 * screen-reader support and break the logical reading order; per a11y guidance,
 * indented / sidebar-style content is tagged as a plain paragraph so AT walks
 * it in the natural sequence.  If a region is purely decorative, mark it as an
 * Artifact at the emission site instead.
 *
 * The classifier is stateless and operates on a single page's paragraphs at a time
 * so it can be called from the existing per-page loop in {@link ITextTaggedPDF}.
 *
 * Usage:
 *   List<ClassifiedParagraph> classified =
 *       LayoutStructureClassifier.classify(paragraphs, pageNum, pageWidthIn, pageHeightIn);
 */
public final class LayoutStructureClassifier {

    // ── bullet / ordered-list detection ─────────────────────────────────────

    /** Bullet characters that open a list item. */
    private static final Pattern BULLET_PREFIX = Pattern.compile(
            "^[\\u2022\\u2023\\u25E6\\u2043\\u2219\\u25AA\\u25CF\\u25CB•◦▪▸‣\\-\\*] ");

    /** Single-letter ordered prefix ({@code "E. "}, {@code "M) "}, {@code "i: "}).
     *  Ambiguous with name initials — only treated as a list item when the
     *  paragraph has a neighbor LI on at least one side.  Multi-letter Romans
     *  ({@code "II."}, {@code "iii)"}), numeric prefixes ({@code "1.")}, and
     *  parens-wrapped numbers ({@code "(1)"}) are NOT considered ambiguous —
     *  they don't appear as name initials. */
    private static final Pattern AMBIGUOUS_LI_PREFIX = Pattern.compile("^[a-zA-Z][.):] ");

    /** Ordered prefixes: "1.", "1)", "(1)", "a.", "a)", "A.", "i.", "IV.", etc. */
    private static final Pattern ORDERED_PREFIX = Pattern.compile(
            "^(?:\\(\\d+\\)|\\d+[.):]|[a-zA-Z][.):]|[ivxlcdmIVXLCDM]{1,6}[.)]) ");

    // ── TOC entry: text containing 3+ leader dots and a trailing page number ─
    private static final Pattern TOC_ENTRY = Pattern.compile(
            ".*\\.{3,}\\s*\\d+\\s*$");

    // ── reference / bibliography entry ───────────────────────────────────────
    /** Bracket citation like [1], [12], [Smi99]. */
    private static final Pattern BRACKET_CITE = Pattern.compile(
            "^\\[\\w{1,10}\\]");

    /** Author-year: "Smith, J. (2020)" or "Smith 2020" at start of paragraph. */
    private static final Pattern AUTHOR_YEAR = Pattern.compile(
            "^[A-Z][a-zA-Z,. ]{2,40}\\(?\\d{4}\\)?[,.]");

    // ── headings that open a references / bibliography section ───────────────
    private static final Pattern REF_HEADING = Pattern.compile(
            "(?i)^(references|bibliography|works cited|literature cited)\\s*$");

    private LayoutStructureClassifier() {}

    // ── public API ───────────────────────────────────────────────────────────

    /**
     * Classifies paragraphs on a single page.
     *
     * @param paragraphs  Azure paragraphs for this page (already filtered to pageNum)
     * @param pageNum     1-based page number (used to extract bounding-region x)
     * @param pageWidthIn Page width in inches
     * @return List of {@link ClassifiedParagraph} in the same order as input
     */
    public static List<ClassifiedParagraph> classify(
            List<DocumentParagraph> paragraphs, int pageNum, double pageWidthIn) {

        if (paragraphs == null || paragraphs.isEmpty()) return Collections.emptyList();

        // Detect "References" heading to flip mode for subsequent paragraphs.
        boolean inReferences = false;

        List<ClassifiedParagraph> result = new ArrayList<>(paragraphs.size());

        for (DocumentParagraph para : paragraphs) {
            String azureRole = para.getRole() != null ? para.getRole().toString() : null;
            String content   = para.getContent() != null ? para.getContent().trim() : "";

            // Track when we enter the references section
            if (isHeading(azureRole) && REF_HEADING.matcher(content).matches()) {
                inReferences = true;
            }

            String role = determineRole(azureRole, content, inReferences);
            result.add(new ClassifiedParagraph(para, role));
        }

        // Second pass: demote single-letter LI candidates that are surrounded by
        // non-LI paragraphs.  "E. RODNEY HORNBAKE, MD …" sitting between two
        // ordinary roster lines is a name with an initial first name, not a list
        // item; only the ambiguous (single-letter) prefix is rechecked, so
        // bullets, multi-digit, and multi-letter Roman prefixes are unaffected.
        refineSingleLetterListItems(result);

        return result;
    }

    private static void refineSingleLetterListItems(List<ClassifiedParagraph> result) {
        int n = result.size();
        for (int i = 0; i < n; i++) {
            ClassifiedParagraph cp = result.get(i);
            if (!StandardRoles.LI.equals(cp.role)) continue;
            String content = cp.paragraph.getContent() != null
                    ? cp.paragraph.getContent().trim() : "";
            if (!AMBIGUOUS_LI_PREFIX.matcher(content).find()) continue;

            boolean prevIsLI = (i > 0) && StandardRoles.LI.equals(result.get(i - 1).role);
            boolean nextIsLI = (i + 1 < n) && StandardRoles.LI.equals(result.get(i + 1).role);
            if (prevIsLI || nextIsLI) continue;        // part of a list run — keep as LI

            // Isolated single-letter prefix — almost certainly a name initial.
            result.set(i, new ClassifiedParagraph(cp.paragraph, StandardRoles.P));
        }
    }

    // ── classification logic ─────────────────────────────────────────────────

    private static String determineRole(
            String azureRole, String content, boolean inReferences) {

        // Non-body Azure roles pass through unchanged (headings, captions, footnotes, …)
        if (!isBodyRole(azureRole)) {
            return mapAzureRole(azureRole);
        }

        // 1. List items (bullet or ordered)
        if (BULLET_PREFIX.matcher(content).find() || ORDERED_PREFIX.matcher(content).find()) {
            return StandardRoles.LI;
        }

        // 2. TOC entry
        if (TOC_ENTRY.matcher(content).matches()) {
            return StandardRoles.TOCI;
        }

        // 3. Bibliography / reference entry.
        // ISO 32005 + PDF/UA-2: BibEntry cannot be a direct Document child, and
        // several common grouping parents (Index, Sect, DocumentFragment) also
        // forbid it.  Emitting these as plain <P> keeps them readable in order
        // and avoids Table 5 containment failures (Document-BibEntry,
        // BibEntry-Formula).  Semantic BibEntry tagging is deferred until a
        // reliably allowed ancestor is always present.
        if (inReferences && !content.isEmpty()) {
            return StandardRoles.P;
        }
        if (BRACKET_CITE.matcher(content).find() || AUTHOR_YEAR.matcher(content).find()) {
            return StandardRoles.P;
        }

        // 4. Default body paragraph.  Indented content (sidebars, callouts,
        //    block quotes) is intentionally left as plain P so screen readers
        //    follow the natural reading order.
        return StandardRoles.P;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** True for roles that Azure returns as plain paragraph text (null = P, or "body"). */
    private static boolean isBodyRole(String azureRole) {
        if (azureRole == null) return true;
        return switch (azureRole) {
            case "title", "sectionHeading", "heading",
                 "footnote", "caption", "formula", "code",
                 "pageNumber", "pageHeader", "pageFooter" -> false;
            default -> true;
        };
    }

    private static boolean isHeading(String azureRole) {
        if (azureRole == null) return false;
        return switch (azureRole) {
            case "title", "sectionHeading", "heading" -> true;
            default -> false;
        };
    }

    /** Maps Azure non-body roles to PDF StandardRoles strings. */
    static String mapAzureRole(String azureRole) {
        if (azureRole == null) return StandardRoles.P;
        return switch (azureRole) {
            case "title"          -> StandardRoles.H1;
            case "sectionHeading" -> StandardRoles.H2;
            case "heading"        -> StandardRoles.H3;
            case "footnote"       -> StandardRoles.FENOTE;
            case "caption"        -> StandardRoles.CAPTION;
            case "formula"        -> StandardRoles.FORMULA;
            case "code"           -> StandardRoles.CODE;
            case "pageNumber", "pageHeader", "pageFooter" -> null; // artifact — skip
            default               -> StandardRoles.P;
        };
    }

    // ── result type ──────────────────────────────────────────────────────────

    /** A paragraph paired with its resolved PDF role (null = skip as artifact). */
    public static final class ClassifiedParagraph {
        public final DocumentParagraph paragraph;
        /** PDF StandardRoles string, or null to skip (artifact). */
        public final String role;

        ClassifiedParagraph(DocumentParagraph paragraph, String role) {
            this.paragraph = paragraph;
            this.role = role;
        }
    }
}
