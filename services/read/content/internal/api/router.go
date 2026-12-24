package api

import (
	"fmt"
	"log/slog"
	"net/http"

	"github.com/andrew-craig/cairn-reader/pkg/auth"
	"github.com/andrew-craig/cairn-reader/pkg/logging"
	sharedmw "github.com/andrew-craig/cairn-reader/pkg/middleware"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/api/handlers"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/api/middleware"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/database"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/repository"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/service"
	"github.com/go-chi/chi/v5"
)

// NewRouter creates and configures the HTTP router
func NewRouter(db *database.DB, ingestRSSServiceURL string, emailIngestServiceURL string, internalAPIKey string, authMiddleware *auth.Middleware, internalAuthMiddleware *auth.InternalAuthMiddleware) http.Handler {
	r := chi.NewRouter()

	// Apply global middleware
	r.Use(logging.ChiRequestLogger(slog.Default()))
	r.Use(sharedmw.Recovery)
	// CORS is applied globally (before route/method resolution) so it covers health
	// checks and reliably answers browser preflight OPTIONS for Authorization requests.
	r.Use(sharedmw.CORS(sharedmw.DefaultCORSConfig()))
	r.Use(sharedmw.SecureHeadersRelaxed)
	r.Use(middleware.ValidateJSON)

	// Initialize repositories
	contentRepo := repository.NewContentRepository(db.DB)
	userContentRepo := repository.NewUserContentRepository(db.DB)
	sourceRouteRepo := repository.NewSourceRouteRepository(db.DB)
	feedbackRepo := repository.NewContentFeedbackRepository(db.DB)

	// Initialize services
	contentService := service.NewContentService(contentRepo, db.DB)
	urlDetector := service.NewURLDetector()
	ingestRSSClient := service.NewIngestRSSClient(ingestRSSServiceURL, internalAPIKey)
	emailIngestClient := service.NewEmailIngestClient(emailIngestServiceURL, internalAPIKey)

	// Initialize handlers
	contentHandler := handlers.NewContentHandler(contentService)
	userContentHandler := handlers.NewUserContentHandler(userContentRepo, contentRepo, sourceRouteRepo, contentService, urlDetector, ingestRSSClient)
	feedbackHandler := handlers.NewFeedbackHandler(service.NewFeedbackService(userContentRepo, contentRepo, feedbackRepo), feedbackRepo)
	bulkHandler := handlers.NewBulkHandler(contentService, userContentRepo, contentRepo)
	detectionHandler := handlers.NewDetectionHandler(urlDetector)
	subscriptionAggregator := handlers.NewSubscriptionAggregatorHandler(ingestRSSClient, emailIngestClient, sourceRouteRepo)

	// Health check endpoints (Kubernetes-compatible)
	// Liveness probe - indicates if the process is running
	r.Get("/health/live", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = fmt.Fprintf(w, `{"status":"ok"}`)
	})

	// Readiness probe - indicates if the service is ready to accept traffic
	// Returns 503 Service Unavailable if dependencies are unreachable
	r.Get("/health/ready", func(w http.ResponseWriter, r *http.Request) {
		// Check database connection with timeout
		ctx := r.Context()
		if err := db.Ping(ctx); err != nil {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusServiceUnavailable)
			_, _ = fmt.Fprintf(w, `{"status":"error","checks":{"database":"error"}}`)
			return
		}

		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = fmt.Fprintf(w, `{"status":"ok","checks":{"database":"ok"}}`)
	})

	// Root endpoint
	r.Get("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = fmt.Fprintf(w, `{"service":"content-service","version":"0.5.0","status":"Phase 2 - Router & Middleware Integration complete"}`)
	})

	// API v1 routes - all under /api/v1/content prefix for consistent service boundary
	r.Route("/api/v1/content", func(r chi.Router) {
		r.Use(sharedmw.RequireHTTPS)

		// URL detection endpoints - user-facing "add link" flow (web/mobile), requires login
		r.Group(func(r chi.Router) {
			r.Use(authMiddleware.RequireAuth)
			r.Post("/detect", detectionHandler.DetectURL)
			r.Post("/discover-feed", detectionHandler.DiscoverFeed)
		})

		// Content management + bulk operation routes - internal service-to-service only
		// (Ingest RSS Service, Email Ingest Service)
		r.Group(func(r chi.Router) {
			r.Use(internalAuthMiddleware.RequireInternalAPIKey)
			r.Post("/", contentHandler.CreateContent)
			r.Get("/{content_id}", contentHandler.GetContent)
			r.Put("/{content_id}", contentHandler.UpdateContent)
			r.Post("/bulk", bulkHandler.BulkCreateContent)
			r.Post("/check-duplicate", bulkHandler.CheckDuplicates)
		})

		// Protected user-content routes (nested under /user/{user_id})
		r.Route("/user/{user_id}", func(r chi.Router) {
			// Apply RequireAuth middleware to all routes in this group
			r.Use(authMiddleware.RequireAuth)

			r.Get("/", userContentHandler.ListUserContents)
			r.Post("/", userContentHandler.AddContentToUser)
			r.Get("/count", userContentHandler.CountUserContents)
			r.Get("/search", userContentHandler.SearchUserContents)
			r.Get("/{content_id}", userContentHandler.GetUserContent)
			r.Get("/{content_id}/epub", userContentHandler.GetUserContentEPUB)
			r.Patch("/{content_id}", userContentHandler.UpdateUserContent)
			r.Delete("/{content_id}", userContentHandler.DeleteUserContent)
			r.Put("/{content_id}/feedback", feedbackHandler.PutFeedback)
			r.Get("/{content_id}/feedback", feedbackHandler.GetFeedback)

			// Subscription aggregation endpoint - returns unified list from all sources
			r.Get("/subscriptions", subscriptionAggregator.ListAllSubscriptions)
			// Unsubscribe from an RSS feed (proxies to Ingest RSS service)
			r.Delete("/subscriptions/rss/{feed_id}", subscriptionAggregator.UnsubscribeRSS)
			// Choose where a source's future items land: Feed or Reads
			r.Put("/subscriptions/{type}/{key}/list", subscriptionAggregator.SetSourceList)
		})

		// Protected bulk user-content route
		r.With(authMiddleware.RequireAuth).Post("/user/bulk", bulkHandler.BulkAddToUsers)
	})

	// Internal API routes - used by internal services (Ingest RSS, etc.)
	// Protected by API key-based service-to-service authentication
	r.Route("/api/v1/internal", func(r chi.Router) {
		r.Use(sharedmw.RequireHTTPS)
		r.Use(internalAuthMiddleware.RequireInternalAPIKey)
		// Internal bulk operations for Ingest RSS Service
		r.Post("/content/user/bulk", bulkHandler.BulkAddToUsersInternal)
	})

	return r
}
