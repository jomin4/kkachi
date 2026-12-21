# 기여 안내

Kkachi 에 관심을 가져 주셔서 고맙습니다. 이 프로젝트는 메일서버 구조를 배우기 위한 학습용 프로젝트입니다.

## 시작하기 전에

- [프로젝트 브리프](docs/PROJECT_BRIEF.md) 의 "하지 않을 것" 과 "원칙" 을 먼저 읽어 주세요.
- 새 기능은 이슈로 먼저 제안해 주세요. 범위 밖의 기능은 정중히 거절될 수 있습니다.

## 개발 환경

- Java 25 (Temurin 권장). 빌드는 Gradle wrapper 로 하므로 Gradle 을 따로 설치할 필요는 없습니다.
- 빌드와 테스트: `./gradlew build` (Windows PowerShell 은 `gradlew.bat build`). 컴파일러 경고도 오류로 취급합니다.
- 모듈은 5개이고 의존 방향은 `kkachi-common` ← `kkachi-store` ← `kkachi-smtp` / `kkachi-pop3` ← `kkachi-server` 한 방향입니다.
  `kkachi-common` 은 메일 주소 · 사용자 목록 · 비밀번호 해시와 줄 읽기 · TCP 서버 뼈대 같은 공통 코드,
  `kkachi-store` 는 `MailStore`(저장)와 `MailboxStore`(읽기), Maildir 구현,
  `kkachi-smtp` 는 SMTP 세션, `kkachi-pop3` 는 POP3 세션, `kkachi-server` 는 설정 · 로그를 맡고 모두를 엮는 실행 진입점입니다.
  `kkachi-smtp` 와 `kkachi-pop3` 는 서로를 모릅니다. 역방향 의존은 두지 않습니다.
  런타임 외부 의존성은 없고, 테스트에만 JUnit Jupiter 와 AssertJ 를 씁니다.

수동 확인에 쓰는 도구와 운영체제별 준비 사항입니다.

| 도구 | 필요한 버전 | Windows 에서 |
|---|---|---|
| `swaks` | v0.1 ~ (v0.4 는 `-tls` 지원 버전) | Perl 스크립트라 WSL 또는 Docker 로 실행하는 것이 가장 간단합니다 |
| Thunderbird | v0.2 ~ | 그대로 설치. v0.4 제출 확인은 `docker/compose.thunderbird.yaml` 로 (README 참고) |
| Docker | v0.3 ~ (필수) | Docker Desktop (WSL 2 백엔드) |
| `nc` / `telnet` | 선택 | WSL 의 `nc`, 또는 "Telnet 클라이언트" Windows 기능 |

- 저장소는 `.gitattributes` 로 줄 끝을 LF 로 맞춥니다. SMTP · POP3 대화를 담은 테스트 픽스처(`fixtures/`, `testdata/`, `*.eml`)는 CRLF 가 그대로 유지되도록 변환하지 않습니다.

## 브랜치와 커밋

- `main` 에서 기능 브랜치를 만듭니다. 예: `feat/smtp-data-command`
- 커밋 메시지는 [Conventional Commits](https://www.conventionalcommits.org/) 를 따릅니다.

| 접두어 | 쓰임 |
|---|---|
| `feat:` | 새 기능 |
| `fix:` | 버그 수정 |
| `test:` | 테스트 추가 · 수정 |
| `docs:` | 문서 |
| `refactor:` | 동작 변화 없는 구조 개선 |
| `chore:` | 빌드 · 설정 |

## PR 체크리스트

- 실패하는 테스트를 먼저 쓰고 구현했나요?
- 프로토콜 동작은 실제 소켓을 여는 통합 테스트로 확인했나요?
- 응답 코드 · 동작에 근거 RFC 절을 주석으로 남겼나요?
- 오픈 릴레이가 생기지 않나요?
- 문서(README, CHANGELOG)를 함께 고쳤나요?

## 코드 규칙

- 코드 식별자와 주석은 영어, 문서는 한국어로 씁니다.
- 프로토콜 처리는 라이브러리 없이 직접 구현합니다.
