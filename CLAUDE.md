# CLAUDE.md

Kkachi 레포에서 작업하는 Claude Code 를 위한 안내입니다.

## 프로젝트

Kkachi 는 Postfix + Dovecot 의 핵심 구조(SMTP 수신, Maildir 저장, POP3, 큐 · 외부 전달, 제출 · 인증)를
Java 로 다시 만드는 **학습용 미니 메일서버**입니다. 운영용이 아닙니다.

## 먼저 읽을 문서

1. `docs/PROJECT_BRIEF.md` — 목표, 버전별 완료 기준, 하지 않을 것, 원칙, 열린 질문
2. `docs/references.md` — 구현 근거가 되는 RFC
3. `docs/notes/` — 사용자가 공부한 메일서버 · systemctl 정리 노트 (배경 지식)

## 작업 방식

- superpowers 워크플로를 따릅니다: brainstorming → 설계 문서 승인 → writing-plans → TDD 로 구현 → 리뷰.
- **한 번에 한 버전만** 설계합니다. v0.1 ~ v0.4 는 완료. 브리프에 정한 버전은 모두 끝났고, 다음 버전은 사용자와 새로 정합니다.
- 브리프의 "결정됨" 항목은 바꾸지 말고, "열린 질문" 은 brainstorming 에서 사용자와 함께 정합니다.
- 브리프와 다르게 가야 할 이유가 생기면 구현 전에 사용자에게 먼저 묻습니다.

## 반드시 지킬 규칙

- SMTP · POP3 프로토콜을 대신 구현해 주는 라이브러리를 쓰지 않습니다. (직접 구현이 프로젝트의 목적)
- 기본 바인드 주소는 `127.0.0.1` 입니다. `0.0.0.0` 은 사용자가 명시적으로 설정할 때만 씁니다.
- 기본 포트는 관리자 권한이 필요 없는 번호를 씁니다. (SMTP 2525, POP3 1110, 제출 2587)
- 내 도메인이 아닌 수신자를 인증 없이 받으면 안 됩니다. 오픈 릴레이 방지가 모든 기능보다 우선입니다.
- 실제 외부 메일 주소로 메일을 보내는 코드나 테스트를 만들지 않습니다.
  외부 전달 테스트는 로컬 DNS 를 쓰는 Docker 네트워크나 가짜 DNS 로 합니다.
- 기능마다 실패하는 테스트를 먼저 씁니다. 프로토콜 동작은 실제 소켓을 여는 통합 테스트로 확인합니다.
- 응답 코드와 동작에는 근거가 되는 RFC 절을 주석으로 남깁니다.

## 표기 규칙

- 문서와 커밋 본문은 한국어, 코드 식별자와 코드 주석은 영어.
- 커밋 메시지는 Conventional Commits (`feat:`, `fix:`, `docs:`, `test:`, `refactor:`, `chore:`).
- 버전을 마칠 때 `CHANGELOG.md`, README 로드맵 체크박스, README "빠른 시작" 을 갱신합니다.

## 빌드와 구조 (v0.1 ~ v0.3 에서 결정됨)

- 빌드: Gradle wrapper + Kotlin DSL. 공통 설정은 `buildSrc` 의 `kkachi.java-conventions` 플러그인 (`-Xlint:all -Werror`).
  `./gradlew build` (Windows: `.\gradlew.bat build`) 가 모든 테스트를 돌립니다.
- Java 25 (Temurin). 연결마다 가상 스레드 하나, 블로킹 I/O.
- 모듈: `kkachi-common` → `kkachi-store` → `kkachi-smtp` / `kkachi-pop3` / `kkachi-queue` → `kkachi-server` (오른쪽이 왼쪽에 의존).
  `kkachi-smtp` 와 `kkachi-queue` 는 서로를 모릅니다. 받는 사람을 Maildir 과 큐로 나누는 `RoutingStore` 는 `kkachi-server` 에 있습니다.
  SMTP 테스트 도우미(`SmtpTestClient`, `SmtpServerFixture`)는 `kkachi-smtp` 의 testFixtures (TLS 시험용 `TestTls` 도 여기),
  POP3 테스트 도우미(`Pop3TestClient`, `Pop3ServerFixture`)는 `kkachi-pop3` 의 testFixtures,
  큐 테스트 도우미(`FakeMxResolver`, `ScriptedSmtpServer`, `RecordingTransport`)는 `kkachi-queue` 의 testFixtures 에 있습니다.
- 테스트: JUnit Jupiter + AssertJ.
- CI: `.github/workflows/build.yml` (GitHub Actions, `./gradlew build`). push 와 PR 마다 돕니다.
- `./gradlew dockerTest` 는 Docker 두 동네 시험(`docker/`)입니다. Docker 엔진과 `PATH` 의 Java 21 이상이 필요하고 `build` · `check` 에는 들어가지 않습니다.
- 실행 jar `kkachi-server/build/libs/kkachi-server.jar` 는 의존 모듈을 모두 담은 단일 jar 입니다 (Docker 이미지가 이것을 복사).
- 자세한 결정 근거: `docs/superpowers/specs/2026-12-17-v0.1-smtp-maildir-design.md`, `docs/superpowers/specs/2026-12-18-v0.2-pop3-design.md`,
  `docs/superpowers/specs/2026-12-18-v0.3-queue-relay-design.md`,
  `docs/superpowers/specs/2026-12-20-v0.4-submission-auth-tls-design.md`

## GitHub 레포

- 주소: https://github.com/jomin4/kkachi (public). push 는 사용자가 요청할 때만 합니다.
- 버전을 마치면 태그 `vX.Y.Z` 와 GitHub 릴리스(본문은 CHANGELOG 의 해당 절)를 만듭니다. README 의 릴리스 배지가 최신 릴리스를 읽습니다.
- 레포 주인이 직접 할 곳: Settings → Social preview 에 `assets/banner.png` 업로드
