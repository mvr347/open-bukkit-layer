// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.jvm;

/**
 * Thrown by {@link JvmPlugin#load} when the server must not start without the Java plugin: the
 * message goes to the console as it is and the process ends with exit code 1. Only for a load before
 * the worlds exist, as nothing is saved.
 */
public final class StartRefused extends Exception {
    private static final long serialVersionUID = 1;

    public StartRefused(String message) {
        super(message);
    }
}
