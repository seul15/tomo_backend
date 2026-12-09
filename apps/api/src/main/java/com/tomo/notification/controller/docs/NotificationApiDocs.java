package com.tomo.notification.controller.docs;

import com.tomo.common.openapi.OpenApiConfig;
import com.tomo.common.response.CommonResponse;
import com.tomo.common.response.ErrorResponse;
import com.tomo.notification.dto.response.NotificationListResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;

/** 알림 조회 및 읽음 처리 API 명세. */
@Tag(name = "Notification", description = "알림 목록 조회 및 읽음 처리 API")
public interface NotificationApiDocs {
  /**
   * 본인의 유효한 알림을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param type 유형 필터
   * @param read 읽음 필터
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @param request HTTP 요청
   * @return 알림 목록 응답
   */
  @Operation(
      summary = "알림 목록 조회",
      description =
          """
                              ### 요청 방법
                              - `GET /api/v1/notifications`, Access Token 인증 필수. 사용자 ID는 인증 정보에서만 결정합니다.
                              - type: TODO 또는 SYSTEM, 미전달 시 전체. read: true/false, 미전달 시 전체.
                              - page: 0부터 시작, 기본 0. size: 1~100, 기본 20. 빈 값·중복 파라미터·잘못된 타입·범위 초과는 400입니다.

                              ### 처리 및 응답
                              - 본인의 만료되지 않은 알림만 생성 시각과 ID 내림차순으로 조회합니다.
                              - notification은 배열이며 데이터가 없으면 빈 배열입니다. totalElements는 필터 적용 전체 개수입니다.
                              - TODO는 todoId를 반환하고 SYSTEM은 null입니다. 삭제된 To-do도 기존 알림은 유지합니다.
                              - read는 최초 읽음 시각 기록 여부, createdAt은 UTC ISO 8601입니다.
                              - suppressTodoNotification은 복구 기한 내 활성 집중 세션이 있을 때 true입니다. 알림 목록은 유지하되 즉시 노출만 제한합니다. 마지막 접속 시각은 갱신하지 않습니다.
                              - FCM 수신 시 이 API를 갱신하고, read=false&page=0&size=1을 30초마다 조회하는 방식도 보조 수단으로 유지합니다.
                              - 집중 중 필수 시스템 표시에는 type=SYSTEM을 사용합니다. 집중 중 생성된 To-do는 푸시하지 않으며 종료 후 목록에서만 확인합니다.
                              - 푸시 수신 자체로 읽음 처리하지 않습니다. 클릭 시 인증·소유권 확인 후 기존 읽음 API를 사용합니다.
                              - Firebase 접수 여부나 브라우저 푸시 실패와 무관하게 DB 목록이 최종 기준입니다.
                              - 웹 푸시는 알림 권한을 허용한 유효 등록 세션에 전달하며, 예약 시각부터 최대 5분 동안만 유효합니다.
                              - FCM data-only payload는 notificationId, type, todoId, sessionId, revision, validUntil을 문자열로 제공합니다. 제목·본문·회원 ID는 전송하지 않습니다.
                              - Service Worker는 현재 세션과 등록 버전 및 validUntil을 검증하고, 만료되었거나 다른 세션의 푸시는 표시하지 않습니다. 동일 notificationId는 중복 표시하지 않습니다.
                              - 푸시 실패·권한 거부·지원하지 않는 환경은 기존 목록 폴링으로 처리합니다. 이미 외부 발송 요청한 메시지의 취소는 보장하지 않습니다.
                              - 현재 웹 푸시 발송 대상은 To-do 예약 알림입니다. 시스템 알림의 생성·외부 발송은 별도 기능 범위입니다.

                              ### 오류 응답
                              - `400 INVALID_REQUEST`: 지원하지 않는 알림 유형·읽음 조건, 페이지 범위 오류, 빈 값 또는 중복 파라미터
                              - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                              - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
                              """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                                    {
                                      "success": true,
                                      "data": {
                                        "notification": [
                                          {
                                            "notificationId": 1,
                                            "type": "TODO",
                                            "title": "To-do 알림",
                                            "body": "자료구조 공부 예정 시간입니다.",
                                            "todoId": 15,
                                            "read": false,
                                            "createdAt": "2026-12-05T10:30:00Z"
                                          }
                                        ],
                                        "page": 0,
                                        "size": 20,
                                        "totalElements": 1,
                                        "suppressTodoNotification": false
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "400",
        description = "조회 조건이 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_REQUEST",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_REQUEST",
                                        "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token이 없거나 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_ACCESS_TOKEN",
                                        "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INTERNAL_SERVER_ERROR",
                                        "message": "서버 처리 중 오류가 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """)))
  })
  CommonResponse<NotificationListResponse> getNotifications(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "알림 유형", schema = @Schema(allowableValues = {"TODO", "SYSTEM"}))
          String type,
      @Parameter(description = "읽음 여부", schema = @Schema(type = "boolean")) String read,
      @Parameter(
              description = "페이지 번호",
              schema = @Schema(type = "integer", minimum = "0", defaultValue = "0"))
          String page,
      @Parameter(
              description = "페이지 크기",
              schema =
                  @Schema(type = "integer", minimum = "1", maximum = "100", defaultValue = "20"))
          String size,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 본인의 알림을 읽음 처리한다.
   *
   * @param userId 인증된 사용자 ID
   * @param notificationId 양수 알림 ID
   * @param request HTTP 요청
   * @return data 없는 성공 응답
   */
  @Operation(
      summary = "알림 읽음 처리",
      description =
          """
                              ### 요청 방법
                              - `PATCH /api/v1/notifications/{notificationId}/read`, Access Token 인증 필수.
                              - notificationId는 양의 Long 정수입니다. 요청 본문은 없습니다.

                              ### 처리 기준
                              - 본인의 유효한 알림만 읽음 처리합니다. 이미 읽은 알림은 최초 읽음 시각을 유지하며 200을 반환합니다.
                              - 관련 To-do가 삭제된 경우에도 알림이 유효하면 읽음 처리할 수 있습니다.

                              ### 오류 응답
                              - `400 INVALID_NOTIFICATION_ID`: `notificationId`가 양의 정수가 아니거나 유효한 ID 형식이 아닌 경우
                              - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                              - `403 NOTIFICATION_READ_FORBIDDEN`: 다른 사용자의 유효한 알림을 읽음 처리하려는 경우
                              - `404 NOTIFICATION_NOT_FOUND`: 요청한 알림이 존재하지 않거나 만료된 경우
                              - `409 CONCURRENT_REQUEST_CONFLICT`: 동시 요청으로 DB 잠금 경합이 발생한 경우. 최신 상태를 확인한 후 다시 요청할 수 있습니다.
                              - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
                              """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                                    {
                                      "success": true,
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "400",
        description = "notificationId 형식이 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_NOTIFICATION_ID",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_NOTIFICATION_ID",
                                        "message": "notificationId가 올바르지 않거나 유효한 ID 형식이 아닙니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token이 없거나 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_ACCESS_TOKEN",
                                        "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "403",
        description = "다른 사용자의 알림을 읽음 처리할 권한이 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "NOTIFICATION_READ_FORBIDDEN",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "NOTIFICATION_READ_FORBIDDEN",
                                        "message": "다른 사용자의 알림을 읽음 처리할 권한이 없습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "404",
        description = "요청한 알림이 존재하지 않거나 만료됨",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "NOTIFICATION_NOT_FOUND",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "NOTIFICATION_NOT_FOUND",
                                        "message": "요청한 알림이 존재하지 않습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "409",
        description = "동시 요청으로 읽음 처리 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "CONCURRENT_REQUEST_CONFLICT",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "CONCURRENT_REQUEST_CONFLICT",
                                        "message": "동일한 리소스에 대한 요청이 동시에 처리되어 충돌이 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INTERNAL_SERVER_ERROR",
                                        "message": "서버 처리 중 오류가 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """)))
  })
  CommonResponse<Void> markRead(
      @Parameter(hidden = true) String userId,
      @Parameter(
              description = "알림 ID",
              required = true,
              schema = @Schema(type = "integer", format = "int64", minimum = "1"))
          String notificationId,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 본인의 모든 유효한 알림을 읽음 처리한다.
   *
   * @param userId 인증된 사용자 ID
   * @param request HTTP 요청
   * @return data 없는 성공 응답
   */
  @Operation(
      summary = "전체 알림 읽음 처리",
      description =
          """
                              ### 요청 방법
                              - `PATCH /api/v1/notifications/read-all`, Access Token 인증 필수. 요청 본문은 없습니다.

                              ### 처리 기준
                              - 현재 페이지·필터와 관계없이 본인의 모든 유효 알림을 읽음 처리합니다.
                              - 빈 목록이나 이미 읽은 알림에 대해 반복 요청해도 200을 반환하며 최초 읽음 시각을 유지합니다.
                              - 전체 읽음 처리 트랜잭션이 먼저 회원 잠금을 얻으면, 그 트랜잭션 완료 후 새로 생성된 알림은 미확인 상태로 유지됩니다.

                              ### 오류 응답
                              - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
                              - `409 CONCURRENT_REQUEST_CONFLICT`: 동시 요청으로 DB 잠금 경합이 발생한 경우. 최신 상태를 확인한 후 다시 요청할 수 있습니다.
                              - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
                              """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                                    {
                                      "success": true,
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token이 없거나 유효하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INVALID_ACCESS_TOKEN",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INVALID_ACCESS_TOKEN",
                                        "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "409",
        description = "동시 요청으로 전체 읽음 처리 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "CONCURRENT_REQUEST_CONFLICT",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "CONCURRENT_REQUEST_CONFLICT",
                                        "message": "동일한 리소스에 대한 요청이 동시에 처리되어 충돌이 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """))),
    @ApiResponse(
        responseCode = "500",
        description = "서버 내부 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "INTERNAL_SERVER_ERROR",
                        value =
                            """
                                    {
                                      "success": false,
                                      "error": {
                                        "code": "INTERNAL_SERVER_ERROR",
                                        "message": "서버 처리 중 오류가 발생했습니다."
                                      },
                                      "meta": {
                                        "requestId": "example-request-id",
                                        "timestamp": "2026-12-05T10:30:00Z"
                                      }
                                    }
                                    """)))
  })
  CommonResponse<Void> markAllRead(
      @Parameter(hidden = true) String userId,
      @Parameter(hidden = true) HttpServletRequest request);
}
