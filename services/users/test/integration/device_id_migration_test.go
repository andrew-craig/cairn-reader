//go:build integration
// +build integration

package integration

import (
	"context"
	"io/fs"
	"testing"
	"testing/fstest"
	"time"

	"github.com/andrew-craig/cairn-reader/services/users/internal/auth"
	"github.com/andrew-craig/cairn-reader/services/users/internal/database"
	"github.com/andrew-craig/cairn-reader/services/users/internal/services"
	"github.com/andrew-craig/cairn-reader/services/users/migrations"
	"github.com/andrew-craig/cairn-reader/services/users/test/integration/testutil"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// An account created with a device ID before migration 000011 renamed the
// column must still be able to log in with it afterwards.
func TestDeviceIDMigration_ExistingAccountCanLogin_Integration(t *testing.T) {
	testutil.WaitForDatabase(t, 30*time.Second)
	testutil.WaitForVault(t, 30*time.Second)

	env := testutil.SetupTestEnvironment(t)
	defer env.Cleanup(t)

	ctx := context.Background()

	// A separate database, so the shared one is never migrated backwards.
	const dbName = "cairn_users_device_id_migration"
	_, err := env.DB.Pool.Exec(ctx, "DROP DATABASE IF EXISTS "+dbName+" WITH (FORCE)")
	require.NoError(t, err)
	_, err = env.DB.Pool.Exec(ctx, "CREATE DATABASE "+dbName)
	require.NoError(t, err)
	defer func() {
		_, err := env.DB.Pool.Exec(ctx, "DROP DATABASE "+dbName+" WITH (FORCE)")
		assert.NoError(t, err)
	}()

	cfg := testutil.DBConfig()
	cfg.Database = dbName

	// Migrate to the schema before the rename and create an account in it.
	files, err := fs.Glob(migrations.FS, "*.sql")
	require.NoError(t, err)
	before := fstest.MapFS{}
	for _, name := range files {
		if name < "000011" {
			data, err := fs.ReadFile(migrations.FS, name)
			require.NoError(t, err)
			before[name] = &fstest.MapFile{Data: data}
		}
	}
	require.NoError(t, database.RunMigrationsFS(cfg, before))

	db, err := database.New(cfg)
	require.NoError(t, err)
	defer db.Close()

	deviceID := testutil.RandomDeviceID()
	var userID uuid.UUID
	require.NoError(t, db.Pool.QueryRow(ctx,
		"INSERT INTO users (expo_device_id) VALUES ($1) RETURNING id", deviceID).Scan(&userID))

	require.NoError(t, database.RunMigrationsFS(cfg, migrations.FS))

	authService := services.NewAuthService(services.AuthServiceConfig{
		UserRepo:            database.NewUserRepository(db),
		RefreshTokenService: auth.NewRefreshTokenService(database.NewRefreshTokenRepository(db), 7*24*time.Hour),
		JWTManager:          env.JWTManager,
		PasswordHasher:      env.PasswordHash,
	})

	response, err := authService.LoginMobile(ctx, deviceID, "", "")
	require.NoError(t, err)
	assert.Equal(t, userID, response.User.ID)

	// The unique constraint still applies.
	_, err = authService.RegisterMobile(ctx, deviceID, "", "")
	assert.ErrorIs(t, err, services.ErrAccountExists)
}
