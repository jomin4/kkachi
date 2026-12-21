# Changelog

이 프로젝트의 주요 변경 사항을 기록합니다.
형식은 [Keep a Changelog](https://keepachangelog.com/ko/1.1.0/) 를, 버전은 [Semantic Versioning](https://semver.org/lang/ko/) 을 따릅니다.

## [Unreleased]

## [0.4.0] - 2026-12-21

### Added

- 제출 포트 (`submission_port`, 기본 2587): 같은 smtpd 를 제출 설정으로 한 번 더 띄움 (Postfix `master.cf` 의 submission). 받기 포트(2525)의 동작은 v0.3 그대로
- `STARTTLS` (RFC 3207): JSSE 로 직접 구현, TLS 1.2 · 1.3 만 허용. 인증서는 `keytool` 로 만든 PKCS12 (`smtpd_tls_keystore`)
- `AUTH PLAIN` · `AUTH LOGIN` (RFC 4954, RFC 4616): TLS 연결 뒤에만 허용, 비밀번호 검사는 v0.2 의 `Authenticator`
- 보낸 사람 검사: 로그인한 본인 주소(대소문자 무시)가 아닌 `MAIL FROM` 은 `553 5.7.1`. 로그인한 사용자는 다른 도메인 앞 메일도 v0.3 큐로 보낼 수 있음
- `Received:` 헤더의 `with ESMTPS` · `ESMTPSA`
- 설정 키 `submission_port`, `smtpd_tls_keystore`, `smtpd_tls_keystore_password`. 키스토어가 없으면 제출 포트는 꺼진 채 시작 (`submission disabled: ...` 로그)
- Docker 시험 확인 6 · 7 (제출 포트 로그인 · 전달, 받기 포트 거절 유지). 확인 4 의 대기 시간은 150초로 늘림
- Thunderbird 수동 확인용 `docker/compose.thunderbird.yaml` (포트는 `127.0.0.1` 에만 공개)
- 테스트 도우미 `TestTls` (`kkachi-smtp` 의 testFixtures)
- README 빠른 시작에 제출 포트 켜기 (STARTTLS 인증서 만들기), Docker 절에 확인 6 · 7 과 Thunderbird 안내, 설정 표에 v0.4 키 추가

### Security

- TLS 1.2 이상만 허용 (RFC 8996, RFC 8314)
- 비밀번호 · AUTH base64 · 키스토어 비밀번호는 로그, 오류 메시지, 응답, `toString()` 에 나오지 않음
- 로그인 3회 실패하면 연결을 끊음
- 암호화(STARTTLS) 전에는 `AUTH` 를 받지 않음

## [0.3.0] - 2026-12-19

### Added

- 다른 도메인으로 보내기: `mynetworks` (기본 `127.0.0.1/32, ::1/128`) 에서 온 클라이언트만 다른 도메인 앞 메일을 맡길 수 있음. 그 밖은 v0.1 그대로 `554 5.7.1 Relay access denied`
- `mynetworks` 에 `0.0.0.0/0` · `::/0` 처럼 모든 주소를 덮는 값을 쓰면 시작 오류 (오픈 릴레이 방지), 비워 두면 아무도 중계 못 함
- 새 모듈 `kkachi-queue`: 폴더 큐 (`tmp` · `body` · `incoming` · `active` · `deferred`), 상태 변경은 봉투 파일 이름 바꾸기 한 번
- 큐 관리자 (`qmgr`): 가상 스레드로 배달, 동시 배달 수 상한 `default_process_limit`, `queue_run_delay` 마다 `deferred/` 를 훑음
- MX 조회 (JDK 내장 JNDI DNS, 새 의존성 없음): 우선순위 순서, MX 가 없으면 A 레코드, Null MX (RFC 7505) 는 즉시 반송
- SMTP 클라이언트: 받는 사람별 결과, 여러 줄 응답과 확장 상태 코드 없는 응답 해석, `EHLO` 거절 시 `HELO`, `BODY=8BITMIME` 전달
- 4xx 는 `minimal_backoff_time` (기본 300s) 부터 두 배씩 상한 `maximal_backoff_time` (기본 4000s) 까지 재시도, `maximal_queue_lifetime` (기본 5d) 을 넘기면 반송
- 5xx · 기간 초과는 DSN 반송 메일 (RFC 3464, `multipart/report` 세 칸, `Final-Recipient` · `Status`). 봉투 보낸 사람 `<>`, 보낸 사람이 빈 메일은 반송하지 않음
- `Received:` 헤더가 `hopcount_limit` (기본 50) 개 이상이거나 MX 가 자기 자신이면 루프로 보고 반송
- 재시작 때 큐 정리: `active/` 에 남은 봉투는 `incoming/` 으로 되돌려 다시 배달, `tmp/` 비우기, 주인 없는 본문 지우기
- 내 도메인과 다른 도메인이 섞인 메일은 Maildir 과 큐 양쪽 저장이 모두 끝나야 `250`. 큐 확정이 실패하면 Maildir 사본을 지우고 `451`
- Postfix 모양의 큐 로그 (`qmgr: {id}: from=<...>`, `smtp: {id}: to=<...>, relay=..., status=...`, `bounce: ...`)
- 설정 키 `mynetworks`, `queue_directory`, `minimal_backoff_time`, `maximal_backoff_time`, `maximal_queue_lifetime`, `queue_run_delay`, `smtp_client_port`, `default_process_limit`, `hopcount_limit`
- Docker 두 동네 시험 (`docker/`, `./gradlew dockerTest`): 내부 전용 Docker 네트워크에서 가짜 DNS (CoreDNS, `.test` 만 답함) 로 a.test · b.test 가 서로 메일을 주고받는지 확인. `build` · `check` 에는 들어가지 않음
- 큐 테스트 도우미 (`FakeMxResolver`, `ScriptedSmtpServer`, `RecordingTransport`) 를 `kkachi-queue` 의 testFixtures 로 제공
- README 빠른 시작에 `mynetworks` 설명과 Docker 두 동네 수동 안내, 설정 표에 v0.3 키 추가
- 참고 자료에 RFC 6522, RFC 3463 (반송 Status), RFC 7505, RFC 3834, RFC 6152 추가

### Changed

- 큐 번호 생성기 `QueueIds` 와 `MessageWriter` 를 `kkachi-common` 으로 옮김
- 다른 도메인 큐 몫의 받는 사람이 여럿이면 `for` 없는 `Received:` 헤더를 붙임 (Postfix 와 같은 방식)
- `SmtpServerFixture` 의 기본 `mynetworks` 는 빈 값 (v0.1 의 "다른 도메인은 554" 테스트가 그대로 통과)

## [0.2.0] - 2026-12-18

### Added

- POP3 서버 (기본 `127.0.0.1:1110`): `USER`, `PASS`, `STAT`, `LIST`, `RETR`, `DELE`, `RSET`, `NOOP`, `QUIT`, 그리고 `UIDL`, `CAPA`
- `DELE` 한 메일은 `QUIT` 뒤에만 실제로 삭제. 끊김 · 시간 초과 · 서버 종료 때는 지우지 않음
- 로그인 때 `new/` 의 메일을 `cur/` 로 옮기고 파일 이름에 빈 꼬리표 `2,` 를 붙임. 구분자는 OS 별 (Windows `;`, 그 밖 `:`)
- 같은 메일함에 두 번째 로그인은 `-ERR [IN-USE]`. 로그인 실패는 2초 지연, 3번 실패하면 연결 종료
- 사용자 파일의 비밀번호 칸 `{PBKDF2-SHA256}` 해시와 `java -jar kkachi-server.jar pw` 명령. 칸이 비어 있으면 메일은 받지만 로그인은 못 함
- 설정 키 `pop3_port`, `pop3_timeout`, `maildir_info_separator`
- 새 모듈 `kkachi-pop3`. 줄 읽기와 TCP 서버 뼈대를 `kkachi-common` 으로 옮겨 SMTP 와 POP3 가 함께 씀
- 서버가 SMTP 와 POP3 를 함께 실행하고 함께 종료. 시작 로그에 `pop3=` 추가
- README 빠른 시작에 `nc` POP3 대화 예시, Thunderbird 설정, `pw` 사용법 추가
- 참고 자료에 RFC 2449, RFC 3206 추가

### Changed

- 예제 `config/users` 의 alice · bob 에 시험용 비밀번호 해시를 넣음 (postmaster 는 비워 둠)
- v0.1 사용자 파일은 수정 없이 계속 유효

## [0.1.0] - 2026-12-17

### Added

- SMTP 수신 (기본 `127.0.0.1:2525`): `EHLO`/`HELO`, `MAIL FROM`, `RCPT TO`, `DATA`, `RSET`, `NOOP`, `QUIT`, 명령 순서 오류 `503`, 크기 초과 `552`
- `EHLO` 확장 `SIZE`, `8BITMIME`, `ENHANCEDSTATUSCODES`
- 본문의 맨 CR · 맨 LF 거부 `550 5.6.0`, 한 메일의 수신자 수 제한 `452 4.5.3`, `VRFY` 는 사용자 존재를 밝히지 않고 `252`
- 입력이 없으면 `smtpd_timeout` 뒤 `421 4.4.2` 로 연결 종료, `smtpd_timeout` 에 `s` · `m` · `h` 접미사 허용
- 정상 종료: 열린 세션에 `421 4.3.2` 를 보내고 닫음. 진행 중인 배달은 끝까지 마치고 그 `250` 다음에 `421` 을 보냄
- 오픈 릴레이 방지: 내 도메인이 아닌 수신자는 `554 5.7.1 Relay access denied`, 없는 사용자는 `550`
- Maildir 두 단계 저장 (`tmp/` → fsync → `new/`), 받은 메일에 `Return-Path:` · `Received:` 헤더 추가
- 설정 파일 `config/kkachi.conf` (Postfix `main.cf` 식) 와 사용자 파일 `config/users` (Dovecot passwd-file 식)
- maillog 식 로그 (연결 · 명령 · 저장 결과), 선택적 파일 로그
- Gradle 멀티 모듈 구성 (`kkachi-common` · `kkachi-store` · `kkachi-smtp` · `kkachi-server`)과 GitHub Actions CI 워크플로 (GitHub 레포를 만든 뒤부터 동작)
- README 빠른 시작 (Windows/WSL 안내 포함)
- 프로젝트 브리프, 로고 · 배너, README, 기여 안내, 보안 정책
- 메일서버 · systemctl 정리 노트 (`docs/notes/`)
- `.gitattributes` — 줄 끝을 LF 로 통일하고 프로토콜 픽스처의 CRLF 는 보존
- 참고 자료에 RFC 2034 (`ENHANCEDSTATUSCODES`), RFC 1870 (`SIZE`) 추가
- 브리프 열린 질문에 Windows Maildir 구분자, 사용자 · 계정 설정, 줄 끝 처리 추가
- 기여 안내에 수동 확인 도구와 Windows 준비 사항 추가

### Fixed

- README 의 제출 포트 표기를 기본값 `2587` 로 맞춤
