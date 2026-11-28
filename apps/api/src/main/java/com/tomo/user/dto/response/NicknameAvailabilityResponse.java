package com.tomo.user.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 닉네임 중복 조회 응답.
 *
 * @param isAvailable 조회 시점에 닉네임 사용이 가능하면 true
 */
@Schema(description = "닉네임 중복 확인 결과")
public record NicknameAvailabilityResponse(
    @Schema(
            description = "현재 사용 가능하면 true, 다른 사용자가 이미 사용 중이면 false. 실제 등록 성공을 보장하지 않습니다.",
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean isAvailable) {}
