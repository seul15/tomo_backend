뽀모도로 집중 타이머와 To-do·학습 기록·회고·통계·알림을 하나의 흐름으로 연결하는 학습 몰입 지원 서비스 **TOMO**의 백엔드 저장소로, 기능별 업무 코드는 `apps:api`에서 관리하고 외부 시스템 연동은 `integrations` 모듈로 분리합니다.

## ⚙️ 기술 스택 (Tech Stack)

<div align="center">

### Backend & Infrastructure

<p>
<img src="https://img.shields.io/badge/Java_21-007396?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21">
<img src="https://img.shields.io/badge/Spring_Boot_3.5.16-6DB33F?style=for-the-badge&logo=springboot&logoColor=white" alt="Spring Boot 3.5.16">
<img src="https://img.shields.io/badge/Gradle_8.14.3-02303A?style=for-the-badge&logo=gradle&logoColor=white" alt="Gradle 8.14.3">
<img src="https://img.shields.io/badge/Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white" alt="Docker">
<img src="https://img.shields.io/badge/Google_Cloud-4285F4?style=for-the-badge&logo=googlecloud&logoColor=white" alt="Google Cloud">
</p>

### Database & Persistence

<p>
<img src="https://img.shields.io/badge/MySQL-4479A1?style=for-the-badge&logo=mysql&logoColor=white" alt="MySQL">
<img src="https://img.shields.io/badge/Spring_Data_JPA-6DB33F?style=for-the-badge&logo=spring&logoColor=white" alt="Spring Data JPA">
<img src="https://img.shields.io/badge/Flyway-CC0200?style=for-the-badge&logo=flyway&logoColor=white" alt="Flyway">
<img src="https://img.shields.io/badge/Redis-DC382D?style=for-the-badge&logo=redis&logoColor=white" alt="Redis">
<img src="https://img.shields.io/badge/Redisson-DC382D?style=for-the-badge" alt="Redisson">
</p>

### Auth & API Documentation

<p>
<img src="https://img.shields.io/badge/Spring_Security-6DB33F?style=for-the-badge&logo=springsecurity&logoColor=white" alt="Spring Security">
<img src="https://img.shields.io/badge/OAuth2-000000?style=for-the-badge" alt="OAuth2">
<img src="https://img.shields.io/badge/JWT-000000?style=for-the-badge&logo=jsonwebtokens&logoColor=white" alt="JWT">
<img src="https://img.shields.io/badge/OpenAPI-6BA539?style=for-the-badge&logo=openapiinitiative&logoColor=white" alt="OpenAPI">
<img src="https://img.shields.io/badge/Scalar-1A1A1A?style=for-the-badge" alt="Scalar">
</p>

### Real-time & Storage

<p>
<img src="https://img.shields.io/badge/WebSocket_%26_STOMP-0082C9?style=for-the-badge" alt="WebSocket and STOMP">
<img src="https://img.shields.io/badge/RabbitMQ-FF6600?style=for-the-badge&logo=rabbitmq&logoColor=white" alt="RabbitMQ">
<img src="https://img.shields.io/badge/Cloudinary-3448C5?style=for-the-badge&logo=cloudinary&logoColor=white" alt="Cloudinary">
<img src="https://img.shields.io/badge/Firebase_FCM-DD2C00?style=for-the-badge&logo=firebase&logoColor=white" alt="Firebase Cloud Messaging">
</p>

### Monitoring & Quality

<p>
<img src="https://img.shields.io/badge/Prometheus-E6522C?style=for-the-badge&logo=prometheus&logoColor=white" alt="Prometheus">
<img src="https://img.shields.io/badge/Grafana-F46800?style=for-the-badge&logo=grafana&logoColor=white" alt="Grafana">
<img src="https://img.shields.io/badge/Grafana_Loki-F46800?style=for-the-badge&logo=grafana&logoColor=white" alt="Grafana Loki">
<img src="https://img.shields.io/badge/JUnit_5-25A162?style=for-the-badge&logo=junit5&logoColor=white" alt="JUnit 5">
<img src="https://img.shields.io/badge/Testcontainers-2496ED?style=for-the-badge" alt="Testcontainers">
<img src="https://img.shields.io/badge/GitHub_Actions-2088FF?style=for-the-badge&logo=githubactions&logoColor=white" alt="GitHub Actions">
</p>

