package com.aies.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 学生申请或教师拒绝打回时提供原因。 */
public record ReturnReasonRequest(@NotBlank @Size(max = 500) String reason) {
}
