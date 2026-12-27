package handlers

import (
	"errors"
	"log/slog"
	"net/http"

	"github.com/andrew-craig/cairn-reader/pkg/api"
	"github.com/andrew-craig/cairn-reader/pkg/auth"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/api/dto"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/api/middleware"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/models"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/repository"
	"github.com/andrew-craig/cairn-reader/services/read/content/internal/service"
	"github.com/google/uuid"
)

// BulkHandler handles bulk operation HTTP requests
type BulkHandler struct {
	contentService  service.ContentService
	userContentRepo repository.UserContentRepository
	contentRepo     repository.ContentRepository
}

// NewBulkHandler creates a new BulkHandler
func NewBulkHandler(contentService service.ContentService, userContentRepo repository.UserContentRepository, contentRepo repository.ContentRepository) *BulkHandler {
	return &BulkHandler{
		contentService:  contentService,
		userContentRepo: userContentRepo,
		contentRepo:     contentRepo,
	}
}

// BulkCreateContent handles POST /api/v1/content/bulk
func (h *BulkHandler) BulkCreateContent(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, maxBulkContentBodySize)

	var req dto.BulkCreateContentRequest
	if err := middleware.DecodeJSONBody(r, &req); err != nil {
		var maxBytesErr *http.MaxBytesError
		if errors.As(err, &maxBytesErr) {
			api.WriteError(w, http.StatusRequestEntityTooLarge, api.ErrCodeBadRequest, "Request body too large", nil, "v1")
			return
		}
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeBadRequest, "Invalid request body", nil, "v1")
		return
	}

	// Validate request
	if err := req.Validate(); err != nil {
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeValidation, err.Error(), nil, "v1")
		return
	}

	// Convert DTOs to service types
	serviceItems := make([]service.BulkContentItem, len(req.Contents))
	for i, item := range req.Contents {
		// Default source type to RSS if not specified
		if item.SourceType == "" {
			item.SourceType = models.SourceTypeRSS
		}

		serviceItems[i] = service.BulkContentItem{
			URL:            item.URL,
			HTML:           item.HTML,
			SourceType:     item.SourceType,
			SourceFeedID:   item.SourceFeedID,
			SourceSenderID: item.SourceSenderID,
			PublishedAt:    item.PublishedAt,
			Title:          item.Title,
			Author:         item.Author,
		}
	}

	// Process bulk creation
	contents, errors, err := h.contentService.BulkCreateFromHTML(r.Context(), serviceItems)
	if err != nil {
		api.WriteError(w, http.StatusInternalServerError, api.ErrCodeInternal, "Failed to bulk create contents: "+err.Error(), nil, "v1")
		return
	}

	// Build response
	response := &dto.BulkCreateContentResponse{
		Created:  make([]*dto.ContentResponse, 0),
		Existing: make([]*dto.ContentResponse, 0),
		Failed:   make([]dto.BulkFailedItem, 0),
	}

	// Separate created vs existing based on whether they were just created or already existed
	for _, content := range contents {
		contentResp := contentToResponse(content)
		// For simplicity, we'll put all in created. In a more sophisticated implementation,
		// we could track which ones were already existing
		response.Created = append(response.Created, contentResp)
	}

	// Add failed items
	for _, bulkErr := range errors {
		response.Failed = append(response.Failed, dto.BulkFailedItem{
			Index:   bulkErr.Index,
			URL:     bulkErr.URL,
			Error:   "processing_error",
			Message: bulkErr.Message,
		})
	}

	api.WriteSuccess(w, http.StatusOK, response, "v1")
}

// CheckDuplicates handles POST /api/v1/content/check-duplicate
func (h *BulkHandler) CheckDuplicates(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, maxSmallBatchBodySize)

	var req dto.CheckDuplicatesRequest
	if err := middleware.DecodeJSONBody(r, &req); err != nil {
		var maxBytesErr *http.MaxBytesError
		if errors.As(err, &maxBytesErr) {
			api.WriteError(w, http.StatusRequestEntityTooLarge, api.ErrCodeBadRequest, "Request body too large", nil, "v1")
			return
		}
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeBadRequest, "Invalid request body", nil, "v1")
		return
	}

	// Validate request
	if err := req.Validate(); err != nil {
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeValidation, err.Error(), nil, "v1")
		return
	}

	// Convert DTOs to service types
	serviceItems := make([]service.DuplicateCheckItem, len(req.Items))
	for i, item := range req.Items {
		serviceItems[i] = service.DuplicateCheckItem{
			ContentHash:  item.ContentHash,
			SourceFeedID: item.SourceFeedID,
		}
	}

	// Check duplicates
	existingContents, err := h.contentService.CheckDuplicates(r.Context(), serviceItems)
	if err != nil {
		api.WriteError(w, http.StatusInternalServerError, api.ErrCodeInternal, "Failed to check duplicates: "+err.Error(), nil, "v1")
		return
	}

	// Build response
	response := &dto.CheckDuplicatesResponse{
		Results: make([]dto.DuplicateCheckResult, 0),
	}

	for _, item := range req.Items {
		result := dto.DuplicateCheckResult{
			ContentHash: item.ContentHash,
			Exists:      false,
		}

		if content, found := existingContents[item.ContentHash]; found {
			result.Exists = true
			result.ContentID = &content.ID
			result.Content = contentToResponse(content)
		}

		response.Results = append(response.Results, result)
	}

	api.WriteSuccess(w, http.StatusOK, response, "v1")
}

