package database

import (
	"context"
	"io/fs"
	"testing"
	"testing/fstest"

	"github.com/andrew-craig/cairn-reader/services/users/migrations"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// migrationsBefore returns the migration files that sort before the given prefix.
func migrationsBefore(t *testing.T, prefix string) fs.FS {
	t.Helper()
	names, err := fs.Glob(migrations.FS, "*.sql")
	require.NoError(t, err)

	files := fstest.MapFS{}
	for _, name := range names {
		if name < prefix {
			data, err := fs.ReadFile(migrations.FS, name)
			require.NoError(t, err)
			files[name] = &fstest.MapFile{Data: data}
		}
	}
	return files
}

// setupScratchDB creates an empty database, dropped when the test ends, and
// applies the migrations up to 000009.
func setupScratchDB(t *testing.T) (*Config, *DB) {
	t.Helper()
	ctx := context.Background()

	admin := setupTestDB(t)
	t.Cleanup(admin.Close)

	cfg := testDBConfig()
	cfg.Database = "migrate_test_" + uuid.New().String()[:8]
	_, err := admin.Pool.Exec(ctx, "CREATE DATABASE "+cfg.Database)
	require.NoError(t, err)
	t.Cleanup(func() {
		_, err := admin.Pool.Exec(ctx, "DROP DATABASE "+cfg.Database+" WITH (FORCE)")
		assert.NoError(t, err)
	})

	require.NoError(t, RunMigrationsFS(cfg, migrationsBefore(t, "000010")))

	db, err := New(cfg)
	require.NoError(t, err)
	t.Cleanup(db.Close)
	return cfg, db
}

func insertEmail(t *testing.T, db *DB, email string) uuid.UUID {
	t.Helper()
	var id uuid.UUID
	err := db.Pool.QueryRow(context.Background(),
		"INSERT INTO users (email, password_hash) VALUES ($1, 'hash') RETURNING id", email).Scan(&id)
	require.NoError(t, err)
	return id
}

func emailOf(t *testing.T, db *DB, id uuid.UUID) *string {
	t.Helper()
	var email *string
	require.NoError(t, db.Pool.QueryRow(context.Background(),
		"SELECT email FROM users WHERE id = $1", id).Scan(&email))
	return email
}

func TestMigration000010_LowercasesEmails(t *testing.T) {
	cfg, db := setupScratchDB(t)
	ctx := context.Background()
	upTo10 := migrationsBefore(t, "000011")

	mixed := insertEmail(t, db, "Mixed.Case@Example.com")
	lower := insertEmail(t, db, "lower@example.com")
	var device uuid.UUID
	require.NoError(t, db.Pool.QueryRow(ctx,
		"INSERT INTO users (expo_device_id) VALUES ('device-1') RETURNING id").Scan(&device))

	require.NoError(t, RunMigrationsFS(cfg, upTo10))

	assert.Equal(t, "mixed.case@example.com", *emailOf(t, db, mixed))
	assert.Equal(t, "lower@example.com", *emailOf(t, db, lower))
	assert.Nil(t, emailOf(t, db, device))

	const insert = "INSERT INTO users (email, password_hash) VALUES ('Upper@example.com', 'hash')"
	_, err := db.Pool.Exec(ctx, insert)
	require.ErrorContains(t, err, "check_email_lowercase")
	_, err = db.Pool.Exec(ctx, "INSERT INTO users (expo_device_id) VALUES ('device-2')")
	require.NoError(t, err, "device-only accounts have no email")

	// Down only removes the constraint.
	require.NoError(t, RollbackMigration(cfg, "../../migrations"))
	assert.Equal(t, "mixed.case@example.com", *emailOf(t, db, mixed))
	_, err = db.Pool.Exec(ctx, insert)
	require.NoError(t, err)
}

func TestMigration000010_StopsOnClash(t *testing.T) {
	cfg, db := setupScratchDB(t)
	ctx := context.Background()
	upTo10 := migrationsBefore(t, "000011")

	first := insertEmail(t, db, "Reader@example.com")
	second := insertEmail(t, db, "reader@example.com")
	other := insertEmail(t, db, "Other@example.com")

	err := RunMigrationsFS(cfg, upTo10)
	require.ErrorContains(t, err, "1 email address(es) are used by more than one account")
	require.ErrorContains(t, err, "UPDATE schema_migrations SET version = 9, dirty = false;")
	assert.NotContains(t, err.Error(), "example.com", "the error goes to the logs")

	assert.Equal(t, "Reader@example.com", *emailOf(t, db, first))
	assert.Equal(t, "reader@example.com", *emailOf(t, db, second))
	assert.Equal(t, "Other@example.com", *emailOf(t, db, other))

	// The clear message appears once; later starts only report the dirty version.
	require.ErrorContains(t, RunMigrationsFS(cfg, upTo10), "Dirty database version 10")

	// The documented recovery, first without and then with the clash resolved.
	reset := func() {
		_, err := db.Pool.Exec(ctx, "UPDATE schema_migrations SET version = 9, dirty = false")
		require.NoError(t, err)
	}
	reset()
	require.ErrorContains(t, RunMigrationsFS(cfg, upTo10), "are used by more than one account")

	_, err = db.Pool.Exec(ctx, "DELETE FROM users WHERE id = $1", second)
	require.NoError(t, err)
	reset()
	require.NoError(t, RunMigrationsFS(cfg, upTo10))
	assert.Equal(t, "reader@example.com", *emailOf(t, db, first))
	assert.Equal(t, "other@example.com", *emailOf(t, db, other))
}
