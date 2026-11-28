# Architecture

```
 app ──► feature-{auth,notes,import,backup,settings}   (Compose UI, Android)
            │
            ▼
        core-security (Android) ── Session, BiometricStore(Keystore), ScreenProtection, ClipboardGuard
            │                       │
            ▼                       ▼
        core-domain (JVM) ─────► core-database (Android/Room: RoomVaultStore, ciphertext-only tables)
   Note/NoteRepository/Search       │
   ImportService/AutoLockPolicy     ▼
   Markdown/PlaintextExporter    core-crypto (JVM): Argon2id/HKDF/AEAD, Vault QNV1, Backup QNBK1, MiniJson
            │
            ▼
        avernus-compat (JVM): detector + CVBFv4 reader  (read-only)
```

* **Pure-JVM modules** (`core-crypto`, `avernus-compat`, `core-domain`) contain every security-relevant decision and are the ones compiled+tested in the authoring sandbox. UI modules contain no crypto.
* **Port/adapter:** `VaultStore` (blocking, transactional) is implemented by `InMemoryVaultStore` (tests) and `RoomVaultStore` (device).
* **Flow:** unlock → `Session` derives KEK, unwraps DEK → `NoteRepository.load()` decrypts all records into memory → search/sort in memory (no plaintext index on disk) → lock wipes DEK and drops the in-memory list.
* **Import (Avernus):** SAF pick (file, salt, optional keyfile) → detect → Argon2id (256 MiB) → HMAC → AEAD → JSON → preview → confirm → single transaction {write notes, re-read & compare} → report. Any exception rolls back.
* **Productization hooks:** `Argon2Provider` (native swap), `VaultStore` (alternate storage), `ImportService` (add importers e.g. other note apps), `PlaintextExporter` (policy-gated), Markdown parser is renderer-agnostic.
* **Deploy:** offline-first; no backend. CI suggestion: GitHub Actions (`tools/jvm_verify.sh`-equivalent `./gradlew test`, lint, `assembleRelease`), signing via GitHub secrets.

## Threading and state (Phase 2)
```
 Compose screens ──collectAsStateWithLifecycle──► NotesController.state (immutable NotesUiState)
      │ events (create/pin/trash/...)                     ▲ combine(repo.notes, folders, quarantined, local)
      ▼                                                   │
 NotesViewModel(viewModelScope) ─► NotesController ─► NoteRepository (suspend writes, in-memory reads)
                                       │                    │ access.run { }   (fair Mutex + 1 background thread)
                                       ▼                    ▼
                                EditorController      UnlockedVault ─► VaultStore (Room, off the main thread)
```
* `VaultAccess` is the single serialisation point for the vault/database: note writes, draft writes, import commit, password rotation, restore and backup all use it, so they cannot interleave. It is NOT re-entrant: never call `run` inside a `run` block.
* Reads (`get`, `query`, search) use the in-memory decrypted snapshot and are non-blocking; no plaintext index exists on disk.
* `Session` owns the `AutoLockPolicy`/`LockCoordinator`; `AppLockController` (Application) is the only process lifecycle observer. Activities hold no lock state, so recreation cannot duplicate observers.
* On lock the host clears the ViewModelStore: controllers/editors (and their decrypted text) are dropped. Unsaved edits survive as encrypted draft records and are applied after the next unlock (`recoverDrafts`).
