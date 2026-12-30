# PerWorlds adapter

Lets [PerWorlds](https://hangar.papermc.io/TheNextLvl/PerWorlds) save and load the player data of each
group of worlds on the Open Bukkit Layer. On Paper, PerWorlds reads Paper's configuration
(`GlobalConfiguration`) and changes Mojang's player directly; this adapter provides its own class of
that name (`SimpleVersionHandler` of PerWorlds' 26.4 internals), which does the same through the
Bukkit API. Only PerWorlds sees it: the layer's own `GlobalConfiguration` has no `advancements`.

Advancements are separate for each group, too: PerWorlds' saved ones replace the player's without their
rewards, chat messages and events, as on Paper. What a group lacks, the player can earn there at once; on
Paper only after joining again. This needs a server with `soulshale.players` 1.37. With an older one the
advancements stay with the player and are the same in every group. The tab that was open in the
advancement screen is not kept.

## Licence

GPL-3.0-only, like the Open Bukkit Layer it extends. It is the Open Bukkit Layer's own code written
against the replaced class's members: it contains no code of PerWorlds.
