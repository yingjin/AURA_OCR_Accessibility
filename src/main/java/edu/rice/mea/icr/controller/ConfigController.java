package edu.rice.mea.icr.controller;

import edu.rice.mea.icr.service.AuraServiceCatalog;
import edu.rice.mea.icr.service.DocIntelligenceProperties;
import edu.rice.mea.icr.service.FigureAltTextService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Public UI configuration for authenticated clients (Services tab visibility, etc.).
 */
@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final DocIntelligenceProperties properties;
    private final FigureAltTextService figureAltTextService;

    public ConfigController(DocIntelligenceProperties properties, FigureAltTextService figureAltTextService) {
        this.properties = properties;
        this.figureAltTextService = figureAltTextService;
    }

    /**
     * Lists every registered service and which ids are shown in the Services tab dropdown.
     * Configure via {@code doci.ui.display-services} (comma-separated) in application.properties.
     */
    @GetMapping("/services")
    public ResponseEntity<Map<String, Object>> services() {
        List<String> displayIds = AuraServiceCatalog.resolveDisplayServiceIds(
                properties.getUi().getDisplayServices());

        List<Map<String, Object>> all = new ArrayList<>();
        for (AuraServiceCatalog.ServiceInfo s : AuraServiceCatalog.allServices()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.id());
            row.put("label", s.label());
            row.put("legacy", s.legacy());
            all.add(row);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("allServices", all);
        body.put("displayServices", displayIds);
        return ResponseEntity.ok(body);
    }

    /**
     * Vision LLM providers available for figure alt text (OpenAI / Gemini / Claude).
     * Does not expose API keys — only whether each provider is configured and suggested models.
     */
    @GetMapping("/alt-text")
    public ResponseEntity<Map<String, Object>> altText() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("defaultProvider", figureAltTextService.defaultProviderId());
        body.put("anyConfigured", figureAltTextService.anyConfigured());
        body.put("providers", figureAltTextService.listProvidersForUi());
        return ResponseEntity.ok(body);
    }
}
