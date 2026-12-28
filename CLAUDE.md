# Notes for Claude on the fork

## Lessons

- **A chunk in its load event may refuse `blocks.get` while `chunks.read` still works (2026-12-28, live log of the fork's owner).** `Chunk#getTileEntities`
  threw "Chunk unavailable for block read" into plugins' `ChunkLoadEvent` handlers. It now falls back to the chunk's sections. The same read ran the caller's
  predicate only after building a state for every block entity: run predicates first, as Paper does.
- **`isChunkLoaded` must answer false, never throw**, for a chunk or world the server does not hold.
- **Merge upstream release tags, not upstream `main`**: `main` of the layer pins a server interface newer than the latest server release.