</div>

웹 MVP 핵심 기능(소셜 로그인·최초 가입 동의·프로필, 카테고리·To-do, 개인 집중 세션·복구·회고, 기간별 집중 통계, To-do·시스템 알림 및 FCM 웹 푸시)을 REST API(`/api/v1`) 기반으로 제공하며, 실시간 집중방(WebSocket/STOMP·RabbitMQ)·친구·같이 달리기·그룹·챌린지·랭킹 등 2차 기능과 3차 확장 기능은 단계적으로 확장합니다.

운영 배포 플랫폼은 GCP(Compute Engine·Cloud SQL for MySQL)를 기준으로 하며, 프로필 이미지 업로드·저장은 운영 GCS 및 로컬·개발 Cloudinary, 개발 환경은 GitHub Actions CI/CD와 Grafana Cloud(Prometheus·Loki) 모니터링 파이프라인으로 운영합니다.

## 🏗️ 백엔드 아키텍처 (Backend System Architecture)

HTTP 요청은 Controller에서 받아 Service·Facade에서 처리하며, JPA 저장 구현은 `apps:api`에 두고 Redis·파일 저장·메시징·푸시 연동은 `integrations` 모듈로 분리합니다.

개인 집중 세션은 MySQL을 원본으로 관리하고 Transactional Outbox를 통해 Redis 파생 캐시와 비동기 동기화합니다.

```mermaid
flowchart TD
    Client["웹 클라이언트"] -->|HTTP / REST API| Security["Spring Security / OAuth2 / JWT"]
    subgraph API["apps:api · Spring Boot"]
        Security --> Controller["Controller / HTTP DTO"]
        Controller --> Service["Service / Facade / 업무 모델"]
        Service --> Persistence["JPA Entity / Repository"]
        Docs["OpenAPI / Scalar"]
        Flyway["Flyway Migration (V1~V8)"]
        Metrics["Actuator / Micrometer / Logback"]
    end
    Persistence --> MySQL[(MySQL)]
    Flyway --> MySQL
    Service --> RedisModule["integrations:redis"]
    RedisModule --> Redis[(Redis / Redisson)]
    Service --> StorageModule["integrations:storage"]
    StorageModule --> Cloudinary["Cloudinary (local/dev)"]
    StorageModule --> GCS["Google Cloud Storage (prod)"]
    Service --> MessagingModule["integrations:messaging"]
    MessagingModule --> RabbitMQ["RabbitMQ"]
    MessagingModule --> FCM["Firebase Cloud Messaging"]
    Client <-->|"실시간 집중방 · 2차 기능"| WebSocket["WebSocket / STOMP"]
    WebSocket --- Service
    Metrics --> Alloy["Grafana Alloy / Prometheus"]
    Alloy --> Grafana["Grafana Cloud / Loki"]
```

## 🔐 인증 구조 (Authentication)

Google·Kakao 소셜 로그인은 OAuth Redirect 기반 Authorization Code 방식으로 처리하며, 가입 상태에 따라 최초 가입 전용 `Signup Token`(10분) 또는 `Access Token`(1시간)과 `Refresh Token`(7일)을 HttpOnly 쿠키 대신 응답 본문으로 발급합니다.

```text
1. 클라이언트가 Google 또는 Kakao 인가 코드를 전달해 소셜 로그인을 요청한다.
2. 서버가 소셜 인증을 검증해 가입 미완료 회원에게는 Signup Token을, 가입 완료 회원에게는 로그인 세션과 Access·Refresh Token을 발급한다.
3. 가입 미완료 회원은 필수 동의 3종(이용약관, 개인정보 수집·이용, 만 14세 이상 확인)과 닉네임·선택 프로필 이미지를 등록해 ACTIVE 상태로 전환한다.
4. 클라이언트가 보호된 API 요청의 Authorization 헤더에 Bearer Access Token을 전달하고, 서버가 토큰·로그인 세션·계정 상태를 검증한다.
5. Access Token 만료 시 Bearer Refresh Token으로 토큰을 회전 재발급(유효기간 7일 연장, 10초 이후 직전 토큰 재사용 탐지 시 세션 무효화)하며, 로그아웃·탈퇴 시 세션과 Refresh Token·브라우저 푸시 등록 정보를 폐기한다.
```

