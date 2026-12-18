package com.tomo.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** social_identities 테이블에 대응하는 소셜 인증 정보 엔티티. */
@Entity
@Table(
    name = "social_identities",
    uniqueConstraints = {
      @UniqueConstraint(columnNames = {"provider", "provider_subject"}),
      @UniqueConstraint(columnNames = "users_id")
    })
public class SocialIdentity {
  /** 소셜 이메일의 최대 저장 길이. */
  public static final int MAX_EMAIL_LENGTH = 320;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "social_identities_id")
  private Long id;

  @Column(name = "users_id", nullable = false, length = 36)
  private String userId;

  @Enumerated(EnumType.STRING)
  @Column(name = "provider", nullable = false)
  private SocialProvider provider;

  @Column(name = "provider_subject", nullable = false, length = 255)
  private String providerSubject;

  @Column(name = "email", length = MAX_EMAIL_LENGTH)
  private String email;

  @Column(name = "linked_at", nullable = false, updatable = false)
  private LocalDateTime linkedAt;

  protected SocialIdentity() {}

  /**
   * 소셜 인증 정보를 생성한다.
   *
   * @param userId 사용자 ID
   * @param provider 소셜 제공자
   * @param providerSubject 소셜 사용자 식별값
   * @param email 이메일
   */
  public SocialIdentity(
      String userId, SocialProvider provider, String providerSubject, String email) {
    this.userId = userId;
    this.provider = provider;
    this.providerSubject = providerSubject;
    this.email = email;
    this.linkedAt = LocalDateTime.now(ZoneOffset.UTC);
  }

  public Long getId() {
    return id;
  }

  public String getUserId() {
    return userId;
  }

  public SocialProvider getProvider() {
    return provider;
  }

  public String getProviderSubject() {
    return providerSubject;
  }

  public String getEmail() {
    return email;
  }

  public LocalDateTime getLinkedAt() {
    return linkedAt;
  }
}
