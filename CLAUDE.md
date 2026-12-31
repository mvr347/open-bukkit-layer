# Notes for Claude on the fork

## Lessons

- **A chunk in its load event may refuse `blocks.get` while `chunks.read` still works (2026-12-28, live log of the fork's owner).** `Chunk#getTileEntities`
  threw "Chunk unavailable for block read" into plugins' `ChunkLoadEvent` handlers. It now falls back to the chunk's sections. The same read ran the caller's
  predicate only after building a state for every block entity: run predicates first, as Paper does.
- **`isChunkLoaded` must answer false, never throw**, for a chunk or world the server does not hold.
- **Merge upstream release tags, not upstream `main`**: `main` of the layer pins a server interface newer than the latest server release.
- **Per-player state the layer keeps must be dropped in `VServer.left` (2026-12-29).** Boss bars stayed "seen" by a player who left, so `showBossBar`/`addPlayer`
  after a rejoin sent nothing; pending cookie requests never ended. A new map or set keyed by player gets its removal there.
- **A `WeakHashMap` whose value holds the key never frees anything (2026-12-29)** (`NmsBridge` menu views held their menu). Make such a value weak.
- **Break a load-order cycle inside the cycle (2026-12-29).** "Load the first remaining file" also loaded plugins that only depended on the cycle before their
  dependencies.
- **A clean auto-merge can still be wrong (2026-12-31, 0.1.61).** Upstream cuts releases from its own branch, so a fork patch or an upstream cherry-pick can land
  twice without a conflict (`NmsBridge.playerKeys` doubled). After a merge, `git diff <new tag> HEAD` must equal `git diff <old tag> <old fork head>`; then build.