기능별 Controller는 `controller/docs`의 `*ApiDocs` 인터페이스를 구현해 문서 설명을 분리하며, 인증이 필요한 API에는 `OpenApiConfig`에 등록된 `bearerAuth`(`OpenApiConfig.BEARER_AUTH`, Access/Signup Token) 또는 `refreshBearerAuth`(`OpenApiConfig.REFRESH_BEARER_AUTH`, Refresh Token)를 `@SecurityRequirement`로 선언합니다.

## 🗄️ 데이터 처리 방식 (Database & Persistence)

| 구분 | 기술 | 역할 |
| --- | --- | --- |
| Main Database | MySQL | 사용자·소셜 인증·로그인 세션, 약관 버전·가입 동의 이력, 카테고리·To-do, 집중 세션·회차·구간·Outbox·회고, 알림 저장 |
| ORM | Spring Data JPA / Hibernate | 엔티티 매핑과 데이터 조회·저장 (`open-in-view: false`, `ddl-auto: none`) |
| Migration | Flyway | 테이블·인덱스·제약조건·초기 약관 데이터의 버전별 변경 관리 (`V1`~`V8`) |
| Cache / Lock | Redis / Redisson | Refresh Token 해시·재사용 탐지, 집중 세션 파생 캐시·복구 기한 관리 및 분산 락 |
| File Storage | Cloudinary · GCS | 프로필 이미지(JPEG·PNG·WebP 정적 이미지, 최대 5 MiB) 업로드·저장 및 미연결 이미지 정리 |
| Messaging / Push | RabbitMQ / Firebase FCM | To-do 예약 알림 웹 푸시 발송(FCM) 및 다중 서버 실시간 이벤트 전파 기반(RabbitMQ) |

스키마 마이그레이션은 `apps/api/src/main/resources/db/migration/`에서 `V1__init_schema.sql`부터 버전 순서대로 관리하며, `ddl-auto: none`으로 Hibernate의 자동 스키마 생성을 끄고 Flyway로만 변경 이력을 적용합니다.

이미 적용된 마이그레이션은 수정하지 않고 후속 버전 파일을 추가하며, To-do 삭제는 `deleted_at` 기반 Soft Delete로 처리해 과거 집중 기록의 연결 정보를 유지합니다.

개인 집중 세션은 계정당 활성 세션 1개와 마지막 정상 접속 확인 시각(`last_seen_at`) 기준 5분(300초) 복구 기한 정책을 적용하며, MySQL 원본과 Transactional Outbox(`focus_session_outbox`)를 단일 트랜잭션으로 저장한 뒤 Redis 파생 캐시로 동기화합니다.

## 🚀 배포 및 모니터링 (Deployment & Monitoring)

운영 배포 환경은 GCP(Compute Engine·Cloud SQL for MySQL)를 기준으로 설계되어 있으며, 개발 환경에서는 GitHub Actions CI/CD, systemd 기반 `tomo.service`, Grafana Cloud(Prometheus·Loki)와 Grafana Alloy 파이프라인을 구성해 운영합니다.

