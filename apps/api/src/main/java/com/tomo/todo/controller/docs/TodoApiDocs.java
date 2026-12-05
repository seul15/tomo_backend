package com.tomo.todo.controller.docs;

import com.tomo.common.openapi.OpenApiConfig;
import com.tomo.common.response.CommonResponse;
import com.tomo.common.response.ErrorResponse;
import com.tomo.todo.dto.request.TodoCompletionUpdateRequest;
import com.tomo.todo.dto.request.TodoCreateRequest;
import com.tomo.todo.dto.request.TodoUpdateRequest;
import com.tomo.todo.dto.response.TodoDetailResponse;
import com.tomo.todo.dto.response.TodoListResponse;
import com.tomo.todo.service.model.TodoListSort;
import com.tomo.todo.service.model.TodoListStatus;
import com.tomo.todo.service.model.TodoReminderFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.http.MediaType;

/** To-do 기능 명세. */
@Tag(name = "Todo", description = "To-do 관리 기능")
public interface TodoApiDocs {

  /**
   * 인증된 사용자의 To-do를 생성한다.
   *
   * @param userId 인증된 사용자 ID
   * @param requestBody To-do 생성 요청 본문
   * @param request HTTP 요청
   * @return 데이터가 없는 성공 응답
   */
  @Operation(
      summary = "To-do 생성",
      description =
          """
          Access Token으로 인증된 사용자가 필수 정보와 선택 알림 시각을 입력해 To-do를 생성합니다.

          ### 요청 방법
          - `POST /api/v1/todos`
          - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
          - `Content-Type: application/json`
          - 사용자 ID는 인증된 Access Token에서 확인합니다.
          - Path, Query 입력값은 없습니다.

          ### 요청 필드 및 검증 규칙
          - `title`: To-do 제목으로 필수값이며 빈 문자열·공백만 있는 문자열·앞뒤 공백(줄 바꿈 없는 공백 포함)을 허용하지 않고 유니코드 코드 포인트 기준 1~200자여야 합니다.
          - `name`: 공부 카테고리 이름으로 필수값이며 앞뒤 공백 없이 1~100자여야 하고, 현재 인증된 사용자에게 실제로 등록된 카테고리여야 합니다.
          - `priority`: 우선순위로 필수값이며 `HIGH`, `MEDIUM`, `LOW` 중 하나여야 합니다.
          - `dueDate`: 마감일로 필수값이며 ISO 8601 날짜 형식(`YYYY-MM-DD`)을 사용합니다.
          - `estimatedMinutes`: 예상 학습시간(분)으로 필수값이며 `1` 이상의 양의 정수여야 합니다.
          - `reminderAt`: 알림 시각으로 선택 항목(`null` 또는 생략 가능)이며, 전달 시 ISO 8601 `date-time` 형식(예: `2026-10-06T18:00:00+09:00`)을 사용하고 서버에는 UTC 기준으로 변환되어 저장됩니다.
          - 요청 본문이 없거나 필수값 누락·형식 오류·미등록 카테고리 등 도메인 검증 조건을 충족하지 못하면 `400 INVALID_REQUEST`를 반환합니다.

          ### 생성 및 저장 기준
          - 신규 To-do는 인증된 사용자의 식별값(`users_id`)과 함께 미완료(`completed_at = null`)·미삭제(`deleted_at = null`) 상태로 저장됩니다.
          - 생성 시각(`created_at`)과 수정 시각(`updated_at`)은 서버 UTC 시각 기준으로 기록됩니다.

          ### 성공 응답 및 프론트 연동
          - HTTP 200 응답으로 `data` 필드 없이 `success: true`와 `meta`(`requestId`, `timestamp`)만 반환합니다.
          - 알림을 설정하지 않는 경우 `reminderAt` 필드를 생략하거나 `null`로 전달할 수 있습니다. 현재 또는 과거 시각을 전달하면 값은 저장하지만 알림을 생성하지 않습니다.

          ### 오류 응답
          - `400 INVALID_REQUEST`: 요청 본문 누락, 필수 필드 누락, 문자열 공백·길이 제한 위반, 예상 학습시간 1분 미만, 등록되지 않은 카테고리 지정 또는 형식 오류
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 TODO_CREATE_FORBIDDEN`: To-do를 생성할 권한이 없는 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              description = "To-do 생성 요청 본문",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = TodoCreateRequest.class),
                      examples =
                          @ExampleObject(
                              name = "To-do 생성 요청",
                              value =
                                  """
                                  {
                                    "title": "자료구조 2장 학습",
                                    "name": "전공",
                                    "priority": "HIGH",
                                    "dueDate": "2026-10-06",
                                    "estimatedMinutes": 60,
                                    "reminderAt": "2026-10-06T18:00:00+09:00"
                                  }
                                  """))))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "To-do 생성 성공 (data 필드 없이 success와 meta만 반환)",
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
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "요청 필드 또는 도메인 검증 조건 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_REQUEST",
                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "403",
        description = "To-do 생성 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_CREATE_FORBIDDEN",
                                "message": "To-do를 생성할 권한이 없습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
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
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """)))
  })
  CommonResponse<Void> createTodo(
      @Parameter(hidden = true) String userId,
      @Valid TodoCreateRequest requestBody,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 사용자의 To-do 목록을 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param date 조회 날짜
   * @param status 상태 필터 (TODAY, EXPECTED)
   * @param sort 정렬 기준 (ESTIMATED_MINUTES, PRIORITY)
   * @param filter 알림 설정 여부 필터 (REMINDER, NO_REMINDER)
   * @param page 페이지 번호(0부터 시작)
   * @param size 페이지 크기
   * @param request HTTP 요청
   * @return To-do 목록 조회 응답
   */
  @Operation(
      summary = "To-do 목록 조회",
      description =
          """
          Access Token으로 인증된 사용자의 삭제되지 않은 To-do 목록을 조회 조건과 정렬·페이지네이션에 따라 조회합니다.

          ### 요청 방법
          - `GET /api/v1/todos`
          - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
          - 사용자 ID는 인증된 Access Token에서 확인합니다.
          - Query Parameter로 필터·정렬·페이지 조건을 선택적으로 전달하며, Path, Body 입력값은 없습니다.

          ### 조회 조건 및 정렬·페이지네이션 규칙
          - `date` (Query): 조회 기준 날짜(`YYYY-MM-DD`)로 선택 항목이며, 단독 전달 시 해당 마감일(`dueDate == date`)의 To-do를 조회합니다.
          - `status` (Query): `TODAY`(오늘), `EXPECTED`(예정) 중 하나를 전달할 수 있으며, 미전달 시 전체 To-do를 조회합니다 (`date`가 함께 전달되면 `date`를 기준일로 사용하고, 미전달 시 한국 표준시 오늘 날짜를 기준일로 사용하여 `TODAY`는 `dueDate == 기준일`, `EXPECTED`는 `dueDate > 기준일`을 조회합니다).
          - `sort` (Query): `ESTIMATED_MINUTES`(예상시간 오름차순), `PRIORITY`(우선순위 높은 순: `HIGH` → `MEDIUM` → `LOW`) 중 하나를 전달할 수 있으며, 미전달 시 생성일시 최신순(`created_at DESC`)으로 조회하고 생성일시가 같으면 우선순위가 높은 순으로 정렬합니다.
          - `filter` (Query): `REMINDER`(알림 설정됨), `NO_REMINDER`(알림 미설정) 중 하나를 전달할 수 있으며, 미전달 시 알림 설정 여부와 관계없이 조회합니다.
          - `page` (Query): 페이지 번호로 `0`부터 시작하며 미전달 시 기본값은 `0`입니다 (`0` 미만이면 `400 INVALID_REQUEST`를 반환합니다).\n          - `size` (Query): 페이지 크기로 `1` 이상의 양의 정수여야 하며 미전달 시 기본값은 `20`입니다 (`0` 이하이면 `400 INVALID_REQUEST`를 반환합니다).

          ### 성공 응답 및 프론트 연동
          - HTTP 200 응답의 `data`에 `todo` 배열과 현재 페이지 번호(`page`), 페이지 크기(`size`), 전체 결과 수(`totalElements`)가 포함됩니다.
          - 조건에 해당하는 To-do가 없는 경우 빈 배열(`"todo": []`)과 `totalElements: 0`을 반환합니다.

          ### 오류 응답
          - `400 INVALID_REQUEST`: 날짜·열거형·숫자 쿼리 파라미터 형식 오류, `page`가 0 미만이거나 `size`가 1 미만인 경우
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "To-do 목록 조회 성공",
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
                                "todo": [
                                  {
                                    "todoId": 1,
                                    "title": "자료구조 2장 학습",
                                    "name": "전공",
                                    "priority": "HIGH",
                                    "dueDate": "2026-10-06",
                                    "completed": false,
                                    "reminderAt": "2026-10-06T18:00:00+09:00"
                                  }
                                ],
                                "page": 0,
                                "size": 20,
                                "totalElements": 1
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "요청 필드 또는 도메인 검증 조건 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_REQUEST",
                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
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
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """)))
  })
  CommonResponse<TodoListResponse> getTodoList(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "조회 날짜 (ISO 8601)", example = "2026-10-06") LocalDate date,
      @Parameter(description = "TODAY(오늘), EXPECTED(예정). 미전달 시 전체 To-do 조회", example = "TODAY")
          TodoListStatus status,
      @Parameter(
              description =
                  "ESTIMATED_MINUTES(예상시간순), PRIORITY(우선순위순). 미전달 시 생성일시 최신순(동률 시 우선순위 높은 순)",
              example = "ESTIMATED_MINUTES")
          TodoListSort sort,
      @Parameter(
              description = "REMINDER(알림 설정됨), NO_REMINDER(알림 미설정). 미전달 시 알림 설정 여부와 관계없이 조회",
              example = "REMINDER")
          TodoReminderFilter filter,
      @Parameter(description = "페이지 번호(0부터 시작, 기본값 0)", example = "0") Integer page,
      @Parameter(description = "페이지 크기(기본값 20)", example = "20") Integer size,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 사용자의 To-do 상세 정보를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 조회할 To-do ID
   * @param request HTTP 요청
   * @return To-do 상세 조회 응답
   */
  @Operation(
      summary = "To-do 상세 조회",
      description =
          """
          Access Token으로 인증된 사용자가 본인 소유의 삭제되지 않은 To-do 상세 정보를 조회합니다.

          ### 요청 방법
          - `GET /api/v1/todos/{todoId}`
          - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
          - 사용자 ID는 인증된 Access Token에서 확인합니다.
          - Path Parameter로 조회할 `todoId`를 전달하며, Query, Body 입력값은 없습니다.

          ### 경로 변수 및 권한 검증 규칙
          - `todoId` (Path): 조회할 To-do ID로 `1` 이상의 양의 정수여야 하며, 정수가 아니거나 `0` 이하인 경우 `400 INVALID_TODO_ID`를 반환합니다.
          - 삭제되지 않은 대상 To-do가 존재하지 않으면 `404 TODO_NOT_FOUND`를 반환합니다.
          - 다른 사용자가 등록한 To-do는 조회할 수 없으며 `403 TODO_VIEW_FORBIDDEN`을 반환합니다.

          ### 성공 응답 및 프론트 연동
          - HTTP 200 응답의 `data`에 `title`, `name`, `priority`, `estimatedMinutes`, `dueDate`, `reminderAt`, `completed` 필드가 반환됩니다.
          - `completed`는 완료 시각(`completed_at`) 존재 여부에 따라 완료 시 `true`, 미완료 시 `false`로 반환됩니다.
          - `reminderAt`은 ISO 8601 `date-time` 형식으로 반환되며 알림이 설정되지 않은 경우 `null`입니다.

          ### 오류 응답
          - `400 INVALID_TODO_ID`: `todoId`가 양의 정수가 아니거나 유효한 ID 형식이 아닌 경우
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 TODO_VIEW_FORBIDDEN`: 다른 사용자가 등록한 To-do를 조회하려 한 경우
          - `404 TODO_NOT_FOUND`: 요청한 To-do가 존재하지 않거나 이미 삭제된 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "To-do 상세 조회 성공",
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
                                "title": "자료구조 2장 학습",
                                "name": "전공",
                                "priority": "HIGH",
                                "estimatedMinutes": 60,
                                "dueDate": "2026-10-06",
                                "reminderAt": "2026-10-06T18:00:00+09:00",
                                "completed": false
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "유효하지 않은 To-do ID",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_TODO_ID",
                                "message": "todoId가 올바르지 않거나 유효한 ID 형식이 아닙니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "403",
        description = "To-do 조회 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_VIEW_FORBIDDEN",
                                "message": "다른 사용자가 등록한 To-do를 조회할 권한이 없습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "404",
        description = "요청한 To-do가 존재하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_NOT_FOUND",
                                "message": "요청한 To-do가 존재하지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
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
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """)))
  })
  CommonResponse<TodoDetailResponse> getTodoDetail(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "To-do ID", example = "1", required = true) Long todoId,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 사용자의 To-do를 수정한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 수정할 To-do ID
   * @param requestBody To-do 수정 요청 본문
   * @param request HTTP 요청
   * @return 데이터가 없는 성공 응답
   */
  @Operation(
      summary = "To-do 수정",
      description =
          """
          Access Token으로 인증된 사용자가 본인 소유의 삭제되지 않은 To-do 정보를 부분 또는 전체 수정합니다.

          ### 요청 방법
          - `PATCH /api/v1/todos/{todoId}`
          - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
          - `Content-Type: application/json`
          - 사용자 ID는 인증된 Access Token에서 확인합니다.
          - Path Parameter로 수정할 `todoId`를 전달하며, Query 입력값은 없습니다.

          ### 요청 필드 및 검증 규칙
          - `todoId` (Path): 수정할 To-do ID로 `1` 이상의 양의 정수여야 합니다.
          - `title` (Body): 변경할 To-do 제목으로 선택 항목이며, 전달 시 null이 아니어야 하고 앞뒤 공백(줄 바꿈 없는 공백 포함) 없이 유니코드 코드 포인트 기준 1~200자여야 합니다.
          - `name` (Body): 변경할 공부 카테고리 이름으로 선택 항목이며, 전달 시 null이 아니어야 하고 앞뒤 공백 없이 1~100자이며 현재 인증된 사용자에게 등록된 카테고리여야 합니다.
          - `priority` (Body): 변경할 우선순위로 선택 항목이며, 전달 시 null이 아니어야 하고 `HIGH`, `MEDIUM`, `LOW` 중 하나여야 합니다.
          - `dueDate` (Body): 변경할 마감일로 선택 항목이며, 전달 시 null이 아니어야 하고 ISO 8601 날짜 형식(`YYYY-MM-DD`)을 사용합니다.
          - `estimatedMinutes` (Body): 변경할 예상 학습시간(분)으로 선택 항목이며, 전달 시 null이 아니어야 하고 `1` 이상의 양의 정수여야 합니다.
          - `reminderAt` (Body): 변경할 알림 시각으로 선택 항목이며, 전달 시 ISO 8601 `date-time` 형식(예: `2026-10-07T18:00:00+09:00`)을 사용하고 서버에는 UTC 기준으로 변환되어 저장됩니다. 명시적으로 null을 전달하면 기존 알림을 해제합니다. 변경된 알림 시각이 현재 또는 과거이면 값은 저장하되 발송하지 않습니다.
          - 누락된 필드는 기존 값을 유지합니다. 요청 본문이 없거나 변경할 필드가 하나도 전달되지 않은 경우, 또는 전달된 필드가 형식·도메인 조건을 위반하면 `400 INVALID_REQUEST`를 반환합니다.

          ### 권한 검증 및 수정 규칙
          - 삭제되지 않은 대상 To-do가 존재하지 않으면 `404 TODO_NOT_FOUND`를 반환합니다.
          - 다른 사용자가 등록한 To-do는 수정할 수 없으며 `403 TODO_UPDATE_FORBIDDEN`을 반환합니다.
          - 요청에 포함된 필드만 새 값으로 갱신하고 생략된 필드는 기존 값을 유지합니다. `reminderAt: null`은 알림을 해제하며, 그 외 필드의 명시적 null은 `400 INVALID_REQUEST`로 거부합니다.
          - 수정 시각(`updated_at`)은 서버 UTC 시각 기준으로 갱신되며, 동일 To-do에 대한 동시 수정 경합이 감지되면 `409 TODO_UPDATE_CONFLICT`로 차단합니다.

          ### 성공 응답 및 프론트 연동
          - HTTP 200 응답으로 `data` 필드 없이 `success: true`와 `meta`(`requestId`, `timestamp`)만 반환합니다.

          ### 오류 응답
          - `400 INVALID_REQUEST`: `todoId` 형식 오류·양의 정수 아님, 요청 본문 누락, 변경 필드 미전달, 문자열 공백·길이 제한 위반, 예상 학습시간 1분 미만 또는 미등록 카테고리 지정
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 TODO_UPDATE_FORBIDDEN`: 다른 사용자가 등록한 To-do를 수정하려 한 경우
          - `404 TODO_NOT_FOUND`: 요청한 To-do가 존재하지 않거나 이미 삭제된 경우
          - `409 TODO_UPDATE_CONFLICT`: 동일한 To-do에 대한 동시 수정 요청으로 충돌이 발생한 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              description = "To-do 수정 요청 본문",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = TodoUpdateRequest.class),
                      examples =
                          @ExampleObject(
                              name = "To-do 수정 요청",
                              value =
                                  """
                                  {
                                    "title": "자료구조 3장 학습",
                                    "name": "전공",
                                    "priority": "MEDIUM",
                                    "dueDate": "2026-10-07",
                                    "estimatedMinutes": 90,
                                    "reminderAt": "2026-10-07T18:00:00+09:00"
                                  }
                                  """))))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "To-do 수정 성공 (data 필드 없이 success와 meta만 반환)",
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
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "요청 필드 또는 도메인 검증 조건 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_REQUEST",
                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "403",
        description = "To-do 수정 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_UPDATE_FORBIDDEN",
                                "message": "다른 사용자가 등록한 To-do를 수정할 권한이 없습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "404",
        description = "요청한 To-do가 존재하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_NOT_FOUND",
                                "message": "요청한 To-do가 존재하지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "409",
        description = "동일한 To-do 동시 수정 요청 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_UPDATE_CONFLICT",
                                "message": "동일한 To-do에 대한 동시 수정 요청으로 충돌이 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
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
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """)))
  })
  CommonResponse<Void> updateTodo(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "To-do ID", example = "1", required = true) Long todoId,
      @Valid TodoUpdateRequest requestBody,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 사용자의 To-do를 삭제한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 삭제할 To-do ID
   * @param request HTTP 요청
   * @return 데이터가 없는 성공 응답
   */
  @Operation(
      summary = "To-do 삭제",
      description =
          """
          Access Token으로 인증된 사용자가 본인 소유의 삭제되지 않은 To-do를 서비스 삭제 정책에 따라 삭제합니다.

          ### 요청 방법
          - `DELETE /api/v1/todos/{todoId}`
          - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
          - 사용자 ID는 인증된 Access Token에서 확인합니다.
          - Path Parameter로 삭제할 `todoId`를 전달하며, Query, Body 입력값은 없습니다.

          ### 경로 변수 및 삭제 규칙
          - `todoId` (Path): 삭제할 To-do ID로 `1` 이상의 양의 정수여야 하며, 정수가 아니거나 `0` 이하인 경우 `400 INVALID_TODO_ID`를 반환합니다.
          - 삭제되지 않은 대상 To-do가 존재하지 않으면 `404 TODO_NOT_FOUND`를 반환합니다.
          - 다른 사용자가 등록한 To-do는 삭제할 수 없으며 `403 TODO_DELETE_FORBIDDEN`을 반환합니다.
          - 기존 집중 세션·순공시간 기록과 과거 집중 기록 확인에 필요한 To-do 제목 등 최소 정보를 보존하기 위해 삭제 시각(`deleted_at`)을 서버 UTC 기준으로 기록하는 소프트 삭제로 처리합니다.
          - 삭제된 To-do는 이후 상세·목록·캘린더 조회 및 수정·완료 상태 변경 대상에서 제외됩니다.
          - 동일한 To-do에 대한 동시 삭제 요청 경합이 발생하면 `409 TODO_DELETE_CONFLICT`로 차단합니다.

          ### 성공 응답 및 프론트 연동
          - HTTP 200 응답으로 `data` 필드 없이 `success: true`와 `meta`(`requestId`, `timestamp`)만 반환합니다.

          ### 오류 응답
          - `400 INVALID_TODO_ID`: `todoId`가 양의 정수가 아니거나 유효한 ID 형식이 아닌 경우
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 TODO_DELETE_FORBIDDEN`: 다른 사용자가 등록한 To-do를 삭제하려 한 경우
          - `404 TODO_NOT_FOUND`: 요청한 To-do가 존재하지 않거나 이미 삭제된 경우
          - `409 TODO_DELETE_CONFLICT`: 동일한 To-do에 대한 동시 삭제 요청으로 충돌이 발생한 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "To-do 삭제 성공 (data 필드 없이 success와 meta만 반환)",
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
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "유효하지 않은 To-do ID",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_TODO_ID",
                                "message": "todoId가 올바르지 않거나 유효한 ID 형식이 아닙니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "403",
        description = "To-do 삭제 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_DELETE_FORBIDDEN",
                                "message": "다른 사용자가 등록한 To-do를 삭제할 권한이 없습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "404",
        description = "요청한 To-do가 존재하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_NOT_FOUND",
                                "message": "요청한 To-do가 존재하지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "409",
        description = "동일한 To-do 동시 삭제 요청 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_DELETE_CONFLICT",
                                "message": "동일한 To-do에 대한 동시 삭제 요청으로 충돌이 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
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
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """)))
  })
  CommonResponse<Void> deleteTodo(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "To-do ID", example = "1", required = true) Long todoId,
      @Parameter(hidden = true) HttpServletRequest request);

  /**
   * 인증된 사용자의 To-do 완료 상태를 변경한다.
   *
   * @param userId 인증된 사용자 ID
   * @param todoId 상태를 변경할 To-do ID
   * @param requestBody To-do 완료 상태 변경 요청 본문
   * @param request HTTP 요청
   * @return 데이터가 없는 성공 응답
   */
  @Operation(
      summary = "To-do 완료 처리",
      description =
          """
          Access Token으로 인증된 사용자가 본인 소유의 삭제되지 않은 To-do의 완료 여부를 변경합니다.

          ### 요청 방법
          - `PATCH /api/v1/todos/{todoId}/completion`
          - `Authorization: Bearer {accessToken}` 헤더가 필요합니다.
          - `Content-Type: application/json`
          - 사용자 ID는 인증된 Access Token에서 확인합니다.
          - Path Parameter로 상태를 변경할 `todoId`를 전달하며, Query 입력값은 없습니다.

          ### 요청 필드 및 상태 변경 규칙
          - `todoId` (Path): 완료 상태를 변경할 To-do ID로 `1` 이상의 양의 정수여야 하며, 정수가 아니거나 `0` 이하인 경우 `400 INVALID_REQUEST`를 반환합니다.
          - `isCompleted` (Body): 변경할 완료 여부(`boolean`)로 필수값이며 `true`(완료 처리) 또는 `false`(완료 해제)여야 합니다.
          - 삭제되지 않은 대상 To-do가 존재하지 않으면 `404 TODO_NOT_FOUND`를 반환합니다.
          - 다른 사용자가 등록한 To-do의 완료 상태는 변경할 수 없으며 `403 TODO_COMPLETION_FORBIDDEN`을 반환합니다.
          - `isCompleted: true` 요청 시 완료 시각(`completed_at`)과 수정 시각(`updated_at`)을 서버 UTC 시각으로 기록하고, `isCompleted: false` 요청 시 `completed_at`을 `null`로 해제하며 `updated_at`을 갱신합니다.
          - 이미 완료된 To-do에 `isCompleted: true`를 재요청하거나 이미 미완료인 To-do에 `isCompleted: false`를 재요청한 경우, 또는 동시 상태 변경 경합이 발생한 경우 `409 TODO_STATE_CONFLICT`로 차단합니다.

          ### 성공 응답 및 프론트 연동
          - HTTP 200 응답으로 `data` 필드 없이 `success: true`와 `meta`(`requestId`, `timestamp`)만 반환합니다.

          ### 오류 응답
          - `400 INVALID_REQUEST`: `todoId`가 양의 정수가 아닌 경우, 요청 본문이 없거나 `isCompleted` 필드가 누락·형식 오류인 경우
          - `401 INVALID_ACCESS_TOKEN`: Access Token이 없거나 형식이 올바르지 않거나 만료·폐기된 경우
          - `403 TODO_COMPLETION_FORBIDDEN`: 다른 사용자가 등록한 To-do의 완료 상태를 변경하려 한 경우
          - `404 TODO_NOT_FOUND`: 요청한 To-do가 존재하지 않거나 이미 삭제된 경우
          - `409 TODO_STATE_CONFLICT`: 현재 완료 상태와 동일한 상태를 요청했거나 동시 상태 변경 요청으로 충돌이 발생한 경우
          - `500 INTERNAL_SERVER_ERROR`: 서버 내부 처리 오류
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              description = "To-do 완료 상태 변경 요청 본문",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = TodoCompletionUpdateRequest.class),
                      examples =
                          @ExampleObject(
                              name = "To-do 완료 처리 요청",
                              value =
                                  """
                                  {
                                    "isCompleted": true
                                  }
                                  """))))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "To-do 완료 상태 변경 성공 (data 필드 없이 success와 meta만 반환)",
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
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "요청 필드 또는 도메인 검증 조건 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_REQUEST",
                                "message": "요청 필드 또는 도메인 검증 조건이 올바르지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INVALID_ACCESS_TOKEN",
                                "message": "accessToken이 없거나 형식이 올바르지 않거나 만료·폐기되었습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "403",
        description = "To-do 완료 상태 변경 권한 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_COMPLETION_FORBIDDEN",
                                "message": "다른 사용자가 등록한 To-do의 완료 상태를 변경할 권한이 없습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "404",
        description = "요청한 To-do가 존재하지 않음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_NOT_FOUND",
                                "message": "요청한 To-do가 존재하지 않습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "409",
        description = "To-do 현재 상태와 요청한 완료 상태 충돌",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "TODO_STATE_CONFLICT",
                                "message": "To-do의 현재 상태와 요청한 완료 상태가 충돌합니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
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
                        value =
                            """
                            {
                              "success": false,
                              "error": {
                                "code": "INTERNAL_SERVER_ERROR",
                                "message": "서버 처리 중 오류가 발생했습니다."
                              },
                              "meta": {
                                "requestId": "req_01J9ABCDEF",
                                "timestamp": "2026-10-06T10:00:00+09:00"
                              }
                            }
                            """)))
  })
  CommonResponse<Void> updateTodoCompletion(
      @Parameter(hidden = true) String userId,
      @Parameter(description = "To-do ID", example = "1", required = true) Long todoId,
      @Valid TodoCompletionUpdateRequest requestBody,
      @Parameter(hidden = true) HttpServletRequest request);
}
