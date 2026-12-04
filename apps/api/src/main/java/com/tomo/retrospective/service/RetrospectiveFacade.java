package com.tomo.retrospective.service;

import com.tomo.common.auth.exception.AuthErrorCode;
import com.tomo.common.auth.session.ActiveUserWriteLock;
import com.tomo.common.exception.BusinessException;
import com.tomo.focus.service.FocusReflectionSessionQueryService;
import com.tomo.focus.service.model.FocusSessionReflectionAccess;
import com.tomo.retrospective.exception.FocusRecordErrorCode;
import com.tomo.retrospective.service.command.CreateFocusReflectionCommand;
import com.tomo.retrospective.service.command.UpdateFocusReflectionCommand;
import com.tomo.retrospective.service.model.FocusReflectionCreateResult;
import com.tomo.retrospective.service.model.FocusReflectionDetailResult;
import com.tomo.retrospective.service.model.FocusReflectionUpdateTarget;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 집중 회고 작성·수정·상세 조회와 집중 세션 접근·상태 검증을 조정한다. */
@Service
public class RetrospectiveFacade {
  private final RetrospectiveCommandService retrospectiveCommandService;
  private final RetrospectiveQueryService retrospectiveQueryService;
  private final FocusReflectionSessionQueryService focusReflectionSessionQueryService;
  private final ActiveUserWriteLock activeUserWriteLock;

  /**
   * 집중 회고 명령·조회 서비스와 집중 세션 검증 계약을 주입받는다.
   *
   * @param retrospectiveCommandService 집중 회고 명령 서비스
   * @param retrospectiveQueryService 집중 회고 조회 서비스
   * @param focusReflectionSessionQueryService 집중 세션 회고 접근 검증 계약
   * @param activeUserWriteLock 탈퇴와 쓰기 요청을 직렬화하는 사용자 잠금 계약
   */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "Spring이 관리하는 빈을 공유 의존성으로 주입받는다.")
  public RetrospectiveFacade(
      RetrospectiveCommandService retrospectiveCommandService,
      RetrospectiveQueryService retrospectiveQueryService,
      FocusReflectionSessionQueryService focusReflectionSessionQueryService,
      ActiveUserWriteLock activeUserWriteLock) {
    this.retrospectiveCommandService = retrospectiveCommandService;
    this.retrospectiveQueryService = retrospectiveQueryService;
    this.focusReflectionSessionQueryService = focusReflectionSessionQueryService;
    this.activeUserWriteLock = activeUserWriteLock;
  }

  /**
   * 인증된 사용자의 종료된 집중 세션에 집중 회고를 작성한다.
   *
   * @param command 집중 회고 작성 입력 값
   * @return 생성된 집중 회고 ID
   * @throws BusinessException 인증 정보, 입력값, 세션 존재·소유권·종료 상태 또는 중복 회고 검증에 실패한 경우
   */
  @Transactional
  public FocusReflectionCreateResult createReflection(CreateFocusReflectionCommand command) {
    RetrospectiveCommandService.validateCreateCommand(command);
    activeUserWriteLock.requireActiveUser(command.userId());

    FocusSessionReflectionAccess access =
        focusReflectionSessionQueryService.getSessionForReflection(
            command.userId(), command.sessionId());
    if (access == FocusSessionReflectionAccess.FORBIDDEN) {
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_CREATE_FORBIDDEN);
    }

    return retrospectiveCommandService.createReflection(command);
  }

  /**
   * 인증된 사용자가 작성한 집중 회고를 수정한다.
   *
   * @param command 집중 회고 수정 입력 값
   * @throws BusinessException 인증 정보, 입력값, 회고 존재, 수정 권한 또는 동시 수정 충돌 검증에 실패한 경우
   */
  @Transactional
  public void updateReflection(UpdateFocusReflectionCommand command) {
    RetrospectiveCommandService.validateUpdateCommand(command);
    activeUserWriteLock.requireActiveUser(command.userId());

    FocusReflectionUpdateTarget target =
        retrospectiveCommandService.getReflectionForUpdate(command.recordId());
    if (!focusReflectionSessionQueryService.isSessionOwner(command.userId(), target.sessionId())) {
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_UPDATE_FORBIDDEN);
    }

    retrospectiveCommandService.updateReflection(command, target);
  }

  /**
   * 인증된 사용자가 작성한 집중 회고 상세 정보를 조회한다.
   *
   * @param userId 인증된 사용자 ID
   * @param recordId 조회할 집중 회고 ID
   * @return 집중 회고 상세 조회 결과
   * @throws BusinessException 인증 정보, recordId, 회고 존재 또는 조회 권한 검증에 실패한 경우
   */
  @Transactional(readOnly = true)
  public FocusReflectionDetailResult getReflectionDetail(String userId, Long recordId) {
    if (userId == null || userId.isBlank()) {
      throw new BusinessException(AuthErrorCode.INVALID_ACCESS_TOKEN);
    }
    RetrospectiveQueryService.validateRecordId(recordId);

    FocusReflectionDetailResult detail = retrospectiveQueryService.getReflectionDetail(recordId);
    if (!focusReflectionSessionQueryService.isSessionOwner(userId, detail.sessionId())) {
      throw new BusinessException(FocusRecordErrorCode.FOCUS_RECORD_VIEW_FORBIDDEN);
    }

    return detail;
  }
}
