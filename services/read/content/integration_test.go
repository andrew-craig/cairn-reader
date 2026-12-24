//go:build integration
// +build integration

package main

import (
	"archive/zip"
	"bytes"
	"context"
	"database/sql"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"
	"time"

	"github.com/andrew-craig/cairn-reader/pkg/auth"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/api"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/database"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/models"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/repository"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/testutil"
	"github.com/golang-jwt/jwt/v5"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"crypto/rand"
	"crypto/rsa"
)

// jwtTestEnv holds shared state for JWT auth integration tests.
type jwtTestEnv struct {
	server     *httptest.Server
	privateKey *rsa.PrivateKey
	db         *sql.DB
}

// setupJWTTestEnv creates a test HTTP server with a generated RSA key pair —
// no Vault dependency. Cleanup is registered via t.Cleanup.
func setupJWTTestEnv(t *testing.T) *jwtTestEnv {
	t.Helper()

	privateKey, err := rsa.GenerateKey(rand.Reader, 2048)
	require.NoError(t, err)

	testDB := testutil.SetupTestDatabase(t)
	t.Cleanup(testDB.Cleanup)

	validator := auth.NewValidator(&privateKey.PublicKey)
	authMiddleware := auth.NewMiddleware(validator)
	internalAuthMiddleware := auth.NewInternalAuthMiddleware("test-internal-key")

	dbWrapper := &database.DB{DB: testDB.DB}
	router := api.NewRouter(dbWrapper, "", "", "test-internal-key", authMiddleware, internalAuthMiddleware)
	server := httptest.NewServer(router)
	t.Cleanup(server.Close)

	return &jwtTestEnv{server: server, privateKey: privateKey, db: testDB.DB}
}

// makeToken signs a JWT for userID with the given expiry (negative = already expired).
func (e *jwtTestEnv) makeToken(t *testing.T, userID uuid.UUID, expiry time.Duration) string {
	t.Helper()
	now := time.Now()
	claims := &auth.Claims{
		UserID: userID,
		RegisteredClaims: jwt.RegisteredClaims{
			Issuer:    "cairn-user-service",
			Audience:  jwt.ClaimStrings{"cairn-api"},
			Subject:   userID.String(),
			IssuedAt:  jwt.NewNumericDate(now),
			ExpiresAt: jwt.NewNumericDate(now.Add(expiry)),
			NotBefore: jwt.NewNumericDate(now),
		},
	}
	token := jwt.NewWithClaims(jwt.SigningMethodRS256, claims)
	signed, err := token.SignedString(e.privateKey)
	require.NoError(t, err)
	return signed
}

// get issues a GET to path, setting X-Forwarded-Proto: https (required by RequireHTTPS middleware)
// and optionally an Authorization header.
func (e *jwtTestEnv) get(t *testing.T, path, authHeader string) *http.Response {
	t.Helper()
	req, err := http.NewRequest(http.MethodGet, e.server.URL+path, nil)
	require.NoError(t, err)
	req.Header.Set("X-Forwarded-Proto", "https")
	if authHeader != "" {
		req.Header.Set("Authorization", authHeader)
	}
	resp, err := http.DefaultClient.Do(req)
	require.NoError(t, err)
	return resp
}

// TestJWTAuthIntegration exercises the full RequireAuth middleware → handler pipeline
// without Vault. The four sub-tests cover the contract for protected endpoints.
func TestJWTAuthIntegration(t *testing.T) {
	if testing.Short() {
		t.Skip("Skipping integration test")
	}

	env := setupJWTTestEnv(t)
	userID := uuid.New()
	otherUserID := uuid.New()

	t.Run("ValidJWT_ReturnsOK", func(t *testing.T) {
		token := env.makeToken(t, userID, time.Hour)
		path := fmt.Sprintf("/api/v1/content/user/%s", userID)
		resp := env.get(t, path, "Bearer "+token)
		defer resp.Body.Close()
		assert.Equal(t, http.StatusOK, resp.StatusCode)
	})

	t.Run("MissingAuthHeader_ReturnsUnauthorized", func(t *testing.T) {
		path := fmt.Sprintf("/api/v1/content/user/%s", userID)
		resp := env.get(t, path, "")
		defer resp.Body.Close()
		assert.Equal(t, http.StatusUnauthorized, resp.StatusCode)
	})

	t.Run("ExpiredJWT_ReturnsUnauthorized", func(t *testing.T) {
		token := env.makeToken(t, userID, -time.Hour)
		path := fmt.Sprintf("/api/v1/content/user/%s", userID)
		resp := env.get(t, path, "Bearer "+token)
		defer resp.Body.Close()
		assert.Equal(t, http.StatusUnauthorized, resp.StatusCode)
	})

	t.Run("WrongUserID_ReturnsForbidden", func(t *testing.T) {
		// Valid token for userID but accessing otherUserID's content → 403
		token := env.makeToken(t, userID, time.Hour)
		path := fmt.Sprintf("/api/v1/content/user/%s", otherUserID)
		resp := env.get(t, path, "Bearer "+token)
		defer resp.Body.Close()
		assert.Equal(t, http.StatusForbidden, resp.StatusCode)
	})
}

