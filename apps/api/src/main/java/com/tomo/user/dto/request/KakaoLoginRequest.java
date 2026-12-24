package com.tomo.user.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Kakao Authorization Code를 서버에 전달하는 로그인 요청.
 *
 * <p>프론트엔드에서 OAuth state를 확인한 후 전달하는 인가 코드다.
 *
 * @param authorizationCode Kakao에서 발급받은 인가 코드
 * @param redirectUri 인가 요청에 사용한 전체 URI (허용 URI가 하나인 경우 생략 가능)
 */
@Schema(description = "Kakao 소셜 로그인 요청")
public record KakaoLoginRequest(
    @Schema(
            description = "Kakao 인증 완료 후 발급된 일회용 Authorization Code",
            example = "kakao-authorization-code",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String authorizationCode,
    @Schema(
            description =
                """
                인가 코드 발급에 사용한 전체 URI
                - 제공자별 허용 URI가 하나인 경우에만 생략 가능
                - 빈 문자열과 공백은 허용하지 않음
                """,
            example = "http://localhost:5173",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String redirectUri) {}
