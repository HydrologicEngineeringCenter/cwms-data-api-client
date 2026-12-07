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

import mil.army.usace.hec.cwms.http.client.request.CancellableHttpRequest;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ProtocolException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class TestTraceRequestLoggingAndFailures {
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String PARENT_ID = "00f067aa0ba902b7";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + PARENT_ID + "-01";

    @Test
    void logsSanitizedRequestAtFineAndCorrelatesTheServerHeader() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("response-secret"));
            server.start();
            HttpUrl apiRoot = server.url("/destination").newBuilder()
                    .username("username-secret")
                    .password("password-secret")
                    .build();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(apiRoot.toString()).build())
                    .addQueryParameter("token", "query-secret")
                    .addQueryHeader("traceparent", TRACEPARENT)
                    .addQueryHeader("X-Private", "header-secret");
            Logger logger = Logger.getLogger(HttpRequestBuilderImpl.class.getName());
            Level previousLevel = logger.getLevel();
            boolean previousParentHandlers = logger.getUseParentHandlers();
            List<LogRecord> records = new ArrayList<>();
            Handler handler = new Handler() {
                @Override
                public void publish(LogRecord record) {
                    records.add(record);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.FINE);
            logger.addHandler(handler);
            try {
                try (HttpRequestResponse ignored = builder.post().withBody("request-body-secret")
                        .withMediaType("text/plain").execute()) {
                    RecordedRequest request = server.takeRequest();
                    LogRecord requestLog = records.stream()
                            .filter(record -> record.getMessage().contains("POST"))
                            .findFirst().orElseThrow();
                    String message = requestLog.getMessage();
                    assertEquals(Level.FINE, requestLog.getLevel());
                    assertTrue(message.contains("POST"));
                    assertTrue(message.contains("/destination"));
                    assertTrue(message.contains(traceIdFrom(request)));
                    assertFalse(message.contains("username-secret"));
                    assertFalse(message.contains("password-secret"));
                    assertFalse(message.contains("query-secret"));
                    assertFalse(message.contains("header-secret"));
                    assertFalse(message.contains("response-secret"));
                    assertFalse(message.contains("request-body-secret"));
                    assertNotEquals(TRACE_ID, traceIdFrom(request));
                }
            } finally {
                logger.removeHandler(handler);
                logger.setLevel(previousLevel);
                logger.setUseParentHandlers(previousParentHandlers);
            }
        }
    }

    @Test
    void doesNotEmitFineRecordWhenFineIsDisabled() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse());
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build());
            Logger logger = Logger.getLogger(HttpRequestBuilderImpl.class.getName());
            Level previousLevel = logger.getLevel();
            boolean previousParentHandlers = logger.getUseParentHandlers();
            List<LogRecord> records = new ArrayList<>();
            Handler handler = new Handler() {
                @Override
                public void publish(LogRecord record) {
                    records.add(record);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.INFO);
            logger.addHandler(handler);
            try (HttpRequestResponse ignored = builder.get().execute()) {
                assertTrue(records.isEmpty());
            } finally {
                logger.removeHandler(handler);
                logger.setLevel(previousLevel);
                logger.setUseParentHandlers(previousParentHandlers);
            }
        }
    }

    @Test
    void typedHttpFailureUsesMarkerWithoutChangingMessage() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(404).setBody("not found"));
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", TRACEPARENT);

            NoDataFoundException exception = assertThrows(NoDataFoundException.class,
                    () -> executeExpectingFailure(builder));
            assertNotEquals(TRACE_ID, TraceIdMarker.find(exception).orElseThrow());
            assertTrue(Arrays.stream(exception.getSuppressed()).anyMatch(TraceIdMarker.class::isInstance));
            assertFalse(exception.getMessage().contains(TraceIdMarker.find(exception).orElseThrow()));
            assertEquals(404, exception.getErrorCode());
            assertEquals("not found", exception.getResponseBody().orElseThrow());
        }
    }

    @Test
    void everyHttpFailureTypeUsesMarkerAndPreservesMetadata() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(404));
            server.enqueue(new MockResponse().setResponseCode(401));
            server.enqueue(new MockResponse().setResponseCode(409));
            server.enqueue(new MockResponse().setResponseCode(418));
            server.start();
            int[] statusCodes = {404, 401, 409, 418};
            Class<?>[] exceptionTypes = {
                    NoDataFoundException.class,
                    UnauthorizedException.class,
                    DataAlreadyExistsException.class,
                    CwmsHttpResponseException.class
            };

            for (int i = 0; i < statusCodes.length; i++) {
                HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                        new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                        .addQueryHeader("traceparent", TRACEPARENT);
                CwmsHttpResponseException exception = assertThrows(CwmsHttpResponseException.class,
                        () -> executeExpectingFailure(builder));
                assertEquals(exceptionTypes[i], exception.getClass());
                assertNotEquals(TRACE_ID, TraceIdMarker.find(exception).orElseThrow());
                assertTrue(Arrays.stream(exception.getSuppressed()).anyMatch(TraceIdMarker.class::isInstance));
                assertFalse(exception.getMessage().contains(TraceIdMarker.find(exception).orElseThrow()));
                assertEquals(statusCodes[i], exception.getErrorCode());
                assertEquals(TraceIdMarker.find(exception).orElseThrow(), traceIdFrom(server.takeRequest()));
            }
        }
    }

    @Test
    void rejectedAuthenticationRetryLogsRequestTrace() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(401));
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(new ApiConnectionInfoBuilder(
                    server.url("/").toString()).withAuthorizationKeyProvider(() -> "Bearer unchanged").build())
                    .addQueryHeader("traceparent", TRACEPARENT);
            Logger logger = Logger.getLogger(SimpleAuthHeaderAuthenticator.class.getName());
            Level previousLevel = logger.getLevel();
            boolean previousParentHandlers = logger.getUseParentHandlers();
            List<LogRecord> records = new ArrayList<>();
            Handler handler = new Handler() {
                @Override
                public void publish(LogRecord record) {
                    records.add(record);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.FINE);
            logger.addHandler(handler);
            try {
                UnauthorizedException exception = assertThrows(UnauthorizedException.class,
                        () -> executeExpectingFailure(builder));
                String traceId = traceIdFrom(server.takeRequest());
                assertEquals(traceId, TraceIdMarker.find(exception).orElseThrow());
                assertFalse(exception.getMessage().contains(traceId));
                assertTrue(records.stream().anyMatch(record -> record.getMessage().contains("Re-authentication attempt failed")
                        && record.getMessage().contains(traceId)));
            } finally {
                logger.removeHandler(handler);
                logger.setLevel(previousLevel);
                logger.setUseParentHandlers(previousParentHandlers);
            }
        }
    }

    @Test
    void connectionFailureUsesMarkerAndRetainsCause() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            String apiRoot = server.url("/").toString();
            server.shutdown();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(new ApiConnectionInfoBuilder(apiRoot).build())
                    .addQueryHeader("traceparent", TRACEPARENT);

            ServerNotFoundException exception = assertThrows(ServerNotFoundException.class,
                    () -> executeExpectingFailure(builder));
            assertNotEquals(TRACE_ID, TraceIdMarker.find(exception).orElseThrow());
            assertTrue(Arrays.stream(exception.getSuppressed()).anyMatch(TraceIdMarker.class::isInstance));
            assertFalse(exception.getMessage().contains(TRACE_ID));
            assertNotNull(exception.getCause());
        }
    }

    @Test
    void sslCancellationUsesMarkerAndRetainsOriginalFailure() {
        IOException cause = new IOException("TLS credentials canceled");
        SslCanceledException exception = TraceIdMarker.attach(new SslCanceledException(cause, "https://example.test"),
                TRACE_ID);

        assertEquals(TRACE_ID, TraceIdMarker.find(exception).orElseThrow());
        assertEquals("https://example.test", exception.getUrl());
        assertSame(cause, exception.getCause());
        assertFalse(exception.getMessage().contains(TRACE_ID));
    }

    @Test
    void includesTraceIdInCancelledRequestIoException() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            CancellableHttpRequest request = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", TRACEPARENT)
                    .get().cancellable();
            request.cancel();

            IOException exception = assertThrows(IOException.class, request::execute);
            assertNotEquals(TRACE_ID, TraceIdMarker.find(exception).orElseThrow());
            assertFalse(exception.getMessage().contains(TraceIdMarker.find(exception).orElseThrow()), "original exception must not be rewrapped");
        }
    }

    @Test
    void preservesTransportExceptionSubtypeAndAttachesTraceId() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setStatus("NOT-HTTP garbage"));
            server.start();
            HttpRequestBuilder builder = new HttpRequestBuilderImpl(
                    new ApiConnectionInfoBuilder(server.url("/").toString()).build())
                    .addQueryHeader("traceparent", TRACEPARENT);

            ProtocolException exception = assertThrows(ProtocolException.class,
                    () -> executeExpectingFailure(builder));
            assertNotEquals(TRACE_ID, TraceIdMarker.find(exception).orElseThrow());
            assertTrue(Arrays.stream(exception.getSuppressed()).anyMatch(TraceIdMarker.class::isInstance));
        }
    }

    @Test
    void attachKeepsInstanceAndDoesNotDuplicate() {
        IOException original = new IOException("boom");

        assertSame(original, TraceIdMarker.attach(original, TRACE_ID));
        assertSame(original, TraceIdMarker.attach(original, "ffffffffffffffffffffffffffffffff"));

        assertEquals("boom", original.getMessage());
        assertEquals(1, original.getSuppressed().length);
        assertEquals(TRACE_ID, TraceIdMarker.find(original).orElseThrow());
        assertEquals(TRACE_ID, TraceIdMarker.find(new RuntimeException(original)).orElseThrow());
        assertFalse(TraceIdMarker.find(new IOException("untraced")).isPresent());
        assertSame(original, TraceIdMarker.attach(original, null));
    }

    @Test
    void findHandlesCyclesInCauseChain() {
        IOException first = new IOException("first");
        IOException second = new IOException("second");
        first.initCause(second);
        second.initCause(first);
        TraceIdMarker.attach(second, TRACE_ID);

        assertEquals(TRACE_ID, TraceIdMarker.find(first).orElseThrow());
    }

    private static void executeExpectingFailure(HttpRequestBuilder builder) throws IOException {
        try (HttpRequestResponse ignored = builder.get().execute()) {
            throw new AssertionError("Expected the HTTP request to fail");
        }
    }

    private static String traceIdFrom(RecordedRequest request) {
        String traceparent = request.getHeader("traceparent");
        assertNotNull(traceparent);
        return traceparent.split("-")[1];
    }
}