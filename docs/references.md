# 참고 자료

구현할 때 근거로 삼는 표준 문서입니다. 코드 주석에는 `RFC 5321 §4.1.1` 처럼 절 번호를 적습니다.

## 버전별 핵심 문서

| 버전 | 문서 | 내용 |
|---|---|---|
| v0.1 | RFC 5321 | SMTP — 명령, 응답 코드, 명령 순서, dot-stuffing, `Received:` 추가 |
| v0.1 | RFC 5322 | 메일 형식 — 헤더와 본문의 구조 |
| v0.1 | Maildir 형식 (D. J. Bernstein) | `tmp/` → `new/` → `cur/` 저장 규칙, 파일 이름 규칙 |
| v0.1 | RFC 3463 | 확장 상태 코드 (예: `5.7.1`) |
| v0.1 | RFC 2034 | `ENHANCEDSTATUSCODES` 확장 — 확장 상태 코드를 쓰려면 EHLO 응답에서 광고한다 |
| v0.1 | RFC 1870 | `SIZE` 확장 — EHLO 에서 최대 크기 광고, `MAIL FROM ... SIZE=` 사전 거부, 초과 시 `552` |
| v0.2 | RFC 1939 | POP3 — 상태 전이, 명령, `+OK` / `-ERR` |
| v0.2 | RFC 2449 | POP3 확장 — `CAPA`, 응답 코드, 응답 줄 255바이트 제한 |
| v0.2 | RFC 3206 | POP3 응답 코드 — `AUTH`, `SYS/TEMP` |
| v0.3 | RFC 5321 §5 | MX 조회 순서, A 레코드로의 대체 |
| v0.3 | RFC 3464 | 반송 메일(DSN) 형식 — `message/delivery-status` 의 `Final-Recipient`, `Action`, `Status` |
| v0.3 | RFC 6522 | `multipart/report` — DSN 의 세 칸 구성, 원래 메일 머리만 담는 `text/rfc822-headers` |
| v0.3 | RFC 3463 | 반송 · 재시도의 `Status` 값 (예: `5.1.1`, `4.4.1`, `5.4.6`) |
| v0.3 | RFC 7505 | Null MX — MX 가 `.` 하나뿐인 도메인은 메일을 받지 않는다 |
| v0.3 | RFC 3834 | 자동 응답 — 반송 메일의 `Auto-Submitted: auto-replied` |
| v0.3 | RFC 6152 | `8BITMIME` — `MAIL FROM ... BODY=8BITMIME` 값을 큐까지 보존해 다음 서버에 전달 |
| v0.4 | RFC 6409 | 메일 제출(Submission) 포트의 역할 |
| v0.4 | RFC 3207 | SMTP STARTTLS |
| v0.4 | RFC 4954 | SMTP AUTH |
| v0.4 | RFC 4616 | SASL PLAIN |
| v0.4 | RFC 8314 | 제출과 메일 접근에서 TLS 사용 권고 |

## 비교해 보면 좋은 실제 구현

| 대상 | 볼 점 |
|---|---|
| Postfix 아키텍처 문서 | smtpd, cleanup, qmgr, local, smtp 로 역할을 나눈 이유 |
| Dovecot 문서 | Maildir 처리, POP3 · IMAP 세션 구조 |

## 테스트 도구

| 도구 | 쓰임 |
|---|---|
| `swaks` | SMTP 대화를 직접 보내며 테스트 |
| Thunderbird | 실제 메일 앱으로 POP3 · 제출 테스트 |
| Mailpit | 로컬 테스트용 SMTP 서버 · 웹 메일함 |
| `nc` / `telnet` | 명령을 한 줄씩 직접 입력해 보기 |
