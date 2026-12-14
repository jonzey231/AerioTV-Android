---
paths:
  - "app/src/main/java/com/aeriotv/android/core/sync/**"
---
# Sync (Google Drive and Dispatcharr)

- Dispatcharr Sync follows `docs/DispatcharrSyncSchema.md`. The file is byte-identical in the Android
  and Apple repos. Search its section headings and read only what you need. A schema change updates
  the document and both apps (see its sections 6 and 10).
- Never write a Dispatcharr App Data key before reading it in the same session.
- Playlist definitions and credentials are never stored in Dispatcharr Sync.
- Merges are per item by that item's change time, never by push time. Removals need tombstones
  (`SyncStamps`), or a merge brings items back.
