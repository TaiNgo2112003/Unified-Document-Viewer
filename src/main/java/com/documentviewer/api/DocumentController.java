package com.documentviewer.api;

import com.documentviewer.application.DocumentAggregationService;
import com.documentviewer.domain.SearchResult;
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
        HttpStatus httpStatus = HttpStatus.OK;
        if (result.status() == SearchStatus.FAILED) {
            httpStatus = result.allTimedOut() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        }
        return ResponseEntity.status(httpStatus).body(SearchResponse.from(result));
    }
}
