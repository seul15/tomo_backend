package com.tomo.user.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 현재 로그인 세션의 푸시 등록 결과.
 *
 * @param version 다음 변경 요청에서 사용할 서버 버전
 */
@Schema(description = "브라우저 푸시 등록 결과")
public record PushRegistrationResponse(
    @Schema(
            description = "서버 등록 버전. 변경 이력이 없는 경우 null",
            nullable = true,
            example = "2026-12-05T14:30:00.000001Z",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String version) {}
