package com.documind.chat;

import com.documind.auth.AuthenticatedUser;
import com.documind.chat.dto.AskQuestionRequest;
import com.documind.chat.dto.AskQuestionResponse;
import com.documind.chat.dto.ChatMessageResponse;
import com.documind.chat.dto.ConversationResponse;
import com.documind.chat.dto.CreateConversationRequest;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.common.web.PageResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for chat conversations and grounded RAG question-answering (docs/api-documentation.md, §6.2).
 *
 * <p>The owner is always resolved from {@link AuthenticatedUser}; no {@code userId} field or parameter is accepted.
 */
@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    /** {@code 201 Created} with {@code Location} and {@link ConversationResponse}. */
    @PostMapping
    public ResponseEntity<ConversationResponse> create(
            @AuthenticationPrincipal AuthenticatedUser me,
            @RequestBody(required = false) @Valid CreateConversationRequest request) {
        ConversationResponse response = conversationService.create(requireUserId(me), request);
        return ResponseEntity.created(URI.create("/api/v1/conversations/" + response.id()))
                .body(response);
    }

    /** {@code 200 OK} with paged {@link ConversationResponse} rows ordered by {@code updatedAt DESC, id ASC}. */
    @GetMapping
    public PageResponse<ConversationResponse> list(
            @AuthenticationPrincipal AuthenticatedUser me,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size) {
        return conversationService.list(requireUserId(me), page, size);
    }

    /** {@code 200 OK} with metadata for one user-owned conversation. */
    @GetMapping("/{id}")
    public ConversationResponse getDetail(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id) {
        return conversationService.getDetail(requireUserId(me), id);
    }

    /** {@code 200 OK} with paged {@link ChatMessageResponse} rows in chronological order. */
    @GetMapping("/{id}/messages")
    public PageResponse<ChatMessageResponse> getMessages(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size) {
        return conversationService.getMessages(requireUserId(me), id, page, size);
    }

    /** {@code 201 Created} with the persisted USER/ASSISTANT message pair and validated citations. */
    @PostMapping("/{id}/messages")
    public ResponseEntity<AskQuestionResponse> askQuestion(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id,
            @Valid @RequestBody AskQuestionRequest request) {
        AskQuestionResponse response = conversationService.askQuestion(
                requireUserId(me), id, request.question());
        return ResponseEntity.status(201).body(response);
    }

    /** {@code 204 No Content} after ownership-scoped deletion (messages cascade in PostgreSQL). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser me,
            @PathVariable UUID id) {
        conversationService.delete(requireUserId(me), id);
        return ResponseEntity.noContent().build();
    }

    private static UUID requireUserId(AuthenticatedUser me) {
        if (me == null) {
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        return me.id();
    }
}
