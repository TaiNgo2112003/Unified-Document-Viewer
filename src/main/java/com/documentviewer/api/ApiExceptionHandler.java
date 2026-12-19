package com.documentviewer.api;

import com.documentviewer.application.SearchUnavailableException;
import com.documentviewer.domain.Vin;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.UUID;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(Vin.InvalidVinException.class)
    ResponseEntity<ApiError> invalidVin(Vin.InvalidVinException exception,
                                       HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(new ApiError(requestId(request), "INVALID_VIN", exception.getMessage()));
    }

    @ExceptionHandler(SearchUnavailableException.class)
    ResponseEntity<ApiError> unavailable(SearchUnavailableException exception,
                                         HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError(requestId(request), exception.code(), exception.getMessage()));
    }

    private UUID requestId(HttpServletRequest request) {
        return (UUID) request.getAttribute(RequestContextFilter.REQUEST_ID);
    }

    record ApiError(UUID requestId, String code, String message) {
    }
}
