// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/**
 * Loot tables and advancements load beside the server thread for a plugin that asks for them, so
 * the first bot of a plugin does not hold the tick (#2926).
 */
final class LootSelfTest {
    private LootSelfTest() {}

    static void run() throws Exception {
        firstUseFindsThemLoaded();
        reloads();
        failingLoad();
        mojangsData();
        pluginsThatAsk();
    }

    private static void firstUseFindsThemLoaded() throws Exception {
        List<Thread> loads = new CopyOnWriteArrayList<>();
        var begun = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        var data = new OnDemand<>(() -> {
            loads.add(Thread.currentThread());
            begun.countDown();
            await(go);
            return new Object();
        });
        Thread background = Thread.ofPlatform().start(data::prepare);
        begun.await();
        // Asked for while it loads: waits for the end of that load instead of a second one.
        Thread.ofPlatform().start(() -> {
            sleep(50);
            go.countDown();
        });
        Object first = data.get();
        background.join();
        data.prepare();
        SelfTest.check(
                loads.equals(List.of(background)) && data.get() == first,
                "the first use takes what was loaded in the background");
    }

    private static void reloads() throws Exception {
        var file = new int[] {1};
        var begun = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        var data = new OnDemand<>(() -> {
            int read = file[0];
            begun.countDown();
            await(go);
            return read;
        });
        Thread background = Thread.ofPlatform().start(data::prepare);
        begun.await();
        file[0] = 2;
        data.reloaded();
        go.countDown();
        background.join();
        SelfTest.check(data.get() == 2, "a reload while they load: the first use gets the data after it");
        file[0] = 3;
        data.reloaded();
        data.prepare();
        SelfTest.check(data.get() == 2, "what a plugin asked for before a reload stays");

        var later = new OnDemand<>(() -> file[0]);
        later.prepare();
        file[0] = 4;
        later.reloaded();
        later.prepare();
        file[0] = 5;
        SelfTest.check(later.get() == 4, "a reload before the first use loads them again in the background");
    }

    private static void failingLoad() {
        var data = new OnDemand<Object>(() -> {
            throw new IllegalStateException("broken data pack");
        });
        for (Runnable ask : List.<Runnable>of(data::prepare, data::get, data::get)) {
            try {
                ask.run();
            } catch (IllegalStateException e) {
                continue;
            }
            throw new AssertionError("a failing load answers");
        }
        SelfTest.check(true, "a load that fails in the background fails again for who asks");
    }

    private static void mojangsData() throws Exception {
        Thread background = Thread.ofPlatform().start(Nms::prepareLoot);
        background.join();
        var registries = Nms.server().reloadableRegistries();
        Nms.lootReloaded();
        Nms.prepareLoot();
        SelfTest.check(
                Nms.server().getAdvancements().getAllAdvancements().size() > 1000
                        && registries == Nms.server().reloadableRegistries(),
                "Mojang's loot tables and advancements, loaded in the background");
    }

    /** Which plugin jars name the loot tables or advancements: this class does. */
    private static void pluginsThatAsk() throws Exception {
        SelfTest.check(uses("bots/Bot.class").equals("[LOOT]"), "a plugin that asks for the advancements");
        SelfTest.check(
                uses("bots/v1_21_R3/Bot.class").equals("[]")
                        && uses("shaded/commandapi/nms/NMS_26_Common.class").equals("[]"),
                "adapters for older versions and CommandAPI's suggestions load nothing");
    }

    private static String uses(String entry) throws Exception {
        File jar = File.createTempFile("uses", ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar.toPath()));
                InputStream in = LootSelfTest.class.getResourceAsStream("LootSelfTest.class")) {
            out.putNextEntry(new JarEntry(entry));
            in.transferTo(out);
        }
        try {
            var uses = Class.forName("org.openbukkit.NmsMode").getDeclaredMethod("uses", File.class);
            uses.setAccessible(true);
            return uses.invoke(null, jar).toString();
        } finally {
            Files.delete(jar.toPath());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
