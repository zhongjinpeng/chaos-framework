package com.chaos.ai.support;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ToolCall;
import com.chaos.ai.testing.StubChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MaskingChatModelTest {

    private final RegexTextMasker masker = RegexTextMasker.withBuiltIns(List.of());

    @Test
    void builtInRulesShouldMaskCommonPersonalData() {
        assertThat(masker.mask("手机 13812345678，身份证 11010519491231002X，卡号 6222021234567890123，邮箱 zhangsan@example.com"))
                .isEqualTo("手机 138****5678，身份证 110105********002X，卡号 6222********0123，邮箱 z***@example.com");
    }

    @Test
    void numbersThatDoNotMatchShouldBeKept() {
        assertThat(masker.mask("订单 2026121000001 金额 12345678")).isEqualTo("订单 2026121000001 金额 12345678");
        assertThat(masker.mask("编号 138123456789")).isEqualTo("编号 138123456789");
    }

    @Test
    void customRulesShouldApplyAfterBuiltIns() {
        RegexTextMasker custom = RegexTextMasker.withBuiltIns(
                List.of(RegexTextMasker.Rule.of("plate", "[京沪粤][A-Z][0-9A-Z]{5}", "***")));
        assertThat(custom.mask("车牌京A12345")).isEqualTo("车牌***");
    }

    @Test
    void userAndToolMessagesShouldBeMaskedButSystemAndAssistantKept() {
        StubChatModel stub = new StubChatModel("m").thenReply("ok");
        MaskingChatModel model = new MaskingChatModel(stub, masker);

        model.chat(ChatRequest.builder()
                .system("客服电话 13800000000")
                .user("我的手机是 13812345678")
                .message(ChatMessage.assistant(null, List.of(new ToolCall("c1", "lookup", "{}"))))
                .message(ChatMessage.toolResult("c1", "{\"mobile\":\"13912345678\"}"))
                .build());

        ChatRequest sent = stub.requests.getFirst();
        assertThat(sent.system()).isEqualTo("客服电话 13800000000");
        assertThat(sent.messages().get(0).content()).isEqualTo("我的手机是 138****5678");
        assertThat(sent.messages().get(1).toolCalls()).hasSize(1);
        assertThat(sent.messages().get(2).content()).isEqualTo("{\"mobile\":\"139****5678\"}");
        assertThat(sent.messages().get(2).toolCallId()).isEqualTo("c1");
    }
}
