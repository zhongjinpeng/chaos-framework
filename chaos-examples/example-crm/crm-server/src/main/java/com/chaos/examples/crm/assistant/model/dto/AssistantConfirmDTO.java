package com.chaos.examples.crm.assistant.model.dto;

import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 坐席对待确认操作的决定：列出的调用执行，其余视为拒绝；空列表表示全部拒绝。
 *
 * @param approvedToolCallIds 同意执行的工具调用 ID
 * @author Michael
 * @since 4.1.0
 */
public record AssistantConfirmDTO(
        @NotNull(message = "approvedToolCallIds 不能为空，全部拒绝时传空数组")
        List<String> approvedToolCallIds
) {
}
