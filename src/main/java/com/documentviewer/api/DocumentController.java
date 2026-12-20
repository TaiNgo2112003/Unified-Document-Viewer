package com.documentviewer.api;

import com.documentviewer.application.DocumentAggregationService;
import com.documentviewer.domain.SearchResult;
import com.documentviewer.domain.DossierDetails;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.documentviewer.domain.SearchStatus;
import com.documentviewer.domain.Vin;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public class DocumentController {
    private final DocumentAggregationService aggregation;

    public DocumentController(DocumentAggregationService aggregation) {
        this.aggregation = aggregation;
    }

    @GetMapping("/api/v1/vehicles/{vin}/documents")
    public ResponseEntity<SearchResponse> documents(
            @PathVariable String vin, @RequestAttribute(RequestContextFilter.REQUEST_ID) UUID requestId
    ) {
        SearchResult result = aggregation.search(Vin.normalize(vin), requestId);
        return ResponseEntity.status(status(result)).body(SearchResponse.from(result));
    }

    @GetMapping("/api/v1/vehicles/{vin}/dossier")
    public ResponseEntity<DossierResponse> dossier(
            @PathVariable String vin, @RequestAttribute(RequestContextFilter.REQUEST_ID) UUID requestId
    ) {
        SearchResult result = aggregation.searchDossier(Vin.normalize(vin), requestId);
        return ResponseEntity.status(status(result)).body(new DossierResponse(SearchResponse.from(result), result.dossier()));
    }

    private static HttpStatus status(SearchResult result) {
        if (result.status() == SearchStatus.FAILED) {
            return result.allTimedOut() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        }
        return HttpStatus.OK;
    }

    public record DossierResponse(@JsonUnwrapped SearchResponse search, @JsonUnwrapped DossierDetails details) {
    }
}
