package com.documentviewer.domain;

import java.util.Locale;
import java.util.regex.Pattern;

public final class Vin {
    private static final Pattern VALID_FORMAT = Pattern.compile("[A-HJ-NPR-Za-hj-npr-z0-9]{17}");

    private Vin() {
    }

    public static String normalize(String input) {
        String trimmed = input.strip();
        if (!VALID_FORMAT.matcher(trimmed).matches()) {
            throw new InvalidVinException();
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    public static final class InvalidVinException extends RuntimeException {
        public InvalidVinException() {
            super("VIN must contain 17 valid characters.");
        }
    }
}
