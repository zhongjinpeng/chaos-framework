package com.chaos.ai.support;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ContentPart;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ToolSpec;
import com.chaos.ai.testing.RecordingListener;
import com.chaos.ai.testing.StubChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FallbackChatModelTest {

    private static final AiException RATE_LIMITED = new AiException(AiErrorCode.AI_RATE_LIMITED, "p", "busy");
    private static final AiException AUTH_FAILED = new AiException(AiErrorCode.AI_PROVIDER_ERROR, "p", "bad key");
    private static final ToolSpec TOOL = new ToolSpec("lookup", "查询", "{\"type\":\"object\"}");

    @Test
    void chatShouldFallBackOnRetryableErrors() {
        StubChatModel primary = new StubChatModel("primary").thenFail(RATE_LIMITED, null);
        StubChatModel backup = new StubChatModel("backup").thenReply("来自备用");
        FallbackChatModel model = new FallbackChatModel(List.of(primary, backup));

        assertThat(model.chat(ChatRequest.of("hi")).text()).isEqualTo("来自备用");
        assertThat(model.info().name()).isEqualTo("primary");
    }

    @Test
    void chatShouldNotFallBackOnNonRetryableErrors() {
        StubChatModel primary = new StubChatModel("primary").thenFail(AUTH_FAILED, null);
        StubChatModel backup = new StubChatModel("backup").thenReply("不该到这里");

        assertThatThrownBy(() -> new FallbackChatModel(List.of(primary, backup)).chat(ChatRequest.of("hi")))
                .isSameAs(AUTH_FAILED);
        assertThat(backup.requests).isEmpty();
    }

    @Test
    void chatShouldThrowLastErrorWhenAllCandidatesFail() {
        AiException timeout = new AiException(AiErrorCode.AI_TIMEOUT, "p", "slow");
        StubChatModel primary = new StubChatModel("primary").thenFail(RATE_LIMITED, null);
        StubChatModel backup = new StubChatModel("backup").thenFail(timeout, null);

        assertThatThrownBy(() -> new FallbackChatModel(List.of(primary, backup)).chat(ChatRequest.of("hi")))
                .isSameAs(timeout);
    }

    @Test
    void candidatesWithoutRequiredCapabilitiesShouldBeSkipped() {
        StubChatModel noTools = new StubChatModel("no-tools", new ModelCapabilities(false, true, false, 0));
        StubChatModel withTools = new StubChatModel("with-tools").thenReply("ok");
        ChatRequest request = ChatRequest.builder().user("hi").tool(TOOL).build();

        assertThat(new FallbackChatModel(List.of(noTools, withTools)).chat(request).text()).isEqualTo("ok");
        assertThat(noTools.requests).isEmpty();

        assertThatThrownBy(() -> new FallbackChatModel(List.of(noTools)).chat(request))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CAPABILITY_UNSUPPORTED));

        StubChatModel textOnly = new StubChatModel("text-only", new ModelCapabilities(true, true, false, 0));
        StubChatModel vision = new StubChatModel("vision", new ModelCapabilities(true, true, true, 0)).thenReply("看到图了");
        ChatRequest visionRequest = ChatRequest.builder()
                .user(List.of(ContentPart.imageData("image/png", "AQID"))).build();
        assertThat(new FallbackChatModel(List.of(textOnly, vision)).chat(visionRequest).text()).isEqualTo("看到图了");
        assertThat(textOnly.requests).isEmpty();
    }

    @Test
    void streamShouldFallBackWhenNothingWasEmitted() {
        StubChatModel primary = new StubChatModel("primary").thenFail(RATE_LIMITED, null);
        StubChatModel backup = new StubChatModel("backup").thenReply("好");
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = new FallbackChatModel(List.of(primary, backup)).stream(ChatRequest.of("hi"), listener);

        assertThat(handle.completion().join().text()).isEqualTo("好");
        assertThat(listener.text).containsExactly("好");
        assertThat(listener.errors).isEmpty();
        assertThat(listener.terminalCalls).hasValue(1);
    }

    @Test
    void streamShouldNotFallBackAfterOutputStarted() {
        StubChatModel primary = new StubChatModel("primary").thenFail(RATE_LIMITED, "半");
        StubChatModel backup = new StubChatModel("backup").thenReply("不该到这里");
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = new FallbackChatModel(List.of(primary, backup)).stream(ChatRequest.of("hi"), listener);

        assertThat(handle.completion()).isCompletedExceptionally();
        assertThat(listener.text).containsExactly("半");
        assertThat(listener.errors).containsExactly(RATE_LIMITED);
        assertThat(backup.requests).isEmpty();
    }

    @Test
    void cancelShouldCancelCurrentAttempt() {
        StubChatModel primary = new StubChatModel("primary").thenHang();
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = new FallbackChatModel(List.of(primary)).stream(ChatRequest.of("hi"), listener);
        handle.cancel();

        assertThat(primary.cancelled).isTrue();
        assertThat(handle.completion()).isCancelled();
        assertThat(listener.terminalCalls).hasValue(0);
    }

    @Test
    void cancellingCompletionShouldCancelTheStream() {
        StubChatModel primary = new StubChatModel("primary").thenHang();

        ChatStreamHandle handle = new FallbackChatModel(List.of(primary))
                .stream(ChatRequest.of("hi"), new RecordingListener());
        handle.completion().cancel(false);

        assertThat(primary.cancelled).isTrue();
    }

    @Test
    void responsesShouldPassThroughUnchanged() {
        StubChatModel primary = new StubChatModel("primary").thenReply("x");
        ChatResponse response = new FallbackChatModel(List.of(primary)).chat(ChatRequest.of("hi"));
        assertThat(response.usage().totalTokens()).isEqualTo(15);
    }
}