- **CI (`.github/workflows/ci.yml`)**: `develop`·`main` 브랜치의 PR 및 Push 시 테스트·ArchUnit·Spotless·SpotBugs·Checkstyle·JaCoCo 커버리지 검증(라인 80%, 분기 55%)과 실행 JAR(`tomo-service.jar`) 빌드를 자동 수행합니다.
- **Dev CD (`.github/workflows/dev-cd.yml`)**: `develop` 브랜치 CI 성공 시 검증된 JAR을 개발 서버로 배포하고 `/actuator/health` 헬스 체크를 수행하며, 기동 실패 시 직전 정상 버전으로 자동 롤백합니다.
- **로깅 · 메트릭**: `requestId` 기반 MDC 요청 추적과 민감정보(토큰·비밀번호·API 키) 마스킹을 적용해 `stdout → systemd journal → Grafana Alloy → Grafana Cloud Loki` 경로로 로그를 수집하며, 세부 운영 절차는 [로그 모니터링 가이드](docs/monitoring-logs.md)에서 관리합니다.

| 구성 요소 | 사용 기술 | 역할 |
| --- | --- | --- |
| 애플리케이션 서버 | Compute Engine / systemd (`tomo.service`) / Docker | Spring Boot 실행 JAR(`tomo-service.jar`) 실행 |
| 관계형 DB | Cloud SQL for MySQL (운영 목표) / Aiven MySQL (개발) | 영구 데이터 저장 및 TLS 연결 |
| 캐시 · 메시징 | Redis(Valkey) / RabbitMQ(CloudAMQP) | 토큰·집중 세션 파생 캐시 및 메시징 연동 |
| 파일 · 웹 푸시 | Cloudinary · GCS / Firebase Cloud Messaging | 프로필 이미지 저장 및 To-do 예약 웹 푸시 발송 |
| 지표 수집 · 대시보드 | Actuator / Micrometer / Prometheus / Grafana Cloud | 애플리케이션 상태·지표 수집 및 시각화 |
| 로그 수집 | Logback / systemd journal / Grafana Alloy / Loki | `requestId` 요청 추적 및 중앙 로그 조회 |
| CI/CD | GitHub Actions (`ci.yml`, `dev-cd.yml`) | 품질·커버리지 검증, 빌드, 자동 배포 및 롤백 |

## 🛠️ 개발 환경

- Java 21 (OpenJDK 21 LTS)
- Spring Boot 3.5.16, Spring MVC
- Gradle 8.14.3 (Wrapper 포함)
- Docker (로컬 MySQL·Redis·RabbitMQ 실행 및 Testcontainers 통합 테스트)
- 기본 브랜치: `develop` / 기본 패키지: `com.tomo`
- Spring Profile: `local`(`application-local.yaml`), `dev`(`application-dev.yaml`), `test`(`application-test.yaml`)

`JAVA_HOME`을 JDK 21 경로로 설정하고, IntelliJ에서는 루트 `settings.gradle`을 열어 Project SDK와 Gradle JVM을 Java 21, Gradle Distribution을 Wrapper로 지정합니다.

## 📂 프로젝트 구조

```text
backend/
├── apps/api/         # API 서버 실행 모듈 (인증·유저·카테고리·To-do·집중·회고·통계·알림)
├── integrations/     # storage(Cloudinary·GCS)·redis(Redis·Redisson)·messaging(RabbitMQ·FCM)
├── infra/            # monitoring(Grafana Alloy·journald)·docker·gcp 배포·운영 설정
├── gradle/wrapper/   # Gradle Wrapper
└── docs/             # 코드·명세·협업 규칙 및 로그 모니터링 가이드
```

`apps:api`에서 사용하는 Java 라이브러리 모듈인 `integrations:storage`, `integrations:redis`, `integrations:messaging`은 각각 파일 저장(Cloudinary·GCS), Redis 캐시·Redisson 분산 락, RabbitMQ·Firebase Admin SDK 연동을 담당합니다.

`infra`는 배포·모니터링 설정을 관리하는 디렉터리로 Gradle 모듈에 포함하지 않으며, 배치 앱은 필요해지는 시점에 추가합니다.

Spring 라이브러리와 JUnit·Mockito·AssertJ·Testcontainers의 버전은 루트 `build.gradle`에서 Spring Boot BOM을 공통 적용해 관리하되, 각 모듈에 같은 BOM 선언을 반복하거나 품질 검사 도구의 의존성에 적용하지 않습니다.

