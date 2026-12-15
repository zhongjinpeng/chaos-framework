package com.chaos.examples.crm.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ModelInfo;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.ai.tool.AnnotatedTools;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.examples.crm.assistant.tool.CrmAssistantTools;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.examples.crm.ticket.model.dto.CreateTicketDTO;
import com.chaos.examples.crm.ticket.model.vo.AfterSaleTicketVO;
import com.chaos.examples.crm.ticket.service.AfterSaleTicketService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 坐席助手的工具与确认流程：模型用脚本代替，验证工具结果不含手机号、建工单必须经坐席确认。
 *
 * @author Michael
 * @since 4.1.0
 */
class CrmAssistantFlowTest {

    private final CustomerService customerService = mock(CustomerService.class);
    private final PointsService pointsService = mock(PointsService.class);
    private final AfterSaleTicketService ticketService = mock(AfterSaleTicketService.class);
    private final BusinessNumberGenerator numbers = mock(BusinessNumberGenerator.class);
    private final List<ToolCallback> tools = AnnotatedTools.from(
            new CrmAssistantTools(customerService, pointsService, ticketService, numbers));

    @Test
    void toolsShouldDeclareSchemasAndRequireConfirmationForWrites() {
        assertThat(tools).extracting(tool -> tool.spec().name())
                .containsExactlyInAnyOrder("customerProfile", "pointsBalance", "createAfterSaleTicket");
        assertThat(tools).filteredOn(ToolCallback::requiresConfirmation).extracting(tool -> tool.spec().name())
                .containsExactly("createAfterSaleTicket");
    }

    @Test
    void customerProfileShouldNotExposeMobileToModel() {
        when(customerService.getCustomerById(1L)).thenReturn(new CustomerVO(1L, "C001", "张三", "13812345678",
                "GOLD", "ACTIVE", LocalDateTime.now()));

        String result = tool("customerProfile").call("{\"customerId\":1}");

        assertThat(result).contains("张三").contains("GOLD").doesNotContain("138");
    }

    @Test
    void ticketShouldOnlyBeCreatedAfterConfirmation() {
        when(numbers.next(any(), any())).thenReturn("AS202612100001");
        when(ticketService.createTicket(any())).thenReturn(new AfterSaleTicketVO(9L, "AS202612100001", 1L, "张三",
                "ORD-1", BigDecimal.TEN, 0, 100, "OPEN", LocalDateTime.now()));
        ScriptedModel model = new ScriptedModel()
                .then(new ChatResponse("将为客户 1 的订单 ORD-1 创建售后工单，请确认。", "",
                        List.of(new ToolCall("call-1", "createAfterSaleTicket",
                                "{\"customerId\":1,\"orderNo\":\"ORD-1\",\"issueSummary\":\"商品破损\"}")),
                        FinishReason.TOOL_CALLS, TokenUsage.EMPTY, "scripted"))
                .then(new ChatResponse("已创建工单 AS202612100001。", "", List.of(), FinishReason.STOP,
                        TokenUsage.EMPTY, "scripted"));
        ChatAssistant assistant = ChatAssistant.builder(model).name("crm-agent").tools(tools).build();

        AssistantReply paused = assistant.chat("demo1", "客户 1 的订单 ORD-1 商品破损，帮我建个售后单");
        assertThat(paused.pendingToolCalls()).singleElement()
                .satisfies(call -> assertThat(call.name()).isEqualTo("createAfterSaleTicket"));
        verify(ticketService, never()).createTicket(any());

        AssistantReply done = assistant.confirm("demo1", Set.of("call-1"));

        assertThat(done.text()).contains("AS202612100001");
        verify(ticketService).createTicket(new CreateTicketDTO("AS202612100001", 1L, "ORD-1", "商品破损", 0));
        List<ChatMessage> toolResults = model.requests.getLast().messages().stream()
                .filter(message -> message.role() == ChatMessage.Role.TOOL).toList();
        assertThat(toolResults).singleElement()
                .satisfies(message -> assertThat(message.content()).contains("AS202612100001"));
    }

    private ToolCallback tool(String name) {
        return tools.stream().filter(tool -> tool.spec().name().equals(name)).findFirst().orElseThrow();
    }

    private static final class ScriptedModel implements ChatModel {

        private final Deque<ChatResponse> script = new ArrayDeque<>();
        private final List<ChatRequest> requests = new ArrayList<>();

        ScriptedModel then(ChatResponse response) {
            script.add(response);
            return this;
        }

        @Override
        public ModelInfo info() {
            return new ModelInfo("agent", "scripted", "scripted", ModelCapabilities.DEFAULT);
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            requests.add(request);
            return script.removeFirst();
        }

        @Override
        public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
