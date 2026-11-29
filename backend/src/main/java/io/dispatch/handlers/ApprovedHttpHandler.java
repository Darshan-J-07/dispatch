package io.dispatch.handlers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dispatch.DispatchSettings;
import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
class ApprovedHttpHandler implements JobHandler {
    private final Map<String, URI> targets;
    private final ObjectMapper json;
    private final CloseableHttpClient client;

    ApprovedHttpHandler(DispatchSettings settings, ObjectMapper json) {
        this.json = json;
        deadlines.setRemoveOnCancelPolicy(true);
        Map<String, URI> approved = new HashMap<>();
        for (String item : settings.httpTargets().split(",")) {
            if (item.isBlank()) continue;
            String[] parts = item.strip().split("=", 2);
            if (parts.length != 2 || !parts[0].matches("[a-z0-9-]{1,32}")) throw new IllegalArgumentException("Invalid approved HTTP target");
            URI uri = URI.create(parts[1]);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                    || !uri.getHost().matches("(?i)[a-z0-9-]+(?:\\.[a-z0-9-]+)+")
                    || !Character.isLetter(uri.getHost().charAt(uri.getHost().lastIndexOf('.') + 1))
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || approved.putIfAbsent(parts[0], uri) != null) {
                throw new IllegalArgumentException("Approved HTTP targets require unique aliases and HTTPS endpoints");
            }
        }
        this.targets = Map.copyOf(approved);
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(8).setMaxConnPerRoute(4)
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(2))
                        .setSocketTimeout(Timeout.ofSeconds(2)).build())
                .setDnsResolver(new SystemDefaultDnsResolver() {
                    @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                        InetAddress[] addresses = Arrays.stream(super.resolve(host)).filter(ApprovedHttpHandler::publicAddress).toArray(InetAddress[]::new);
                        if (addresses.length == 0) {
                            throw new UnknownHostException("Endpoint does not resolve to a supported public address");
                        }
                        return addresses;
                    }
                }).build();
        client = HttpClients.custom().setConnectionManager(manager).disableRedirectHandling()
                .disableAutomaticRetries().disableCookieManagement().disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofSeconds(1))
                        .setResponseTimeout(Timeout.ofSeconds(2)).build()).build();
    }

    // Restrict to public IPv4. The same checked addresses are handed to the socket connector.
    static boolean publicAddress(InetAddress address) {
        if (address.getAddress().length != 4 || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int a = Byte.toUnsignedInt(bytes[0]);
        int b = Byte.toUnsignedInt(bytes[1]);
        int c = Byte.toUnsignedInt(bytes[2]);
        return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 192 && b == 0 && (c == 0 || c == 2))
                && !(a == 192 && b == 88 && c == 99)
                && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113);
    }

    @Override public String name() { return "http-get"; }

    @Override public void validate(JsonNode input) {
        String target = BuiltInHandlers.text(input, "target", 32);
        if (!targets.containsKey(target)) throw new Rejected("HTTP target is not configured");
    }

    @Override public JsonNode execute(JsonNode input, Context context) throws Exception {
        HttpGet request = new HttpGet(targets.get(input.path("target").asText()));
        // Abort a trickling response after a fixed total budget as well as socket idle timeouts.
        try (var timer = new Deadline(request)) {
            return client.execute(request, response -> {
                int status = response.getCode();
                if (status == 429 || status >= 500) throw new Retryable("Approved endpoint is temporarily unavailable");
                if (status < 200 || status >= 300) throw new Rejected("Approved endpoint returned an unsuccessful status");
                var entity = response.getEntity();
                byte[] bytes;
                if (entity == null) {
                    bytes = new byte[0];
                } else {
                    if (entity.getContentLength() > 32768) {
                        request.cancel();
                        throw new Rejected("HTTP response exceeds size limit");
                    }
                    try (var body = entity.getContent()) {
                        bytes = body.readNBytes(32769);
                        if (bytes.length > 32768) {
                            request.cancel();
                            throw new Rejected("HTTP response exceeds size limit");
                        }
                    }
                }
                try {
                    String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    return json.createObjectNode().put("status", status).put("bytes", bytes.length).put("sha256", digest);
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new IllegalStateException(e);
                }
            });
        } catch (UnknownHostException e) {
            throw new Rejected("Approved endpoint address could not be validated");
        } catch (IOException e) {
            throw new Retryable("Approved endpoint could not be reached");
        }
    }

    private final ScheduledThreadPoolExecutor deadlines =
            new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("http-deadlines").factory());

    private final class Deadline implements AutoCloseable {
        private final Future<?> cancellation;

        Deadline(HttpGet request) {
            cancellation = deadlines.schedule(() -> request.cancel(), 5, TimeUnit.SECONDS);
        }

        @Override public void close() { cancellation.cancel(false); }
    }

    @PreDestroy void close() throws IOException {
        deadlines.shutdownNow();
        client.close();
    }
}