// TestEPUBExportIntegration fetches an article's EPUB through the real router
// and database, slowly enough that the body outlasts the server's WriteTimeout.
func TestEPUBExportIntegration(t *testing.T) {
	if testing.Short() {
		t.Skip("Skipping integration test")
	}

	env := setupJWTTestEnv(t)
	ctx := context.Background()
	userID, otherUserID := uuid.New(), uuid.New()

	noise := make([]byte, 2<<20) // hex of random bytes, so the EPUB is about this size
	_, err := rand.Read(noise)
	require.NoError(t, err)
	article := &models.Content{
		ContentHash: "epub-test",
		OriginalURL: "https://example.com/post",
		Title:       "Slow article",
		SourceType:  "manual",
		// A loopback image: the production fetch guard has to refuse it.
		CleanedHTML: `<p><img src="` + env.server.URL + `/health/live" alt="internal"></p><p>` + hex.EncodeToString(noise) + `</p>`,
	}
	require.NoError(t, repository.NewContentRepository(env.db).Create(ctx, article))
	require.NoError(t, repository.NewUserContentRepository(env.db).Create(ctx, &models.UserContent{
		UserID: userID, ContentID: article.ID, Status: models.StatusUnread,
	}))
	path := func(user uuid.UUID) string {
		return fmt.Sprintf("/api/v1/content/user/%s/%s/epub", user, article.ID)
	}

	t.Run("SlowDownload_Completes", func(t *testing.T) {
		server := httptest.NewUnstartedServer(env.server.Config.Handler)
		server.Config.WriteTimeout = time.Second
		// Small buffers, so the server is still writing while the client waits.
		server.Config.ConnContext = func(ctx context.Context, c net.Conn) context.Context {
			_ = c.(*net.TCPConn).SetWriteBuffer(4096)
			return ctx
		}
		server.Start()
		defer server.Close()
		slow := &jwtTestEnv{server: server, privateKey: env.privateKey}

		resp := slow.get(t, path(userID), "Bearer "+env.makeToken(t, userID, time.Hour))
		defer resp.Body.Close()
		require.Equal(t, http.StatusOK, resp.StatusCode)
		assert.Equal(t, "application/epub+zip", resp.Header.Get("Content-Type"))

		time.Sleep(1500 * time.Millisecond)
		body, err := io.ReadAll(resp.Body)
		require.NoError(t, err)
		assert.EqualValues(t, resp.ContentLength, len(body))

		zr, err := zip.NewReader(bytes.NewReader(body), int64(len(body)))
		require.NoError(t, err)
		f, err := zr.Open("OEBPS/article.xhtml")
		require.NoError(t, err)
		xhtml, err := io.ReadAll(f)
		require.NoError(t, err)
		assert.Contains(t, string(xhtml), "<p>[internal]</p>")
	})

	t.Run("NotInUsersLists_ReturnsNotFound", func(t *testing.T) {
		resp := env.get(t, path(otherUserID), "Bearer "+env.makeToken(t, otherUserID, time.Hour))
		defer resp.Body.Close()
		assert.Equal(t, http.StatusNotFound, resp.StatusCode)
	})

	t.Run("OtherUsersPath_ReturnsForbidden", func(t *testing.T) {
		resp := env.get(t, path(userID), "Bearer "+env.makeToken(t, otherUserID, time.Hour))
		defer resp.Body.Close()
		assert.Equal(t, http.StatusForbidden, resp.StatusCode)
	})

	t.Run("MissingAuthHeader_ReturnsUnauthorized", func(t *testing.T) {
		resp := env.get(t, path(userID), "")
		defer resp.Body.Close()
		assert.Equal(t, http.StatusUnauthorized, resp.StatusCode)
	})
}

// TestVaultJWTIntegration verifies that the Vault client can load the JWT public key
// and construct a working validator. Skipped automatically when VAULT_ADDR is unset
// so it is safe to run in CI without Vault.
func TestVaultJWTIntegration(t *testing.T) {
	if testing.Short() {
		t.Skip("Skipping integration test")
	}

	vaultAddr := os.Getenv("VAULT_ADDR")
	if vaultAddr == "" {
		t.Skip("VAULT_ADDR not set — skipping Vault integration test")
	}

	publicKeyPath := os.Getenv("JWT_PUBLIC_KEY_PATH")
	if publicKeyPath == "" {
		publicKeyPath = "secret/data/jwt/public-key"
	}

	vaultClient, err := auth.NewVaultClient(&auth.VaultConfig{
		Address: vaultAddr,
		Token:   os.Getenv("VAULT_TOKEN"),
	})
	require.NoError(t, err, "failed to create Vault client")

	publicKey, err := vaultClient.GetPublicKey(publicKeyPath)
	require.NoError(t, err, "failed to fetch JWT public key from Vault")
	require.NotNil(t, publicKey)

	validator := auth.NewValidator(publicKey)
	require.NotNil(t, validator)
	t.Logf("Vault JWT public key loaded from %s (path: %s)", vaultAddr, publicKeyPath)
}
