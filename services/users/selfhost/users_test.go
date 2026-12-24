package selfhost

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"encoding/json"
	"log/slog"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	userMigrations "github.com/andrew-craig/cairn-reader/services/users/migrations"
	"github.com/go-chi/chi/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/stretchr/testify/require"
	"golang.org/x/crypto/bcrypt"
)

func testUsersConfig(t *testing.T) UsersConfig {
	t.Helper()

	privateKey, err := rsa.GenerateKey(rand.Reader, 2048)
	require.NoError(t, err)

	return UsersConfig{
		DBHost:           getEnvOrDefault("TEST_DB_HOST", "localhost"),
		DBPort:           getEnvOrDefault("TEST_DB_PORT", "5432"),
		DBUser:           getEnvOrDefault("TEST_DB_USER", "postgres"),
		DBPassword:       getEnvOrDefault("TEST_DB_PASSWORD", "postgres"),
		DBName:           getEnvOrDefault("TEST_DB_NAME", "cairn_test"),
		DBSSLMode:        getEnvOrDefault("TEST_DB_SSLMODE", "disable"),
		PrivateKey:       privateKey,
		PublicKey:        &privateKey.PublicKey,
		JWTAccessExpiry:  time.Hour,
		JWTRefreshExpiry: 24 * time.Hour,
		BcryptCost:       10,
	}
}

func getEnvOrDefault(key, defaultValue string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return defaultValue
}

// mountTestUsers mounts the user service exactly as self-host does, skipping the
// test when no database is available.
func mountTestUsers(t *testing.T) (chi.Router, *pgxpool.Pool) {
	t.Helper()

	cfg := testUsersConfig(t)

	if err := RunUsersMigrations(cfg, userMigrations.FS); err != nil {
		t.Skip("database not available for testing:", err)
	}

	router := chi.NewRouter()
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)

	pool, cleanup, err := MountUsers(ctx, cfg, router, slog.Default())
	require.NoError(t, err)
	t.Cleanup(cleanup)

	return router, pool
}

// TestMountUsers_VerifyEmailDoesNotPanic reproduces H4: the self-host build never
// wired EmailVerificationService/PasswordResetTokenRepo into AuthServiceConfig /
// RouterConfig, so hitting /verify-email or /forgot-password through the self-host
// wiring nil-pointer panicked. Password-reset was removed outright (see
// router_test.go in internal/handlers), so this asserts /verify-email now returns a
// coherent, non-panicking response through the exact wiring self-host uses.
func TestMountUsers_VerifyEmailDoesNotPanic(t *testing.T) {
	router, _ := mountTestUsers(t)

	req := httptest.NewRequest("GET", "/api/v1/auth/verify-email?token=bogus-token", nil)
	req.Header.Set("X-Forwarded-Proto", "https")
	w := httptest.NewRecorder()

	require.NotPanics(t, func() {
		router.ServeHTTP(w, req)
	})

	require.Equal(t, 400, w.Code, "expected a coherent 400 for an invalid token, not a recovered panic")

	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	require.Equal(t, "bad_request", body["error"],
		"an \"internal_error\" code would mean the request panicked and was recovered, not handled; response body: %s", w.Body.String())
}

// TestMountUsers_AuthDefaults checks the password and rate limit defaults through
// the exact wiring self-host uses. They are not configurable there.
func TestMountUsers_AuthDefaults(t *testing.T) {
	router, pool := mountTestUsers(t)
	ctx := context.Background()

	const existingEmail = "selfhost-existing@example.com"
	const newEmail = "selfhost-new@example.com"
	deleteUsers := func() {
		_, err := pool.Exec(ctx, "DELETE FROM users WHERE email IN ($1, $2)", existingEmail, newEmail)
		require.NoError(t, err)
	}
	deleteUsers()
	t.Cleanup(deleteUsers)

	// An account created while self-host still accepted simple passwords.
	hash, err := bcrypt.GenerateFromPassword([]byte("simplepassword"), bcrypt.MinCost)
	require.NoError(t, err)
	_, err = pool.Exec(ctx, "INSERT INTO users (email, password_hash) VALUES ($1, $2)", existingEmail, string(hash))
	require.NoError(t, err)

	post := func(path, email, password string) *httptest.ResponseRecorder {
		body := `{"email":"` + email + `","password":"` + password + `"}`
		req := httptest.NewRequest("POST", path, strings.NewReader(body))
		req.Header.Set("X-Forwarded-Proto", "https")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		return w
	}

	w := post("/api/v1/auth/register", newEmail, "simplepassword")
	require.Equal(t, 400, w.Code, "a simple password must be rejected; response body: %s", w.Body.String())
	require.Contains(t, w.Body.String(), "password does not meet strength requirements")

	w = post("/api/v1/auth/register", newEmail, "Str0ng!password")
	require.Equal(t, 201, w.Code, w.Body.String())

	w = post("/api/v1/auth/login", existingEmail, "simplepassword")
	require.Equal(t, 200, w.Code, "an existing simple password must still log in; response body: %s", w.Body.String())

	// Three of the ten requests per minute are used up.
	for i := 4; i <= 10; i++ {
		w = post("/api/v1/auth/login", existingEmail, "simplepassword")
		require.Equal(t, 200, w.Code, "request %d is within the limit", i)
	}
	w = post("/api/v1/auth/login", existingEmail, "simplepassword")
	require.Equal(t, 429, w.Code, "request 11 is over the limit")
}