개별 버전을 지정하는 주요 라이브러리는 JJWT 0.13.0, springdoc Scalar 2.9.1, Redisson 3.52.0, Cloudinary 2.6.0, Firebase Admin 9.12.0, TwelveMonkeys WebP 3.15.3, Google Cloud Storage 2.75.0, ArchUnit 1.5.0입니다.

## ▶️ 서버 실행과 패키징

### Windows (PowerShell)

```powershell
# 서버 실행 (local 프로필)
$env:SPRING_PROFILES_ACTIVE="local"
.\gradlew.bat :apps:api:bootRun

# 실행 JAR 생성
.\gradlew.bat :apps:api:bootJar
```

### macOS·Linux

```bash
# 서버 실행 (local 프로필)
export SPRING_PROFILES_ACTIVE=local
./gradlew :apps:api:bootRun

# 실행 JAR 생성
./gradlew :apps:api:bootJar
```

서버는 기본 포트 `8080`에서 실행되며 `SERVER_PORT` 환경변수로 포트를 변경할 수 있고, 실행 JAR은 `apps/api/build/libs/tomo-service.jar`에 생성됩니다.

### 실행 전 준비

Docker 등으로 로컬 MySQL(`8.4.6`)·Redis(`7.4`)·RabbitMQ(`3.13`)를 실행한 뒤 `application-local.yaml`에서 참조하는 환경변수(`DB_*`, `REDIS_*`, `RABBITMQ_*`, `OPENAPI_ENABLED`, `MANAGEMENT_ENDPOINTS`, `CORS_ALLOWED_ORIGINS` 및 기능 검증 시 `GOOGLE_*`, `KAKAO_*`, `CLOUDINARY_*`, `FIREBASE_PROJECT_ID`, `GOOGLE_APPLICATION_CREDENTIALS`)를 실행 환경에 등록하되, 접속값과 비밀값은 저장소에 올리지 않습니다.

### 프로필 이미지 저장소

- `local`과 `dev`는 기존 `CLOUDINARY_*` 설정을 사용합니다. 로컬은 `tomo/local/profiles/`에 업로드하며 잔여 파일은 수동으로 정리합니다. 개발은 `tomo/profiles/`만 정리합니다. 전환 전에 로컬 DB에서 기존 개발 경로를 참조하는 테스트 데이터가 있는지 확인합니다.
- `prod`는 서울 리전의 비공개 버킷 이름을 `GCS_BUCKET_NAME`, 기존 기본 이미지의 객체명을 `GCS_DEFAULT_PROFILE_OBJECT`(예시 `tomo/defaults/default.png`)에 설정합니다. 기본 이미지는 배포 전에 해당 경로에 원본 형식으로 등록합니다. 사용자 이미지 경로는 `tomo/profiles/`입니다.
- GCS는 FCM 인증 파일과 독립적으로 Compute Engine VM에 연결된 서비스 계정을 사용합니다. 별도 키 파일 없이 버킷의 객체 생성·조회·목록·삭제 권한 및 서명 계정의 `iam.serviceAccounts.signBlob` 권한과 IAM Credentials API를 준비합니다. 공개 액세스 방지, 소프트 삭제 및 버전 관리 비활성 상태를 확인합니다.
- 운영 `profileImageUrl`은 V4 GET 서명 URL입니다. `GCS_SIGNED_URL_EXPIRATION` 기본값은 `1h`입니다. 만료 시 내 정보를 다시 조회하고 서명 장애로 값이 null이면 프론트 기본 이미지를 사용합니다. URL을 로그에 남기지 않습니다.
- IAM 서명은 인스턴스별 동시 16건, 응답 대기 3초로 제한합니다. 한도 초과나 서명 장애 시 URL은 null로 반환합니다. SDK의 재시도 중 취소가 지연되면 작업이 끝날 때까지 해당 슬롯을 유지합니다.
- 운영 검증은 테스트 계정으로 기본 이미지와 업로드 이미지를 표시한 뒤 서명 누락·만료 요청 거부, 이미지 교체·초기화·탈퇴 후 객체 삭제, 표시 요청의 `x-goog-custom-audit-purpose=profile-image-display` 및 감사 로그 필터를 확인합니다. 운영 데이터 이관 대상이 없음을 재확인하고 검증 후 운영 Cloudinary 설정만 제거합니다.

