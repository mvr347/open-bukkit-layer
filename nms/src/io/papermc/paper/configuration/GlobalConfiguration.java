// SPDX-License-Identifier: Apache-2.0
package io.papermc.paper.configuration;

import org.openbukkit.nms.NmsHost;
import org.openbukkit.nms.PaperMembers;

/**
 * Paper's settings of the whole server ({@code GlobalConfiguration.get()}) as far as plugins read
 * them. Plugins that find this class rely on its {@code proxies} (floodgate, EssentialsX, XSeries):
 * a section a plugin of scripts/internals-refs.txt reads must be here, or the plugin fails where it
 * would fall back without the class.
 */
public class GlobalConfiguration extends ConfigurationPart {
    private static final GlobalConfiguration INSTANCE = new GlobalConfiguration();

    public Proxies proxies = new Proxies();
    public Collisions collisions = new Collisions();

    public static GlobalConfiguration get() {
        return INSTANCE;
    }

    /** Paper's {@code proxies} section, with the server's own proxy settings. */
    public class Proxies extends ConfigurationPart {
        private final NmsHost.ProxySetup setup = PaperMembers.proxySetup();

        public BungeeCord bungeeCord = new BungeeCord();
        public Velocity velocity = new Velocity();
        public boolean proxyProtocol;

        public boolean isProxyOnlineMode() {
            return setup.onlineMode();
        }

        public class BungeeCord extends ConfigurationPart {
            public boolean enabled = setup.bungeeCord();
            public boolean onlineMode = setup.proxyChecksAccounts();
        }

        public class Velocity extends ConfigurationPart {
            public boolean enabled = setup.velocity();
            public boolean onlineMode = setup.proxyChecksAccounts();
            /** Always empty: plugins do not get the secret. */
            public String secret = "";
        }
    }

    /** Paper's {@code collisions} section. */
    public class Collisions extends ConfigurationPart {
        public boolean enablePlayerCollisions = true;
    }
}
