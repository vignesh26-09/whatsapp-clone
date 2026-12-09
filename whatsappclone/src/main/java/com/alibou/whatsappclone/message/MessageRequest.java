package com.alibou.whatsappclone.message;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class MessageRequest {

    private String content;
    private String senderId;
    private String receiverId;
    private MessageType type;
    private String chatId;
    @JsonProperty("isPriority")
    private boolean isPriority;
    @Min(1)
    @Max(1440)
    private Integer reminderIntervalMinutes;
    @Min(1)
    @Max(20)
    private Integer reminderMaxRepeats;
}
