package com.hmdp.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdp.client.AssistantChatClient;
import com.hmdp.config.AssistantChatTraceFilter;
import com.hmdp.dto.AssistantChatRequest;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.regex.Pattern;

@RestController
@RequiredArgsConstructor
public class AssistantChatController {
    private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private final AssistantChatClient assistant;

    @PostMapping("/assistant/chat")
    public ResponseEntity<Result> chat(@RequestBody AssistantChatRequest request,
                                       @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                       @RequestAttribute(AssistantChatTraceFilter.REQUEST_ID_ATTRIBUTE) String requestId) {
        UserDTO user = UserHolder.getUser();
        if (user == null || user.getId() == null || user.getId() <= 0 || !StringUtils.hasText(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Result.fail("请先登录"));
        }
        if (request.getConversationId() == null || !CONVERSATION_ID.matcher(request.getConversationId()).matches()
                || !StringUtils.hasText(request.getMessage())
                || request.getMessage().trim().length() > 2000
                || (request.getSearchContext() != null && !request.getSearchContext().isNull()
                    && !request.getSearchContext().isObject())) {
            return ResponseEntity.badRequest().body(Result.fail("对话编号、消息或搜索条件格式不正确"));
        }

        try {
            return ResponseEntity.ok(Result.ok(assistant.chat(request, user.getId(), token, requestId)));
        } catch (ResponseStatusException exception) {
            return ResponseEntity.status(exception.getStatus()).body(Result.fail(exception.getReason()));
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result> invalidBody() {
        return ResponseEntity.badRequest().body(Result.fail("对话请求格式不正确"));
    }

    @PostMapping("/assistant/reviews/compare")
    public ResponseEntity<Result> compareReviews(@RequestBody JsonNode request,
                                                 @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                                 @RequestAttribute(AssistantChatTraceFilter.REQUEST_ID_ATTRIBUTE) String requestId) {
        if (UserHolder.getUser() == null || !StringUtils.hasText(token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Result.fail("请先登录"));
        }
        try {
            return ResponseEntity.ok(Result.ok(assistant.compareReviews(request, token, requestId)));
        } catch (ResponseStatusException exception) {
            return ResponseEntity.status(exception.getStatus()).body(Result.fail(exception.getReason()));
        }
    }
}
