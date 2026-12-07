package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

@Data
public class AssistantChatRequest {
    @JsonProperty("conversation_id")
    private String conversationId;
    private String message;
    @JsonProperty("search_context")
    private JsonNode searchContext;
}
