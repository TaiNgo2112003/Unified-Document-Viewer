package com.documentviewer.application;

public class SearchUnavailableException extends RuntimeException {
    private final String code;

    public SearchUnavailableException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
