package com.tomo.notification.controller;

import com.tomo.common.exception.BusinessException;
import com.tomo.common.exception.CommonErrorCode;
import com.tomo.common.response.CommonResponse;
import com.tomo.notification.controller.docs.NotificationApiDocs;
import com.tomo.notification.dto.response.NotificationListResponse;
import com.tomo.notification.entity.NotificationType;
import com.tomo.notification.exception.NotificationErrorCode;
import com.tomo.notification.service.NotificationFacade;
import com.tomo.notification.service.NotificationService;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 본인의 알림 조회 및 읽음 처리 API. */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController implements NotificationApiDocs {
  private final NotificationFacade notificationFacade;
  private final NotificationService notificationService;

  /**
   * 알림 서비스와 Facade를 주입받는다.
   *
   * @param notificationFacade 목록 조회 Facade
   * @param notificationService 읽음 처리 서비스
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Spring이 관리하는 알림 서비스와 Facade를 공유 의존성으로 주입받는다.")
  public NotificationController(
      NotificationFacade notificationFacade, NotificationService notificationService) {
    this.notificationFacade = notificationFacade;
    this.notificationService = notificationService;
  }

  /**
   * 본인의 유효한 알림을 필터 및 페이지 조건으로 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param type 유형 필터
   * @param read 읽음 필터
   * @param page 페이지 번호
   * @param size 페이지 크기
   * @param request HTTP 요청
   * @return 알림 목록 응답
   * @throws BusinessException 필터 또는 페이지 형식 오류
   */
  @Override
  @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<NotificationListResponse> getNotifications(
      @AuthenticationPrincipal String userId,
      @RequestParam(value = "type", required = false) String type,
      @RequestParam(value = "read", required = false) String read,
      @RequestParam(value = "page", required = false) String page,
      @RequestParam(value = "size", required = false) String size,
      HttpServletRequest request) {
    for (String name : new String[] {"type", "read", "page", "size"}) {
      String[] values = request.getParameterValues(name);
      if (values != null && (values.length != 1 || values[0].isEmpty())) {
        throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
      }
    }
    NotificationListResponse response =
        NotificationListResponse.from(
            notificationFacade.getNotifications(
                userId,
                parseType(type),
                parseRead(read).orElse(null),
                parsePageValue(page, NotificationService.DEFAULT_PAGE),
                parsePageValue(size, NotificationService.DEFAULT_SIZE)));
    return CommonResponse.success(response, request.getRequestId());
  }

  /**
   * 본인 알림을 읽음 처리한다.
   *
   * @param userId 인증된 사용자 ID
   * @param notificationId 알림 ID
   * @param request HTTP 요청
   * @return data 없는 성공 응답
   * @throws BusinessException 알림 ID 또는 접근 조건 오류
   */
  @Override
  @PatchMapping(value = "/{notificationId}/read", produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> markRead(
      @AuthenticationPrincipal String userId,
      @PathVariable("notificationId") String notificationId,
      HttpServletRequest request) {
    notificationService.markRead(userId, parseNotificationId(notificationId));
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  /**
   * 본인의 전체 유효 알림을 읽음 처리한다.
   *
   * @param userId 인증된 사용자 ID
   * @param request HTTP 요청
   * @return data 없는 성공 응답
   */
  @Override
  @PatchMapping(value = "/read-all", produces = MediaType.APPLICATION_JSON_VALUE)
  public CommonResponse<Void> markAllRead(
      @AuthenticationPrincipal String userId, HttpServletRequest request) {
    notificationService.markAllRead(userId);
    return CommonResponse.successWithoutData(request.getRequestId());
  }

  private static NotificationType parseType(String value) {
    if (value == null) {
      return null;
    }
    return Arrays.stream(NotificationType.values())
        .filter(type -> type.getApiName().equals(value))
        .findFirst()
        .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_REQUEST));
  }

  private static Optional<Boolean> parseRead(String value) {
    if (value == null) {
      return Optional.empty();
    }
    return switch (value) {
      case "true" -> Optional.of(Boolean.TRUE);
      case "false" -> Optional.of(Boolean.FALSE);
      default -> throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    };
  }

  private static int parsePageValue(String value, int defaultValue) {
    if (value == null) {
      return defaultValue;
    }
    if (!value.matches("[0-9]+")) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException exception) {
      throw new BusinessException(CommonErrorCode.INVALID_REQUEST);
    }
  }

  private static long parseNotificationId(String value) {
    if (value == null || !value.matches("[0-9]+")) {
      throw new BusinessException(NotificationErrorCode.INVALID_NOTIFICATION_ID);
    }
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException exception) {
      throw new BusinessException(NotificationErrorCode.INVALID_NOTIFICATION_ID);
    }
  }
}
