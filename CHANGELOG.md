# Changelog

이 프로젝트의 주요 변경 사항을 기록합니다.
형식은 [Keep a Changelog](https://keepachangelog.com/ko/1.1.0/) 를, 버전은 [Semantic Versioning](https://semver.org/lang/ko/) 을 따릅니다.

## [Unreleased]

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
