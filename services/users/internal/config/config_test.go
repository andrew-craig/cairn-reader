package config

import (
	"testing"
	"time"

	"github.com/stretchr/testify/require"
)

// The defaults are written out here, not read from the constants, so changing a
// constant fails this test.
func TestLoad_AuthDefaults(t *testing.T) {
	for _, k := range []string{
		"ENVIRONMENT", "JWT_ACCESS_TOKEN_EXPIRY", "JWT_REFRESH_TOKEN_EXPIRY",
		"REQUIRE_PASSWORD_COMPLEXITY", "RATE_LIMIT_REQUESTS", "RATE_LIMIT_WINDOW",
	} {
		t.Setenv(k, "")
	}
	t.Setenv("DB_USER", "cairn")

	cfg, err := Load()
	require.NoError(t, err)

	require.Equal(t, 15*time.Minute, cfg.JWT.AccessTokenExpiry)
	require.Equal(t, 30*24*time.Hour, cfg.JWT.RefreshTokenExpiry)
	require.True(t, cfg.Security.RequirePasswordComplexity)
	require.Equal(t, 10, cfg.Security.RateLimitRequests)
	require.Equal(t, time.Minute, cfg.Security.RateLimitWindow)
}