### 테스트 환경

테스트는 `application-test.yaml`과 `test` 프로필을 사용하며, Docker 엔진을 실행해 두면 Testcontainers가 테스트용 MySQL `8.4.6`(`tomo_test`)을 자동 생성하고 정리합니다.

커밋 전 자동 검사에도 Docker가 필요하며 첫 실행 시 이미지를 다운로드할 수 있습니다.

### API 문서와 상태 확인

- API 문서: `OPENAPI_ENABLED=true`로 활성화하며 OpenAPI는 `/v3/api-docs`, Scalar는 `/scalar`에서 제공 (로컬: `http://localhost:8080/scalar`)
- 상태 확인: `MANAGEMENT_ENDPOINTS`로 노출 대상 지정 (예: `health` 또는 `health,prometheus`, 로컬: `http://localhost:8080/actuator/health`)

Scalar와 OpenAPI 문서의 GET 요청은 인증 없이 접근할 수 있으며, 그 외 엔드포인트는 Spring Security의 접근 정책을 따릅니다.

Scalar 화면의 제목(`TOMO API`), 라이트 모드 Latte·다크 모드 Mocha 테마 및 파비콘은 `ScalarConfig`, `scalar/catppuccin.css`, `scalar/favicon.png`에서 관리합니다.

## ✅ 커밋 전 자동 검사

클론한 저장소마다 JDK 21 환경에서 한 번 실행해 Git 훅을 활성화합니다.

### Windows (PowerShell)

```powershell
.\gradlew.bat installGitHooks
```

### macOS·Linux

```bash
sh gradlew installGitHooks
```

설치 후에는 `git commit` 전에 `.githooks/pre-commit`이 전체 Java 모듈의 `check`를 자동 실행하며, 테스트·ArchUnit·Spotless·SpotBugs·Checkstyle 중 하나라도 실패하면 커밋을 중단합니다.

Checkstyle은 테스트의 Javadoc을 검사하지 않으며 로컬 기본 실행에서는 JaCoCo 계측과 보고서 생성이 비활성화되어 있습니다.

설치 명령은 해당 클론의 `core.hooksPath`를 `.githooks`로 설정하고 Gradle JVM 경로를 `tomo.hookJavaHome`에 저장하므로, IDE에서도 같은 JVM으로 검사할 수 있으며 JDK 경로가 바뀌면 설치 명령을 다시 실행합니다.

검사는 현재 작업 트리 전체를 대상으로 하므로, 부분 스테이징한 파일은 커밋할 내용과 작업 트리의 차이를 함께 확인합니다.

로컬 훅은 `--no-verify`로 건너뛸 수 있으나, PR 및 브랜치 Push 시 GitHub Actions CI에서 전체 품질 검사와 커버리지 검증이 다시 실행됩니다.

## 🔍 수동 검사 및 포맷 수정

커밋 전에 미리 검사하거나 오류를 수정할 때는 아래 명령을 직접 실행하며, 자동 훅과 수동 `check` 모두 코드를 수정하지 않고 검사만 수행합니다.

### Windows (PowerShell)

```powershell
# 전체 검사
.\gradlew.bat check

# 커버리지 포함 전체 검사 (라인 80% · 분기 55%)
.\gradlew.bat -Pcoverage=true check jacocoTestReport

# Java 포맷 자동 수정
.\gradlew.bat spotlessApply

# 아키텍처 테스트만 실행
.\gradlew.bat :apps:api:test --tests 'com.tomo.architecture.ArchitectureTest'
```

### macOS·Linux

```bash
# 전체 검사
./gradlew check

# 커버리지 포함 전체 검사 (라인 80% · 분기 55%)
./gradlew -Pcoverage=true check jacocoTestReport

# Java 포맷 자동 수정
./gradlew spotlessApply

# 아키텍처 테스트만 실행
./gradlew :apps:api:test --tests 'com.tomo.architecture.ArchitectureTest'
```

