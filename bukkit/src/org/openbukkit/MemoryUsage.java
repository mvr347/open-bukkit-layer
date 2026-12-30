// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.management.ObjectName;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulInterop;
import org.openbukkit.jvm.Native;

/**
 * What the JVM holds, for the server's memory report ({@code /soulshale memory}): the function
 * {@code usage} of the API {@code openbukkit:memory}. The server asks it on a thread of its own
 * that holds no lock, so no tick waits for a garbage collection; until somebody asks, nothing is
 * counted.
 *
 * <p>The answer is a JSON object; more fields may come. Sizes are bytes, {@code null} is unknown:
 *
 * <ul>
 *   <li>{@code heap_used}, {@code heap_reserved} (what the JVM took from the system so far),
 *       {@code heap_resident} (how much of that is in memory), {@code heap_limit};
 *   <li>{@code heap_setting}: the key in {@code [jvm]} of the layer's configuration the limit comes from;
 *   <li>{@code classes}, {@code code} (compiled code), {@code direct} (direct buffers);
 *   <li>{@code threads}, {@code collector}.
 * </ul>
 */
final class MemoryUsage {
    private MemoryUsage() {}

    private static final String API = "openbukkit:memory";

    /** Offers the function; nothing on a server without calls between plugins. */
    static void offer() {
        if (!SoulInterop.available()) {
            return;
        }
        var s = Native.scratch();
        MemorySegment function = s.alloc(SoulInterop.FunctionSpec.SIZE);
        function.set(JAVA_INT, SoulInterop.FunctionSpec.size, (int) SoulInterop.FunctionSpec.SIZE);
        function.set(JAVA_INT, SoulInterop.FunctionSpec.access, SoulInterop.FUNCTION_ACCESS_RESTRICTED);
        function.set(JAVA_INT, SoulInterop.FunctionSpec.flags, SoulInterop.FUNCTION_FLAG_CONCURRENT);
        function.asSlice(SoulInterop.FunctionSpec.name, SoulCore.Str.SIZE).copyFrom(s.str("usage"));
        MemorySegment spec = s.alloc(SoulInterop.ApiSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulInterop.ApiSpec.size, (int) SoulInterop.ApiSpec.SIZE);
        spec.asSlice(SoulInterop.ApiSpec.name, SoulCore.Str.SIZE).copyFrom(s.str(API));
        spec.set(JAVA_INT, SoulInterop.ApiSpec.major, 1);
        spec.set(JAVA_INT, SoulInterop.ApiSpec.later, SoulCore.OWNER_BACKGROUND);
        spec.asSlice(SoulInterop.ApiSpec.functions, SoulCore.Items.SIZE).copyFrom(s.items(function, 1));
        spec.set(
                ADDRESS, SoulInterop.ApiSpec.run, Native.upcall(MemoryUsage.class, "usage", SoulInterop.Fn.FunctionFn));
        int status = SoulInterop.offer(Native.plugin, spec, s.alloc(8));
        if (status != SoulCore.STATUS_OK) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, API + " is not offered: " + Native.lastError());
        }
    }

    /** The upcall; on any thread, without the layer's lock. */
    @SuppressWarnings("unused")
    private static int usage(MemorySegment user, MemorySegment ctx, MemorySegment call, MemorySegment answer) {
        try {
            NativeServices.write(answer, usage().toString().getBytes(StandardCharsets.UTF_8));
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "The JVM's memory cannot be read: " + Native.trace(t));
            return SoulCore.STATUS_ERROR;
        }
    }

    /** What the JVM tells now; collects no garbage. */
    static JsonObject usage() {
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long classes = 0;
        long code = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            var usage = pool.getType() == MemoryType.NON_HEAP ? pool.getUsage() : null;
            if (usage == null) {
                continue;
            }
            // "Metaspace" includes the pool "Compressed Class Space"; the code is in one pool
            // ("CodeCache") or in several ("CodeHeap 'profiled nmethods'").
            if (pool.getName().equals("Metaspace")) {
                classes = usage.getCommitted();
            } else if (pool.getName().startsWith("Code")) {
                code += usage.getCommitted();
            }
        }
        long direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(pool -> pool.getName().equals("direct"))
                .mapToLong(BufferPoolMXBean::getMemoryUsed)
                .sum();
        JsonObject out = new JsonObject();
        out.addProperty("heap_used", heap.getUsed());
        out.addProperty("heap_reserved", heap.getCommitted());
        OptionalLong resident = heapResident();
        if (resident.isPresent()) {
            out.addProperty("heap_resident", resident.getAsLong());
        } else {
            out.add("heap_resident", JsonNull.INSTANCE);
        }
        out.addProperty("heap_limit", heap.getMax());
        out.addProperty(
                "heap_setting", heapSetting(ManagementFactory.getRuntimeMXBean().getInputArguments()));
        out.addProperty("classes", classes);
        out.addProperty("code", code);
        out.addProperty("direct", direct);
        out.addProperty("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        out.addProperty("collector", collector());
        return out;
    }

    /**
     * The key in {@code [jvm]} that sets the largest heap: the layer passes {@code max-heap} as an
     * {@code -Xmx} before the options of {@code options}, whose own one wins.
     */
    static String heapSetting(List<String> arguments) {
        long limits = arguments.stream()
                .filter(a -> a.startsWith("-Xmx") || a.startsWith("-XX:MaxHeapSize="))
                .count();
        return limits > 1 ? "options" : "max-heap";
    }

    private static String collector() {
        String names = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(GarbageCollectorMXBean::getName)
                .collect(Collectors.joining(" "));
        return names.startsWith("G1")
                ? "G1"
                : names.startsWith("ZGC")
                        ? "Z"
                        : names.startsWith("PS") ? "Parallel" : names.startsWith("Copy") ? "Serial" : names;
    }

    /** How much of the heap is in memory; empty where the JVM or the system does not tell. */
    private static OptionalLong heapResident() {
        if (Native.resident == 0) {
            return OptionalLong.empty();
        }
        try {
            // What jcmd's GC.heap_info prints; it stops no thread.
            String info = (String) ManagementFactory.getPlatformMBeanServer()
                    .invoke(
                            new ObjectName("com.sun.management:type=DiagnosticCommand"),
                            "gcHeapInfo",
                            new Object[] {},
                            new String[] {});
            TreeMap<Long, Long> ranges = ranges(info);
            if (ranges.isEmpty()) {
                return OptionalLong.empty();
            }
            MethodHandle resident = Native.LINKER.downcallHandle(
                    MemorySegment.ofAddress(Native.resident), FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG));
            long sum = 0;
            for (var range : ranges.entrySet()) {
                long bytes = (long) resident.invokeExact((long) range.getKey(), range.getValue() - range.getKey());
                if (bytes < 0) {
                    return OptionalLong.empty();
                }
                sum += bytes;
            }
            return OptionalLong.of(sum);
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "The heap's address is not known: " + t);
            return OptionalLong.empty();
        }
    }

    private static final Pattern RANGE = Pattern.compile("\\[0x([0-9a-f]+)(?:, ?0x[0-9a-f]+)?, ?0x([0-9a-f]+)\\)");

    /**
     * The address ranges the text of {@code GC.heap_info} names, from the first to the last address of
     * each {@code [0x…, 0x…, 0x…)}, by their start. A generation's spaces lie inside its own range:
     * ranges that overlap become one, so nothing counts twice.
     */
    static TreeMap<Long, Long> ranges(String info) {
        TreeMap<Long, Long> found = new TreeMap<>();
        Matcher m = RANGE.matcher(info);
        while (m.find()) {
            found.merge(Long.parseLong(m.group(1), 16), Long.parseLong(m.group(2), 16), Math::max);
        }
        TreeMap<Long, Long> merged = new TreeMap<>();
        found.forEach((start, end) -> {
            var last = merged.lastEntry();
            if (last != null && start <= last.getValue()) {
                merged.put(last.getKey(), Math.max(last.getValue(), end));
            } else {
                merged.put(start, end);
            }
        });
        return merged;
    }
}
