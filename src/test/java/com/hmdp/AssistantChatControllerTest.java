package com.hmdp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdp.client.AssistantChatClient;
import com.hmdp.config.AssistantChatTraceFilter;
import com.hmdp.controller.AssistantChatController;
import com.hmdp.interceptor.LoginInterceptor;
import com.hmdp.interceptor.RefreshTokenInterceptor;
import com.hmdp.utils.RedisConstants;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
class AssistantChatControllerTest {
    private static final String PATH = "/assistant/chat";
    private static final String VALID_REQUEST = "{\"conversation_id\":\"dinner-001\",\"message\":\"第二家有券吗\"}";
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer upstream;
    private MockMvc mvc;
    private volatile JsonNode forwarded;
    private volatile String upstreamRequestId;
    private volatile String upstreamLoginToken;
    private volatile String upstreamInternalToken;
    private volatile int upstreamStatus = 200;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/internal/assistant/chat", this::answer);
        upstream.createContext("/internal/assistant/reviews/compare", this::answer);
        upstream.start();
        String baseUrl = "http://127.0.0.1:" + upstream.getAddress().getPort();
        AssistantChatClient client = new AssistantChatClient(new RestTemplateBuilder(), baseUrl, "server-fixture");

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> sessions = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(sessions);
        when(sessions.entries(RedisConstants.LOGIN_USER_KEY + "login-fixture"))
                .thenReturn(Collections.singletonMap("id", "101"));
        when(sessions.entries(RedisConstants.LOGIN_USER_KEY + "expired-fixture"))
                .thenReturn(Collections.emptyMap());
        mvc = MockMvcBuilders.standaloneSetup(new AssistantChatController(client))
                .addInterceptors(new RefreshTokenInterceptor(redis), new LoginInterceptor())
                .addFilters(new AssistantChatTraceFilter()).build();
    }

    @AfterEach
    void tearDown() {
        upstream.stop(0);
    }

    @Test
    void blocksMissingAndExpiredSessionsBeforeCallingPython() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_REQUEST))
                .andExpect(status().isUnauthorized()).andExpect(header().exists("X-Request-ID"));
        mvc.perform(post(PATH).header("authorization", "expired-fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_REQUEST))
                .andExpect(status().isUnauthorized());
        assertEquals(0, requests.get());
    }

    @Test
    void sendsOnlyServerIdentityAndCorrelatesTheRequest(CapturedOutput logs) throws Exception {
        String body = VALID_REQUEST.substring(0, VALID_REQUEST.length() - 1)
                + ",\"user_id\":999,\"search_context\":{\"typeId\":1,\"x\":120,\"y\":30}}";
        String requestId = mvc.perform(post(PATH).header("authorization", "login-fixture")
                        .header("X-Request-ID", "client-supplied").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.result.status").value("ok"))
                .andExpect(jsonPath("$.data.conversation_id").value("dinner-001"))
                .andReturn().getResponse().getHeader("X-Request-ID");

        assertEquals(1, requests.get());
        assertEquals(101, forwarded.get("user_id").asInt());
        assertEquals(1, forwarded.at("/search_context/typeId").asInt());
        assertEquals("login-fixture", upstreamLoginToken);
        assertEquals("server-fixture", upstreamInternalToken);
        assertNotEquals("client-supplied", requestId);
        assertEquals(requestId, upstreamRequestId);
        assertTrue(logs.getAll().contains("request_id=" + requestId + " status=200"));
    }

    @Test
    void translatesPythonValidationAndServiceFailures() throws Exception {
        upstreamStatus = 422;
        mvc.perform(post(PATH).header("authorization", "login-fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_REQUEST))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        upstreamStatus = 500;
        mvc.perform(post(PATH).header("authorization", "login-fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_REQUEST))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.success").value(false));
        assertEquals(2, requests.get());
    }

    @Test
    void reviewComparisonRequiresLoginAndKeepsRequestId() throws Exception {
        String path = "/assistant/reviews/compare";
        String request = "{\"shop_ids\":[205,308],\"dimension\":\"quiet\"}";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());
        String requestId = mvc.perform(post(path).header("authorization", "login-fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviews").isArray())
                .andReturn().getResponse().getHeader("X-Request-ID");

        assertEquals(1, requests.get());
        assertEquals(205, forwarded.at("/shop_ids/0").asInt());
        assertEquals(requestId, upstreamRequestId);
        assertEquals("server-fixture", upstreamInternalToken);
    }

    private void answer(HttpExchange exchange) throws IOException {
        try {
            forwarded = json.readTree(exchange.getRequestBody());
            upstreamRequestId = exchange.getRequestHeaders().getFirst("X-Request-ID");
            upstreamLoginToken = exchange.getRequestHeaders().getFirst("authorization");
            upstreamInternalToken = exchange.getRequestHeaders().getFirst("X-Assistant-Internal-Token");
            requests.incrementAndGet();
            ObjectNode payload = json.createObjectNode().put("request_id", upstreamRequestId);
            if (exchange.getRequestURI().getPath().endsWith("/compare")) {
                payload.putArray("reviews");
            } else {
                payload.put("conversation_id", forwarded.get("conversation_id").asText());
                payload.putObject("result").put("status", "ok");
            }
            byte[] body = json.writeValueAsBytes(payload);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("X-Request-ID", upstreamRequestId);
            exchange.sendResponseHeaders(upstreamStatus, body.length);
            exchange.getResponseBody().write(body);
        } finally {
            exchange.close();
        }
    }
}
