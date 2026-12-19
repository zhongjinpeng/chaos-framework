package com.chaos.ai.support;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ContentPart;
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

    @Test
    void multimodalMessagesShouldMaskTextOnlyAndPreserveImages() {
        StubChatModel stub = new StubChatModel("m").thenReply("ok");
        MaskingChatModel model = new MaskingChatModel(stub, masker);
        // 包含会被手机号正则命中的 11 位数字（+ 作为非数字边界），验证不会被脱敏破坏
        ContentPart.ImageDataPart image = ContentPart.imageData("image/png", "13812345678+ABCD");
        ContentPart.ImageUrlPart url = ContentPart.imageUrl("https://cdn.example.com/13812345678.png?sig=13912345678");

        model.chat(ChatRequest.builder()
                .user("联系 13812345678", List.of(image, url))
                .build());

        ChatMessage sent = stub.requests.getFirst().messages().getFirst();
        assertThat(sent.content()).isEqualTo("联系 138****5678");
        assertThat(sent.parts()).containsExactly(ContentPart.text("联系 138****5678"), image, url);

        // 自定义规则把文本完全清空时保留图片
        MaskingChatModel wipeText = new MaskingChatModel(stub.thenReply("ok"), text -> "   ");
        wipeText.chat(ChatRequest.builder().user("secret", List.of(image)).build());
        assertThat(stub.requests.get(1).messages().getFirst().parts()).containsExactly(image);
    }
}
