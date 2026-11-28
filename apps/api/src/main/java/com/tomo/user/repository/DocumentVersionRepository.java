package com.tomo.user.repository;

import com.tomo.user.entity.AgreementType;
import com.tomo.user.entity.DocumentPublicationStatus;
import com.tomo.user.entity.DocumentVersion;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 문서 버전 조회·저장 Repository. */
public interface DocumentVersionRepository extends JpaRepository<DocumentVersion, Long> {
  /**
   * 지정한 동의 항목에서 가입에 적용할 승인된 현재 문서 한 건을 조회한다.
   *
   * @param type 필수 동의 또는 확인 항목
   * @param publicationStatus 문서 승인 상태
   * @return 현재 승인 문서가 있으면 해당 문서
   */
  @Query(
      "select d from DocumentVersion d where d.documentType = :type "
          + "and d.publicationStatus = :status and d.isCurrent = true")
  Optional<DocumentVersion> findCurrentApproved(
      @Param("type") AgreementType type,
      @Param("status") DocumentPublicationStatus publicationStatus);
}
