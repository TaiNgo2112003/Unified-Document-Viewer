package com.documentviewer.integration;

import com.documentviewer.config.UpstreamProperties;
import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.Source;
import com.documentviewer.domain.SourceResult;
import com.documentviewer.domain.SourceStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

@Component
public class UpstreamHttpClient {
    private static final Logger log = LoggerFactory.getLogger(UpstreamHttpClient.class);
    private final HttpClient client;
    private final UpstreamProperties properties;
    private final MeterRegistry metrics;

    public UpstreamHttpClient(HttpClient client, UpstreamProperties properties, MeterRegistry metrics) {
        this.client = client;
        this.properties = properties;
        this.metrics = metrics;
    }

    public CompletableFuture<SourceResult> fetch(
            Source source, URI uri, UUID requestId, Function<String, List<DocumentMetadata>> parse
    ) {
        return fetchValue(source, uri, requestId, parse).thenApply(outcome ->
                outcome.status() == SourceStatus.SUCCESS
                        ? SourceResult.success(source, outcome.durationMs(), outcome.value())
                        : SourceResult.failure(source, outcome.status(), outcome.errorCode(), outcome.durationMs()));
    }

    public <T> CompletableFuture<Outcome<T>> fetchValue(
            Source source, URI uri, UUID requestId, Function<String, T> parse
    ) {
        long started = System.nanoTime();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(properties.requestTimeout())
                .header("Accept", "application/json")
                .header("X-Request-ID", requestId.toString())
                .GET().build();
        CompletableFuture<HttpResponse<String>> transport =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        return transport.thenApply(response -> {
                    if (response.statusCode() != 200) {
                        return new Outcome<T>(SourceStatus.ERROR, "UPSTREAM_HTTP_ERROR", null, 0);
                    }
                    return new Outcome<>(SourceStatus.SUCCESS, null, parse.apply(response.body()), 0);
                })
                .orTimeout(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .handle((result, failure) -> {
                    long duration = elapsedMs(started);
                    Outcome<T> completed;
                    if (failure == null) {
                        completed = new Outcome<>(result.status(), result.errorCode(), result.value(), duration);
                    } else {
                        Throwable cause = unwrap(failure);
                        if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
                            transport.cancel(true);
                            completed = new Outcome<>(SourceStatus.TIMEOUT, "UPSTREAM_TIMEOUT", null, duration);
                        } else if (cause instanceof UpstreamDocuments.InvalidResponseException) {
                            completed = new Outcome<>(SourceStatus.ERROR, "UPSTREAM_INVALID_RESPONSE", null, duration);
                        } else {
                            completed = new Outcome<>(SourceStatus.ERROR, "UPSTREAM_UNAVAILABLE", null, duration);
                        }
                    }
                    metrics.timer("document.source.duration", "source", source.name(), "status", completed.status().name())
                            .record(duration, TimeUnit.MILLISECONDS);
                    log.info("upstream_completed requestId={} source={} status={} durationMs={} errorCode={}",
                            requestId, source, completed.status(), duration, completed.errorCode());
                    return completed;
                });
    }

    public record Outcome<T>(SourceStatus status, String errorCode, T value, long durationMs) {
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
