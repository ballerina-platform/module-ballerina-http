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
 * {@link #enter()}, the listener records the pause instead, and {@link #exit(DefaultBackPressureListener, boolean)}
 * waits once the monitor has been released.
 * <p>
 * Scopes can nest when a listener writes to another message. Each scope keeps its own pause, so a write that fails
 * or ends its body drops only the pause recorded for it. A pause kept by a nested scope is handed to the enclosing
 * one, which still holds a monitor, and is waited on when the outermost scope exits.
 */
final class DeferredWriterPause {

    private static final ThreadLocal<DeferredWriterPause> CURRENT = ThreadLocal.withInitial(DeferredWriterPause::new);

    private int depth;
    private DefaultBackPressureListener pending;

    private DeferredWriterPause() {
    }

    /**
     * Opens a scope.
     *
     * @return the pause of the enclosing scope, set aside until this scope exits
     */
    static DefaultBackPressureListener enter() {
        DeferredWriterPause current = CURRENT.get();
        DefaultBackPressureListener enclosingPause = current.pending;
        current.pending = null;
        current.depth++;
        return enclosingPause;
    }

    /**
     * Closes a scope and, when it is the outermost one, waits on the pause it kept.
     *
     * @param enclosingPause what {@link #enter()} returned
     * @param keepPause      false when the write failed or ended its body, so its writer does not wait to write again
     */
    static void exit(DefaultBackPressureListener enclosingPause, boolean keepPause) {
        DeferredWriterPause current = CURRENT.get();
        DefaultBackPressureListener pause = keepPause ? current.pending : null;
        current.pending = enclosingPause;
        if (--current.depth > 0) {
            // The enclosing scope still holds a monitor, so it waits; if it has a pause of its own, only that one.
            if (current.pending == null) {
                current.pending = pause;
            }
            return;
        }
        if (pause != null) {
            pause.awaitWritable();
        }
    }

    static boolean defer(DefaultBackPressureListener listener) {
        DeferredWriterPause current = CURRENT.get();
        if (current.depth == 0) {
            return false;
        }
        current.pending = listener;
        return true;
    }
}
