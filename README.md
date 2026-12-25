# Cairn

A modern read-it-later application with native iOS and Android apps, a React web app and Go-based backend services for content ingestion, storage, and user management.

## Overview

Cairn is a monorepo containing:
- **iOS App**: native Swift/SwiftUI application (`apps/ios`)
- **Android App**: native Kotlin/Jetpack Compose application (`apps/android`), not released yet
- **React Native App**: the previous Android client (`apps/mobile`, Expo), kept until the native app replaces it
- **Web App**: React/Vite browser client with the same Feed, Reads and You structure
- **KOReader Plugin**: Lua plugin for reading articles offline on e-readers, see [apps/koreader/README.md](apps/koreader/README.md)
- **Backend Services**: Go microservices for content management and ingestion
- **Infrastructure**: Docker configuration and deployment scripts

### App Features

- 📚 Save articles for later reading
- ⭐ Mark articles as favorites
- ✅ Track read/unread status
- 🗂️ Organize articles in archive
- 🔗 Open articles in browser
- 📤 Share articles
- 🌓 Dark mode support
- 💾 Offline reading for Reads articles (on-device SQLite)

### Backend Features

- RSS feed subscriptions and automatic content delivery
- Newsletter ingestion by email
- Feed and Reads lists, with the destination chosen per source
- User authentication with JWT
- Article storage with cleaned HTML content
- Multi-user content deduplication

## Tech Stack

### Android App
- **Language**: Kotlin, Jetpack Compose with Material 3 (Android 10 minimum)
- **Storage**: SQLite through Room

### iOS App
- **Language**: Swift 6, SwiftUI (iOS 26 minimum)
- **Storage**: SQLite through GRDB

### Backend Services
- **Language**: Go 1.25+
- **Database**: PostgreSQL
- **Authentication**: JWT with RS256 signing
- **Secrets Management**: HashiCorp Vault
- **Deployment**: Docker & Docker Compose

## Project Structure

```
cairn/
├── apps/
│   ├── ios/                 # Native Swift/SwiftUI iOS app
│   ├── android/             # Native Kotlin/Compose Android app
│   ├── mobile/              # Previous Android app (React Native, Expo)
│   ├── web/                 # React (Vite) web app
│   ├── koreader/            # KOReader plugin (Lua) for e-readers
│   └── shared/              # @cairn/shared: API config layer and types used by mobile and web
│
├── services/
│   ├── read/                # Read Service (Go module with several binaries)
│   │   ├── content/         # Content Service + worker (storage, search, Feed/Reads routing)
│   │   ├── fetcher/         # Ingest RSS service + worker (feed subscriptions, polling)
│   │   ├── email/           # Email Ingest service + worker (newsletters)
│   │   └── README.md        # Read service documentation
│   │
│   └── users/               # User Service (authentication, accounts)
│       ├── cmd/             # Application entrypoints
│       ├── internal/        # Private application code
│       ├── migrations/      # Database migrations
│       └── README.md        # User service documentation
│
├── cmd/selfhost/            # Single-process selfhost binary
├── pkg/                     # Go packages shared across services (auth, middleware, config, ...)
├── docs/                    # Architecture, deployment, testing and configuration docs
└── infrastructure/
    └── docker/              # dev, prod and selfhost Docker configurations
```

## Getting Started

### Prerequisites

- Node.js (v16 or later)
- npm or yarn
- Xcode 26 (for the iOS app, on macOS)
- Go 1.25+ (for backend services)
- Docker & Docker Compose (for running backend services)
- PostgreSQL 14+ (if running services locally without Docker)

### Environment Configuration

Before running backend services with Docker, you need to configure environment variables for sensitive data like database passwords and API tokens.

#### Setting Up Environment Files

1. **Infrastructure Services**:
   ```bash
   cd infrastructure/docker/dev
   cp .env.example .env
   # Edit .env with your configuration
   ```

2. **Read Service** (when running standalone):
   ```bash
   cd services/read
   cp .env.example .env
   # Edit .env with your configuration
   ```

#### Environment File Structure

Each `.env.example` file contains template values. Copy it to `.env` and update with your actual values:

- **NEVER commit `.env` files** to version control (already in `.gitignore`)
- Use strong, unique passwords for production
- Keep development passwords simple for local testing
- Update tokens and secrets for each environment

Example `.env` file structure:
```bash
# PostgreSQL Configuration
POSTGRES_USER=your_username
POSTGRES_PASSWORD=your_secure_password_here
POSTGRES_DB=database_name

# Vault Configuration (infrastructure only)
VAULT_DEV_ROOT_TOKEN_ID=your_vault_token_here
```

### iOS App Development

The native app lives in `apps/ios` and is built with Xcode (open `apps/ios/CairnReader.xcodeproj`). See [apps/ios/CLAUDE.md](apps/ios/CLAUDE.md) for layout, build and test instructions.

### Android App Development

The native app lives in `apps/android` and is built with Gradle (JDK 21 and the Android SDK):

```bash
cd apps/android
./gradlew assembleDebug testDebugUnitTest
```

See [apps/android/CLAUDE.md](apps/android/CLAUDE.md) for layout, build and test instructions.

### React Native App Development

1. Navigate to the mobile app directory:

```bash
cd apps/mobile
```

2. Install dependencies:

