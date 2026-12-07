package com.hmdp.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdp.dto.AssistantChatRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class AssistantChatClient {
    public static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final String INTERNAL_TOKEN_HEADER = "X-Assistant-Internal-Token";

    private final RestTemplate http;
    private final String baseUrl;
    private final String internalToken;

    public AssistantChatClient(RestTemplateBuilder builder,
                               @Value("${HMDP_ASSISTANT_URL:http://127.0.0.1:8091}") String baseUrl,
                               @Value("${HMDP_ASSISTANT_INTERNAL_TOKEN:}") String internalToken) {
        this.http = builder.setConnectTimeout(Duration.ofSeconds(3))
                .setReadTimeout(Duration.ofSeconds(90)).build();
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.internalToken = internalToken.trim();
    }

    public JsonNode chat(AssistantChatRequest request, long userId, String loginToken, String requestId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user_id", userId);
        body.put("conversation_id", request.getConversationId());
        body.put("message", request.getMessage().trim());
        if (request.getSearchContext() != null && !request.getSearchContext().isNull()) {
            body.put("search_context", request.getSearchContext());
        }
        JsonNode output = post("/internal/assistant/chat", body, loginToken, requestId);
        if (!request.getConversationId().equals(output.path("conversation_id").asText())
                || !output.path("result").path("status").isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "助手服务响应格式不正确");
        }
        return output;
    }

    public JsonNode compareReviews(JsonNode request, String loginToken, String requestId) {
        JsonNode output = post("/internal/assistant/reviews/compare", request, loginToken, requestId);
        if (!output.path("reviews").isArray()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "评价核验响应格式不正确");
        }
        return output;
    }

    private JsonNode post(String path, Object body, String loginToken, String requestId) {
        if (!StringUtils.hasText(internalToken)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "助手服务尚未配置");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, loginToken);
        headers.set(INTERNAL_TOKEN_HEADER, internalToken);
        headers.set(REQUEST_ID_HEADER, requestId);

        ResponseEntity<JsonNode> response;
        try {
            response = http.postForEntity(URI.create(baseUrl + path), new HttpEntity<>(body, headers), JsonNode.class);
        } catch (ResourceAccessException exception) {
            if (exception.getMostSpecificCause() instanceof SocketTimeoutException) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "助手请求超时，请稍后重试");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法连接助手服务");
        } catch (HttpStatusCodeException exception) {
            if (exception.getRawStatusCode() == 400 || exception.getRawStatusCode() == 422) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "对话参数格式不正确");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "助手服务请求失败");
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "助手服务响应无法解析");
        }

        JsonNode output = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || output == null
                || !requestId.equals(response.getHeaders().getFirst(REQUEST_ID_HEADER))
                || !requestId.equals(output.path("request_id").asText())) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "助手服务响应格式不正确");
        }
        return output;
    }
}
