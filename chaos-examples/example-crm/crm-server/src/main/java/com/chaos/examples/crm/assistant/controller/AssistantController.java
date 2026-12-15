package com.chaos.examples.crm.assistant.controller;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.ai.assistant.ChatAssistants;
import com.chaos.ai.assistant.PendingToolCall;
import com.chaos.examples.crm.assistant.model.dto.AssistantConfirmDTO;
import com.chaos.examples.crm.assistant.model.dto.AssistantMessageDTO;
import com.chaos.web.ai.AssistantSse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 坐席助手接口。会话按当前登录用户隔离，会话 ID 由前端生成（例如 UUID 去掉横线）。
 *
 * <pre>
 * curl -N -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
 *      -d '{"message":"客户 1 现在多少积分？"}' \
 *      http://localhost:8083/api/crm/assistant/conversations/demo1/messages
 * </pre>
 *
 * @author Michael
 * @since 4.1.0
 */
@Validated
@RestController
@RequestMapping("/api/crm/assistant/conversations/{conversationId}")
public class AssistantController {

    static final String ASSISTANT = "crm-agent";
    private static final String CONVERSATION_ID = "[A-Za-z0-9_-]{1,64}";

    private final ChatAssistants assistants;

    public AssistantController(ChatAssistants assistants) {
        this.assistants = assistants;
    }

    /**
     * 发送消息，以 SSE 返回回复（事件 text / tool / done / error）。
     */
    @PostMapping(path = "/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter send(@PathVariable @Pattern(regexp = CONVERSATION_ID) String conversationId,
                           @Valid @RequestBody AssistantMessageDTO dto) {
        return AssistantSse.stream(assistant(), conversationId, dto.message());
    }

    /**
     * 确认或拒绝待确认的操作（例如建售后工单），以 SSE 返回后续回复。
     */
    @PostMapping(path = "/confirmations", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter confirm(@PathVariable @Pattern(regexp = CONVERSATION_ID) String conversationId,
                              @Valid @RequestBody AssistantConfirmDTO dto) {
        return AssistantSse.confirm(assistant(), conversationId, dto.approvedToolCallIds());
    }

    /**
     * 当前用户在该会话中的消息（只返回用户与助手的文本，不含工具调用细节）。
     */
    @GetMapping("/messages")
    public List<MessageView> history(@PathVariable @Pattern(regexp = CONVERSATION_ID) String conversationId) {
        return assistant().history(conversationId).stream()
                .filter(message -> (message.role() == ChatMessage.Role.USER
                        || message.role() == ChatMessage.Role.ASSISTANT)
                        && message.content() != null && !message.content().isBlank())
                .map(message -> new MessageView(message.role().name(), message.content()))
                .toList();
    }

    /**
     * 等待确认的操作，页面刷新后用于恢复确认框。
     */
    @GetMapping("/pending")
    public List<PendingToolCall> pending(@PathVariable @Pattern(regexp = CONVERSATION_ID) String conversationId) {
        return assistant().pending(conversationId);
    }

    /**
     * 删除会话。
     */
    @DeleteMapping
    public void clear(@PathVariable @Pattern(regexp = CONVERSATION_ID) String conversationId) {
        assistant().clear(conversationId);
    }

    private ChatAssistant assistant() {
        return assistants.get(ASSISTANT);
    }

    /**
     * 会话中的一条消息。
     *
     * @param role USER 或 ASSISTANT
     * @param content 文本
     */
    public record MessageView(String role, String content) {
    }
}
