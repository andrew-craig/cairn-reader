// Package selfhost provides initialization functions for the consolidated self-hosted binary.
// These functions wrap internal packages to make them accessible outside the module.
package selfhost

import (
	"context"
	"crypto/rsa"
	"fmt"
	"io/fs"
	"log/slog"
	"net/http"
	"os"
	"strconv"
	"time"

	pkgauth "github.com/andrew-craig/cairn-reader/pkg/auth"
	userAuth "github.com/andrew-craig/cairn-reader/services/users/internal/auth"
	"github.com/andrew-craig/cairn-reader/services/users/internal/config"
	userDB "github.com/andrew-craig/cairn-reader/services/users/internal/database"
	"github.com/andrew-craig/cairn-reader/services/users/internal/handlers"
	"github.com/andrew-craig/cairn-reader/services/users/internal/services"

	"github.com/go-chi/chi/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

// Token lifetime defaults, re-exported for cmd/selfhost, which can't import
// services/users/internal.
const (
	DefaultJWTAccessExpiry  = config.DefaultAccessTokenExpiry
	DefaultJWTRefreshExpiry = config.DefaultRefreshTokenExpiry
)

// envInt returns the int value of the given env var, or fallback if unset/invalid.
func envInt(key string, fallback int) int {
	if v := os.Getenv(key); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
	}
	return fallback
}

// UsersConfig holds configuration for the user service.
type UsersConfig struct {
	DBHost     string
	DBPort     string
	DBUser     string
	DBPassword string
	DBName     string
	DBSSLMode  string

	PrivateKey *rsa.PrivateKey
	PublicKey  *rsa.PublicKey

	JWTAccessExpiry  time.Duration
	JWTRefreshExpiry time.Duration
	BcryptCost       int
}

// RunUsersMigrations runs embedded migrations for the users database.
func RunUsersMigrations(cfg UsersConfig, migrations fs.FS) error {
	dbCfg := &userDB.Config{
		Host:     cfg.DBHost,
		Port:     cfg.DBPort,
		User:     cfg.DBUser,
		Password: cfg.DBPassword,
		Database: cfg.DBName,
		SSLMode:  cfg.DBSSLMode,
	}
	return userDB.RunMigrationsFS(dbCfg, migrations)
}

// MountUsers initializes the user service and mounts routes on the provided router.
// Returns the underlying *pgxpool.Pool for health checks, a cleanup function, and any error.
func MountUsers(ctx context.Context, cfg UsersConfig, r chi.Router, logger *slog.Logger) (*pgxpool.Pool, func(), error) {
	dbCfg := &userDB.Config{
		Host:            cfg.DBHost,
		Port:            cfg.DBPort,
		User:            cfg.DBUser,
		Password:        cfg.DBPassword,
		Database:        cfg.DBName,
		SSLMode:         cfg.DBSSLMode,
		MaxOpenConns:    int32(envInt("DB_MAX_CONNS", 3)),
		MaxIdleConns:    int32(envInt("DB_MIN_CONNS", 1)),
		ConnMaxLifetime: 5 * time.Minute,
	}

	db, err := userDB.New(dbCfg)
	if err != nil {
		return nil, nil, fmt.Errorf("users db: %w", err)
	}

	// Initialize repositories
	userRepo := userDB.NewUserRepository(db)
	refreshTokenRepo := userDB.NewRefreshTokenRepository(db)

	// Initialize auth components
	passwordHasher := userAuth.NewPasswordHasher(cfg.BcryptCost)
	jwtManager := userAuth.NewJWTManagerWithConfig(userAuth.JWTManagerConfig{
		PrivateKey: cfg.PrivateKey,
		PublicKey:  cfg.PublicKey,
		Expiry:     cfg.JWTAccessExpiry,
		Issuer:     "cairn-user-service",
		Audience:   "cairn-api",
	})

	refreshTokenService := userAuth.NewRefreshTokenService(
		refreshTokenRepo,
		cfg.JWTRefreshExpiry,
	)

	// Initialize services
	authService := services.NewAuthService(services.AuthServiceConfig{
		UserRepo:            userRepo,
		RefreshTokenService: refreshTokenService,
		JWTManager:          jwtManager,
		PasswordHasher:      passwordHasher,
		PasswordMinLength:   8,
		RequireComplexity:   config.DefaultRequirePasswordComplexity,
	})

	userService := services.NewUserService(services.UserServiceConfig{
		UserRepo:          userRepo,
		RefreshTokenRepo:  refreshTokenRepo,
		PasswordHasher:    passwordHasher,
		PasswordMinLength: 8,
		RequireComplexity: config.DefaultRequirePasswordComplexity,
	})

	emailVerificationService := services.NewEmailVerificationService(userRepo)

	// Selfhost loads the JWT key from a local file and never rotates it (no
	// KeyRotationManager here), so the validator is built once and never updated.
	jwtValidator := pkgauth.NewValidator(cfg.PublicKey)

	// Start token cleanup in background
	go tokenCleanupLoop(ctx, refreshTokenService)

	// Mount routes on master router
	router := handlers.Router(handlers.RouterConfig{
		DB:                       db,
		VaultClient:              nil, // No vault in selfhost mode
		AuthService:              authService,
		UserService:              userService,
		EmailVerificationService: emailVerificationService,
		Validator:                jwtValidator,
		AuthRateLimit:            config.DefaultRateLimitRequests,
		AuthRateLimitWindow:      config.DefaultRateLimitWindow,
		Logger:                   logger,
	})

	// Register at specific path prefixes rather than mounting at "/" to avoid conflicts
	// when multiple services share the same chi router in the selfhost binary.
	r.Handle("/api/v1/auth", router)
	r.Handle("/api/v1/auth/*", router)
	r.Handle("/api/v1/user", router)
	r.Handle("/api/v1/user/*", router)

	return db.Pool, func() { db.Close() }, nil
}

func tokenCleanupLoop(ctx context.Context, svc *userAuth.RefreshTokenService) {
	ticker := time.NewTicker(1 * time.Hour)
	defer ticker.Stop()

	// Run initial cleanup
	if count, err := svc.CleanupExpiredTokens(ctx); err == nil && count > 0 {
		slog.Info("cleaned up expired tokens", slog.Int64("count", count))
	}

	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			if count, err := svc.CleanupExpiredTokens(ctx); err == nil && count > 0 {
				slog.Info("cleaned up expired tokens", slog.Int64("count", count))
			}
		}
	}
}

// StubHandler returns an http.Handler that does nothing (used to suppress per-service health routes).
var _ http.Handler = http.DefaultServeMux
