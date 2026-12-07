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

import java.security.SecureRandom;

final class HttpTraceContext {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static final class Traceparent {
        private final String traceId;

        private Traceparent(String traceId) {
            this.traceId = traceId;
        }
    }

    private final String traceId;
    private final Request request;

    private HttpTraceContext(String traceId, Request request) {
        this.traceId = traceId;
        this.request = request;
    }

    static HttpTraceContext create(Request request) {
        String traceId = generateId(16);
        String spanId = generateId(8);
        Traceparent outgoing = new Traceparent(traceId);

        Request.Builder requestBuilder = request.newBuilder()
                .removeHeader("traceparent")
                .removeHeader("tracestate")
                .header("traceparent", "00-" + traceId + "-" + spanId + "-00");
        requestBuilder.tag(Traceparent.class, outgoing);
        return new HttpTraceContext(traceId, requestBuilder.build());
    }

    String traceId() {
        return traceId;
    }

    Request request() {
        return request;
    }

    static String traceSuffix(Request request) {
        Traceparent context = request.tag(Traceparent.class);
        return context == null ? "" : "\nTrace ID: " + context.traceId;
    }

    private static String generateId(int byteCount) {
        byte[] bytes = new byte[byteCount];
        boolean nonzero;
        do {
            RANDOM.nextBytes(bytes);
            nonzero = false;
            for (byte value : bytes) {
                if (value != 0) {
                    nonzero = true;
                    break;
                }
            }
        } while (!nonzero);

        char[] result = new char[byteCount * 2];
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = HEX[(bytes[i] & 0xf0) >>> 4];
            result[i * 2 + 1] = HEX[bytes[i] & 0x0f];
        }
        return new String(result);
    }
}