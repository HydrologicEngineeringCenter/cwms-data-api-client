/*
 * MIT License
 *
 * Copyright (c) 2023 Hydrologic Engineering Center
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

import okhttp3.MediaType;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class TestHttpRequestResponse {

    @Test
    void testHttpRequestResponse() throws IOException {
        String bodyStr =
                "{\"message\":\"Unable to find category based on parameters given\",\"incidentIdentifier\":\"-49092149940938\",\"details\":{}}";
        ResponseBody body = ResponseBody.create(bodyStr, MediaType.parse("application/json"));
        HttpRequestResponse httpRequestResponse = new HttpRequestResponse(body, Collections.emptySet(), null, false);
        assertEquals(bodyStr, httpRequestResponse.getBody());
        assertNull(httpRequestResponse.getTraceId());
    }

    @Test
    void testHttpRequestResponseStream() throws IOException {
        String bodyStr = "Hello World";
        byte[] bytes = bodyStr.getBytes();
        ResponseBody body = ResponseBody.create(bytes, MediaType.parse("text/plain"));
        HttpRequestResponse httpRequestResponse = new HttpRequestResponse(body, Collections.emptySet(), null, false);
        try (InputStream inputStream = httpRequestResponse.getStream()) {
            String result = new BufferedReader(new InputStreamReader(inputStream))
                    .lines().collect(Collectors.joining("\n"));
            assertEquals(bodyStr, result);
        }
    }

    @Test
    void tracesLateStreamReadFailureAndPreservesBodyOwnership() throws IOException {
        AtomicBoolean bodyClosed = new AtomicBoolean();
        HttpRequestResponse response = new HttpRequestResponse(bodyThatFailsAfterFirstChunk(bodyClosed),
                Collections.emptySet(), null, false, 200, "4bf92f3577b34da6a3ce929d0e0e4736");
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", response.getTraceId());

        IOException exception;
        try (response; InputStream stream = response.getStream()) {
            assertEquals('p', stream.read());
            exception = assertThrows(IOException.class, stream::readAllBytes);
        }

        assertEquals(response.getTraceId(), TraceIdMarker.find(exception).orElseThrow());
        assertEquals("simulated body read failure", exception.getMessage());
        assertTrue(bodyClosed.get());
    }

    @Test
    void tracesResponseStringReadFailureAndRetainsCause() {
        HttpRequestResponse response = new HttpRequestResponse(bodyThatFailsAfterFirstChunk(new AtomicBoolean()),
                Collections.emptySet(), null, false, 200, "4bf92f3577b34da6a3ce929d0e0e4736");

        IOException exception = assertThrows(IOException.class, response::getBody);

        assertEquals(response.getTraceId(), TraceIdMarker.find(exception).orElseThrow());
        assertEquals("simulated body read failure", exception.getMessage());
        response.close();
    }

    private static ResponseBody bodyThatFailsAfterFirstChunk(AtomicBoolean bodyClosed) {
        return new ResponseBody() {
            private final BufferedSource source = Okio.buffer(new Source() {
                private boolean firstChunk = true;

                @Override
                public long read(Buffer sink, long byteCount) throws IOException {
                    if (firstChunk) {
                        firstChunk = false;
                        sink.writeUtf8("partial");
                        return 7;
                    }
                    throw new IOException("simulated body read failure");
                }

                @Override
                public Timeout timeout() {
                    return Timeout.NONE;
                }

                @Override
                public void close() {
                    bodyClosed.set(true);
                }
            });

            @Override
            public MediaType contentType() {
                return MediaType.parse("text/plain");
            }

            @Override
            public long contentLength() {
                return -1;
            }

            @Override
            public BufferedSource source() {
                return source;
            }
        };
    }

}
