// Server URL and persistence backend for the Cairn API client, used by apps/web
// (docs/decisions/web-app-adr.md).
//
// Two things are app-specific and therefore injected rather than hardcoded here:
//   - the server URL (VITE_API_URL or the serving origin on web) —
//     supplied via configureServerUrl.
//   - the persistence backend (localStorage on web) —
//     supplied as a StorageAdapter via configureStorage.
// Both must be configured once during app startup.

export interface StorageAdapter {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
  removeItem(key: string): Promise<void>;
}

let storage: StorageAdapter | null = null;
let serverUrl = '';

/** Configure the persistence backend. Must be called once during app startup. */
export function configureStorage(adapter: StorageAdapter): void {
  storage = adapter;
}

/** Set the server URL. Must be called once during app startup. */
export function configureServerUrl(url: string): void {
  serverUrl = url;
}

/** The configured persistence backend. Exported for the auth layer, which
 *  persists the session through the same adapter. */
export function getStorage(): StorageAdapter {
  if (!storage) {
    throw new Error('Storage adapter not configured. Call configureStorage() first.');
  }
  return storage;
}

export function getServerUrl(): string {
  return serverUrl;
}
