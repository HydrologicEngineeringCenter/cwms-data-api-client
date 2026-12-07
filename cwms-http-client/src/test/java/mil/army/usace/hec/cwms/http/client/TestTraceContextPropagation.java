/*
 * MIT License
 *
 * Copyright (c) 2026 Hydrologic Engineering Center
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package mil.army.usace.hec.cwms.http.client;

import okhttp3.Request;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TestTraceContextPropagation {
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String OTHER_TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String PARENT_ID = "00f067aa0ba902b7";

    @Test
    void replacesCallerTraceAndDropsTracestate() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse());
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", "00-" + TRACE_ID + "-" + PARENT_ID + "-01")
                    .addQueryHeader("tracestate", "vendor=value");

            try (HttpRequestResponse ignored = builder.get().execute()) {
                RecordedRequest request = server.takeRequest();
                assertValidTraceparent(request.getHeader("traceparent"));
                String[] traceparent = request.getHeader("traceparent").split("-");
                assertEquals("00", traceparent[0]);
                assertNotEquals(TRACE_ID, traceparent[1]);
                assertNotEquals(PARENT_ID, traceparent[2]);
                assertEquals("00", traceparent[3]);
                assertNull(request.getHeader("tracestate"));
            }
        }
    }

    @Test
    void generatesValidContextWhenCallerProvidesNone() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse());
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build());

            try (HttpRequestResponse ignored = builder.get().execute()) {
                RecordedRequest request = server.takeRequest();
                assertValidTraceparent(request.getHeader("traceparent"));
                assertNull(request.getHeader("tracestate"));
            }
        }
    }

    @Test
    void replacesMalformedContextAndDropsStaleTracestate() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse());
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", "invalid")
                    .addQueryHeader("tracestate", "vendor=stale");

            try (HttpRequestResponse ignored = builder.get().execute()) {
                RecordedRequest request = server.takeRequest();
                assertValidTraceparent(request.getHeader("traceparent"));
                assertNull(request.getHeader("tracestate"));
            }
        }
    }

    @Test
    void allZeroTraceIdStartsNewTraceAndDropsTracestate() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse());
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", "00-00000000000000000000000000000000-" + PARENT_ID + "-01")
                    .addQueryHeader("tracestate", "vendor=stale");
            try (HttpRequestResponse response = builder.get().execute()) {
                RecordedRequest request = server.takeRequest();
                String traceId = traceIdFrom(request);
                assertNotEquals("00000000000000000000000000000000", traceId);
                assertNull(request.getHeader("tracestate"));
                assertEquals(traceId, response.getTraceId());
            }
        }
    }

    @Test
    void preservesContextAcrossRedirects() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(307).addHeader("Location", "/redirected"));
            server.enqueue(new MockResponse());
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", "00-" + TRACE_ID + "-" + PARENT_ID + "-01");

            try (HttpRequestResponse ignored = builder.get().execute()) {
                RecordedRequest first = server.takeRequest();
                RecordedRequest second = server.takeRequest();
                assertValidTraceparent(first.getHeader("traceparent"));
                assertValidTraceparent(second.getHeader("traceparent"));
                assertEquals(first.getHeader("traceparent"), second.getHeader("traceparent"));
                assertNotEquals(TRACE_ID, first.getHeader("traceparent").split("-")[1]);
            }
        }
    }

    @Test
    void preservesContextAcrossAuthenticationRetry() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(401));
            server.enqueue(new MockResponse());
            server.start();
            AtomicInteger keyRequests = new AtomicInteger();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(new ApiConnectionInfoBuilder(
                    server.url("/").toString()).withAuthorizationKeyProvider(
                    () -> keyRequests.incrementAndGet() == 1 ? "Bearer initial" : "Bearer refreshed").build())
                    .addQueryHeader("traceparent", "00-" + TRACE_ID + "-" + PARENT_ID + "-01");

            try (HttpRequestResponse ignored = builder.get().execute()) {
                RecordedRequest first = server.takeRequest();
                RecordedRequest second = server.takeRequest();
                assertEquals(first.getHeader("traceparent"), second.getHeader("traceparent"));
                assertNotEquals(TRACE_ID, second.getHeader("traceparent").split("-")[1]);
                assertEquals("Bearer initial", first.getHeader("Authorization"));
                assertEquals("Bearer refreshed", second.getHeader("Authorization"));
            }
        }
    }

    @Test
    void concurrentActiveContextsRemainIsolated() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse());
            server.enqueue(new MockResponse());
            server.start();
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Future<?> first = executor.submit(() -> executeWithContext(server, TRACE_ID));
                Future<?> second = executor.submit(() -> executeWithContext(server, OTHER_TRACE_ID));
                first.get();
                second.get();

                RecordedRequest firstRequest = server.takeRequest();
                RecordedRequest secondRequest = server.takeRequest();
                Set<String> traceIds = new HashSet<>();
                traceIds.add(traceIdFrom(firstRequest));
                traceIds.add(traceIdFrom(secondRequest));
                assertEquals(2, traceIds.size());
                assertFalse(traceIds.contains(TRACE_ID));
                assertFalse(traceIds.contains(OTHER_TRACE_ID));
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private static void executeWithContext(MockWebServer server, String traceId) {
        try (HttpRequestResponse ignoredResponse = new HttpRequestBuilderImpl(
                new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                .addQueryHeader("traceparent", "00-" + traceId + "-" + PARENT_ID + "-00").get().execute()) {
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void assertValidTraceparent(String traceparent) {
        assertNotNull(traceparent);
        String[] parts = traceparent.split("-");
        assertEquals(4, parts.length);
        assertEquals("00", parts[0]);
        assertTrue(parts[1].matches("[0-9a-f]{32}") && !parts[1].matches("0{32}"));
        assertTrue(parts[2].matches("[0-9a-f]{16}") && !parts[2].matches("0{16}"));
        assertTrue(parts[3].matches("[0-9a-f]{2}"));
    }

    private static String traceIdFrom(RecordedRequest request) {
        String traceparent = request.getHeader("traceparent");
        assertValidTraceparent(traceparent);
        return traceparent.split("-")[1];
    }
}