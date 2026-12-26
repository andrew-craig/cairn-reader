# Cairn Desktop Web App Requirements

## Overview

This document specifies requirements for a **desktop web application** for Cairn, a read-it-later product. The web app delivers the same core experience as the existing mobile apps (`apps/ios`, native Swift/SwiftUI; `apps/android`, native Kotlin/Compose) — saving and reading long-form content — optimized for desktop browsers and larger viewports.

The guiding principle is **maximum reuse of the mobile apps**: their feature set, backend service contracts, data models, service-layer logic, design tokens, and information architecture should be carried over directly. The web app is a new **presentation layer** over the same backend, not a new product.

### Goals

- Provide a full-featured reading experience in the browser on desktop (and degrade gracefully to tablet/mobile widths).
- Reach feature parity with the mobile apps' authenticated experience.
- Use the same backend contracts as the mobile apps, so a single backend serves every client.
- Match the mobile apps' visual identity (typography, color, spacing) so the clients feel like one product.

### Non-Goals (initial release)

- Offline-first / PWA installability
- Push notifications
- A separate web backend or BFF — the web app talks to the **existing** services.
- Reimplementing or changing any backend service. This is a frontend-only effort.
- Device-ID anonymous login (not viable on web).

## Shared code

The framework-agnostic layers (types, auth and server-URL logic parameterized over a storage adapter) live in the `apps/shared` workspace, which only the web app uses: the native apps have their own Swift and Kotlin versions of the same rules. See [docs/decisions/web-app-adr.md](../decisions/web-app-adr.md).

## Technology Stack

- **Framework**: React.
- **Language**: TypeScript, strict mode.
- **Build/dev**: Vite (fast dev server, simple SPA build). Next.js is an alternative only if SSR/SEO of public pages becomes a requirement — not needed for an authenticated reader.
- **Routing**: A standard client-side router (e.g. React Router). The screen graph below maps 1:1 to routes.
- **Styling**: CSS. Colors are generated from `design/tokens/colors.json`, the palette shared with the mobile apps.
- **HTML article rendering**: Render `cleaned_html` directly in the DOM. Content **must be sanitized** before injection (see Security).
- **Fonts**: Inter (UI and headings), Atkinson Hyperlegible Next (article body) and Crimson Pro (brand).

The app is a **single-page authenticated client** that calls the existing Cairn
backend over REST with JWT bearer auth.

## Architecture

```
Desktop Browser (React SPA)
  → REST + JWT bearer  →  Existing Cairn backend (same origin by default)
                          ├── User Service   (auth, account)
                          └── Read Service    (content, subscriptions, newsletters)
```

