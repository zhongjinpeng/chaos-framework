package com.chaos.web.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.push.InMemoryPushTicketStore;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushTicketStore;
import com.chaos.web.exception.GlobalExceptionHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.chaos.core.metrics.ChaosMeterNames;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * SSE 推送测试：连接隔离、一次性票据兑换、401 拒绝、断线重连补发、全局上限与主动断开。
 *
 * @author Michael
 * @since 1.0.0
 */
class SsePushTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final LocalPushRelay pushRelay = new LocalPushRelay();

    private final PushTicketStore ticketStore = new InMemoryPushTicketStore();

    private final SseConnectionRegistry registry =
            new SseConnectionRegistry(pushRelay, Duration.ofMinutes(1), Duration.ofMinutes(1), 2, 4);

    private final PushService pushService = new PushService(pushRelay, objectMapper);

    private final PushReplayHandler replayHandler = (tenantId, userId, lastEventId) ->
            "evt-1".equals(lastEventId)
                    ? List.of(new PushMessage("evt-2", tenantId, userId, "replayed", "{\"seq\":2}"))
                    : List.of();

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new PushController(registry, ticketStore, Duration.ofSeconds(30), replayHandler))
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new PushTicketAuthenticationFilter(ticketStore))
            .build();

    @AfterEach
    void tearDown() {
        registry.close();
        RequestContext.clear();
    }

    @Test
    void shouldDeliverOnlyToTargetUserInSameTenantAndSupportExplicitTenantOverloads() throws Exception {
        MvcResult alice = connect("tenant-a", "alice");
        MvcResult bob = connect("tenant-a", "bob");
        MvcResult otherTenant = connect("tenant-b", "alice");

        RequestContext.setTenantId("tenant-a");
        pushService.pushToUser("alice", "order-paid", Map.of("orderNo", "A1"));
        pushService.pushToTenant("notice", Map.of("text", "维护通知"));
        RequestContext.clear();

        // 后台任务无 RequestContext 时通过显式 tenantId 重载及事件 ID 推送
        pushService.pushToUserWithId("msg-99", "tenant-b", "alice", "bg-job", Map.of("ok", true));
        pushService.pushToTenant("tenant-b", "tenant-broadcast", Map.of("scope", "b"));
        registry.close();

        String aliceStream = body(alice);
        assertThat(aliceStream).contains("event:order-paid").contains("{\"orderNo\":\"A1\"}")
                .contains("event:notice");
        assertThat(body(bob)).doesNotContain("order-paid").contains("event:notice");
        String tenantBStream = body(otherTenant);
        assertThat(tenantBStream).doesNotContain("order-paid")
                .contains("id:msg-99")
                .contains("event:bg-job")
                .contains("event:tenant-broadcast");
    }

    /** 没有内容写出时响应头不会发送，浏览器要等到第一条消息或心跳才收到 open 事件。 */
    @Test
    void shouldRespondImmediatelyAfterConnecting() throws Exception {
        assertThat(connect("tenant-a", "alice").getResponse().getContentAsString()).startsWith(":connected");
    }

    @Test
    void shouldIssueOneTimeTicketConnectAndRejectUnauthenticatedOrReplayedTicketsWith401() throws Exception {
        mockMvc.perform(post("/api/push/tickets"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));

        mockMvc.perform(get("/api/push/connect"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));

        RequestContext.setTenantId("tenant-a");
        RequestContext.setUserId("carol");
        String ticketBody;
        try {
            ticketBody = mockMvc.perform(post("/api/push/tickets"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
        } finally {
            RequestContext.clear();
        }
        JsonNode json = objectMapper.readTree(ticketBody);
        String ticket = json.get("ticket").asString();
        assertThat(ticket).isNotBlank();
        assertThat(json.get("expiresAt").asString()).isNotBlank();

        // 首次携带一次性 ticket 与 Last-Event-ID 建连成功并触发断线补发
        MvcResult connected = mockMvc.perform(get("/api/push/connect")
                        .param("ticket", ticket)
                        .header("Last-Event-ID", "evt-1"))
                .andExpect(request().asyncStarted())
                .andReturn();

        pushService.pushToUser("tenant-a", "carol", "live", Map.of("v", 3));
        registry.close();

        String stream = body(connected);
        assertThat(stream)
                .contains("id:evt-2")
                .contains("event:replayed")
                .contains("event:live");

        // 同一张票据已被原子作废，重放返回 401
        mockMvc.perform(get("/api/push/connect").param("ticket", ticket))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldCloseOldestPerUserEnforceGlobalMaxAndSupportDisconnectUserAndTenant() throws Exception {
        connect("tenant-a", "alice");
        connect("tenant-a", "alice");
        connect("tenant-a", "alice");
        assertThat(registry.connectionCount()).isEqualTo(2);

        connect("tenant-a", "bob");
        connect("tenant-b", "dave");
        assertThat(registry.connectionCount()).isEqualTo(4);

        // 全局达到上限 4 时，新用户建连返回 429
        assertThatThrownBy(() -> registry.connect("tenant-c", "eve"))
                .isInstanceOf(ChaosException.class);

        assertThat(registry.disconnectUser("tenant-a", "bob")).isEqualTo(1);
        assertThat(registry.connectionCount()).isEqualTo(3);

        assertThat(registry.disconnectTenant("tenant-a")).isEqualTo(2);
        assertThat(registry.connectionCount()).isEqualTo(1);
    }

    @Test
    void shouldReleaseConnectionSlotWhenReplayHandlerThrows() throws Exception {
        PushReplayHandler failing = (tenantId, userId, lastEventId) -> {
            throw new IllegalStateException("replay store down");
        };
        MockMvc failingMvc = MockMvcBuilders
                .standaloneSetup(new PushController(registry, ticketStore, Duration.ofSeconds(30), failing))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        RequestContext.setTenantId("tenant-a");
        RequestContext.setUserId("alice");
        try {
            for (int i = 0; i < 6; i++) {
                failingMvc.perform(get("/api/push/connect").header("Last-Event-ID", "evt-1"))
                        .andExpect(status().is5xxServerError());
            }
        } finally {
            RequestContext.clear();
        }
        // 全局上限为 4：若补发失败泄漏槽位，第 5 次起会变成 429 且计数不归零
        assertThat(registry.connectionCount()).isZero();
    }

    @Test
    void shouldDeliverMessagesToEachConnectionInPublishOrder() throws Exception {
        MvcResult alice = connect("tenant-a", "alice");
        int total = 200;
        for (int i = 0; i < total; i++) {
            pushService.pushToUserWithId("m-" + i, "tenant-a", "alice", "seq", Map.of("i", i));
        }
        registry.close();

        String stream = body(alice);
        int previous = -1;
        for (int i = 0; i < total; i++) {
            int index = stream.indexOf("id:m-" + i + "\n");
            assertThat(index).as("message m-%d present", i).isGreaterThan(previous);
            previous = index;
        }
    }

    @Test
    void shouldBoundPerConnectionQueueAndCountDroppedMessages() throws Exception {
        AtomicInteger dropped = new AtomicInteger();
        SseConnectionRegistry metered = new SseConnectionRegistry(pushRelay, Duration.ofMinutes(1),
                Duration.ofMinutes(1), 2, 4, (name, tags) -> {
                    if (ChaosMeterNames.PUSH_DROPPED.equals(name)) {
                        dropped.incrementAndGet();
                    }
                });
        try {
            SseEmitter emitter = metered.connect("tenant-a", "slow");
            Field writeLockField = ResponseBodyEmitter.class.getDeclaredField("writeLock");
            writeLockField.setAccessible(true);
            Lock writeLock = (Lock) writeLockField.get(emitter);
            int total = SseConnectionRegistry.PER_CONNECTION_QUEUE_CAPACITY + 50;
            // 模拟慢客户端：投递线程卡在写出，后续消息只能在单连接有界队列中排队
            writeLock.lock();
            try {
                for (int i = 0; i < total; i++) {
                    metered.deliver(new PushMessage("s-" + i, "tenant-a", "slow", "seq", "{}"));
                }
            } finally {
                writeLock.unlock();
            }
            assertThat(dropped.get()).isBetween(total - SseConnectionRegistry.PER_CONNECTION_QUEUE_CAPACITY - 1,
                    total - SseConnectionRegistry.PER_CONNECTION_QUEUE_CAPACITY);
        } finally {
            metered.close();
        }
    }

    private MvcResult connect(String tenantId, String userId) throws Exception {
        RequestContext.setTenantId(tenantId);
        RequestContext.setUserId(userId);
        try {
            return mockMvc.perform(get("/api/push/connect")).andExpect(request().asyncStarted()).andReturn();
        } finally {
            RequestContext.clear();
        }
    }

    private String body(MvcResult result) throws Exception {
        return mockMvc.perform(asyncDispatch(result)).andReturn().getResponse().getContentAsString();
    }
}
