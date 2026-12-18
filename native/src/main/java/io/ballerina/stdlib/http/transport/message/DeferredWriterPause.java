/*
 *  Copyright (c) 2026, WSO2 LLC. (https://www.wso2.com).
 *
 *  WSO2 LLC. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package io.ballerina.stdlib.http.transport.message;

/**
 * Moves a writer's back-pressure wait out of the {@link HttpCarbonMessage} monitor.
 * <p>
 * Message listeners run inside the synchronized {@link HttpCarbonMessage#addHttpContent} and
 * {@link MessageFuture#setMessageListener}. A {@link DefaultBackPressureListener} that blocked there would hold the
 * message monitor for the whole wait, which on JDK 21 pins the virtual thread's carrier. Within a scope opened by
 * {@link #enter()}, the listener records the pause instead, and {@link #exit(boolean)} waits once the monitor has
 * been released.
 */
final class DeferredWriterPause {

    private static final ThreadLocal<DeferredWriterPause> CURRENT = ThreadLocal.withInitial(DeferredWriterPause::new);

    private int depth;
    private DefaultBackPressureListener pending;

    private DeferredWriterPause() {
    }

    static void enter() {
        CURRENT.get().depth++;
    }

    /**
     * Closes the scope and, when it is the outermost one, waits on a pause recorded within it.
     *
     * @param await false when the write failed, so the writer does not wait to write again
     */
    static void exit(boolean await) {
        DeferredWriterPause scope = CURRENT.get();
        if (--scope.depth > 0) {
            return;
        }
        DefaultBackPressureListener listener = scope.pending;
        scope.pending = null;
        if (await && listener != null) {
            listener.awaitWritable();
        }
    }

    static boolean defer(DefaultBackPressureListener listener) {
        DeferredWriterPause scope = CURRENT.get();
        if (scope.depth == 0) {
            return false;
        }
        scope.pending = listener;
        return true;
    }
}
