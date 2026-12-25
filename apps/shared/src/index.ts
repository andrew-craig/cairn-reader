// Public surface of the @cairn/shared package: framework-agnostic code used by
// apps/web — the data-model types, the API server-URL /
// persistence layer, and the authentication / token-refresh state machine. The
// latter two are parameterized over an injected default URL and a
// StorageAdapter, which the web app supplies (serving origin + localStorage).
export * from './types';
export * from './config/api';
export * from './services/auth';
export * from './utils/date';
export * from './utils/errors';
export * from './utils/http';
export * from './utils/readProgress';
export * from './utils/social';
export * from './utils/throttle';
