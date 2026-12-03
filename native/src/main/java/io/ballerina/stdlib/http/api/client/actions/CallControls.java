/*
 * Copyright (c) 2026, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.client.actions;

import io.ballerina.runtime.api.Environment;
import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.values.BDecimal;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BHandle;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.stdlib.http.api.HttpConstants;
import io.ballerina.stdlib.http.api.HttpErrorType;
import io.ballerina.stdlib.http.api.HttpUtil;
import io.ballerina.stdlib.http.transport.contract.CallDeadline;
import io.ballerina.stdlib.http.transport.contract.CallExchange;
import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.exceptions.CallCancelledException;
import io.ballerina.stdlib.http.transport.contract.exceptions.CallTimeoutException;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.ResponseHandle;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

/**
 * Natives that tie a request to the total time budget of the call it is sent for, and let the caller cancel it.
 */
public final class CallControls {

    // About 146 years, far beyond any call, and well clear of overflowing the nanosecond clock
    private static final long MAX_BUDGET_NANOS = TimeUnit.DAYS.toNanos(365L * 146);
    private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(TimeUnit.SECONDS.toNanos(1));

    private CallControls() {
    }

    /**
     * Starts the total time budget of the call being made. A budget that is not positive means the call has none.
     * The budget belongs to the invocation: it is kept on the strand that makes the call, so concurrent calls that
     * send the same request object do not affect each other's budget.
     *
     * @param env     the environment of the calling strand
     * @param seconds the total time of the call in seconds
     * @param fromView whether the time is the one of a view made by {@code withDeadline}, not the client's own
     */
    public static void setCallDeadline(Environment env, BDecimal seconds, boolean fromView) {
        env.setStrandLocal(HttpConstants.CALL_DEADLINE_FROM_VIEW, fromView);
        BigDecimal nanos = seconds.decimalValue().multiply(NANOS_PER_SECOND);
        if (nanos.signum() <= 0) {
            // Not a null, as the strand local of an environment may not take one
            env.setStrandLocal(HttpConstants.CALL_DEADLINE, Boolean.FALSE);
            return;
        }
        long budget = nanos.compareTo(BigDecimal.valueOf(MAX_BUDGET_NANOS)) >= 0 ? MAX_BUDGET_NANOS :
                Math.max(nanos.longValue(), 1L);
        env.setStrandLocal(HttpConstants.CALL_DEADLINE, CallDeadline.startingNow(budget));
    }

    /**
     * Keeps the time of the call being made on the strand, to be put back by {@link #restoreCallDeadline}.
     *
     * @param env the environment of the calling strand
     * @return what to give to {@link #restoreCallDeadline}
     */
    public static BHandle saveCallDeadline(Environment env) {
        return ValueCreator.createHandleValue(new Object[]{env.getStrandLocal(HttpConstants.CALL_DEADLINE),
                env.getStrandLocal(HttpConstants.CALL_DEADLINE_FROM_VIEW)});
    }

    /**
     * Puts back the time of the call being made, after a call of its own that the strand made, such as the
     * retrieval of a token, replaced it.
     *
     * @param env   the environment of the calling strand
     * @param saved what {@link #saveCallDeadline} returned
     */
    public static void restoreCallDeadline(Environment env, BHandle saved) {
        Object[] state = (Object[]) saved.getValue();
        env.setStrandLocal(HttpConstants.CALL_DEADLINE, state[0] != null ? state[0] : Boolean.FALSE);
        env.setStrandLocal(HttpConstants.CALL_DEADLINE_FROM_VIEW, state[1] != null ? state[1] : Boolean.FALSE);
    }

    /**
     * Tells whether the time of the call being made is the one of a view made by {@code withDeadline}.
     *
     * @param env the environment of the calling strand
     * @return true if the time came from a view, false if it is the client's own or there is none
     */
    public static boolean isCallDeadlineFromView(Environment env) {
        return Boolean.TRUE.equals(env.getStrandLocal(HttpConstants.CALL_DEADLINE_FROM_VIEW));
    }

