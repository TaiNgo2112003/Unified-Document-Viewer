package com.documentviewer.config;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.upstreams")
public record UpstreamProperties(
        URI salesBaseUrl,
        URI serviceBaseUrl,
        URI registryBaseUrl,
        Duration connectTimeout,
        Duration requestTimeout
) {
    public UpstreamProperties {
        validateUrl(salesBaseUrl);
        validateUrl(serviceBaseUrl);
        validateUrl(registryBaseUrl);
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()
                || requestTimeout == null || requestTimeout.toMillis() < 1) {
            throw new IllegalArgumentException("Upstream timeouts must be positive.");
        }
    }

    private static void validateUrl(URI url) {
        if (url == null || url.getHost() == null
                || !("http".equals(url.getScheme()) || "https".equals(url.getScheme()))) {
            throw new IllegalArgumentException("Upstream base URLs must be absolute HTTP or HTTPS URLs.");
        }
    }
}
