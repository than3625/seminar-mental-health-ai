package com.seminar.mentalhealth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Data;
import lombok.experimental.FieldDefaults;

@Data
@FieldDefaults(level = AccessLevel.PRIVATE)
public class UpdateChatSessionTitleRequest {
    @NotBlank(message = "Tiêu đề cuộc trò chuyện không được để trống")
    @Size(max = 100, message = "Tiêu đề tối đa 100 ký tự")
    String title;
}