# Cairn Architecture

This document provides a detailed overview of Cairn's architecture, design decisions, data flows, and technical implementation across the iOS app, the Android app, the web app, the KOReader plugin, and all backend services.

## Table of Contents

- [System Overview](#system-overview)
- [iOS App](#ios-app)
- [Android App](#android-app)
- [React Native App](#react-native-app)
- [Web App](#web-app)
- [KOReader Plugin](#koreader-plugin)
- [User Service](#user-service)
- [Read Service](#read-service)
- [Email Ingest Service](#email-ingest-service)
- [Security Considerations](#security-considerations)
- [Performance Considerations](#performance-considerations)
- [Monitoring & Observability](#monitoring--observability)

## System Overview

Cairn is a microservices-based read-it-later application backend designed for scalability, reliability, and maintainability. The system consists of multiple independent services that communicate via REST APIs.

### High-Level Architecture

```mermaid
flowchart TB
    subgraph Clients["Client Layer"]
        IOS["iOS App<br/>Swift / SwiftUI"]
        Mobile["Android App<br/>Kotlin / Compose"]
        Web["Web App<br/>React / Vite"]
        KOReader["KOReader Plugin<br/>Lua"]
    end

    subgraph Backend["Backend Services"]
        UserSvc["User Service<br/>Auth · Users · JWT"]
        ReadSvc["Read Service<br/>Content · Articles · RSS Subscriptions"]
        EmailSvc["Email Ingest Service<br/>Newsletter Ingestion"]
    end

    DB[("PostgreSQL<br/>one consolidated instance,<br/>separate logical DB per service")]

    IOS -->|REST| UserSvc
    IOS -->|REST| ReadSvc
    Mobile -->|REST| UserSvc
    Mobile -->|REST| ReadSvc
    Web -->|REST| UserSvc
    Web -->|REST| ReadSvc
    KOReader -->|REST| UserSvc
    KOReader -->|REST| ReadSvc
    EmailSvc -->|"internal bulk delivery"| ReadSvc

    UserSvc --> DB
    ReadSvc --> DB
    EmailSvc --> DB
```

### Port Reference

Ports differ between what a service listens on inside its container and where the dev Docker Compose (`infrastructure/docker/dev/docker-compose.yml`) exposes it on the host. Service-to-service calls inside the Docker network always use container ports; a developer hitting a service from their own machine uses the dev host port.

| Service | Container Port | Dev Host Port |
|---|---|---|
| User Service | 8080 | 8082 |
| Read: Content Service | 8080 | 8083 |
| Read: Content Worker (health only) | 8084 | 8084 |
| Read: RSS Fetcher Service | 8081 | 8085 |
| Read: RSS Fetcher Worker (health only) | 8086 | 8086 |
| Email Ingest Service | 8087 | 8089 |
| Email Ingest Worker (health only) | 8090 | 8090 |
| HashiCorp Vault | 8200 | 8200 |
| PostgreSQL | 5432 | 5432 |

The selfhost single-container build (`infrastructure/docker/selfhost/`) runs every service behind one process and exposes it on a single port, `8099`.

### Design Principles

1. **Service Isolation**: Each service owns its data; no direct database access across services
2. **REST-Only Communication**: Services communicate exclusively via HTTP REST APIs
3. **Eventual Consistency**: Acceptable for content delivery; outbox pattern ensures reliability
4. **Idempotency**: Operations designed to be safely retried
5. **Fail-Safe Defaults**: Graceful degradation when dependencies are unavailable
6. **Single Responsibility**: Each service has a clear, focused purpose

---

## iOS App

The iOS App (`apps/ios`) is a native Swift/SwiftUI client and the only iOS build; it replaced the React Native app's iOS build and keeps its bundle id (`com.cairnapp.cairnreader`). It talks to the same REST APIs and follows the same offline model as the React Native App below, built from system components (`TabView`, `NavigationStack`, `List`, `.searchable`, `.swipeActions`, sheets and forms).

**Technology Stack**:
- Swift 6, SwiftUI, iOS 26 minimum (iPhone and iPad)
- Keychain for the session; `identifierForVendor` as the device ID for device login
- GRDB (SQLite) for the per-user Reads store and outbox, in the App Group container
- `NWPathMonitor` for connectivity; a web view for the reader
- Fastlane (`apps/ios/fastlane`) and the `iOS Native TestFlight` workflow for releases

**Data ownership**: Reads articles live in the on-device store and screens observe it; every edit goes through the outbox; everything that belongs to the signed-in user is owned by one `UserSession` that ends at sign-out. See [apps/ios/CLAUDE.md](/apps/ios/CLAUDE.md) for the code layout and details.

## Android App

The Android App (`apps/android`) is a native Kotlin/Jetpack Compose client, ported from the iOS App and developed together with it: the same types, rules and data ownership, with Material 3 components. It is not released yet; it replaces the React Native App below once it has passed QA on physical devices.

**Technology Stack**:
- Kotlin, Jetpack Compose with Material 3, Navigation 3; Android 10 (API 29) minimum
- A file encrypted with an Android Keystore key for the session; `ANDROID_ID` as the device ID for device login
- Room (SQLite) for the per-user Reads store and outbox; DataStore for the server URL
- OkHttp for requests; `ConnectivityManager` for connectivity; a `WebView` for the reader, with the iOS App's page, stylesheet and fonts

See [apps/android/CLAUDE.md](/apps/android/CLAUDE.md) for the code layout, how it maps to the iOS code, and where the two deliberately differ.

## React Native App

The React Native App (`apps/mobile`) is the previous Android client: it gets no new features and is removed once the native Android App replaces it. It is an Expo client for Android (it also runs on web for development) that lets users save and read articles from RSS feeds, newsletters, and manually added links. It contains no business logic of its own — auth and storage both live in the backend services — and acts as a thin REST client with local persistence for tokens and an offline-friendly article cache.

### Service Purpose and Responsibilities

**Core Responsibilities**:
- Tab-based navigation across Feed (skim list), Reads (articles to read or triage), and You (profile/settings), plus modal/stack screens for article detail, adding links, and search
- Device-ID and email/password authentication, with proactive access-token refresh before each API call
- A service layer (`AuthService`, `ReadService`) that attaches `Authorization: Bearer` headers and retries on 401/5xx
- Local persistence via AsyncStorage (auth tokens, the chosen backend server URL, and a stale-render snapshot of the last Feed page) and SQLite (the offline-capable Reads article store — see "Offline Reading" below)
- Runtime backend switching (a server URL field on the login screen) for pointing the app at a self-hosted or local backend without a rebuild

**Technology Stack**:
- React Native 0.81 + Expo SDK 54 (Android; Web for development)
- TypeScript, React Navigation (stack + bottom tabs)
- React Context (`AuthContext`) for auth state
- `@cairn/shared` workspace package for the API config layer and data types (shared with the web app)
- AsyncStorage for the Feed snapshot and auth/session state; `expo-sqlite` for the offline Reads store; `expo-network` for connectivity detection
- `react-native-render-html` for rendering saved article content

### App Architecture

```mermaid
flowchart LR
    subgraph MobileApp["React Native App (Expo)"]
        direction TB
        Login["LoginScreen<br/>device ID or email/password"]
        AddArticle["AddArticleScreen<br/>(global modal, + header button)"]

        subgraph FeedTab["Feed tab"]
            Feed["FeedScreen"]
        end

        subgraph ReadsTab["Reads tab"]
            Reads["ReadsScreen"]
            Bookmarks["BookmarksScreen"]
        end

        Detail["ReadArticleDetailScreen<br/>(shared reader)"]

        subgraph YouTab["You tab"]
            You["YouScreen"]
            Account["AccountScreen"]
            Rss["RssScreen"]
            Newsletters["NewslettersScreen"]
            About["AboutScreen"]
        end

        subgraph Services["Service layer (src/services/)"]
            AuthSvc["AuthService"]
            ReadSvc["ReadService"]
        end

        AuthCtx["AuthContext (React Context)"]
        Storage["AsyncStorage<br/>tokens + article cache"]
    end

    subgraph Backend["Backend services (single server URL, path-routed)"]
        UserSvc["User Service<br/>:8082"]
        Content["Content Service<br/>:8083"]
        EmailIngest["Email Ingest Service<br/>:8089"]
    end

    Login -->|"loginWithDevice() / loginWithEmail()"| AuthSvc
    AuthCtx -->|"ensureValidToken() on launch"| AuthSvc
    AuthSvc -->|"persist access + refresh tokens"| Storage
    AuthSvc -->|"POST /api/v1/auth/..."| UserSvc

    Feed --> ReadSvc
    Reads --> ReadSvc
    Bookmarks --> ReadSvc
    Detail --> ReadSvc
    AddArticle --> ReadSvc
    Rss --> ReadSvc
    Newsletters --> ReadSvc

    Feed --> Detail
    Reads --> Detail

    ReadSvc -->|"getAccessToken()"| AuthSvc

    ReadSvc -->|"Bearer token · /api/v1/content/..."| Content
    ReadSvc -->|"Bearer token · /api/v1/source/email/..."| EmailIngest

    You --> Account
    You --> Rss
    You --> Newsletters
    You --> About
    You --> Bookmarks
```

The app talks to a single backend server URL (defaulting to `https://cairnreader.app`, overridable per-device) rather than per-service hosts; the ports above are the underlying services that URL's `/api/v1/...` paths route to in the dev `docker-compose` environment.

### Offline Reading

Reads articles are readable with no network connection, and edits made offline sync once the connection returns. Feed items are never written to the local store or prefetched and stay online-only (only the last Feed page is kept as a stale-render snapshot).

- **Local store**: a single on-device SQLite database (`expo-sqlite`, `apps/mobile/src/services/db.ts`) holds an `articles` table (metadata, user state, and an opportunistically cached `body`) and an `outbox` table, migrated via `PRAGMA user_version`. `ArticleStore` is a read-through cache for the initial render of the Reads, Bookmarks, and article-detail screens — pagination against the network is unaffected.
- **Body prefetch**: after every list sync, `ArticlePrefetchService` downloads `cleaned_html` in the background for unread/reading articles with no cached body — newest first, 3 concurrent workers, capped at the 100 most recently added Reads articles, then evicts cached bodies outside that cap. A body is diffed against the server's `content_hash` from the list page, so an unchanged body is never re-downloaded; a changed hash clears the stale cached body until it's refetched.
- **Mutation outbox**: status, favorite, scroll-position, and archive edits write to the local store first, then attempt the backend call; a `NetworkError` (server unreachable) queues the write in the `outbox` table instead of losing it. The outbox drains in FIFO order on reconnect, replaying each row until one comes back retryable (network/401/5xx), which halts the batch to preserve ordering — a definitive 4xx drops the row instead of retrying it forever.
- **Connectivity and sync triggers**: `expo-network` backs a global offline banner and gates the prefetch pass and the article-detail network fetch (both skip outright while offline; mutations instead just attempt the call and let a thrown `NetworkError` route them to the outbox). A sync (outbox drain, then prefetch) fires on reconnect, on the app returning to the foreground, and on every Reads sync (including pull-to-refresh) — never merely because the app happens to be online or active.
- **Conflict resolution**: last-write-wins, no client timestamps or server versioning — acceptable for a single-device-dominant read-it-later app, but a replayed offline write can clobber a newer value written from another device in the meantime.
- **Out of scope**: the web app (no service worker/IndexedDB — an explicit non-goal per `docs/detailed_requirements/web_app_requirements.md`), image caching (remote `<img>` URLs still fail silently offline; tracked separately), backend delta-sync/ETag support, and manual per-article download (prefetch is automatic, not user-triggered).

---

## Web App

The Web App is a React (Vite) browser client offering the same core reading experience as the mobile app — a Feed and a Reads list, RSS/newsletter subscriptions, and saved links — served as a single-page application, typically same-origin with the backend it talks to.

### Service Purpose and Responsibilities

**Core Responsibilities**:
- Route-based navigation across Feed, Reads, and You (account/rss/newsletters/bookmarks/about), guarded by a `RequireAuth` route wrapper
- Email/password authentication only — browsers have no Expo device identifier, so device-ID login (mobile-only) isn't offered
- A service layer: `AuthService` comes from `@cairn/shared` (shared with the React Native App); `ReadService` and `SystemService` live in `apps/web/src/services` and are ported from the React Native App's equivalents, with a `localStorage` adapter (`storage.ts`)
- Session persistence via `localStorage`, with proactive token refresh and a single 401-retry choke point (`fetchWithAuth`)
- Same-origin backend resolution by default (`window.location.origin`), overridable via `VITE_API_URL` in development — this is what lets the selfhost single-container build (port `8099`) serve the SPA and all APIs behind one origin

**Technology Stack**:
- React + Vite, TypeScript
- React Router (`BrowserRouter`)
- React Context (`AuthContext`) for auth state
- `@cairn/shared` workspace package for the API config layer and data types (shared with the mobile app)
- `localStorage` for token and session persistence

### App Architecture

```mermaid
flowchart TB
    subgraph Browser["Web App (apps/web) — Browser"]
        direction TB

        subgraph Routing["App.tsx — BrowserRouter"]
            Login["/login (Login.tsx)"]
            RequireAuth{"RequireAuth<br/>(isAuthenticated?)"}
            AppLayout["AppLayout<br/>(Sidebar / BottomNav)"]
            Feed["/feed, /feed/:id"]
            Reads["/reads, /reads/:id"]
            You["/you, /you/account, /you/rss,<br/>/you/newsletters, /you/bookmarks,<br/>/you/about"]
        end

        AuthCtx["AuthContext<br/>(user, isAuthenticated, login, logout)"]

        subgraph Services["Service layer (src/services)"]
            AuthSvc["AuthService (@cairn/shared)"]
            ReadSvc["ReadService (read.ts)"]
            SystemSvc["SystemService (system.ts)"]
        end

        subgraph SharedCfg["@cairn/shared config"]
            ServerUrl["getServerUrl / setServerUrl<br/>(seeded from VITE_API_URL<br/>or window.location.origin)"]
            FetchAuth["fetchWithAuth()<br/>proactive refresh + 401 retry"]
        end

        LS[("localStorage<br/>access/refresh token, user,<br/>expires_at, server_url")]

        Login -->|"loginWithEmail()"| AuthSvc
        RequireAuth -->|unauthenticated| Login
        RequireAuth -->|authenticated| AppLayout
        AppLayout --> Feed & Reads & You

        Feed --> ReadSvc
        Reads --> ReadSvc
        You --> ReadSvc
        You --> SystemSvc

        Login --> AuthCtx
        AppLayout --> AuthCtx
        AuthCtx --> AuthSvc
        AuthSvc --> LS
        AuthSvc --> ServerUrl

        ReadSvc --> FetchAuth
        FetchAuth --> AuthSvc
        ReadSvc --> ServerUrl
        SystemSvc --> ServerUrl
    end

    subgraph Backend["Backend Services (REST over HTTPS)"]
        UserSvc["User Service<br/>host :8082 → container :8080<br/>/api/v1/auth/*, /api/v1/user/*"]
        ContentSvc["Content Service (Read)<br/>host :8083 → container :8080<br/>/api/v1/content/*"]
        RssSvc["Ingest RSS Service (Read)<br/>host :8085 → container :8081"]
        EmailSvc["Email Ingest Service<br/>host :8089 → container :8087<br/>/api/v1/source/email/*"]
    end

    AuthSvc -->|"login / register / refresh / logout"| UserSvc
    ReadSvc -->|"content CRUD, search,<br/>detect-url, discover-feed,<br/>unified subscriptions"| ContentSvc
    ReadSvc -->|"get/create newsletter<br/>ingest address"| EmailSvc
    SystemSvc -->|"GET /health/live<br/>(configured backend origin)"| ContentSvc
    ContentSvc -.->|"server-to-server<br/>(feed polling proxy,<br/>not called from the browser)"| RssSvc
```

### Authentication and Session Handling

- `AuthService` is the `@cairn/shared` implementation (the React Native App subclasses it to add device-ID login and account upgrade). The web app wires in a `localStorage` storage adapter instead of `AsyncStorage` and uses email/password login only — there is no device-ID login.
- Tokens (`access_token`, `refresh_token`, `expires_at`, `user`) are cached both in static class fields and `localStorage`, so any tab reload rehydrates the session via `AuthService.initialize()`.
- `AuthService.fetchWithAuth()` is the single choke point every authenticated service call goes through: it proactively refreshes a token expiring within 5 minutes, and reactively retries once on an HTTP 401 before giving up and clearing the session.
- `AuthContext` wraps the router, exposes `{ user, isAuthenticated, isLoading, login, logout }`, and subscribes to `AuthService.onAuthStateChange` so a token wipe triggered deep inside a service call (e.g. a failed refresh) is reflected in the UI and redirects to `/login` via the `RequireAuth` route guard.
- Unlike the mobile app, the web app does not expose a runtime UI to change the backend URL — only mobile has that.

### API Client Layer

- `ReadService` and `SystemService` are thin, per-domain wrappers around `fetch`/`AuthService.fetchWithAuth`, each ported from the equivalent mobile service and adapted to `@cairn/shared`'s `getServerUrl()`.
- `ReadService` talks to the Content Service for everything under `/api/v1/content/*` — the Feed and Reads lists (`?list=feed|reads`), search, saving/removing articles, URL/feed detection, the unified subscriptions list, and choosing Feed or Reads per source — and to the Email Ingest Service for the user's newsletter ingest address. The Content Service, not the browser, is what talks to the Ingest RSS Service server-to-server.
- All response envelopes (`{ data, pagination? }` / `{ message | error }`) are parsed consistently, and backend DTOs are mapped into the shared `Article` UI shape before components ever see them.

---

## KOReader Plugin

The KOReader Plugin (`apps/koreader`) is a Lua plugin for [KOReader](https://koreader.rocks), a reading app for e-readers. It signs in with email and password and syncs only when the user asks. A sync sends the queued changes (finished, favourite, archived), lists all of Reads, removes articles that are no longer there to read, and downloads new ones as EPUB files from the Content Service. See [apps/koreader/CLAUDE.md](/apps/koreader/CLAUDE.md) for the code layout and sync rules.

---

## User Service

The User Service is responsible for managing user access to the Cairn platform, including user registration, authentication, and account management. It provides stateless JWT-based authentication with secure key management through HashiCorp Vault.

### Service Purpose and Responsibilities

**Core Responsibilities**:
- User account creation and management (email/password or mobile device ID)
- Stateless JWT authentication with RS256 signing
- Refresh token management with automatic rotation and reuse detection
- Mobile device authentication via device ID (Android ID on Android, `identifierForVendor` on iOS; sent as `expo_device_id`)
- Account upgrade from device-only to email/password
- Authorization checks ensuring users can only access their own data
- Secure secrets management with HashiCorp Vault

**Technology Stack**:
- Go 1.25+
- Chi HTTP router (`go-chi/chi/v5`)
- PostgreSQL (`cairn_users` logical database) for user data, refresh tokens, and verification/reset tokens
- HashiCorp Vault for JWT key management
- JWT with RS256 (2048-bit RSA keys), `golang-jwt/jwt/v5`
- Bcrypt for password hashing (cost factor 12 by default; valid range 10–14)

### Service Architecture

```mermaid
flowchart TD
    subgraph Clients["Client Applications"]
        MobileApp["Mobile App"]
        WebApp["Web App"]
    end

    subgraph US["User Service (PORT=8080 in container, dev host :8082)"]
        direction TB
        Router["chi Router<br/>internal/handlers/router.go<br/>RequestLogger -> Recovery -> CORS -> RequireHTTPS -> SecurityHeaders"]
        RateLimiter["pkg/middleware RateLimit<br/>per-IP, in-memory, applies to /api/v1/auth/* only"]
        AuthMW["pkg/auth RequireAuth middleware<br/>validates RS256 JWT, puts user_id on request context"]
        AuthHandler["AuthHandler<br/>/api/v1/auth/*"]
        UserHandler["UserHandler<br/>/api/v1/user/*<br/>compares authenticated user_id to path user_id"]
        AuthService["AuthService"]
        UserServiceComp["UserService"]
        JWTManager["JWTManager<br/>internal/auth/jwt.go"]
        RefreshTokenService["RefreshTokenService<br/>internal/auth/refresh_token.go"]
        VaultClient["VaultClient + KeyRotationManager<br/>internal/auth/vault.go"]
        Repositories["Repositories<br/>internal/database"]
    end

    VaultStore[("HashiCorp Vault :8200<br/>RSA key pair (KV secrets)")]
    DB[("PostgreSQL: cairn_users<br/>users, refresh_tokens,<br/>email_verification_tokens")]
    OtherSvcs["Read services<br/>(validate JWTs independently)"]

    MobileApp -- HTTPS --> Router
    WebApp -- HTTPS --> Router
    Router --> RateLimiter --> AuthHandler
    Router --> AuthMW --> UserHandler
    AuthHandler --> AuthService
    UserHandler --> UserServiceComp
    AuthService --> JWTManager
    AuthService --> RefreshTokenService
    AuthService --> Repositories
    UserServiceComp --> Repositories
    Repositories --> DB
    VaultClient -- fetch keys at startup + periodic rotation --> VaultStore
    VaultClient --> JWTManager
    JWTManager -. public key used to verify .-> AuthMW
    VaultStore -. public key fetched independently .-> OtherSvcs
```

**Key Principles**:
1. **Stateless Authentication**: JWTs validated without database lookups (public key only)
2. **Refresh Token Rotation**: A new refresh token is issued — and the old one marked revoked — on every use, within the same `token_family`
3. **Vault Integration**: RSA key pair loaded from Vault at startup; `KeyRotationManager` can refresh keys on an interval and renew the Vault token, updating the live `JWTManager` in place
4. **Service-Layer Authorization**: Each `/api/v1/user/*` handler compares the authenticated `user_id` (from the validated JWT) against the `{user_id}` path parameter and returns `403` on mismatch — this is done in the handler/service layer, not by a dedicated authorization middleware (see "Authorization" under Security Considerations below)
5. **Multi-Device Support**: Email/password accounts work across devices; mobile-only accounts are single-device

### Authentication Flow

#### Registration and Login

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as User Service (chi router)
    participant Auth as AuthService
    participant DB as PostgreSQL

    rect rgb(235, 245, 255)
    note over Client,DB: Registration
    alt Email / password — POST /api/v1/auth/register
        Client->>API: {email, password}
        API->>Auth: Register(email, password)
        Auth->>Auth: ValidatePasswordStrength (min 8 chars; complexity required by default)
        Auth->>Auth: bcrypt.GenerateFromPassword(password, cost=12)
        Auth->>DB: INSERT INTO users (email, password_hash)
        DB-->>Auth: user row
    else Mobile device ID — POST /api/v1/auth/register/mobile
        Client->>API: {expo_device_id}
        API->>Auth: RegisterMobile(expoDeviceID, deviceInfo, ip)
        Auth->>DB: INSERT INTO users (expo_device_id)
        DB-->>Auth: user row
    end
    Auth->>Auth: JWTManager.GenerateToken(user.ID) — RS256, kid header
    Auth->>DB: INSERT INTO refresh_tokens (token_hash, token_family = new UUID)
    Auth-->>API: AuthResponse{user, access_token, refresh_token, expires_in}
    API-->>Client: 201 Created
    end

    rect rgb(255, 246, 230)
    note over Client,DB: Login
    alt Email / password — POST /api/v1/auth/login
        Client->>API: {email, password}
        API->>Auth: Login(email, password, deviceInfo, ip)
        Auth->>DB: SELECT * FROM users WHERE email = $1
        DB-->>Auth: user row
        Auth->>Auth: user.IsLocked()? (locked_until set after 5 consecutive failures, 15 min lockout)
        Auth->>Auth: bcrypt.CompareHashAndPassword(hash, password)
        alt invalid password
            Auth->>DB: RecordFailedLogin (increments failed_login_attempts)
            Auth-->>API: ErrInvalidCredentials
            API-->>Client: 401 Unauthorized
        else valid password
            Auth->>DB: ResetFailedLogins + UpdateLastLoginAt
        end
    else Mobile device ID — POST /api/v1/auth/login/mobile
        Client->>API: {expo_device_id}
        API->>Auth: LoginMobile(expoDeviceID, deviceInfo, ip)
        Auth->>DB: SELECT * FROM users WHERE expo_device_id = $1
        DB-->>Auth: user row
        Auth->>Auth: user.CanLoginWithDevice()? (false for hybrid accounts)
        alt hybrid account
            Auth-->>API: ErrHybridAccountDeviceLogin
            API-->>Client: 401 (must use email/password)
        end
    end
    Auth->>Auth: JWTManager.GenerateToken(user.ID)
    Auth->>DB: INSERT INTO refresh_tokens (new token_family)
    Auth-->>API: AuthResponse{user, access_token, refresh_token, expires_in}
    API-->>Client: 200 OK
    end
```

#### Token Refresh (Rotation + Reuse Detection)

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as User Service (chi router)
    participant RTS as RefreshTokenService
    participant DB as PostgreSQL

    Client->>API: POST /api/v1/auth/refresh {refresh_token}
    API->>RTS: ValidateAndRotateToken(token, deviceInfo, ip)
    RTS->>RTS: hash = SHA-256(token)
    RTS->>DB: SELECT * FROM refresh_tokens WHERE token_hash = $1

    alt token not found
        DB-->>RTS: no rows
        RTS-->>API: ErrRefreshTokenNotFound
        API-->>Client: 401 invalid refresh token
    else token expired
        DB-->>RTS: row, expires_at < now
        RTS->>DB: UPDATE refresh_tokens SET revoked_at = now() WHERE id = $1
        RTS-->>API: ErrTokenExpired
        API-->>Client: 401 refresh token expired
    else reuse detected (revoked_at set, and not a retry within 60s of rotation)
        DB-->>RTS: row, revoked_at IS NOT NULL
        RTS->>DB: UPDATE refresh_tokens SET revoked_at = now() WHERE token_family = $1
        note right of DB: entire token_family revoked —<br/>every session sharing this rotation chain is signed out
        RTS-->>API: ErrTokenReused
        API-->>Client: 401 token reuse detected
    else valid
        DB-->>RTS: row
        RTS->>DB: UPDATE refresh_tokens SET last_used_at = now() WHERE id = $1
        RTS->>RTS: generate new random 32-byte token, SHA-256 hash it
        RTS->>DB: INSERT new refresh_token row (same token_family)
        RTS->>DB: UPDATE refresh_tokens SET revoked_at = now(), rotated_at = now() WHERE id = $1 (old token, skipped on a retry)
        RTS-->>API: newRefreshToken, userID
        API->>API: JWTManager.GenerateToken(userID) — new access token
        API-->>Client: 200 {access_token, refresh_token, expires_in}
    end
```

Note on reuse detection: rotation and logout soft-revoke the previous token (`revoked_at` is set) and keep the row until it expires, so replaying any already-revoked token that has not yet expired is reuse and revokes the whole `token_family`. The one exception is a retry after a lost reply: a token replaced by a refresh (`rotated_at` set) less than 60 seconds ago gets a new token in the same family, as long as the family still has an active token (it has none after a logout, logout-all or reuse detection).

### JWT Token Management

**Access Tokens**:
- Lifetime: 15 minutes by default (`JWT_ACCESS_TOKEN_EXPIRY`)
- Signed with RS256 (2048-bit RSA private key); a `kid` header identifies the signing key for rotation
- Contains a `user_id` claim plus standard registered claims for authorization
- Stateless validation using the public key — no database lookups
- `iss` (`cairn-user-service`) and `aud` (`cairn-api`) are validated, not just the signature

**Refresh Tokens**:
- Lifetime: 30 days by default (`JWT_REFRESH_TOKEN_EXPIRY`)
- Cryptographically random 32-byte token, base64url-encoded; stored as a SHA-256 hash (never the raw token)
- Rotated on every use: new token issued, old token row marked revoked (`revoked_at`, retained until expiry), within the same `token_family`
- Tracks `device_info` (User-Agent) and `ip_address` for security monitoring
- `token_family` groups a chain of rotated tokens for reuse detection (see above)
- Cascade-deleted when the owning user is deleted
- An hourly background job (`tokenCleanupScheduler` in `main.go`, with an initial run at startup) deletes expired refresh tokens (this is the only hard delete)

**Token Claims Structure**:
```json
{
  "user_id": "uuid-v4",
  "iss": "cairn-user-service",
  "aud": ["cairn-api"],
  "sub": "uuid-v4",
  "iat": 1234567890,
  "nbf": 1234567890,
  "exp": 1234567890
}
```

### HashiCorp Vault Integration

**Purpose**: Secure storage and distribution of the JWT signing key pair.

**Vault Storage**:
- RSA private key (2048-bit) for JWT signing
- RSA public key for JWT validation (fetched independently by other services)
- Support for key rotation

**Vault Authentication**:
- Token authentication for development (`VAULT_TOKEN`)
- AppRole authentication for production (`VAULT_ROLE_ID` / `VAULT_SECRET_ID`)
- Periodic Vault token renewal via `KeyRotationManager` (interval configurable, disabled if 0)
- `/health/ready` includes a Vault connectivity check

**Key Rotation Support**:
- `KeyRotationManager` polls Vault on `JWT_KEY_ROTATION_INTERVAL` (disabled if 0) and swaps the live `JWTManager`'s key pair atomically on success
- Rolls back to the previous key pair if the rotation callback fails
- `kid` header lets validators pick the right public key across a rotation

### API Endpoints

**Health Checks** (no auth, no rate limiting):
```
GET  /health/live              # Liveness check
GET  /health/ready             # Readiness check (DB + Vault connectivity)
```

**Authentication Endpoints** (all under `/api/v1/auth`, rate-limited as a single group):
```
POST /api/v1/auth/register             # Create account with email/password
POST /api/v1/auth/register/mobile      # Create mobile-only account (Expo device ID)
POST /api/v1/auth/login                # Login with email/password
POST /api/v1/auth/login/mobile         # Login with Expo device ID
POST /api/v1/auth/refresh              # Exchange refresh token for new access + refresh token
POST /api/v1/auth/logout               # Revoke the sign-in (token family) a refresh token belongs to
POST /api/v1/auth/logout-all           # Revoke all refresh tokens for the user (requires auth)
POST /api/v1/auth/verify-email         # Verify email with token (JSON body)
GET  /api/v1/auth/verify-email         # Verify email with token (query param, for email links)
POST /api/v1/auth/resend-verification  # Resend verification email (requires auth)
```
Password reset (`/forgot-password`, `/reset-password`) is not implemented — see `services/users/CLAUDE.md`.

**User Management Endpoints** (all under `/api/v1/user`, all require JWT authentication):
```
GET    /api/v1/user/{user_id}            # Get user profile
PATCH  /api/v1/user/{user_id}            # Update user email
POST   /api/v1/user/{user_id}/upgrade    # Add email/password to a mobile-only account
PUT    /api/v1/user/{user_id}/password   # Change password
DELETE /api/v1/user/{user_id}            # Delete account and all associated data
```

### Database Schema

#### Users Table

```sql
CREATE TABLE users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email VARCHAR(255) UNIQUE,                     -- NULL for mobile-only
    password_hash VARCHAR(255),                     -- NULL for mobile-only
    expo_device_id VARCHAR(255) UNIQUE,             -- NULL for email-only
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    last_login_at TIMESTAMP WITH TIME ZONE,
    email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    failed_login_attempts INTEGER NOT NULL DEFAULT 0,
    locked_until TIMESTAMP WITH TIME ZONE,          -- account locked until this time (NULL = not locked)
    last_failed_login_at TIMESTAMP WITH TIME ZONE,

    -- Account type constraints
    CONSTRAINT check_account_type CHECK (
        (email IS NOT NULL AND password_hash IS NOT NULL) OR
        (expo_device_id IS NOT NULL)
    ),
    CONSTRAINT check_email_with_password CHECK (
        (email IS NULL AND password_hash IS NULL) OR
        (email IS NOT NULL AND password_hash IS NOT NULL)
    )
);

CREATE INDEX idx_users_email ON users(email) WHERE email IS NOT NULL;
CREATE INDEX idx_users_expo_device_id ON users(expo_device_id) WHERE expo_device_id IS NOT NULL;
CREATE INDEX idx_users_created_at ON users(created_at);
```

**Key Fields**:
- `id`: Primary UUID identifier
- `email` / `password_hash`: NULL together for mobile-only accounts
- `expo_device_id`: the device's ID (Android ID or iOS `identifierForVendor`; the column name predates the native iOS app); NULL for email-only accounts
- `failed_login_attempts` / `locked_until` / `last_failed_login_at`: back the account-lockout policy (locks after 5 consecutive failures, 15-minute lockout by default)

#### Refresh Tokens Table

```sql
CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash VARCHAR(255) NOT NULL UNIQUE,        -- SHA-256 hash, base64url-encoded
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    device_info TEXT,                               -- User-Agent string
    ip_address VARCHAR(45),                          -- IPv4 or IPv6
    token_family UUID,                               -- groups a rotation chain for reuse detection
    revoked_at TIMESTAMP WITH TIME ZONE,             -- set on rotation/logout (migration 000007); NULL = active
    rotated_at TIMESTAMP WITH TIME ZONE              -- set only on rotation (migration 000009)
);

CREATE INDEX idx_refresh_tokens_user_id ON refresh_tokens(user_id);
CREATE INDEX idx_refresh_tokens_token_hash ON refresh_tokens(token_hash);
CREATE INDEX idx_refresh_tokens_expires_at ON refresh_tokens(expires_at);
CREATE INDEX idx_refresh_tokens_token_family ON refresh_tokens(token_family) WHERE token_family IS NOT NULL;
CREATE INDEX idx_refresh_tokens_revoked_at ON refresh_tokens(revoked_at) WHERE revoked_at IS NOT NULL;
```

Rotation and revocation (`MarkTokenRotated`, `RevokeToken`, `RevokeAllUserTokens`, `RevokeTokenFamily`) soft-revoke by setting `revoked_at`; only `CleanupExpiredTokens` hard-deletes rows (once they pass `expires_at`).

#### Email Verification Tokens

A smaller single-use-token table rounds out the schema (migration `000005`):

```sql
CREATE TABLE email_verification_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE,   -- SHA-256 hex digest
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);
```

A `password_reset_tokens` table existed briefly (migration `000006`) but was dropped (migration `000008`) along with the `/forgot-password`/`/reset-password` routes — see `services/users/CLAUDE.md`.

### Security Considerations

**Password Security**:
- Bcrypt hashing, cost factor 12 by default (valid range 10–14, enforced by config validation)
- Complexity required by default — uppercase, lowercase, digit, and special character — toggle via `REQUIRE_PASSWORD_COMPLEXITY`
- Passwords never stored in plaintext or logged

**Token Security**:
- RS256 asymmetric signing (2048-bit RSA keys, stored in Vault)
- Refresh tokens hashed (SHA-256) before database storage
- Rotation on every refresh; token family tracking detects reuse of an already-revoked token and revokes the whole family
- Account lockout after 5 consecutive failed logins (15-minute default lockout)

**Authorization**:
- `pkg/auth`'s `RequireAuth` middleware validates the JWT and puts `user_id` on the request context for all `/api/v1/user/*` routes
- Each `UserHandler` method then compares that authenticated `user_id` against the `{user_id}` path parameter (via the service layer, which returns a 403-mapped error on mismatch) — this check is service-layer logic, not a dedicated middleware

**API Security**:
- Rate limiting on the entire `/api/v1/auth/*` route group, per IP, in-memory (default 10 requests/minute, configurable via `RATE_LIMIT_REQUESTS`/`RATE_LIMIT_WINDOW`); `/api/v1/user/*` is not rate limited
- HTTPS required in production (`RequireHTTPS` middleware)
- CORS is currently hardcoded to a permissive development configuration (allow-origin `*`) — not configurable via environment variables for this service
- Security headers (CSP, HSTS, X-Frame-Options, X-Content-Type-Options)
- Recovery middleware to prevent panic crashes

**Audit Trail**:
- Refresh tokens track `device_info` and `ip_address`
- `last_login_at` on the user row for login monitoring
- `last_used_at` on refresh tokens for usage tracking
- Structured audit events (`account_created`, `login_success`, `login_failure`, `token_refreshed`, `token_reuse_detected`, `refresh_retry_granted`, …) logged via `slog`

**Status**: Fully implemented. See [services/users/README.md](../services/users/README.md) for deployment details.

---

## Read Service

The Read Service is a microservices-based read-it-later backend system designed for scalability, reliability, and maintainability. Under `services/read/` it actually comprises **three** sub-services that communicate exclusively via REST APIs: Content Service, RSS Fetcher Service, and Email Ingest Service. This section covers Content Service and RSS Fetcher Service in depth; Email Ingest Service is covered in its own section but is shown here at the boundary, since it delivers into Content Service through the same internal endpoint RSS Fetcher uses.

### Read Service Architecture

```mermaid
flowchart TB
    Mobile["Mobile / Web App"] -->|"REST /api/v1/content/*"| CS
    CS -->|"internal API key<br/>/api/v1/source/rss/*"| RSS

    subgraph ReadService["Read Service"]
        CS["Content Service<br/>host :8083 → container :8080"]
        RSS["RSS Fetcher Service<br/>host :8085 → container :8081"]
        CSDB[("PostgreSQL: content_service<br/>contents, user_contents,<br/>source_routes")]
        RSSDB[("PostgreSQL: rss_fetcher_service<br/>feeds, feed_subscriptions,<br/>feed_items, content_outbox")]

        CS --- CSDB
        RSS --- RSSDB
        RSS -->|"1. write pending row"| RSSDB
        RSSDB -->|"2. outbox worker polls"| RSS
        RSS -->|"3. POST /api/v1/internal/content/user/bulk<br/>Header: X-Internal-API-Key"| CS
        CS -->|"4. 201 Created → content_service_id"| RSS
    end

    EmailIngest["Email Ingest Service<br/>host :8089 → container :8087<br/>(see Email Ingest Service section)"]
    EmailIngest -->|"POST /api/v1/internal/content/user/bulk<br/>same internal endpoint, same API-key auth"| CS
```

Content Service and RSS Fetcher Service each own a separate logical database (`content_service`
and `rss_fetcher_service`) inside one consolidated Postgres instance in dev/prod — no service
reads another's tables directly. `content_outbox` lives in the RSS Fetcher's own database; delivery
to Content Service happens over the same internal, API-key-authenticated endpoint that Email
Ingest uses, so Content Service treats both producers identically.

### Content Service

**Purpose**: Store and serve article content with user-specific metadata

**Core Responsibilities**:
- Store cleaned and sanitized article content
- Manage user-content relationships (one content → many users)
- Provide CRUD operations for content
- Implement full-text search across user's content
- Support bulk operations for RSS Fetcher and Email Ingest integration
- Handle content deduplication (RSS: by content hash + feed; everything else: by content hash + URL)
- Own Feed vs Reads routing: each user chooses, per source, which list new items land in (see "Feed vs Reads routing" below)
- Expire old Feed items (daily cleanup job)

**Technology Stack**:
- Go 1.25+
- Chi HTTP router
- PostgreSQL with full-text search (GIN indexes)
- go-readability for content extraction
- bluemonday for HTML sanitization

**Endpoints** (all under `/api/v1/content`; see `services/read/content/api/openapi.yaml` for full detail):
```
POST   /api/v1/content                                    # Create content from HTML/URL (internal)
GET    /api/v1/content/{content_id}                       # Get content by ID (internal)
PUT    /api/v1/content/{content_id}                       # Update content (internal)
POST   /api/v1/content/bulk                                # Bulk create/update, max 100 (internal)
POST   /api/v1/content/check-duplicate                     # Check for duplicates (internal)
POST   /api/v1/content/detect                               # Detect if a URL is a feed or a page
POST   /api/v1/content/discover-feed                         # Discover an RSS/Atom feed for a page URL

GET    /api/v1/content/user/{user_id}                      # List user's contents (?list=feed|reads) (JWT)
POST   /api/v1/content/user/{user_id}                       # Add URL to user's list      (JWT)
GET    /api/v1/content/user/{user_id}/count                  # Count contents (?list=...)  (JWT)
GET    /api/v1/content/user/{user_id}/search                 # Full-text search (?list=...) (JWT)
GET    /api/v1/content/user/{user_id}/{content_id}            # Get single item (full HTML) (JWT)
PATCH  /api/v1/content/user/{user_id}/{content_id}            # Update status/favorite/scroll/list (JWT)
DELETE /api/v1/content/user/{user_id}/{content_id}            # Remove from user's list      (JWT)
PUT    /api/v1/content/user/{user_id}/{content_id}/feedback    # Report an extraction problem (JWT)
GET    /api/v1/content/user/{user_id}/{content_id}/feedback    # Get own extraction report    (JWT)
GET    /api/v1/content/user/{user_id}/subscriptions             # List RSS + email subscriptions (JWT)
DELETE /api/v1/content/user/{user_id}/subscriptions/rss/{feed_id} # Unsubscribe from RSS feed  (JWT)
PUT    /api/v1/content/user/{user_id}/subscriptions/{type}/{key}/list # Choose Feed or Reads for a source (JWT)
POST   /api/v1/content/user/bulk                             # Bulk add for authenticated user (JWT)

POST   /api/v1/internal/content/user/bulk                    # Bulk add (X-Internal-API-Key; used
                                                               # by RSS Fetcher and Email Ingest)
```

JWT-protected routes require `Authorization: Bearer <token>` (RS256, public key fetched from
Vault). The internal route requires an `X-Internal-API-Key` header instead — it is not
unauthenticated, contrary to what some drifted docs claim.

**Feed vs Reads routing**: the app has two lists, Feed (skim) and Reads (read or triage), and every
`user_contents` row lives in exactly one (`user_contents.list`, `'feed'|'reads'`). The user picks the
list per source: an RSS subscription goes to Feed or Reads (chosen at subscribe time, changeable later),
an email sender goes to Feed or Reads (new senders default to Reads), and directly saved links always go
to Reads. The Content Service owns this in its `source_routes(user_id, source_type, source_key, list)`
table, where `source_key` is the feed ID (RSS) or sender ID (email), rather than the producers, so the
fetcher and email outboxes stay unchanged apart from the email payload carrying `sender_id`
(delivered to Content as `source_sender_id`). Ingest stamps `list` from the route in the same INSERT
that links the content to the user; no route means Reads. Re-routing a source only updates
`source_routes`, so it affects new items only; existing items stay where they are. A single item can be
moved with `PATCH` `list`; moving into Reads re-stamps `added_at`. Unsubscribing from a feed deletes its
route. Feed items that are not favorited are deleted 30 days after `added_at` by the Content Service's
daily cleanup job (before it reclaims content orphaned for 90+ days).

### RSS Fetcher Service

**Purpose**: Manage RSS feed subscriptions and deliver content to users

**Core Responsibilities**:
- Subscribe/unsubscribe users to RSS feeds
- Poll feeds using intelligent tiered strategy
- Extract full article content from feed items
- Detect content updates via HTTP caching headers
- Deliver content to Content Service via outbox pattern
- Auto-disable failing feeds
- Manage feed polling tiers based on activity

**Technology Stack**:
- Go 1.25+
- Chi HTTP router
- PostgreSQL for feed metadata and outbox
- gofeed for RSS/Atom parsing
- robfig/cron for job scheduling
- sony/gobreaker for circuit breaker

**Endpoints** (all under `/api/v1/source/rss`, requiring the `X-Internal-API-Key` header — this
service has no JWT context of its own and is only reached through the Content Service gateway;
see `services/read/fetcher/api/openapi.yaml`):
```
POST   /api/v1/source/rss/user/{user_id}/subscription           # Subscribe to feed
GET    /api/v1/source/rss/user/{user_id}/subscription           # List user's feeds
DELETE /api/v1/source/rss/user/{user_id}/subscription/{feed_id} # Unsubscribe
PATCH  /api/v1/source/rss/feed/{feed_id}                        # Enable a disabled feed
                                                                  # ({"enabled": true}; disabling
                                                                  # via this endpoint is a no-op)
```

There is no admin "list all feeds" or "get feed details" endpoint currently implemented.

**Background Workers**:
1. **Feed Polling Worker** (`internal/scheduler/poll_scheduler.go`, `internal/worker/feed_worker.go`): Continuously polls active feeds
2. **Content Extraction Worker** (`internal/jobs/content_extraction_job.go`): Extracts full content from feed items
3. **Outbox Delivery Worker** (`internal/worker/outbox_worker.go`): Delivers content to Content Service
4. **Tier Management Job** (`internal/scheduler/tier_manager.go`): Daily job to adjust feed tiers
5. **Cleanup Jobs** (`internal/jobs/outbox_cleanup_job.go`, `internal/jobs/feed_items_cleanup_job.go`): Remove old outbox entries and feed items

### Read Service Data Models

#### Contents Table

```sql
CREATE TABLE contents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    content_hash VARCHAR(64) NOT NULL,       -- SHA-256 hash
    cleaned_html TEXT NOT NULL,              -- Max 5MB, enforced by CHECK
    original_url TEXT NOT NULL,
    canonical_url TEXT,                      -- Normalized URL (tracking params removed)
    title TEXT NOT NULL,
    author TEXT,
    published_at TIMESTAMP WITH TIME ZONE,
    description TEXT,
    image_urls TEXT[],
    source_type VARCHAR(50) NOT NULL,        -- 'rss' | 'web' | 'email'
    source_feed_id UUID,                     -- NULL unless source_type = 'rss'
    source_sender_id UUID,                   -- email sender, used to look up the source route
    metadata JSONB,
    orphaned_at TIMESTAMP WITH TIME ZONE,    -- Set when last user removes it
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),

    CHECK (octet_length(cleaned_html) <= 5242880)
);

CREATE UNIQUE INDEX idx_contents_rss_dedup ON contents(content_hash, source_feed_id) WHERE source_type = 'rss';
CREATE UNIQUE INDEX idx_contents_nonrss_dedup ON contents(content_hash, original_url) WHERE source_type != 'rss';
CREATE INDEX idx_contents_orphaned ON contents(orphaned_at) WHERE orphaned_at IS NOT NULL;
CREATE INDEX idx_contents_url ON contents(original_url);
```

**Key Fields**:
- `content_hash`: SHA-256 hash of `cleaned_html`, used for deduplication
- `canonical_url`: Normalized URL (tracking params removed)
- `orphaned_at`: Timestamp when last user removed content (for cleanup)
- `source_feed_id`: NULL for manually saved / emailed content, set for RSS content
- Deduplication is checked at the application level (`POST /api/v1/content/check-duplicate`) and
  backed by two partial UNIQUE indexes: `(content_hash, source_feed_id)` for RSS rows and
  `(content_hash, original_url)` for all other rows (migration `000004`)

#### User Contents Table

```sql
CREATE TABLE user_contents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    content_id UUID NOT NULL REFERENCES contents(id) ON DELETE CASCADE,
    status TEXT NOT NULL DEFAULT 'unread' CHECK (status IN ('unread', 'reading', 'completed', 'archived')),
    list VARCHAR(10) NOT NULL DEFAULT 'reads' CHECK (list IN ('feed', 'reads')),
    scroll_position NUMERIC(5,4) NOT NULL DEFAULT 0.0 CHECK (scroll_position >= 0 AND scroll_position <= 1),
    is_favorite BOOLEAN NOT NULL DEFAULT FALSE,
    added_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),

    UNIQUE(user_id, content_id)
);

CREATE INDEX idx_user_contents_status ON user_contents(user_id, status);
CREATE INDEX idx_user_contents_favorite ON user_contents(user_id, is_favorite) WHERE is_favorite = TRUE;
CREATE INDEX idx_user_contents_user ON user_contents(user_id, added_at DESC);
CREATE INDEX idx_user_contents_content ON user_contents(content_id);
CREATE INDEX idx_user_contents_user_list_added ON user_contents(user_id, list, added_at DESC);
CREATE INDEX idx_user_contents_feed_expiry ON user_contents(added_at) WHERE list = 'feed' AND is_favorite = false;
```

Note: the primary key is a surrogate `id`, not a composite `(user_id, content_id)` key (that pair
is enforced as a UNIQUE constraint instead). There is no `last_accessed_at` column.
`scroll_position` is a `[0, 1]` fraction of the article scrolled — it was migrated from an
absolute-pixel `INTEGER` column to this fraction to match what the mobile/web readers persist.

**Triggers**:
- **After INSERT**: Clear `orphaned_at` on `contents` when a user adds it
- **After DELETE**: Set `orphaned_at` on `contents` when the last user removes it

#### Source Routes Table

```sql
CREATE TABLE source_routes (
    user_id UUID NOT NULL,
    source_type VARCHAR(50) NOT NULL CHECK (source_type IN ('rss', 'email')),
    source_key UUID NOT NULL,           -- feed ID (rss) or sender ID (email)
    list VARCHAR(10) NOT NULL CHECK (list IN ('feed', 'reads')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, source_type, source_key)
);
```

`contents.source_sender_id` (nullable UUID) records the email sender so ingest can look up the route.

#### Content Sources and Feedback Tables

Migration `000007` adds two tables for extraction-problem reports:
- `content_sources(content_id PK → contents, raw_html, readability_failed, created_at)`: the raw HTML kept next to each extracted article so a report can include it; rows are deleted by the daily cleanup job after a retention period (default 30 days).
- `content_feedback`: one report per `(user_id, content_id)` with `categories TEXT[]`, optional `comment`, `status` (`open` | `resolved`), and a snapshot of the extracted fields and raw HTML taken when the report is submitted.

#### Feeds Table

```sql
CREATE TABLE feeds (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    feed_url TEXT NOT NULL UNIQUE,
    title TEXT,
    description TEXT,
    site_url TEXT,
    polling_tier TEXT NOT NULL DEFAULT 'active' CHECK (polling_tier IN ('active', 'moderate', 'quiet')),
    status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'disabled')),
    last_fetched_at TIMESTAMP WITH TIME ZONE,
    last_published_at TIMESTAMP WITH TIME ZONE,
    next_poll_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    consecutive_error_days INTEGER DEFAULT 0,
    last_error_at TIMESTAMP WITH TIME ZONE,
    last_error_message TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);

CREATE INDEX idx_feeds_next_poll ON feeds(next_poll_at) WHERE status = 'active';
CREATE INDEX idx_feeds_polling_tier ON feeds(polling_tier);
```

**Polling Tiers**:
- `active`: Last published within 7 days → poll every 1 hour
- `moderate`: Last published within 30 days → poll every 6 hours
- `quiet`: Last published over 30 days ago (or never) → poll every 24 hours

Note: `status` only has two values, `active` and `disabled` — there is no `error` status.

#### Feed Subscriptions Table

```sql
CREATE TABLE feed_subscriptions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    feed_id UUID NOT NULL REFERENCES feeds(id) ON DELETE CASCADE,
    subscribed_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),

    UNIQUE(user_id, feed_id)
);

CREATE INDEX idx_feed_subs_user ON feed_subscriptions(user_id);
CREATE INDEX idx_feed_subs_feed ON feed_subscriptions(feed_id);
```

**Trigger**: Enforce 100 feed limit per user

#### Feed Items Table

```sql
CREATE TABLE feed_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    feed_id UUID NOT NULL REFERENCES feeds(id) ON DELETE CASCADE,
    item_url TEXT NOT NULL,
    item_guid TEXT,                          -- RSS GUID if available (nullable)
    title TEXT,
    author TEXT,
    description TEXT,
    published_at TIMESTAMP WITH TIME ZONE,
    content_hash TEXT,                       -- SHA-256, set after processing
    content_service_id UUID,                 -- ID returned from Content Service
    http_last_modified TEXT,
    http_etag TEXT,
    last_checked_at TIMESTAMP WITH TIME ZONE,
    processing_status TEXT NOT NULL DEFAULT 'pending' CHECK (processing_status IN ('pending', 'processing', 'completed', 'failed')),
    retry_count INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    discovered_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    processed_at TIMESTAMP WITH TIME ZONE,

    UNIQUE(feed_id, item_guid)
);

CREATE INDEX idx_feed_items_status ON feed_items(processing_status, discovered_at);
CREATE INDEX idx_feed_items_feed ON feed_items(feed_id, discovered_at DESC);
```

#### Content Outbox Table

```sql
CREATE TABLE content_outbox (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    feed_item_id UUID NOT NULL REFERENCES feed_items(id) ON DELETE CASCADE,
    content_payload JSONB NOT NULL,          -- {title, author, published_at, source_url, source_feed_id, raw_html} (models.FeedItemPayload)
    user_ids UUID[] NOT NULL,                -- Array of user IDs to deliver to
    delivery_status TEXT NOT NULL DEFAULT 'pending' CHECK (delivery_status IN ('pending', 'sending', 'delivered', 'failed')),
    content_service_id UUID,                 -- ID returned from Content Service
    retry_count INTEGER DEFAULT 0,
    max_retries INTEGER NOT NULL DEFAULT 6,
    next_retry_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    last_error TEXT,
    delivered_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);

CREATE INDEX idx_outbox_pending ON content_outbox(next_retry_at) WHERE delivery_status IN ('pending', 'sending');
```

`feeds`, `feed_items` and `content_outbox` also carry a nullable `lease_expires_at` column (migration `000002`) used by the workers to claim rows.

### Communication Patterns

#### RSS Fetcher → Content Service

**Pattern**: REST API calls with outbox pattern for reliability

**Flow**:
1. RSS Fetcher extracts content from feed item
2. RSS Fetcher writes to local `content_outbox` table
3. Outbox worker picks up pending entries
4. Worker calls Content Service's internal bulk endpoint (`POST /api/v1/internal/content/user/bulk`,
   authenticated with `X-Internal-API-Key`) — the same endpoint Email Ingest uses
5. On success: Mark as delivered, store content ID
6. On failure: Increment retry counter, schedule next retry

**Benefits**:
- Decouples content extraction from delivery
- Survives Content Service downtime
- Enables retry with exponential backoff
- Provides audit trail

**Retry Schedule**:
```
Retry 1: 1 minute
Retry 2: 5 minutes
Retry 3: 15 minutes
Retry 4: 1 hour
Retry 5: 4 hours
Retry 6: 12 hours
After 6 retries: Mark as failed
```

#### Circuit Breaker Pattern

**Purpose**: Prevent overwhelming a failing Content Service

**Implementation**: Using `sony/gobreaker` in the RSS Fetcher's Content Service client

**States**:
- **Closed**: Normal operation, requests flow through
- **Open**: Trips once at least 5 requests have been made and ≥60% of them failed; rejects requests immediately
- **Half-Open**: After 30 seconds, allow a test request

**Benefits**:
- Prevents cascade failures
- Allows failing service to recover
- Provides fast-fail behavior

### Content Processing Pipeline

```
┌─────────────────────────────────────────────────────────────┐
│                    Content Processing                        │
└─────────────────────────────────────────────────────────────┘

1. Receive HTML or URL
   │
   ├─ If URL provided → Fetch HTML (30s timeout)
   └─ If HTML provided → Use directly
   │
2. Apply Readability Parsing (go-readability)
   │ ├─ Extract title, author, published_at
   │ ├─ Extract main content
   │ └─ Remove ads, navigation, footers
   │
3. Apply HTML Sanitization (bluemonday)
   │ ├─ Remove <script> tags
   │ ├─ Remove <iframe> tags
   │ ├─ Allow safe HTML tags only
   │ └─ Remove dangerous attributes (onclick, etc.)
   │
4. Generate Content Hash (SHA-256)
   │ └─ Hash of cleaned_html for deduplication
   │
5. Canonicalize URL
   │ ├─ Normalize scheme (https)
   │ ├─ Lowercase host
   │ └─ Remove tracking parameters (utm_*, fbclid, etc.)
   │
6. Validate Size (max 5MB, hardcoded constant)
   │
7. Check for Duplicates (content_hash + source_feed_id, RSS content only)
   │ ├─ If exists → Return existing content
   │ └─ If new → Store in database
   │
8. Store in Database
   └─ Return content ID
```

### Feed Polling Strategy

**Objective**: Reduce load on inactive feeds while keeping active feeds fresh

**Tier Assignment Logic**:

```
IF last_published_at > NOW() - INTERVAL '7 days'
    THEN tier = 'active' (poll every 1 hour)
ELSE IF last_published_at > NOW() - INTERVAL '30 days'
    THEN tier = 'moderate' (poll every 6 hours)
ELSE
    THEN tier = 'quiet' (poll every 24 hours)
```

**Tier Management**:
- Daily background job (`internal/scheduler/tier_manager.go`) evaluates all feeds
- Updates `polling_tier` based on `last_published_at`
- Updates `next_poll_at` based on new tier
- New content promotes feed to the next tier up immediately (quiet → moderate → active)

### Reliability Patterns

#### 1. Outbox Pattern

**Purpose**: Ensure content delivery even if Content Service is temporarily unavailable

**Implementation**:
- RSS Fetcher writes to local `content_outbox` table (ACID transaction)
- Separate worker processes outbox entries
- Worker retries failed deliveries with exponential backoff
- Provides at-least-once delivery guarantee

**Benefits**:
- Decouples content extraction from delivery
- No content loss during Content Service downtime
- Audit trail of all deliveries

#### 2. Circuit Breaker

**Purpose**: Prevent overwhelming a failing Content Service

**Implementation**: Using `sony/gobreaker`

**Configuration**:
- Opens once at least 5 requests have been made and ≥60% failed
- Half-open after 30 seconds
- Test with single request before closing

**Benefits**:
- Fast-fail when service is down
- Prevents resource exhaustion
- Automatic recovery detection

#### 3. Idempotency

**Content Service**:
- Duplicate check on `content_hash + source_feed_id` (RSS) or `content_hash + original_url` (everything else)
- Returns existing content if duplicate
- Safe to retry creation

**RSS Fetcher**:
- Feed items deduplicated by `feed_id + item_guid`
- Outbox entries retried safely

#### 4. Graceful Degradation

**Strategies**:
- Fetch timeout → Use RSS description instead of full article
- Content Service unavailable → Queue in outbox for later delivery
- Feed fetch failure → Increment error counter, auto-disable after 7 consecutive error days

---

## Email Ingest Service

The Email Ingest Service turns forwarded newsletters and articles into read-it-later content. A Cloudflare Email Worker forwards mail addressed to a user's unique `@read.cairnapp.com` inbox to the service's HTTP API, which stores it for asynchronous processing. A background worker cleans and sanitizes the HTML and delivers it into the Content Service, the same way the RSS Fetcher Service does. It lives at `services/read/email/` and ships as two binaries — an API server and a worker — sharing one PostgreSQL database (`ingest_email`).

### Service Purpose and Responsibilities

**Core Responsibilities**:
- Accept forwarded emails from the Cloudflare Email Worker via an API-key-protected ingest endpoint
- Issue each user a permanent, randomly generated 8-character email address (no regeneration)
- Sanitize email HTML with bluemonday and strip tracking pixels, unsubscribe footers, and hidden preheader text — no readability extraction, sanitize only
- Track distinct senders per user so the mobile/web apps can group/filter newsletters
- Reliably deliver processed content to the Content Service via an outbox pattern with retries and a circuit breaker
- Tag each delivered item with its sender (`source_sender_id`) so the Content Service can route it to Feed or Reads (new senders default to Reads)
- Clean up completed raw emails and delivered outbox entries after a 7-day retention window

**Technology Stack**:
- Go, go-chi/chi v5 HTTP router
- PostgreSQL via lib/pq, golang-migrate for schema migrations
- bluemonday for HTML sanitization
- sony/gobreaker for the circuit breaker protecting the Content Service call
- golang-jwt/jwt v5 (user-facing endpoints) and an internal API key (ingest + service-to-service endpoints)
- HashiCorp Vault for the JWT public signing key, same as the other services

### Architecture

```mermaid
flowchart TD
    CF["Cloudflare Email Worker"]

    subgraph api["Email Ingest API — port 8087"]
        EP["POST /api/v1/source/email/ingest<br/>(X-API-Key)"]
    end

    subgraph pg["PostgreSQL — ingest_email"]
        RAW[("raw_emails<br/>status: pending → processing → completed/failed")]
        OB[("content_outbox<br/>status: pending → sending → delivered/failed")]
    end

    subgraph worker["Email Ingest Worker"]
        EPW["EmailProcessorWorker<br/>poll 5s · 3 concurrent"]
        OW["OutboxWorker<br/>poll 10s"]
        CB{{"Circuit breaker<br/>opens @ 5 consecutive failures<br/>half-open after 30s"}}
        RC["RawEmailCleanupJob<br/>daily 05:00 · delete completed over 7d"]
        OC["OutboxCleanupJob<br/>daily 06:00 · delete delivered over 7d"]
    end

    subgraph content["Content Service"]
        BULK["POST /api/v1/content/bulk"]
        LINK["POST /api/v1/internal/content/user/bulk"]
    end

    CF -->|forward email| EP
    EP -->|INSERT pending| RAW
    RAW -->|fetch pending batch| EPW
    EPW -->|clean · sanitize · SHA-256 hash| OB
    OB -->|fetch pending / due for retry| OW
    OW --> CB
    CB -->|closed: call through| BULK
    BULK --> LINK
    LINK -->|200 OK, content_service_id| OW
    OW -.->|mark delivered| OB
    CB -.->|open: reject without calling| OW
    OW -.->|failure: retry_count++, backoff<br/>1m,2m,4m,8m,16m,32m, max 6<br/>skip retry on 4xx| OB
    RC -.-> RAW
    OC -.-> OB
```

### API Endpoints

```
POST /api/v1/source/email/ingest                          # Ingest raw email (API key)
POST /api/v1/source/email/user/{user_id}/address           # Get or create user's address (JWT)
GET  /api/v1/source/email/user/{user_id}/address           # Get user's address, 404 if none (JWT)
GET  /api/v1/source/email/user/{user_id}/senders            # List senders for a user (JWT)
GET  /api/v1/internal/source/email/user/{user_id}/senders   # List senders (internal API key,
                                                              # used by Content Service)
```

### Background Workers & Jobs

1. **EmailProcessorWorker**: Polls `raw_emails` every 5s (3 concurrent), upserts the sender, cleans and sanitizes the HTML, and writes a `content_outbox` entry
2. **OutboxWorker**: Polls `content_outbox` every 10s and delivers due entries to the Content Service behind a circuit breaker
3. **RawEmailCleanupJob**: Daily at 05:00, deletes completed raw emails older than 7 days
4. **OutboxCleanupJob**: Daily at 06:00, deletes delivered outbox entries older than 7 days

### Key Data Models

#### raw_emails

```sql
CREATE TABLE raw_emails (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    sender_id UUID REFERENCES email_senders(id),
    recipient TEXT NOT NULL,
    sender_email TEXT NOT NULL,
    sender_name TEXT,
    subject TEXT,
    html_body TEXT,
    text_body TEXT,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL,
    processing_status VARCHAR(20) NOT NULL DEFAULT 'pending',  -- pending/processing/completed/failed
    content_hash VARCHAR(64),
    retry_count INTEGER NOT NULL DEFAULT 0,                    -- auto-fails at 5
    last_error TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    processed_at TIMESTAMP WITH TIME ZONE,

    CONSTRAINT chk_has_body CHECK (html_body IS NOT NULL OR text_body IS NOT NULL)
);
```

#### content_outbox

```sql
CREATE TABLE content_outbox (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    raw_email_id UUID NOT NULL REFERENCES raw_emails(id) ON DELETE CASCADE,
    content_payload JSONB NOT NULL,   -- {url: "email://<uuid>", html, title, author, source_type: "email"}
    user_id UUID NOT NULL,
    delivery_status VARCHAR(20) NOT NULL DEFAULT 'pending',  -- pending/sending/delivered/failed
    retry_count INTEGER NOT NULL DEFAULT 0,
    max_retries INTEGER NOT NULL DEFAULT 6,
    next_retry_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    last_error TEXT,
    content_service_id UUID,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    delivered_at TIMESTAMP WITH TIME ZONE
);
```

**Key Fields**:
- `email_addresses.local_part`: 8-character random lowercase alphanumeric string, one per user, never regenerated
- `email_senders`: one row per `(user_id, sender_email)`, with an auto-incrementing `email_count` used for grouping in the app
- `raw_emails.content_hash`: SHA-256 of the sanitized HTML, set once processing completes
- `content_outbox.content_payload`: JSONB envelope sent to the Content Service, tagged `source_type: "email"` with a synthetic `email://<uuid>` URL

**Status**: Fully operational. See [services/read/email/CLAUDE.md](/services/read/email/CLAUDE.md) for full endpoint, schema, and configuration details.

---

## Security Considerations

### HTML Sanitization (Read Service)

**Library**: bluemonday (industry-standard Go HTML sanitizer)

**Allowed Tags**:
- Text: `<p>`, `<h1>`-`<h6>`, `<br>`, `<hr>`
- Formatting: `<strong>`, `<em>`, `<u>`, `<s>`
- Lists: `<ul>`, `<ol>`, `<li>`
- Links: `<a>` (with `href` attribute only)
- Media: `<img>` (with `src`, `alt` attributes only)
- Code: `<code>`, `<pre>`
- Tables: `<table>`, `<tr>`, `<td>`, `<th>`

**Blocked/Removed**:
- `<script>` tags and JavaScript
- `<iframe>` and embedded content
- Event handlers (`onclick`, `onerror`, etc.)
- `<form>` elements
- `<style>` tags (inline styles allowed on safe attributes)

### Input Validation

**Content Service**:
- Content size limit: 5MB
- URL format validation
- UUID validation for IDs
- Status enum validation
- Scroll position >= 0

**RSS Fetcher Service**:
- Feed URL format validation
- 100 feed limit per user (enforced by trigger)
- UUID validation for IDs

### Database Security

- No raw SQL queries (use parameterized queries)
- Prepared statements prevent SQL injection
- Foreign key constraints enforce referential integrity
- Check constraints enforce valid enum values

### User Service Security

Password, token, authorization, rate-limiting and header details are covered under "Security Considerations" in the [User Service](#user-service) section above.

### RSS Ingest Security

**Input Validation**:
- Feed URL format validated before storage
- 100 feed limit per user enforced by database trigger
- UUID validation for all resource IDs

**RSS Feed Fetching**:
- Fetch timeout enforced to prevent hanging connections
- Feed error counter tracks unreachable feeds; repeated failures reduce polling priority
- External feed content is sanitized before storage (via Read Service HTML sanitization pipeline)

---

## Performance Considerations

### Connection Pooling

All services use connection pooling:
```go
db.SetMaxOpenConns(25)
db.SetMaxIdleConns(5)
db.SetConnMaxLifetime(5 * time.Minute)
```

### Pagination

- Cursor-based pagination for user content lists (20 items/page)
- Offset-based pagination for feed subscriptions (50 items/page)

### Caching

Future enhancement:
- Cache feed metadata (1 hour TTL)
- Cache user content counts
- HTTP caching headers for API responses

### Batch Processing

- Bulk content creation (max 100 items)
- Batch feed polling (50 feeds per batch)
- Batch outbox delivery (concurrent workers)

---

## Monitoring & Observability

### Health Checks

All services expose:
- `GET /health/live` - Liveness check (is process running?)
- `GET /health/ready` - Readiness check (can handle traffic? DB connected?)

### Logging

Structured logging includes:
- Request ID for tracing
- HTTP method, path, status code
- Response time
- User ID (when available)
- Error stack traces

See [LOGGING_STRATEGY.md](LOGGING_STRATEGY.md) for detailed logging standards.

### Metrics (Future)

Planned Prometheus metrics:
- HTTP request duration (histogram)
- HTTP request count by status code
- Database query duration
- Feed polling success/failure rates
- Outbox queue depth
- Circuit breaker state changes

---

## Deployment Topology

### Single-Instance Constraint

The current architecture is designed for **single-instance deployment** (one container per service). The primary constraint is the in-memory rate limiter in the User Service (`pkg/middleware/rate_limit.go`):

- Uses an in-process `sync.RWMutex`-protected map — not shared across processes
- Auth endpoints are rate-limited per-IP based on local state only
- Running multiple User Service instances would bypass the rate limit (each instance holds an independent counter)

**Planned**: Use the Redis-backed limiter (`pkg/middleware.RateLimitRedis`, not wired into any service yet) to support horizontal scaling of the User Service.

Workers (RSS Fetcher Worker, Email Ingest Worker) also use in-process schedulers and must run as single instances until distributed locking is added.

See [docs/DEPLOYMENT.md](DEPLOYMENT.md#single-instance-topology) for operational guidance.

---

## Scalability Considerations

### Horizontal Scaling

**Services that can be scaled horizontally today** (no in-memory state that affects correctness):
- Read Service - Content Service API (stateless)
- Read Service - RSS Fetcher Service API (stateless)
- Email Ingest Service API (stateless)

**Services that require changes before scaling**:
- User Service API — in-memory rate limiter must be replaced with a Redis-backed one
- RSS Fetcher Worker — requires distributed locks to avoid duplicate feed fetches
- Email Ingest Worker — requires distributed locks to avoid duplicate email processing

**Services that need coordination**:
- RSS Fetcher Worker (use distributed locks)

### Database Scaling

**Current**: One PostgreSQL instance with a separate logical database per service

**Future**:
- Read replicas for read-heavy workloads
- Connection pooler (PgBouncer) for connection management
- Partitioning for large tables (contents, feed_items)

### Worker Scaling

**Current**: Single worker instance per service

**Future**:
- Multiple worker instances with job queue (Redis/RabbitMQ)
- Distributed job scheduling
- Worker-specific scaling based on queue depth

---

## Future Enhancements

### Authentication & Authorization

- JWT-based authentication (User Service - implemented)
- API key authentication for service-to-service
- Fine-grained authorization policies

### Caching Layer

- Redis for feed metadata caching
- API response caching with ETags
- User content count caching

### Message Queue

- Replace outbox polling with message queue (Redis Streams, RabbitMQ)
- Event-driven architecture for real-time updates

### Observability

- Distributed tracing (OpenTelemetry)
- Prometheus metrics
- Grafana dashboards
- Alert rules for critical failures

### Content Features

- Thumbnail extraction and storage
- PDF support
- Video/podcast content
- Multi-language support with language detection
