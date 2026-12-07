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

package mil.army.usace.hec.cwms.data.api.client.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import mil.army.usace.hec.cwms.http.client.TraceIdMarker;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.util.List;
import mil.army.usace.hec.cwms.data.api.client.model.RssChannel;
import mil.army.usace.hec.cwms.data.api.client.model.RssFeed;
import mil.army.usace.hec.cwms.data.api.client.model.RssItem;
import org.junit.jupiter.api.Test;

class TestRssController extends TestController {

    @Test
    void testInvalidRssResponseIncludesServerTraceId() throws Exception {
        mockHttpServer.enqueue("<rss><channel>");
        mockHttpServer.start();
        RssEndpointInput.GetAll input = RssEndpointInput.getAll("SWT", "TS_STORED");

        IOException exception = assertThrows(IOException.class,
            () -> new RssController().retrieveRssFeed(buildConnectionInfo(), input));
        String traceparent = mockHttpServer.getMockServer().takeRequest().getHeader("traceparent");
        assertNotNull(traceparent);
        String traceId = traceparent.split("-")[1];
        assertEquals(traceId, TraceIdMarker.find(exception).orElseThrow());
        assertTrue(exception instanceof JsonProcessingException);
    }

    @Test
    void testRetrieveMessages() throws IOException {
        String collect = readJsonFile("radar/v1/xml/ts_stored.xml");
        mockHttpServer.enqueue(collect);
        mockHttpServer.enqueue(collect);
        mockHttpServer.start();
        RssEndpointInput.GetAll input = RssEndpointInput.getAll("SWT", "TS_STORED");
        RssFeed rssFeed = new RssController().retrieveRssFeed(buildConnectionInfo(), input);
        assertNotNull(rssFeed.getVersion());
        RssChannel channel = rssFeed.getChannel();
        assertNotNull(channel.getTitle());
        assertNotNull(channel.getDescription());
        assertNotNull(channel.getNextLink());
        List<RssItem> items = channel.getItems();
        assertEquals(2, items.size());
        RssItem rssItem = items.get(0);
        assertNotNull(rssItem.getGuid());
        assertNotNull(rssItem.getPubDate());
        assertNotNull(rssItem.getDescription());

        rssFeed = new RssController().retrieveRssFeedFromLink(buildConnectionInfo(), input, channel.getNextLink());
        assertNotNull(rssFeed);
    }
}
