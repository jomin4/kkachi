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
  <img src="https://img.shields.io/badge/status-v0.1%20released-2f6db5" alt="status">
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

- [x] **v0.1** SMTP 수신 + Maildir 저장 — `swaks` 로 보낸 메일이 파일로 저장된다
- [ ] **v0.2** POP3 — Thunderbird 로 접속해 메일을 받아 본다
- [ ] **v0.3** 큐 + MX 조회 + 외부 전달 — Kkachi 두 대가 서로 메일을 주고받는다
- [ ] **v0.4** 제출 포트 + 인증 + TLS — 메일 앱에서 로그인해 보내기까지 한 바퀴

자세한 완료 기준은 [프로젝트 브리프](docs/PROJECT_BRIEF.md) 에 있습니다.

## 하지 않는 것

웹메일, 스팸 필터, DKIM 서명, IMAP 전체 기능, 웹 대시보드, 클러스터링.
Kkachi 는 **학습과 구조 이해를 위한 프로젝트이며 실제 메일 서비스 운영용이 아닙니다.**

## 빠른 시작

필요한 것: Java 25 (Temurin 권장), 메일을 보낼 `swaks`. Gradle 은 wrapper 가 알아서 받습니다.
아래 명령은 모두 **레포 루트**에서 실행합니다. (상대 경로가 작업 폴더 기준입니다.)

**1. 빌드**

```bash
./gradlew build            # Windows(PowerShell): .\gradlew.bat build
```

**2. 실행**

```bash
java -jar kkachi-server/build/libs/kkachi-server.jar --config config/kkachi.conf
```

`started host=mail.kkachi.test ... listen=127.0.0.1:2525` 로그가 나오면 준비 끝입니다.
(개발 중에는 `./gradlew :kkachi-server:run` 도 됩니다. 이 경우에도 레포 루트가 작업 폴더입니다.)
종료는 `Ctrl+C` 입니다. 포트가 이미 쓰이고 있으면 `ERROR kkachi: cannot bind ...` 를 남기고 종료 코드 1 로 끝납니다.

**3. swaks 로 메일 보내기** (다른 터미널에서)

```bash
swaks --to alice@kkachi.test --from s@other.test --server 127.0.0.1:2525
```

마지막에 `250 2.0.0 Ok: queued as ...` 와 `221 2.0.0 Bye` 가 보이면 성공입니다.

**4. 저장된 파일 확인**

```bash
ls data/maildir/kkachi.test/alice/new/
head data/maildir/kkachi.test/alice/new/*
```

Windows PowerShell 에서는 `head` 대신 `Get-Content data/maildir/kkachi.test/alice/new/* -TotalCount 8` 을 씁니다.

파일 맨 위에 서버가 붙인 `Return-Path:` 와 `Received:` 헤더가 있고, 그 아래에 보낸 메일이 그대로 있습니다.

**5. 외부 도메인은 거부되는지 확인** (오픈 릴레이 방지)

```bash
swaks --to x@other.test --from s@other.test --server 127.0.0.1:2525
```

`554 5.7.1 <x@other.test>: Relay access denied` 로 거부되어야 합니다.

### Windows 에서 swaks 실행

`swaks` 는 Perl 스크립트라 WSL 에서 돌리는 것이 가장 간단합니다. Kkachi 는 `127.0.0.1` 에만 바인드하므로 어느 네트워크 모드인지가 중요합니다.

1. **WSL 이 mirrored 모드일 때** (`%UserProfile%\.wslconfig` 의 `[wsl2]` 에 `networkingMode=mirrored`):
   Kkachi 는 Windows 에서 실행하고, WSL 안에서 `swaks --server 127.0.0.1:2525` 를 쓰면 닿습니다.
   위 3, 5번 명령을 WSL 터미널에 그대로 입력하면 됩니다.
2. **WSL 이 기본(NAT) 모드일 때**: WSL 의 `127.0.0.1` 은 WSL 자신이라 Windows 의 Kkachi 에 닿지 않습니다.
   Kkachi 도 WSL 안에서 실행하세요. (바인드 주소를 `0.0.0.0` 으로 바꾸는 방법은 안내하지 않습니다.)

### 손으로 대화해 보기

`nc` 로 직접 SMTP 를 쳐 볼 수 있습니다. `-C` 는 줄 끝을 CRLF 로 보내는 옵션입니다. (Windows 에서는 WSL 안에서 실행)
아래에서 `>` 는 내가 입력한 줄, 나머지는 서버 응답입니다. (`<ID>` 는 메일마다 달라집니다.)

```text
$ nc -C 127.0.0.1 2525
220 mail.kkachi.test ESMTP Kkachi
> EHLO me.test
250-mail.kkachi.test
250-SIZE 10240000
250-8BITMIME
250 ENHANCEDSTATUSCODES
> MAIL FROM:<s@other.test>
250 2.1.0 Ok
> RCPT TO:<alice@kkachi.test>
250 2.1.5 Ok
> DATA
354 End data with <CR><LF>.<CR><LF>
> Subject: hello
>
> hi alice
> .
250 2.0.0 Ok: queued as <ID>
> QUIT
221 2.0.0 Bye
```

응답을 기다리지 않고 계속 보내는 클라이언트는, `DATA` 가 거부된 뒤 보낸 본문 줄이 명령으로 읽혀 로그에 남을 수 있습니다. (Postfix 도 같습니다.)

### 설정

`config/kkachi.conf` 는 Postfix `main.cf` 처럼 `이름 = 값` 형식입니다. 바꾼 뒤에는 서버를 다시 시작해야 적용됩니다.

| 키 | 기본값 | 뜻 |
|---|---|---|
| `myhostname` | `localhost` | 인사말, `Received:` 헤더, 파일 이름에 쓰는 서버 이름 |
| `mydestination` | (필수) | 메일을 받을 도메인, 쉼표로 구분 |
| `inet_interfaces` | `127.0.0.1` | 바인드 주소 |
| `smtpd_port` | `2525` | SMTP 포트 |
| `message_size_limit` | `10240000` | 메일 최대 크기(바이트), 최대 `1073741824` (1 GiB) |
| `smtpd_recipient_limit` | `100` | 한 메일의 최대 수신자 수 |
| `smtpd_timeout` | `300` | 명령을 기다리는 최대 시간 (`300s` · `5m` · `1h` 도 가능) |
| `mail_root` | `./data/maildir` | Maildir 최상위 폴더 |
| `users_file` | `./config/users` | 사용자 파일 |
| `log_file` | (비움) | 지정하면 콘솔과 함께 이 파일에도 로그를 남김 |

Windows 에서도 경로에는 `/` 를 쓰세요. 역슬래시(`\`)가 있으면 시작할 때 오류가 납니다.

사용자는 `config/users` 에 한 줄에 하나씩 `주소:` 로 적습니다. (비밀번호 칸은 v0.2 까지 비워 둡니다.)
`mydestination` 의 **도메인마다 `postmaster@도메인` 이 꼭 있어야** 합니다. 없으면 서버가 시작되지 않습니다.

```text
alice@kkachi.test:
bob@kkachi.test:
postmaster@kkachi.test:
carol@kkachi.test:
```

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
