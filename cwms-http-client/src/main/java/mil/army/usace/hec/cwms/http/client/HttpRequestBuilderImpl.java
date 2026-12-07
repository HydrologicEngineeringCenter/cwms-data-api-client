/*
 * MIT License
 *
 * Copyright (c) 2025 Hydrologic Engineering Center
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

import static java.util.stream.Collectors.toSet;

import java.io.IOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.SignatureException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import javax.net.ssl.SSLHandshakeException;
import mil.army.usace.hec.cwms.http.client.request.CancellableHttpRequest;
import mil.army.usace.hec.cwms.http.client.request.HttpPatchRequest;
import mil.army.usace.hec.cwms.http.client.request.HttpPostRequest;
import mil.army.usace.hec.cwms.http.client.request.HttpPutRequest;
import mil.army.usace.hec.cwms.http.client.request.HttpRequestExecutor;
import mil.army.usace.hec.cwms.http.client.request.HttpRequestMediaType;
import mil.army.usace.hec.cwms.http.client.request.HttpRequestMethod;
import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import usace.metrics.noop.NoOpTimer;
import usace.metrics.services.Metrics;
import usace.metrics.services.Timer;

public class HttpRequestBuilderImpl implements HttpRequestBuilder {

    private final String endpoint;
    private final HttpUrl httpUrl;
    private final Map<String, String> queryParameters = new HashMap<>();
    private final Map<String, String> queryHeaders = new HashMap<>();
    private final ApiConnectionInfo apiConnectionInfo;
    private HttpRequestMethod method;
    private String body;
    private String mediaType;
    private HttpRequestOptions options = HttpRequestOptions.defaults();

    public HttpRequestBuilderImpl(ApiConnectionInfo apiConnectionInfo, String endpoint) throws IOException {
        Objects.requireNonNull(apiConnectionInfo, "API connection info must be defined");
        String apiRoot = apiConnectionInfo.getApiRoot();
        Objects.requireNonNull(apiRoot, "API root must be defined");
        HttpUrl url = HttpUrl.parse(apiRoot);
        if (url == null) {
            throw new ServerNotFoundException("Invalid HTTP URL: " + apiRoot, apiRoot);
        }
        if (System.getProperty("cwms.interval.localregular.new.enabled", "false").equalsIgnoreCase("true")) {
            this.queryHeaders.put("X-CWMS-LRTS-Formatting", "true");
        }
        this.httpUrl = url;
        this.endpoint = Objects.requireNonNull(endpoint, "Cannot process request against the API root endpoint");
        this.apiConnectionInfo = apiConnectionInfo;
    }

    public HttpRequestBuilderImpl(ApiConnectionInfo apiConnectionInfo) throws IOException {
        this(apiConnectionInfo, "");
    }

    @Override
    public final HttpRequestBuilderImpl addQueryParameter(String key, String value) {
        if (value == null) {
            queryParameters.remove(key);
        } else {
            queryParameters.put(key, value);
        }
        return this;
    }

    @Override
    public final HttpRequestBuilderImpl addQueryHeader(String key, String value) {
        if (value == null) {
            queryHeaders.remove(key);
        } else {
            queryHeaders.put(key, value);
        }
        return this;
    }

    @Override
    public final HttpRequestBuilderImpl addEndpointInput(EndpointInput endpointInput) {
        endpointInput.addInputParameters(this);
        return this;
    }

    private static <T extends IOException> T traceFailure(T exception, String traceId) {
        return TraceIdMarker.attach(exception, traceId);
    }

    @Override
    public final HttpPostRequest post() {
        this.method = HttpRequestMethod.POST;
        return new HttpPostRequestImpl();
    }

    @Override
    public final HttpPutRequest put() {
        this.method = HttpRequestMethod.POST;
        return new HttpPutRequestImpl();
    }

    @Override
    public final HttpPatchRequest patch() {
        this.method = HttpRequestMethod.PATCH;
        return new HttpPatchRequestImpl();
    }

    @Override
    public final HttpRequestExecutor delete() {
        this.method = HttpRequestMethod.DELETE;
        return new HttpRequestExecutorImpl();
    }

    @Override
    public final HttpRequestExecutor get() {
        this.method = HttpRequestMethod.GET;
        return new HttpRequestExecutorImpl();
    }

    @Override
    public final HttpRequestBuilderImpl withOptions(HttpRequestOptions options) {
        this.options = Objects.requireNonNull(options, "Request options must be defined");
        return this;
    }

    protected OkHttpClient buildOkHttpClient() {
        return OkHttpClientFactory.buildOkHttpClient(apiConnectionInfo);
    }

    //Packaged scope for testing
    OkHttpClient buildRequestClient() {
        return options.applyTo(buildOkHttpClient());
    }

    //Packaged scope for testing
    Request createRequest() throws IOException {
        HttpUrl resolve = httpUrl;
        if (!endpoint.isEmpty()) {
            resolve = httpUrl.newBuilder()
                    .addPathSegments(endpoint)
                    .build();
        }
        HttpUrl.Builder urlBuilder = resolve.newBuilder();
        queryParameters.forEach(urlBuilder::addQueryParameter);
        Request.Builder requestBuilder = new Request.Builder();
        RequestBody requestBody = null;
        if (body != null) {
            requestBody = RequestBody.create(body, null);
            MediaType type = MediaType.parse(mediaType);
            if (type == null) {
                throw new IOException("Invalid Media Type: " + mediaType);
            }
            requestBuilder.header("Content-Type", type.toString());
        }
        requestBuilder.url(urlBuilder.build());
        requestBuilder.method(method.getName(), requestBody);
        queryHeaders.forEach(requestBuilder::addHeader);
        return requestBuilder.build();
    }


    //Packaged scope for testing
    HttpRequestBuilderImpl getCurrentInstance() {
        return this;
    }

    private class HttpPostRequestImpl implements HttpPostRequest {

        @Override
        public HttpRequestMediaType withBody(String postBody) {
            body = postBody;
            return new HttpRequiredMediaTypeImpl();
        }
    }

    private class HttpPatchRequestImpl extends HttpRequiredMediaTypeImpl implements HttpPatchRequest {

        @Override
        public HttpRequestMediaType withBody(String postBody) {
            body = postBody;
            return new HttpRequiredMediaTypeImpl();
        }

        @Override
        public HttpRequestExecutor withMediaType(String type) {
            body = "";
            return super.withMediaType(type);
        }
    }

    private class HttpPutRequestImpl implements HttpPutRequest {

        @Override
        public HttpRequestMediaType withBody(String putBody) {
            body = putBody;
            return new HttpRequiredMediaTypeImpl();
        }
    }

    private class HttpRequiredMediaTypeImpl implements HttpRequestMediaType {

        @Override
        public HttpRequestExecutor withMediaType(String type) {
            mediaType = type;
            return new HttpRequestExecutorImpl();
        }
    }

    class HttpRequestExecutorImpl implements HttpRequestExecutor {
        @Override
        public final HttpRequestResponse execute() throws IOException {
            return execute(null);
        }

        @Override
        public final CancellableHttpRequest cancellable() {
            return new CancellableCall();
        }

        private HttpRequestResponse execute(CancellableCall cancellableCall) throws IOException {
            HttpRequestResponse retVal = null;
            HttpTraceContext traceContext = HttpTraceContext.create(createRequest());
            Request request = traceContext.request();
            CwmsHttpLoggingInterceptor.getInstance().logStackTraceForRequest(request);
            ResponseBody responseBody;
            try (Timer.Context timer = createTimer().start()) {
                OkHttpClient client = buildRequestClient();
                Call call = client.newCall(request);
                if (cancellableCall != null) {
                    cancellableCall.attach(call);
                }
                Response execute = call.execute();
                if (execute.isSuccessful()) {
                    responseBody = execute.body();
                    if (responseBody == null) {
                        throw new IOException("Error with request, body not returned for request: " + request);
                    }
                    Set<HttpCookie> cookies = client.cookieJar().loadForRequest(request.url())
                            .stream()
                            .map(OkHttpCookieWrapper::new)
                            .collect(toSet());
                    boolean usedCache = execute.cacheResponse() != null;
	                Headers headers = execute.headers();
                    retVal = new HttpRequestResponse(responseBody, cookies, headers, usedCache, execute.code(), traceContext.traceId());
                } else {
                    handleExecutionError(execute, request, traceContext.traceId());
                }
            } catch (CwmsHttpResponseException exception) {
                throw exception;
            } catch (ConnectException | UnknownHostException | SocketTimeoutException connectException) {
                throw TraceIdMarker.attach(new ServerNotFoundException(connectException, request.url().toString()), traceContext.traceId());
            } catch (SSLHandshakeException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof SignatureException && cause.getMessage().contains("The action was cancelled by the user.")) {
                    throw TraceIdMarker.attach(new SslCanceledException(ex, request.url().toString()), traceContext.traceId());
                } else {
                    throw traceFailure(ex, traceContext.traceId());
                }
            } catch (IOException exception) {
                throw traceFailure(exception, traceContext.traceId());
            }
            return retVal;
        }

        private void handleExecutionError(Response execute, Request request, String traceId) throws IOException {
            try (ResponseBody responseBody = execute.body()) {
                checkError(execute, request, responseBody, traceId);
            }
        }

        private void checkError(Response execute, Request request, ResponseBody responseBody, String traceId)
                throws IOException {
            int code = execute.code();
            switch (code) {
                case HttpURLConnection.HTTP_NOT_FOUND:
                    throw TraceIdMarker.attach(new NoDataFoundException(execute, request, responseBody), traceId);
                case HttpURLConnection.HTTP_UNAUTHORIZED:
                    throw TraceIdMarker.attach(new UnauthorizedException(execute, request, responseBody), traceId);
                case HttpURLConnection.HTTP_CONFLICT:
                    throw TraceIdMarker.attach(new DataAlreadyExistsException(execute, request, responseBody), traceId);
                default:
                    throw TraceIdMarker.attach(new CwmsHttpResponseException(execute, request, responseBody), traceId);
            }
        }

        private Timer createTimer() {
            if (!CwmsHttpClientMetrics.isMetricsEnabled()) {
                return new NoOpTimer();
            }
            Metrics metrics = CwmsHttpClientMetrics.createMetrics(method.getName() + " " + httpUrl.resolve(endpoint));
            Timer timer = metrics.createTimer();
            Properties metricsProperties = new Properties();
            metricsProperties.putAll(queryParameters);
            metricsProperties.putAll(queryHeaders);
            timer.setMetricProperties(metricsProperties);
            return timer;
        }

        HttpRequestBuilderImpl getInstance() {
            return getCurrentInstance();
        }

        private final class CancellableCall implements CancellableHttpRequest {
            private boolean executed;
            private boolean cancelled;
            private Call call;

            @Override
            public HttpRequestResponse execute() throws IOException {
                synchronized (this) {
                    if (executed) {
                        throw new IllegalStateException("Request was already executed");
                    }
                    executed = true;
                }
                return HttpRequestExecutorImpl.this.execute(this);
            }

            synchronized void attach(Call newCall) {
                call = newCall;
                if (cancelled) {
                    newCall.cancel();
                }
            }

            @Override
            public synchronized void cancel() {
                cancelled = true;
                if (call != null) {
                    call.cancel();
                }
            }

            @Override
            public synchronized boolean isCancelled() {
                return cancelled;
            }
        }
    }

}

