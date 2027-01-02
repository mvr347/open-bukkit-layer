// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.nio.file.Path;
import java.util.function.UnaryOperator;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.server.dedicated.DedicatedServerSettings;

/**
 * The shadow server's {@code DedicatedServer.settings}: server.properties as the server started
 * with it, which {@code DedicatedServer}'s own getters read ({@code getMotd}, {@code viewDistance},
 * {@code isUsingWhitelist}, ...; Mojang's {@code placeNewPlayer} path and plugins call them). A
 * plugin's change through its setters stays here: Soulshale owns the file and reads its settings
 * itself, so nothing writes the file.
 */
public final class ShadowSettings extends DedicatedServerSettings {
    private volatile DedicatedServerProperties properties;

    ShadowSettings(Path source) {
        super(source);
        properties = super.getProperties();
    }

    @Override
    public DedicatedServerProperties getProperties() {
        return properties;
    }

    @Override
    public void forceSave() {}

    @Override
    public synchronized DedicatedServerSettings update(UnaryOperator<DedicatedServerProperties> change) {
        properties = change.apply(properties);
        return this;
    }
}