포맷 오류는 `spotlessApply`로 수정한 뒤 변경 파일을 다시 스테이징해 커밋하고, 다른 검사에서 실패하면 오류 메시지와 아래 보고서를 확인해 수정합니다.

### 검사 결과 확인

검사 결과는 각 모듈의 `build/reports/`에서 확인할 수 있으며, 소스나 테스트가 없으면 해당 검사와 보고서 생성을 건너뛸 수 있습니다.

| 도구 | 보고서 경로 (모듈 기준) |
| --- | --- |
| 테스트·ArchUnit | `build/reports/tests/test/index.html` |
| Checkstyle | `build/reports/checkstyle/main.html`, `test.html` |
| SpotBugs | `build/reports/spotbugs/main.html`, `test.html` |
| JaCoCo | `build/reports/jacoco/test/html/index.html` |

CI에서는 `-Pcoverage=true check jacocoTestReport`로 전체 모듈 합산 코드 줄(LINE) 커버리지 80% 이상, 조건 분기(BRANCH) 커버리지 55% 이상을 검증합니다.

## 📦 제공 항목

- GitHub Issue Forms
- Pull Request Template
- GitHub Label 초기화 스크립트
- Commit & Branch Convention
- GitHub Workflow (CI · Dev CD · Coverage Comment)

## 🤝 Conventions

프로젝트에서 사용하는 협업 정책과 가이드는 `docs/`에서 확인할 수 있습니다.

- [Convention](docs/CONVENTION.md)
- [Workflow](docs/WORKFLOW.md)
- [Labels](docs/LABELS.md)
- [코드 규칙](docs/code-rules/README.md)
- [명세 원본 규칙](docs/code-rules/specification.md)
- [로그 모니터링 가이드](docs/monitoring-logs.md)

템플릿으로 새 저장소를 생성한 뒤 Label은 별도로 초기화해야 합니다.

```bash
./scripts/setup-labels.sh
```

Windows PowerShell에서는 다음 스크립트를 사용할 수 있습니다.

```powershell
.\scripts\setup-labels.ps1
```

## 📚 참고자료 (Reference)

- [Spring Boot 공식 문서](https://docs.spring.io/spring-boot/)
- [Spring Security 공식 문서](https://docs.spring.io/spring-security/reference/)
- [Spring Data JPA 공식 문서](https://docs.spring.io/spring-data/jpa/reference/)
- [Flyway 공식 문서](https://documentation.red-gate.com/flyway)
- [Scalar Spring Boot 문서](https://scalar.com/docs-for/spring-boot)
- [Cloudinary 공식 문서](https://cloudinary.com/documentation)
- [Firebase Cloud Messaging 문서](https://firebase.google.com/docs/cloud-messaging)
- [Google Cloud 공식 문서](https://cloud.google.com/docs)
- [Prometheus 공식 문서](https://prometheus.io/docs/introduction/overview/)
- [Grafana 공식 문서](https://grafana.com/docs/grafana/latest/)

## 💁 팀원 소개 (Team Members)

<table align="center">
  <tr>
    <td align="center" width="320">
      <a href="https://github.com/WhiteBin-bin">
        <img src="https://github.com/WhiteBin-bin.png" width="120" height="120" alt="백현빈"/>
        <br/>
        <b>백현빈</b>
      </a>
      <br/><br/>
      DB 마이그레이션 · 배포 · 모니터링<br/>
      카테고리 · To-do 기능 개발<br/>
      집중 세션 · 집중 회고 기능 개발
    </td>
    <td align="center" width="320">
      <a href="https://github.com/seul15">
        <img src="https://github.com/seul15.png" width="120" height="120" alt="이슬"/>
        <br/>
        <b>이슬</b>
      </a>
      <br/><br/>
      인증 · 유저 기능 개발<br/>
      알림 · FCM 웹 푸시 기능 개발<br/>
      기간별 집중 통계 기능 개발
    </td>
  </tr>
</table>
