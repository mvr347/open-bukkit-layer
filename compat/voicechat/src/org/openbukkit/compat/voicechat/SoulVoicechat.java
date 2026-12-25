// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The layer's {@code voicechat} plugin: offers {@link BukkitVoicechatService} as the Simple Voice
 * Chat plugin does; the API's plugins it registers are initialized with the first tick, when
 * every plugin is enabled, and those registered later at once.
 */
public final class SoulVoicechat extends JavaPlugin {
    private final Api api = new Api();

    @Override
    public void onEnable() {
        BukkitVoicechatService service = api::register;
        getServer().getServicesManager().register(BukkitVoicechatService.class, service, this, ServicePriority.Normal);
        getServer().getScheduler().runTask(this, api::start);
    }

    @Override
    public void onDisable() {
        api.stop();
    }
}