// BulkAddToUsers handles POST /api/v1/content/user/bulk (protected)
// Requires authentication - user can only add content to their own account
func (h *BulkHandler) BulkAddToUsers(w http.ResponseWriter, r *http.Request) {
	// Extract authenticated user ID from context
	authenticatedUserID, err := auth.GetUserIDOrError(r.Context())
	if err != nil {
		slog.Error("user ID not found in context", slog.Any("error", err))
		api.WriteError(w, http.StatusInternalServerError, api.ErrCodeInternal, "Authentication context error", nil, "v1")
		return
	}

	r.Body = http.MaxBytesReader(w, r.Body, maxSmallBatchBodySize)

	var req dto.BulkAddToUsersRequest
	if err := middleware.DecodeJSONBody(r, &req); err != nil {
		var maxBytesErr *http.MaxBytesError
		if errors.As(err, &maxBytesErr) {
			api.WriteError(w, http.StatusRequestEntityTooLarge, api.ErrCodeBadRequest, "Request body too large", nil, "v1")
			return
		}
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeBadRequest, "Invalid request body", nil, "v1")
		return
	}

	// Validate request
	if err := req.Validate(); err != nil {
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeValidation, err.Error(), nil, "v1")
		return
	}

	// Verify user can only add content to their own account
	for _, item := range req.Items {
		if item.UserID != authenticatedUserID {
			api.WriteError(w, http.StatusForbidden, api.ErrCodeForbidden, "User can only add content to their own account", nil, "v1")
			return
		}
	}

	h.bulkAddToUsersInternal(w, r, &req)
}

// BulkAddToUsersInternal handles POST /api/v1/internal/content/user/bulk
// For internal services only - requires the internal API key, not a user JWT
// This endpoint is used by Ingest RSS Service and other internal services
func (h *BulkHandler) BulkAddToUsersInternal(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, maxSmallBatchBodySize)

	var req dto.BulkAddToUsersRequest
	if err := middleware.DecodeJSONBody(r, &req); err != nil {
		var maxBytesErr *http.MaxBytesError
		if errors.As(err, &maxBytesErr) {
			api.WriteError(w, http.StatusRequestEntityTooLarge, api.ErrCodeBadRequest, "Request body too large", nil, "v1")
			return
		}
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeBadRequest, "Invalid request body", nil, "v1")
		return
	}

	// Validate request
	if err := req.Validate(); err != nil {
		api.WriteError(w, http.StatusBadRequest, api.ErrCodeValidation, err.Error(), nil, "v1")
		return
	}

	h.bulkAddToUsersInternal(w, r, &req)
}

// bulkAddToUsersInternal is the shared implementation for both protected and internal endpoints
func (h *BulkHandler) bulkAddToUsersInternal(w http.ResponseWriter, r *http.Request, req *dto.BulkAddToUsersRequest) {
	// Prepare user-content records
	userContents := make([]*models.UserContent, len(req.Items))
	for i, item := range req.Items {
		// Default status to unread if not provided
		status := item.Status
		if status == "" {
			status = models.StatusUnread
		}

		userContents[i] = &models.UserContent{
			ID:             uuid.New(),
			UserID:         item.UserID,
			ContentID:      item.ContentID,
			Status:         status,
			ScrollPosition: 0,
			IsFavorite:     false,
		}
	}

	// Bulk create user-content relationships
	err := h.userContentRepo.BulkCreate(r.Context(), userContents)
	if err != nil {
		api.WriteError(w, http.StatusInternalServerError, api.ErrCodeInternal, "Failed to bulk add contents to users: "+err.Error(), nil, "v1")
		return
	}

	// Build response
	response := &dto.BulkAddToUsersResponse{
		Succeeded: make([]uuid.UUID, 0),
		Failed:    make([]dto.BulkFailedItem, 0),
	}

	// All succeeded (conflicts are ignored)
	for _, uc := range userContents {
		response.Succeeded = append(response.Succeeded, uc.ID)
	}

	api.WriteSuccess(w, http.StatusOK, response, "v1")
}