```bash
npm install
```

3. Start the development server:

```bash
npm start
```

4. Run on Android emulator:

```bash
npm run android
```

#### Using Expo Go

1. Install Expo Go on your Android device
2. Run `npm start` to start the development server
3. Scan the QR code with the Expo Go app

### Backend Services Development

#### Running All Services with Docker (Recommended)

```bash
cd infrastructure/docker/dev
docker compose up --build
```

For comprehensive deployment instructions, see [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md). For ports and configuration, see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/CONFIGURATION.md](docs/CONFIGURATION.md).

#### Running Individual Services

See the documentation for each service:
- [Read Service](services/read/README.md) - Content storage, RSS feed management and email ingest
- [User Service](services/users/README.md) - Authentication and user management

## Services Documentation

### Read Service
The Read service handles article storage, RSS subscriptions, newsletter ingestion and the Feed/Reads routing. It consists of three services, each with a background worker:

- **Content Service**: cleaned article storage, search, user metadata, and the per-source Feed/Reads routing (new items only; non-favorited Feed items are deleted after 30 days)
- **Ingest RSS Service** (`ingest_rss`): feed subscriptions, polling and content extraction, with outbox delivery to the Content Service
- **Email Ingest Service**: newsletter ingestion by email

See the [Read Service README](services/read/README.md) for detailed documentation and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for ports.

### User Service
The User service handles authentication and account management.

Features:
- User registration with email/password or mobile device ID
- Stateless JWT authentication with RS256 signing
- Refresh token management with automatic rotation
- Account upgrade from device-only to email/password
- Secure secrets management with HashiCorp Vault

See the [User Service README](services/users/README.md) for detailed documentation.

## App Screens

The native apps have one folder per screen, in `apps/ios/CairnReader/Features` and `apps/android/app/src/main/java/com/cairnapp/cairnreader/features`. The rest of this section names the React Native app's screens; the structure is the same. Its navigation lives in `apps/mobile/src/navigation`: a root stack (`RootNavigator`) wrapping a bottom tab navigator (`TabNavigator`) with three tabs, **Feed | Reads | You**. Screens are in `apps/mobile/src/screens`.

### Tabs
- **Feed** (`FeedScreen`): skim list of items from sources routed to Feed. Online-only; non-favorited items expire after 30 days.
- **Reads** (`ReadsScreen`): items from sources routed to Reads, plus directly saved links. Offline-readable, with search and reading progress.
- **You** (`YouScreen`): profile hub with subscription and bookmark counts and links to the screens below.

### Stack screens
- **ArticleDetail** (`ReadArticleDetailScreen`): the reader, shared by Feed and Reads. Favorite and Next actions; "Save to Reads" for Feed items, Archive for Reads items.
- **AddArticle** (`AddArticleScreen`): save an article by URL.
- **Bookmarks** (`BookmarksScreen`): favorited articles.
- **RSS** and **Newsletters** (`RssScreen`, `NewslettersScreen`): subscriptions, with a per-source Feed/Reads toggle.
- **Account** (`AccountScreen`) and **About** (`AboutScreen`): account settings and app/server versions.
- **Login** (`LoginScreen`): shown instead of the stack when signed out.

## Data Model

The `Article` type, along with the auth and Read service API types, is shared by the React Native and web clients and defined in `apps/shared/src/types` (`article.ts`, `auth.ts`, `read.ts`, exported from `@cairn/shared`).

## Theme

The apps support both light and dark modes, automatically following the system preference. Colors come from one source, `design/tokens/colors.json`, see [design/tokens/README.md](design/tokens/README.md). The Android app's theme is in `Theme.kt` (`apps/android`, package `app`) and the React Native app's in `apps/mobile/src/constants/theme.ts`.

## Architecture

Cairn follows a microservices architecture: the iOS, Android and web clients call the User Service (auth) and the Read services over REST, and each service owns its own logical database in a single PostgreSQL instance. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for diagrams, ports and data flows.

### Service Communication
- All services expose REST APIs; services never access each other's databases
- Services are independently deployable
- JWT-based authentication: the User Service signs RS256 tokens and the other services validate them with the public key from Vault

## Development

### Web App Development

```bash
cd apps/web
npm run dev          # Vite dev server
npm test             # Vitest
```

### React Native App Development

#### Type Checking

```bash
cd apps/mobile
npm run type-check
```

#### Linting

```bash
cd apps/mobile
npm run lint
```

### Backend Services Development

#### Running Tests

```bash
# User service
cd services/users
go test ./...

# Read service
cd services/read
make test                    # Run all tests
make test-coverage           # Generate coverage report
make test-integration        # Run integration tests
```

#### Running with Live Reload

```bash
# Install air for live reloading
go install github.com/cosmtrek/air@latest

# Run with air in each service directory
cd services/users
air
```

#### Database Migrations

See individual service READMEs for migration instructions:
- [User Service Migrations](services/users/README.md)
- [Read Service Migrations](services/read/README.md)

## License

Cairn is licensed under the [GNU Affero General Public License v3.0](LICENSE), version 3 only (`AGPL-3.0-only`). The fonts in `apps/ios/CairnReader/Resources/Fonts` are under the SIL Open Font License, included alongside them.

## Contributing

Contributions are welcome! Please feel free to submit a Pull Request.
