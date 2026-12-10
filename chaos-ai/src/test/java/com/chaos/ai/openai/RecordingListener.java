package com.chaos.ai.openai;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamListener;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 记录流式回调的监听器。
 */
final class RecordingListener implements ChatStreamListener {

    final List<String> text = new CopyOnWriteArrayList<>();
    final List<String> reasoning = new CopyOnWriteArrayList<>();
    final List<ChatResponse> completed = new CopyOnWriteArrayList<>();
    final List<AiException> errors = new CopyOnWriteArrayList<>();
    final AtomicInteger terminalCalls = new AtomicInteger();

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
