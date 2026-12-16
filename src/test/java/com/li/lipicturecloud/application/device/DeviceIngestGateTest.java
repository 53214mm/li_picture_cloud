package com.li.lipicturecloud.application.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.config.DeviceProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;

class DeviceIngestGateTest {
    private static final int MAX = 2 * 1024 * 1024;
    private final ObjectMapper json = new ObjectMapper();
    private final DeviceIngestGate gate = gate(MAX, 4);

    private DeviceIngestGate gate(int max, int permits) {
        return new DeviceIngestGate(new DeviceProperties(true, Duration.ofMinutes(10), permits, max), json);
    }

    // Simulate headers without allocating any upload. Fail on both servlet body access paths.
    private MockHttpServletRequest request(long size) {
        var request = new MockHttpServletRequest("POST", "/api/device/assets") {
            @Override public long getContentLengthLong() { return size; }
            @Override public ServletInputStream getInputStream() { throw new AssertionError("body accessed"); }
            @Override public java.io.BufferedReader getReader() { throw new AssertionError("reader accessed"); }
        };
        request.setContextPath("/api");
        request.setContentType("application/json; charset=utf-8");
        return request;
    }

    private void passes(DeviceIngestGate filter, MockHttpServletRequest request) throws Exception {
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(request);
    }

    private MockHttpServletResponse rejects(DeviceIngestGate filter, MockHttpServletRequest request,
                                              int status, String message) throws Exception {
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/json");
        var result = json.readTree(response.getContentAsByteArray());
        assertThat(result.path("code").asInt()).isEqualTo(status * 100);
        assertThat(result.path("message").asText()).isEqualTo(message);
        return response;
    }

    @Test void otherPathsPassThrough() throws Exception {
        var lookup = request(-1);
        lookup.setRequestURI("/api/device/assets/lookup");
        passes(gate, lookup);
        var get = request(-1);
        get.setMethod("GET");
        passes(gate, get);
        get.setRequestURI("/api/device/me");
        passes(gate, get);
    }

    @Test void missingContentLengthIs411() throws Exception {
        var chunked = request(-1);
        chunked.addHeader("Transfer-Encoding", "chunked");
        chunked.setContentType(null);
        rejects(gate, chunked, 411, "LENGTH_REQUIRED");
    }

    @Test void oversizedIs413() throws Exception {
        rejects(gate, request(MAX + 1L), 413, "BODY_TOO_LARGE");
        rejects(gate, request(Long.MAX_VALUE), 413, "BODY_TOO_LARGE");
    }

    @Test void exactlyMaxIsAllowed() throws Exception {
        passes(gate, request(MAX));
        passes(gate(MAX * 2, 4), request(MAX * 2));
        var plain = request(1);
        plain.setContentType("application/json");
        passes(gate, plain);
    }

    @Test void wrongContentTypeIs415() throws Exception {
        for (String type : new String[]{null, "text/plain", "application/jsonp", "application/*", "not-json"}) {
            var bad = request(2);
            bad.setContentType(type);
            rejects(gate, bad, 415, "UNSUPPORTED_MEDIA_TYPE");
        }
    }

    @Test void fifthConcurrentRequestIs429WithRetryAfter() throws Exception {
        var entered = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        FilterChain wait = (req, res) -> {
            entered.countDown();
            try {
                if (!release.await(10, SECONDS)) throw new AssertionError("not released");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        };
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = new java.util.ArrayList<Future<Void>>();
            try {
                for (int i = 0; i < 4; i++) futures.add(pool.submit(() -> {
                    gate.doFilter(request(1), new MockHttpServletResponse(), wait);
                    return null;
                }));
                assertThat(entered.await(5, SECONDS)).isTrue();
                var response = rejects(gate, request(1), 429, "BUSY");
                assertThat(response.getHeader("Retry-After")).isEqualTo("5");
                var lookup = request(1);
                lookup.setRequestURI("/api/device/assets/lookup");
                passes(gate, lookup);
            } finally { release.countDown(); }
            for (var future : futures) future.get(5, SECONDS);
        }
        passes(gate, request(1));
    }

    @Test void permitIsReleasedWhenChainThrows() throws Exception {
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> gate.doFilter(request(1), new MockHttpServletResponse(),
                    (req, res) -> { throw new IOException("test"); })).isInstanceOf(IOException.class);
        }
        passes(gate, request(1));
    }

    @Test void rejectionDoesNotReadBody() throws Exception {
        var single = gate(MAX, 1);
        single.doFilter(request(1), new MockHttpServletResponse(), (req, res) -> {
            try {
                rejects(single, request(MAX + 1), 413, "BODY_TOO_LARGE");
                rejects(single, request(1), 429, "BUSY");
            } catch (Exception ex) { throw new AssertionError(ex); }
        });
    }
}
