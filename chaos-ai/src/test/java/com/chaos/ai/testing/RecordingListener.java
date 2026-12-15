package com.chaos.ai.testing;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamListener;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 记录流式回调的监听器。
 */
public final class RecordingListener implements ChatStreamListener {

    public final List<String> text = new CopyOnWriteArrayList<>();
    public final List<String> reasoning = new CopyOnWriteArrayList<>();
    public final List<ChatResponse> completed = new CopyOnWriteArrayList<>();
    public final List<AiException> errors = new CopyOnWriteArrayList<>();
    public final AtomicInteger terminalCalls = new AtomicInteger();

    @Override
    public void onText(String delta) {
        text.add(delta);
    }

    @Override
    public void onReasoning(String delta) {
        reasoning.add(delta);
    }

    @Override
    public void onComplete(ChatResponse response) {
        completed.add(response);
        terminalCalls.incrementAndGet();
    }

    @Override
    public void onError(AiException error) {
        errors.add(error);
        terminalCalls.incrementAndGet();
    }
}
