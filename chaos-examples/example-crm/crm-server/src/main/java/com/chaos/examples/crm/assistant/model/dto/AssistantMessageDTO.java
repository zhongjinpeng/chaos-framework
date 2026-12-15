package com.chaos.examples.crm.assistant.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 坐席发给助手的一条消息。
 *
 * @param message 消息内容
 * @author Michael
 * @since 4.1.0
 */
public record AssistantMessageDTO(
        @NotBlank(message = "消息不能为空")
        @Size(max = 2000, message = "消息不能超过 2000 字")
        String message
) {
}
