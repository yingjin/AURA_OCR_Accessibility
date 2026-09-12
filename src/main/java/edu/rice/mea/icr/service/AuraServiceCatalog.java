package edu.rice.mea.icr.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Canonical list of AURA service ids and display labels.
 * Used for UI configuration ({@code doci.ui.display-services}) and the
 * {@code /api/config/services} endpoint.
 */
public final class AuraServiceCatalog {

    public record ServiceInfo(String id, String label, boolean legacy) {}

    private static final List<ServiceInfo> ALL = List.of(
            new ServiceInfo("runPipeline", "Run AURA Pipeline", false),
            new ServiceInfo("getOCR", "Get OCR", false),
            new ServiceInfo("getSearchablePDF", "Get AURA Searchable PDF", false),
            new ServiceInfo("getAzureSearchablePDF", "Get Azure Searchable PDF", false),
            new ServiceInfo("getLayoutJson", "Get Layout JSON", false),
            new ServiceInfo("enhanceLayoutJsonWithMathpixIfPossible", "Enhance Layout JSON (Mathpix)", false),
            new ServiceInfo("taggingPdf", "Get Accessible PDF (PDF/UA-2)", false),
            new ServiceInfo("exportPageText", "Export Page Text (ZIP)", false),
            new ServiceInfo("generateAccessibilityReport", "Generate Accessibility Report", false),
            new ServiceInfo("loadToDB", "Load to DB", false),
            new ServiceInfo("detectDigitalBorn", "Detect digital-born PDFs (CSV)", false),
            new ServiceInfo("mathpixJsonService", "Upload & Mathpix JSON", false),
            // Legacy — still valid for grants/usage_log but hidden from the Services tab by default
            new ServiceInfo("upload", "Upload & OCR (legacy)", true),
            new ServiceInfo("uploadLayoutJson", "Upload & Get Layout JSON (legacy)", true),
            new ServiceInfo("uploadSearchablePDF", "Upload Searchable PDF (legacy)", true)
    );

    private static final Map<String, ServiceInfo> BY_ID = new LinkedHashMap<>();

    static {
        for (ServiceInfo s : ALL) {
            BY_ID.put(s.id(), s);
        }
    }

    private AuraServiceCatalog() {}

    public static List<ServiceInfo> allServices() {
        return ALL;
    }

    public static List<ServiceInfo> uiSelectableServices() {
        List<ServiceInfo> out = new ArrayList<>();
        for (ServiceInfo s : ALL) {
            if (!s.legacy()) {
                out.add(s);
            }
        }
        return out;
    }

    public static boolean isKnown(String id) {
        return id != null && BY_ID.containsKey(id);
    }

    public static String labelFor(String id) {
        ServiceInfo s = BY_ID.get(id);
        return s != null ? s.label() : id;
    }

    /** Default Services-tab list when {@code doci.ui.display-services} is unset. */
    public static List<String> defaultDisplayServiceIds() {
        return uiSelectableServices().stream().map(ServiceInfo::id).toList();
    }

    /**
     * Resolves configured ids: keeps only known non-legacy services, preserves config order.
     * Falls back to {@link #defaultDisplayServiceIds()} when config is empty.
     */
    public static List<String> resolveDisplayServiceIds(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return defaultDisplayServiceIds();
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (String id : configured) {
            if (id == null || id.isBlank()) continue;
            String trimmed = id.trim();
            ServiceInfo info = BY_ID.get(trimmed);
            if (info == null || info.legacy() || seen.contains(trimmed)) continue;
            seen.add(trimmed);
            out.add(trimmed);
        }
        return out.isEmpty() ? defaultDisplayServiceIds() : out;
    }
}
