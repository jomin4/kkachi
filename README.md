<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg">
    <img src="assets/logo.svg" width="150" alt="Kkachi logo">
  </picture>
</p>

<h1 align="center">Kkachi</h1>

<p align="center">
  <b>Postfix + Dovecot 의 핵심 구조를 Java 로 다시 만든 미니 메일서버</b><br>
  A tiny mail server that rebuilds the core of Postfix and Dovecot in Java.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/language-Java-151515" alt="Java">
  <img src="https://img.shields.io/badge/license-MIT-151515" alt="MIT License">
  <img src="https://img.shields.io/badge/status-v0.1%20designing-2f6db5" alt="status">
  <img src="https://img.shields.io/badge/purpose-learning-767676" alt="learning project">
</p>

> 까치가 울면 반가운 소식이 온다.
> Kkachi 는 메일서버의 핵심 구조를 직접 구현하며 배우기 위한 작은 메일서버입니다.

---

## 왜 만들었나요

메일서버를 공부하면 MUA, MTA, MDA, SMTP, POP3, MX 같은 용어와 구성도를 많이 보게 됩니다.
Kkachi 는 그 구성도의 박스를 **하나씩 직접 코드로 만들어 보는** 프로젝트입니다.
기능을 많이 넣기보다, 실제 메일서버가 어떤 구조로 움직이는지를 작고 읽기 쉬운 코드로 보여 주는 것이 목표입니다.

## 구성

<p align="center">
  <img src="docs/concept.png" width="760" alt="Kkachi 개념 구성도">
</p>

| Kkachi 모듈 | 실제 메일서버에서의 역할 | 구현 범위 | 버전 |
|---|---|---|---|
| SMTP 수신 | Postfix `smtpd` (MTA) | EHLO · MAIL FROM · RCPT TO · DATA · RSET · QUIT, 응답 코드, 내 도메인만 수신 | v0.1 |
| Maildir 저장 | local delivery (MDA) | 사용자별 Maildir 형식으로 저장 | v0.1 |
| POP3 | Dovecot (MAA) | USER · PASS · STAT · LIST · RETR · DELE · QUIT | v0.2 |
| 큐 · 외부 전달 | Postfix `qmgr` · `smtp` | MX 조회, 4xx 재시도, 5xx 반송 | v0.3 |
| 제출 · 인증 | Postfix submission (MSA) | 제출 포트 (기본 2587, 실제 서버의 587 역할), SMTP AUTH, STARTTLS | v0.4 |
| 설정 · 로그 | `main.cf` · maillog | 도메인 · 사용자 설정, 단계별 로그 | 공통 |

## 로드맵

- [ ] **v0.1** SMTP 수신 + Maildir 저장 — `swaks` 로 보낸 메일이 파일로 저장된다
- [ ] **v0.2** POP3 — Thunderbird 로 접속해 메일을 받아 본다
- [ ] **v0.3** 큐 + MX 조회 + 외부 전달 — Kkachi 두 대가 서로 메일을 주고받는다
- [ ] **v0.4** 제출 포트 + 인증 + TLS — 메일 앱에서 로그인해 보내기까지 한 바퀴

자세한 완료 기준은 [프로젝트 브리프](docs/PROJECT_BRIEF.md) 에 있습니다.

## 하지 않는 것

웹메일, 스팸 필터, DKIM 서명, IMAP 전체 기능, 웹 대시보드, 클러스터링.
Kkachi 는 **학습과 구조 이해를 위한 프로젝트이며 실제 메일 서비스 운영용이 아닙니다.**

## 빠른 시작

> 준비 중입니다. v0.1 릴리스와 함께 제공됩니다.

## 문서

| 문서 | 내용 |
|---|---|
| [프로젝트 브리프](docs/PROJECT_BRIEF.md) | 목표, 범위, 버전별 완료 기준, 열린 질문 |
| [참고 자료](docs/references.md) | 구현할 때 보는 RFC 와 문서 |
| [메일서버 정리 노트](docs/notes/mail-server-notes.html) | 이 프로젝트의 배경 지식 (A4 9장) |
| [systemctl 정리 노트](docs/notes/systemctl-notes.html) | 서비스 운영 배경 지식 (A4 9장) |
| [기여 안내](CONTRIBUTING.md) | 개발 규칙, 커밋 · PR 방법 |
| [보안 정책](SECURITY.md) | 사용 시 주의점, 취약점 제보 |

## 사용 시 주의

- 로컬 또는 Docker 내부 네트워크에서만 실행하세요. 인터넷에 공개하면 스팸 릴레이 시도의 표적이 됩니다.
- 테스트 메일은 실제 외부 주소로 보내지 마세요.

## 라이선스

[MIT](LICENSE)
