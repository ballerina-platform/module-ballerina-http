/*
 * Copyright (c) 2026, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.transport.contractimpl.sender.http2;

import io.ballerina.stdlib.http.transport.contract.HttpConnectorListener;
import io.ballerina.stdlib.http.transport.message.BackPressureListener;
import io.ballerina.stdlib.http.transport.message.DefaultBackPressureListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonRequest;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import org.testng.annotations.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static io.ballerina.stdlib.http.transport.contract.Constants.INBOUND_RESPONSE_ALREADY_RECEIVED;
import static io.ballerina.stdlib.http.transport.contract.Constants.STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests how {@link OutboundMsgHolder} releases the writer of a request whose stream has ended.
 */
public class OutboundMsgHolderWriterResumeTest {

    @Test(description = "A writer released when the response ends first is failed, so it stops writing")
    public void testReleasedWriterIsFailed() throws Exception {
        OutboundMsgHolder holder = newHolder(new DefaultBackPressureListener());
        holder.setStreamWritable(false);
        Thread writer = Thread.ofVirtual().start(() -> holder.getBackPressureObservable().notifyUnWritable());

        holder.resumeBlockedWriter();
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "The writer was not resumed");
        assertTrue(holder.isStreamWritable());
        assertEquals(holder.getRequest().getIoException().getMessage(), INBOUND_RESPONSE_ALREADY_RECEIVED);
    }

    @Test(description = "The reason a stream ended is kept when the writer is released afterwards")
    public void testReasonOfAnEndedStreamIsKept() {
        OutboundMsgHolder holder = newHolder(new DefaultBackPressureListener());
        holder.failUnfinishedRequest(STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
        holder.resumeBlockedWriter();
        assertEquals(holder.getRequest().getIoException().getMessage(),
                     STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
    }

    @Test(description = "A request whose body has been written is not failed")
    public void testWrittenRequestIsNotFailed() {
        OutboundMsgHolder holder = newHolder(new DefaultBackPressureListener());
        holder.setRequestWritten(true);
        holder.failUnfinishedRequest(STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
        holder.resumeBlockedWriter();
        assertNull(holder.getRequest().getIoException());
    }

    @Test(description = "A passthrough request, which back pressure suspends instead of blocking, is left alone")
    public void testPassthroughRequestIsLeftAlone() {
        boolean[] resumed = new boolean[1];
        OutboundMsgHolder holder = newHolder(new BackPressureListener() {
            @Override
            public void onUnWritable() {
            }

            @Override
            public void onWritable() {
                resumed[0] = true;
            }
        });
        holder.setStreamWritable(false);
        holder.failUnfinishedRequest(STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
        holder.resumeBlockedWriter();
        assertNull(holder.getRequest().getIoException());
        assertFalse(holder.isStreamWritable());
        assertFalse(resumed[0]);
    }

    @Test(description = "An error already set on the request is kept")
    public void testExistingErrorIsKept() {
        OutboundMsgHolder holder = newHolder(new DefaultBackPressureListener());
        holder.getRequest().setIoException(new IOException("reset by the peer"));
        holder.resumeBlockedWriter();
        assertEquals(holder.getRequest().getIoException().getMessage(), "reset by the peer");
    }

    @Test(description = "A request is failed only once, so a retry that clears the error is not failed again")
    public void testRequestIsFailedOnlyOnce() {
        OutboundMsgHolder holder = newHolder(new DefaultBackPressureListener());
        holder.failUnfinishedRequest(STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
        holder.getRequest().setIoException(null);
        holder.failUnfinishedRequest(STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
        holder.resumeBlockedWriter();
        assertNull(holder.getRequest().getIoException());
    }

    @Test(description = "An error reported to the caller fails the request first, even though it removes the "
            + "back-pressure listener that marks the writer")
    public void testReportedErrorFailsTheRequestBeforeTheCallerIsTold() {
        OutboundMsgHolder holder = newHolder(new DefaultBackPressureListener());
        AtomicReference<IOException> errorSeenByTheCaller = new AtomicReference<>();
        holder.getResponseFuture().setHttpConnectorListener(new HttpConnectorListener() {
            @Override
            public void onMessage(HttpCarbonMessage httpMessage) {
            }

            @Override
            public void onError(Throwable throwable) {
                errorSeenByTheCaller.set(holder.getRequest().getIoException());
            }
        });

        holder.getResponseFuture().notifyHttpListener(
                new IOException(STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY));
        assertNull(holder.getBackPressureObservable().getListener());
        assertEquals(errorSeenByTheCaller.get().getMessage(), STREAM_CLOSED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
    }

    private static OutboundMsgHolder newHolder(BackPressureListener listener) {
        HttpCarbonMessage request = new HttpCarbonRequest(
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"));
        OutboundMsgHolder holder = new OutboundMsgHolder(request);
        if (listener instanceof DefaultBackPressureListener) {
            holder.setBlockingWriter();
        }
        holder.getBackPressureObservable().setListener(listener);
        return holder;
    }
}
