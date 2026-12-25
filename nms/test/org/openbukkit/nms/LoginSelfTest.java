// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** What of the self test is about a player's login. */
final class LoginSelfTest {
    private LoginSelfTest() {}

    /**
     * A login lists its connection while a timed task waits (the tap's check for a player's world,
     * whose thread may wait for the lock the server thread holds at the login).
     */
    static void loginWhileATimerWaits() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch world = new CountDownLatch(1);
        new InlineLoop()
                .schedule(
                        () -> {
                            waiting.countDown();
                            try {
                                world.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        },
                        0,
                        TimeUnit.MILLISECONDS);
        waiting.await();
        UUID uuid = UUID.randomUUID();
        Thread login =
                new Thread(() -> LoginConnections.list(uuid, new InetSocketAddress("127.0.0.1", 1)), "selftest-login");
        login.setDaemon(true);
        login.start();
        login.join(5000);
        boolean listed = !login.isAlive();
        world.countDown();
        login.join(5000);
        SelfTest.check(listed, "a login does not wait for timed tasks of the network thread");
        LoginConnections.forget(uuid);
    }
}
