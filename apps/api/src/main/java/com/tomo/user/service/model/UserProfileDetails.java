package com.tomo.user.service.model;

/**
 * 사용자 프로필 정보.
 *
 * @param nickname 닉네임
 * @param profileImagePublicId 저장소 파일 식별자
 * @param profileImageUrl 프로필 이미지 URL
 */
public record UserProfileDetails(
    String nickname, String profileImageUrl, String profileImagePublicId) {}
