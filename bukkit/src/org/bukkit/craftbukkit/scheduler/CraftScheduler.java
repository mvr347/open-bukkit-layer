// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.scheduler;

import org.bukkit.scheduler.BukkitScheduler;

/** Compatibility name of the server's scheduler: plugins tell the server's scheduler by it. */
public abstract class CraftScheduler implements BukkitScheduler {
    protected CraftScheduler() {}

    /** Paper's timer of a {@code Runnable} or a {@code Consumer} of the task (ESU calls it). */
    public abstract org.bukkit.scheduler.BukkitTask runTaskTimer(
            org.bukkit.plugin.Plugin plugin, Object task, long delay, long period);

    /** {@link #runTaskTimer(org.bukkit.plugin.Plugin, Object, long, long)} off the server thread. */
    public abstract org.bukkit.scheduler.BukkitTask runTaskTimerAsynchronously(
            org.bukkit.plugin.Plugin plugin, Object task, long delay, long period);
}
