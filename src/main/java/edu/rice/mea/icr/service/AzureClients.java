package edu.rice.mea.icr.service;

import com.azure.core.http.HttpClient;
import com.azure.core.http.netty.NettyAsyncHttpClientBuilder;

import java.time.Duration;

/**
 * Shared Azure SDK {@link HttpClient} configured with multi-minute timeouts.
 *
 * Default Netty/Azure timeouts (60 s response, 60 s read, 60 s write) are too
 * short for our use case — uploading a 20–100 MB scanned PDF to Document
 * Intelligence over WAN routinely takes longer than 60 s, the SDK's retry
 * policy then burns through its 3 attempts, and the operation fails with
 * {@code Channel response timed out after 60000 milliseconds}.
 *
 * One process-wide instance is reused for all Document Intelligence calls so
 * we don't allocate a fresh Netty event loop per request.
 */
public final class AzureClients {

    // Per-request timeouts.  Semantics from Azure Core / Netty:
    //   connectTimeout  — TCP handshake to the Azure endpoint
    //   writeTimeout    — max idle time between body-write events during upload
    //   responseTimeout — request-fully-sent → first byte of response
    //   readTimeout     — max idle time between successive response bytes
    //
    // The default (60 s response) trips on large scans because Azure Doc
    // Intelligence holds the connection while it validates / queues the job.
    // 30 minutes is generous even for a 600+-page scanned document; if you
    // still see "Channel response timed out", the bottleneck is almost
    // certainly outside this code (corporate proxy, Azure region capacity,
    // or the document is genuinely larger than the service supports).
    private static final HttpClient HTTP_CLIENT = new NettyAsyncHttpClientBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .writeTimeout(Duration.ofMinutes(30))
            .responseTimeout(Duration.ofMinutes(30))
            .readTimeout(Duration.ofMinutes(30))
            .build();

    private AzureClients() {}

    public static HttpClient longTimeoutHttpClient() {
        return HTTP_CLIENT;
    }
}