    /**
     * Gets the time left in the total budget of the call being made.
     *
     * @param env the environment of the calling strand
     * @return the remaining time in seconds, zero if it has run out, or a negative value if the call has no budget
     */
    public static BDecimal remainingCallTime(Environment env) {
        Object callDeadline = env.getStrandLocal(HttpConstants.CALL_DEADLINE);
        if (!(callDeadline instanceof CallDeadline)) {
            return ValueCreator.createDecimalValue(BigDecimal.valueOf(-1));
        }
        long remaining = Math.max(((CallDeadline) callDeadline).remainingNanos(), 0);
        return ValueCreator.createDecimalValue(BigDecimal.valueOf(remaining, 9));
    }

    /**
     * Keeps what a view of a client takes over from the client it is made from, on the strand that makes the view,
     * until the view's initializer takes it.
     *
     * @param env        the environment of the calling strand
     * @param viewSource what the view shares with its client
     */
    public static void stashClientViewSource(Environment env, BObject viewSource) {
        env.setStrandLocal(HttpConstants.CLIENT_VIEW_SOURCE, viewSource);
    }

    /**
     * Takes what a view of a client takes over from the client it is made from, if the strand is making a view.
     *
     * @param env the environment of the calling strand
     * @return the shared state, or null if the strand is not making a view
     */
    public static Object takeClientViewSource(Environment env) {
        Object viewSource = env.getStrandLocal(HttpConstants.CLIENT_VIEW_SOURCE);
        if (viewSource != null) {
            // Not a null, as the strand local of an environment may not take one
            env.setStrandLocal(HttpConstants.CLIENT_VIEW_SOURCE, Boolean.FALSE);
        }
        return viewSource instanceof BObject ? viewSource : null;
    }

    /**
     * Gets the error of a response whose body failed because its call was aborted, by its total time running out or by
     * the caller. What aborted the call is kept on the response, so no message is looked at to tell.
     *
     * @param response the response
     * @return the {@code CallTimeoutError} or {@code CallCancelledError}, or null if the call was not aborted
     */
    public static Object callAbortOf(BObject response) {
        return callAbortError(response.getNativeData(HttpConstants.TRANSPORT_MESSAGE));
    }

    /**
     * Gets the error of a message whose call was aborted while the message was arriving.
     *
     * @param message the transport message of a response, or anything else
     * @return the {@code CallTimeoutError} or {@code CallCancelledError}, or null if the call was not aborted
     */
    public static BError callAbortError(Object message) {
        if (!(message instanceof HttpCarbonMessage)) {
            return null;
        }
        Throwable failure = ((HttpCarbonMessage) message).getCallAbortFailure();
        if (failure instanceof CallTimeoutException) {
            return HttpUtil.createHttpError(failure.getMessage(), HttpErrorType.CALL_TIMEOUT_EXCEEDED);
        }
        if (failure instanceof CallCancelledException) {
            return HttpUtil.createHttpError(failure.getMessage(), HttpErrorType.CALL_CANCELLED);
        }
        return null;
    }

    /**
     * Cancels the call an asynchronous request was submitted for, closing the connection or resetting the stream it
     * is carried on. Nothing happens if the call has ended.
     *
     * @param httpFuture the future of the submitted request
     * @return an error if the future is not one a request was submitted for, otherwise null
     */
    public static Object cancel(BObject httpFuture) {
        Object handle = httpFuture.getNativeData(HttpConstants.TRANSPORT_HANDLE);
        if (!(handle instanceof ResponseHandle)) {
            return HttpUtil.createHttpError("invalid http handle");
        }
        // The exchange of this very submission, even if its request object has been sent again since
        CallExchange exchange = ((ResponseHandle) handle).getOutboundMsgHolder().getCallExchange();
        if (exchange != null) {
            exchange.abort(new CallCancelledException(Constants.CALL_CANCELLED, -1));
        }
        return null;
    }
}
