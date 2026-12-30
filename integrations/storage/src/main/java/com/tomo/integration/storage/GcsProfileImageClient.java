package com.tomo.integration.storage;

import com.google.api.gax.paging.Page;
import com.google.auth.ServiceAccountSigner;
import com.google.auth.oauth2.ComputeEngineCredentials;
import com.google.cloud.http.HttpTransportOptions;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.HttpMethod;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageException;
import com.google.cloud.storage.StorageOptions;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** 비공개 운영 버킷에 사용자 이미지를 저장하고 표시용 GET 요청에만 서명한다. */
public final class GcsProfileImageClient
    implements ProfileImageClient, ProfileImageClient.Signer, AutoCloseable {
  private static final String PREFIX = "tomo/profiles/";
  private static final Pattern USER_IMAGE =
      Pattern.compile(PREFIX + "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.(?:jpg|png|webp)");
  private static final Map<String, String> DISPLAY_QUERY =
      Map.of("x-goog-custom-audit-purpose", "profile-image-display");
  private static final Duration SIGN_TIMEOUT = Duration.ofSeconds(3);
  static final int MAX_SIGNING_TASKS = 16;
  private final Semaphore signSlots = new Semaphore(MAX_SIGNING_TASKS);
  private final Duration signTimeout;
  private final Storage storage;
  private final String bucket;
  private final String defaultObject;
  private final long expirationSeconds;

  /**
   * 운영 VM의 기본 인증 정보를 사용한다. 별도 개인키를 읽지 않는다.
   *
   * @param bucket 프로필 전용 버킷
   * @param defaultObject 기본 이미지 객체명
   * @param expiration 서명 유효 기간
   * @return 운영 이미지 저장소
   */
  public static GcsProfileImageClient create(
      String bucket, String defaultObject, Duration expiration) {
    validateSettings(bucket, defaultObject, expiration);
    return new GcsProfileImageClient(vmOptions().getService(), bucket, defaultObject, expiration);
  }

  static StorageOptions vmOptions() {
    return StorageOptions.newBuilder()
        // FCM에 지정된 키 파일과 무관하게 운영 VM에 연결된 계정을 사용한다.
        .setCredentials(ComputeEngineCredentials.create())
        .setTransportOptions(
            HttpTransportOptions.newBuilder().setConnectTimeout(3000).setReadTimeout(5000).build())
        .build();
  }

  GcsProfileImageClient(Storage storage, String bucket, String defaultObject, Duration expiration) {
    this(storage, bucket, defaultObject, expiration, SIGN_TIMEOUT);
  }

  GcsProfileImageClient(
      Storage storage,
      String bucket,
      String defaultObject,
      Duration expiration,
      Duration signTimeout) {
    validateSettings(bucket, defaultObject, expiration);
    this.signTimeout = signTimeout;
    this.storage = storage;
    this.bucket = bucket;
    this.defaultObject = defaultObject;
    this.expirationSeconds = expiration.toSeconds();
  }

  private static void validateSettings(String bucket, String defaultObject, Duration expiration) {
    if (bucket.isBlank()
        || !bucket.equals(bucket.trim())
        || bucket.contains("/")
        || !defaultObject.matches("tomo/defaults/[a-zA-Z0-9_-]+\\.(?:png|jpg|jpeg|webp)")
        || expiration.toSeconds() < 1
        || expiration.compareTo(Duration.ofDays(7)) > 0) {
      throw new IllegalArgumentException("프로필 이미지 저장소 설정을 확인해주세요.");
    }
  }

  @Override
  public UploadedImage upload(byte[] bytes, String contentType) throws IOException {
    String extension =
        switch (contentType) {
          case "image/jpeg" -> ".jpg";
          case "image/png" -> ".png";
          case "image/webp" -> ".webp";
          default -> throw new IOException("지원하지 않는 이미지 형식입니다.");
        };
    String key = PREFIX + UUID.randomUUID() + extension;
    BlobInfo info =
        BlobInfo.newBuilder(bucket, key)
            .setContentType(contentType)
            .setCacheControl("private, no-store")
            .build();
    storage.create(info, bytes, Storage.BlobTargetOption.doesNotExist());
    return new UploadedImage(null, key);
  }

  @Override
  public String signUrl(String publicId) throws IOException {
    if (publicId != null && !isUserImage(publicId)) {
      throw new IOException("허용되지 않은 프로필 이미지 경로입니다.");
    }
    BlobInfo info =
        BlobInfo.newBuilder(bucket, publicId == null ? defaultObject : publicId).build();
    // IAM 서명은 Storage의 HTTP 타임아웃을 사용하지 않는다. 지연된 작업을 무제한 쌓지 않는다.
    if (!signSlots.tryAcquire()) {
      throw new IOException("프로필 이미지 서명 처리 한도 초과", new RejectedExecutionException());
    }
    FutureTask<String> task = new FutureTask<>(() -> sign(info));
    try {
      Thread.startVirtualThread(
          () -> {
            try {
              task.run();
            } finally {
              // SDK가 인터럽트를 늦게 처리해도 종료 전에는 슬롯을 재사용하지 않는다.
              signSlots.release();
            }
          });
    } catch (RuntimeException | Error failure) {
      signSlots.release();
      throw failure;
    }
    try {
      return task.get(signTimeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException exception) {
      task.cancel(true);
      Thread.currentThread().interrupt();
      throw new IOException("프로필 이미지 서명 대기 중단", exception);
    } catch (TimeoutException exception) {
      task.cancel(true);
      throw new IOException("프로필 이미지 서명 시간 초과", exception);
    } catch (ExecutionException exception) {
      Throwable cause = exception.getCause();
      if (cause instanceof ServiceAccountSigner.SigningException
          || cause instanceof StorageException) {
        throw new IOException("프로필 이미지 서명 요청 실패", cause);
      }
      // ComputeEngineCredentials.getAccount()는 메타데이터 통신 오류를 RuntimeException으로 감싼다.
      if (cause.getClass() == RuntimeException.class
          && cause.getCause() instanceof IOException metadata) {
        throw new IOException("VM 서비스 계정 조회 실패", metadata);
      }
      if (cause instanceof RuntimeException unexpected) {
        throw unexpected;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IOException("프로필 이미지 서명 실패", cause);
    }
  }

  private String sign(BlobInfo info) {
    return storage
        .signUrl(
            info,
            expirationSeconds,
            TimeUnit.SECONDS,
            Storage.SignUrlOption.withV4Signature(),
            Storage.SignUrlOption.httpMethod(HttpMethod.GET),
            Storage.SignUrlOption.withQueryParams(DISPLAY_QUERY))
        .toExternalForm();
  }

  @Override
  public void close() throws Exception {
    storage.close();
  }

  @Override
  public void delete(String publicId) {
    deleteObject(publicId, null);
  }

  @Override
  public void deleteListed(Asset asset) {
    deleteObject(asset.publicId(), asset.generation());
  }

  private void deleteObject(String key, Long generation) {
    if (!isUserImage(key)) {
      throw new IllegalArgumentException("프로필 이미지 삭제 범위를 벗어났습니다.");
    }
    BlobId id = BlobId.of(bucket, key);
    if (generation == null) {
      storage.delete(id);
    } else {
      storage.delete(id, Storage.BlobSourceOption.generationMatch(generation));
    }
  }

  @Override
  public AssetPage list(String nextCursor) {
    List<Storage.BlobListOption> options = new ArrayList<>();
    options.add(Storage.BlobListOption.prefix(PREFIX));
    options.add(Storage.BlobListOption.pageSize(500));
    if (nextCursor != null && !nextCursor.isBlank()) {
      options.add(Storage.BlobListOption.pageToken(nextCursor));
    }
    Page<Blob> page = storage.list(bucket, options.toArray(Storage.BlobListOption[]::new));
    List<Asset> assets = new ArrayList<>();
    for (Blob blob : page.getValues()) {
      if (isUserImage(blob.getName())) {
        assets.add(
            new Asset(
                blob.getName(),
                blob.getCreateTimeOffsetDateTime().toInstant(),
                blob.getGeneration()));
      }
    }
    return new AssetPage(assets, page.getNextPageToken());
  }

  private static boolean isUserImage(String key) {
    return key != null && USER_IMAGE.matcher(key).matches();
  }
}