- The web app uses the **same endpoints** as the mobile apps, on its own origin by default
  (see [Configuration](#configuration)).
- Authentication is JWT bearer (RS256), identical to mobile: access token + refresh
  token, with proactive refresh and 401-retry fallback.
- No new backend, no new database access. The web app is a pure API consumer.

### CORS dependency

Browsers enforce CORS; native apps do not. The backend services **must** return appropriate `Access-Control-Allow-Origin` (and related) headers for the web app's origin(s), and handle preflight `OPTIONS` for the authenticated `Authorization`-header requests. If CORS is not already configured for a browser origin, that is a backend prerequisite and must be tracked as a dependency (see Dependencies). This is the single most likely integration blocker.

## Authentication Requirements

The web app uses `AuthService` from `apps/shared` and the same User Service endpoints as the mobile apps, with one deliberate difference: **no device-ID login**.

### Supported flows

1. **Email/password login** — `POST /api/v1/auth/login`.
2. **Email/password registration** — `POST /api/v1/auth/register`.
3. **Token refresh** — `POST /api/v1/auth/refresh`, proactive (5-minute expiry buffer) plus reactive on 401, mirroring `AuthService.ensureValidToken` / `refreshAccessToken`.
4. **Logout** — clear local tokens, then `POST /api/v1/auth/logout` (revokes refresh token).
5. **Change password** — `PUT /api/v1/user/{id}/password`.

### Explicitly excluded

- **Device-ID / anonymous login** (`/auth/login/mobile`, `/auth/register/mobile`). These depend on device identifiers that don't exist in a browser. Web users authenticate with email/password only.
- **Account upgrade** (`POST /api/v1/user/{id}/upgrade`, device→email) is not applicable since web has no anonymous accounts. A web user who started anonymously on mobile can sign in on web once they have upgraded their mobile account to email/password.

### Token storage

- Tokens (`access_token`, `refresh_token`, `expires_at`) and the cached `user`
  object are persisted in the browser, under the `localStorage` keys
  `@cairn:access_token`, `@cairn:refresh_token`, `@cairn:token_expires_at` and `@cairn:user`.
- **Security note**: `localStorage` is readable by any script on the origin and is
  therefore exposed to XSS. Given the app injects remote article HTML, sanitization
  (see Security) is mandatory. The trade-off vs. httpOnly cookies should be recorded
  as an explicit decision; `localStorage` is the pragmatic reuse path because the
  existing services issue bearer tokens in JSON rather than setting cookies.
- The auth state must be exposed via an `AuthContext` (`user`, `isAuthenticated`, `isLoading`, `login`, `logout`) that
  listens for a token wipe and logs the user out.
- **Several tabs** share the one stored session. Tokens are read from `localStorage` for each call, never kept in
  memory, so a tab always uses the tokens another tab refreshed. There is no lock between tabs: the User Service accepts
  a just-replaced refresh token for 60 seconds, and a tab discards its refresh result if the stored session changed
  meanwhile. After a logout (or a switch of account) in one tab, the others keep what is on screen, make no further
  authenticated calls, and go to login when they next try to.

### Unauthenticated state

When not authenticated, the app shows the login/register screen. All
authenticated routes redirect to login when there is no valid session.

## Information Architecture & Navigation

The mobile apps use a bottom tab bar (`Feed`, `Reads`, `You`) plus a stack of
detail/secondary screens. The web app preserves the **same screen graph** but maps
the primary navigation to a persistent **left sidebar** (or top nav bar) with the three primary destinations: **Feed**, **Reads**, **You**. Removed: Explore (see [docs/archive/explore_web_app_requirements.md](../archive/explore_web_app_requirements.md)).

Feed and Reads are the two lists described in `docs/product_requirements.md`; each is the same article list filtered by `list`.

The top quick-actions bar (add, search) will remain at the top of the list:
- Actions are right-aligned icon buttons: search and, on Reads only, add link.
- Clicking the round search button morphs it into a pill-shaped search field: its border appears, then it stretches leftwards to fill the space, the search icon moving to the leading position and a close (✕) button appearing where the icon was. The ✕ (or Escape) reverses the morph and returns to the full list.

The sub-sections of the You page (Account, RSS, Social, Newsletters, Bookmarks, About) will be shown as sub-items in the left navigation menu.
- Clicking the You item in the left nav will expand this list.
- Clicking on an individual item (e.g. Account) will open a page for that account.

### Route map

| Route | Component (`apps/web/src`) | Purpose |
|---|---|---|
| `/login` | `Login` | Email/password login & registration |
| `/feed` | `ArticleList` | The Feed list (skim) |
| `/reads` | `ArticleList` | The Reads list (read or triage; default landing) |
| `/you` | `You` | Account hub with counts & links |
| `/feed/:id`, `/reads/:id` | `ReadArticle` | Full article reader |
| `/you/account` | `Account` | Profile, change password, log out |
| `/you/rss` | `Rss` | RSS subscriptions management, with per-source list picker |
| `/you/social` | `Social` | Followed social accounts (Mastodon and other fediverse servers, Bluesky), with per-source list picker |
| `/you/newsletters` | `Newsletters` | Newsletter (email-ingest) address & senders, with per-sender list picker |
| `/you/bookmarks` | `Bookmarks` | Saved/bookmarked items |
| `/you/about` | `About` | About |
| Add-link modal | `AddLinkModal` | Add a URL (page or feed) |
| Search (inline) | `FloatingActionBar`, `SearchResults` | Live search of the current list |

Add-link presents as a **modal/overlay** on web, matching mobile; search is an inline field in the list header. Implementation of these should be lightweight as they will be improved as a fast follow.

## Functional Requirements

All endpoints below already exist and are the ones the mobile apps use. The web app calls them through
`ReadService` (`apps/web/src/services/read.ts`), which maps responses to the `Article` type.

### FR-1: Article Lists (Feed and Reads)

- Display the user's content for the selected list via `GET /api/v1/content/user/{userId}` (with the `list` filter) with
  cursor-based pagination (`ReadService.listUserContents`).
- Support **infinite scroll / "load more"** using the returned `cursor` / `has_more`
  (20 items per page).
- Each item renders title, source/author, description/excerpt, lead image, and
  estimated reading time (`word_count / 200`), reusing the `transformToArticle`
  mapping.
- Provide a **refresh** action that reloads the first page.
- Clicking an item opens the article reader (`/feed/:id` or `/reads/:id`), passing along the current
  list and index to enable in-reader navigation.
- Reflect changes made elsewhere (archive, favorite) on return to the list.

### FR-2: Search

- Search saved content via `GET /api/v1/content/user/{userId}/search?q=...`
  (`ReadService.searchUserContents`).
- Present as an inline header field; show results in place of the list, in the same
  list layout; closing the field returns to the full list.

### FR-3: Add Link

- Add flow (`AddLinkModal` + `ReadService.detectURL` / `discoverFeed` / `addURL`):
  - User enters a URL, or a social handle such as `@user@host`.
  - Optionally call `POST /api/v1/content/detect` (the web app gives up after 10s) and
    `POST /api/v1/content/discover-feed` (after 15s; the server's own limit is 20s for
    both) to classify the URL as a
    **page** vs **feed** and surface discovered feeds.
  - Submit via `POST /api/v1/content/user/{userId}` (`addURL`), which returns either
    a saved page (`type: 'page'`) or a created feed subscription (`type: 'feed'`).
- On success, refresh the reading list.

### FR-4: Article Reader

- Render the article from the `Article` model, using `content.cleaned_html`.
- **Render sanitized HTML natively in the DOM** (the native apps use a web
  view). See Security for sanitization requirements.
- Reading experience requirements:
  - Comfortable measure (max content width ~65–75ch), Inter headings, Atkinson
    Hyperlegible Next body, generous line height — a desktop reading column, centered.
  - Display title, author/site, published date, and reading time.
  - **Reading progress / scroll position**: persist scroll position via
    `PATCH /api/v1/content/user/{userId}/{contentId}` (`scroll_position`) and restore
    it on reopen.
  - **Status transitions**: mark `reading` / `completed` / `archived` via the same
    PATCH endpoint (`status`).
  - **Favorite / unfavorite** via the same PATCH (`is_favorite`).
  - **Delete** a saved item via `DELETE /api/v1/content/user/{userId}/{contentId}`.
  - **Open original** in a new tab (the `original_url`).
  - **Previous/next** navigation through the list passed from the list view.

### FR-5: Per-source list choice (Feed or Reads)

- Subscriptions (RSS feeds and email senders) carry a `list` of `feed` or `reads` (default `reads`).
- The RSS, Social and Newsletters pages show a `SourceListToggle` per source to pick its list.
- The Add-link modal lets the user pick the list when subscribing to a feed; saved pages always go to Reads.

### FR-6: You (Left Nav)

- Clicking You in the left nav will show the You items as a sub-menu: **Account**, **RSS**, **Social**, **Newsletters**, **Bookmarks**, **About**, and **Log out**.
- Where appropriate, these items will have a count next to them in the sidebar.
- Counts are fetched in parallel with **independent failure tolerance**
  (`Promise.allSettled`), so one failing endpoint doesn't hide the others:
  - Subscriptions (newsletters are `type === 'email'`; feeds with `rss_data.social` set count as Social) —
    `ReadService.listAllSubscriptions` (`GET /api/v1/content/user/{userId}/subscriptions`).
  - Bookmarks total — `ReadService.listUserContents({ limit: 1 })` total count.
- Refresh counts when re-opening the sub-menu.

### FR-7: RSS and Social (Subscriptions)

- List the user's feed subscriptions via the unified subscriptions endpoint
  (`listAllSubscriptions`), filtering to non-email types. Feeds published by a social account
  (`rss_data.social` set) are listed on the Social page, all others on the RSS page.
- **Unsubscribe** from an RSS feed via
  `DELETE /api/v1/content/user/{userId}/subscriptions/rss/{feedId}`
  (existing items in the reading list are preserved).

### FR-8: Newsletters (Email Ingest)

- Show the user's newsletter ingest email address, creating it on demand via
  `POST /api/v1/source/email/user/{userId}/address` (`getOrCreateEmailAddress`).
- Provide **copy to clipboard** for the address (web Clipboard API).
- List email-type subscriptions from `listAllSubscriptions`.

### FR-9: Bookmarks

- List bookmarked/saved items using the content list
  endpoints, in the same list layout as the Feed and Reads lists.

### FR-10: Account

- Show profile info (email or "Anonymous user").
- **Change password** via `PUT /api/v1/user/{userId}/password`
  (`current_password`, `new_password`).
- **Log out**.

## Data Models

Types live in `apps/shared/src/types`. Core model (`article.ts`):

```typescript
interface Article {
  id: string;
  url: string;
  title: string;
  description?: string;
  content?: string;       // cleaned HTML
  imageUrl?: string;
  author?: string;
  publishedDate?: string;
  readingTime?: number;
  tags: string[];
  isRead: boolean;
  isFavorite: boolean;
  addedAt: number;
  readAt?: number;
  notes?: string;
  scrollPosition?: number;
}
```

Read service types (`read.ts`) — `UserContentResponse`, `ContentResponse`,
`UnifiedSubscription`, `DetectURLResponse`, `AddURLResponse`, etc. — and auth types
(`auth.ts`) are defined there too.

## Design System

Match the visual identity of the mobile apps. Tokens are CSS variables in `apps/web/src/index.css`.

### Color (light / dark)

The palette is `design/tokens/colors.json`, shared by the web, iOS and Android apps. The build script
generates `apps/web/src/theme/colors.css` from it; see [design/tokens/README.md](../../design/tokens/README.md).

### Typography

- **UI and headings**: Inter (400/500/600/700).
- **Article body**: Atkinson Hyperlegible Next.
- **Brand**: Crimson Pro (400/500/600/700).
- Font sizes: `xs 12, sm 14, md 16, lg 18, xl 24, xxl 32`. Web may introduce
  additional larger heading sizes for the desktop reading column.

### Spacing & radius

- Spacing scale: `xs 4, sm 8, md 16, lg 24, xl 32, xxl 48`.
- Border radius: `sm 4, md 8, lg 12, xl 16, full 9999`.

### Dark mode

- Follow system preference by default, as the mobile apps do. A manual
  light/dark toggle is a desirable addition for desktop but optional for v1.

### Desktop layout adaptations

The mobile apps' safe-area and floating tab bar layout does not carry over. The web app
instead must:

- Use a responsive layout with a persistent sidebar/top nav on desktop widths.
- Constrain reading content to a centered, readable column.
- Use a multi-column or grid layout for list/discovery views where horizontal space
  allows, collapsing to a single column at narrow widths.
- Provide standard desktop affordances: hover states (the theme already defines a
  `hover` color), keyboard focus rings, and scrollbars.

## Non-Functional Requirements

### Responsive design

- **Primary target**: desktop browsers (≥1024px), the focus of this effort.
- Must remain usable down to tablet (~768px).
- At mobile widths, mirror the mobile apps more closely. Note this will require a `You` page or modal that is only shown at mobile widths.
- Latest evergreen browsers (Chrome, Firefox, Safari, Edge).

### Performance

- Initial authenticated view (Reads list first page) should render quickly; lists use
  pagination/virtualization as needed for long lists.
- Article HTML rendering should not block interaction; large articles render
  progressively where feasible.

### Accessibility

- Keyboard navigable throughout (nav, lists, reader controls, modals).
- Semantic HTML for article content and controls; visible focus states; sufficient
  contrast (the token palette is high-contrast by design).
- Reader supports browser zoom and respects user font-size preferences.

### Security

- **HTML sanitization is mandatory.** Article `cleaned_html` and any
  description/excerpt HTML originate from remote sources and are injected into the
  DOM; they must be sanitized (e.g. DOMPurify) before rendering to prevent XSS.
  External links open with `rel="noopener noreferrer"`; consider opening in a new
  tab.
- Tokens in `localStorage` are XSS-exposed — sanitization above is the primary
  mitigation. Record the `localStorage`-vs-cookie decision explicitly.
- All API calls require `Authorization: Bearer <token>`; never log tokens.
- Backend **CORS** must allow the web origin (see Architecture → CORS dependency).

### Error handling

- try/catch around async calls, user-friendly error messages
  (no stack traces), graceful network-error handling.
- On refresh failure / expired session, clear tokens and route to login.

### Configuration

- The server base URL defaults to the page's own origin, so a self-hosted instance serves the
  web app and its APIs together. `VITE_API_URL` overrides it at build time (development).
  There is no runtime setting for it.

## Testing Requirements

- **Unit tests** for service logic and transforms, here and in `apps/shared`.
- **Component tests** for the reader, list, add-link, and search flows.
- Type checking (`tsc --noEmit`) and linting must pass.
- Manual verification of auth, save, read (with scroll persistence), archive,
  favorite, delete, subscribe/unsubscribe, and newsletter-address flows
  against a running backend.

## Project Structure

The web app sits alongside the mobile apps:

```
apps/
  ios/      # native Swift/SwiftUI iOS app
  android/  # native Kotlin/Compose Android app
  koreader/ # KOReader plugin (Lua)
  shared/   # types, auth and server-URL logic used by web
  web/      # React (Vite) desktop web app
    src/
      components/    # web UI components (ArticleRow, AddLinkModal, Sidebar, ...)
      contexts/      # AuthContext
      hooks/         # shared hooks
      routes/        # route-level views (Feed/Reads list, You, Reader, ...)
      services/      # read, system, localStorage adapter
      theme/         # generated colors
      utils/         # sanitizing, entity decoding
```

Shared types and auth logic live in `apps/shared` (see Shared code above).

## Dependencies & Prerequisites

1. **Backend CORS** configured for the web origin(s) (preflight + `Authorization`).
   Hard blocker if absent.
2. Confirmation that existing auth/content endpoints are reachable from a
   browser origin with bearer tokens (no mobile-only assumptions).
3. ~~Decision on shared-code strategy~~ Resolved: `apps/shared` (see Shared code above).
4. Fonts (Inter, Atkinson Hyperlegible Next, Crimson Pro) loaded from Google Fonts.

## Out of Scope / Future Work

- PWA / offline reading and installability.
- Push/web notifications.
- SSR/SEO for public or shared article pages.
- Browser extension "save to Cairn" (could later reuse the add-URL flow).
- Highlights/annotations (the model has a `notes` field but no current UI).
- Manual dark-mode toggle (optional for v1).

## Open Questions

1. ~~**Shared code**~~ Resolved: `apps/shared` workspace (see `docs/decisions/web-app-adr.md`).
2. **Token storage**: accept `localStorage` (reuse path, XSS-exposed) or invest in an
   httpOnly-cookie auth model (requires backend changes)?
3. **CORS**: is the backend already configured for any browser origin, or is this net
   new work to schedule first?
4. **Default landing route**: `/reads` (the default landing list) — confirm.
5. **Reader navigation**: keep the pass-the-list prev/next, or fetch
   neighbors on demand from the reader route?
