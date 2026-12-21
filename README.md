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
  <a href="https://github.com/jomin4/kkachi/actions/workflows/build.yml"><img src="https://github.com/jomin4/kkachi/actions/workflows/build.yml/badge.svg" alt="build"></a>
  <a href="https://github.com/jomin4/kkachi/releases/latest"><img src="https://img.shields.io/github/v/release/jomin4/kkachi?color=2f6db5" alt="release"></a>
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
| POP3 (`kkachi-pop3`) | Dovecot pop3 (MAA) | USER · PASS · STAT · LIST · UIDL · RETR · DELE · QUIT, `new/` → `cur/` 이동, 비밀번호 해시 | v0.2 |
| 큐 · 외부 전달 (`kkachi-queue`) | Postfix `qmgr` · `smtp` | 폴더 큐, MX 조회, SMTP 클라이언트, 4xx 재시도, 5xx · 기간 초과 DSN 반송, `mynetworks` 중계 허용 | v0.3 |
| 제출 · 인증 (`kkachi-smtp`, 같은 smtpd 를 제출 설정으로 한 번 더 띄움) | Postfix `master.cf` 의 `submission` 줄 (MSA) | 제출 포트 (기본 2587, 실제 서버의 587 역할), STARTTLS, AUTH PLAIN · LOGIN, 로그인한 본인 주소로만 보내기 | v0.4 |
| 설정 · 로그 | `main.cf` · maillog | 도메인 · 사용자 설정, 단계별 로그 | 공통 |

## 로드맵

- [x] **v0.1** SMTP 수신 + Maildir 저장 — `swaks` 로 보낸 메일이 파일로 저장된다
- [x] **v0.2** POP3 — Thunderbird 로 접속해 메일을 받아 본다
- [x] **v0.3** 큐 + MX 조회 + 외부 전달 — Kkachi 두 대가 서로 메일을 주고받는다
- [x] **v0.4** 제출 포트 + 인증 + TLS — 메일 앱에서 로그인해 보내기까지 한 바퀴

자세한 완료 기준은 [프로젝트 브리프](docs/PROJECT_BRIEF.md) 에 있습니다.

## 하지 않는 것

웹메일, 스팸 필터, DKIM 서명, IMAP 전체 기능, 웹 대시보드, 클러스터링.
Kkachi 는 **학습과 구조 이해를 위한 프로젝트이며 실제 메일 서비스 운영용이 아닙니다.**

## 빠른 시작

필요한 것: Java 25 (Temurin 권장), 메일을 보낼 `swaks`, POP3 로 받아 볼 `nc` 또는 Thunderbird. Gradle 은 wrapper 가 알아서 받습니다.
아래 명령은 모두 **레포 루트**에서 실행합니다. (상대 경로가 작업 폴더 기준입니다.)

**1. 빌드**

```bash
./gradlew build            # Windows(PowerShell): .\gradlew.bat build
```

**2. 실행**

```bash
java -jar kkachi-server/build/libs/kkachi-server.jar --config config/kkachi.conf
```

`started host=mail.kkachi.test ... listen=127.0.0.1:2525 pop3=127.0.0.1:1110` 로그가 나오면 준비 끝입니다.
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

v0.3 부터는 `mynetworks` 에 든 주소에서 온 메일은 다른 도메인으로도 보내 줍니다 (중계).
기본값 `mynetworks = 127.0.0.1/32, ::1/128` 은 "이 컴퓨터에서 온 메일" 이라는 뜻이라, 그대로 두면 swaks 의 다른 도메인 메일도 큐에 들어갑니다.
(Postfix 기본값과 같은 의도된 동작입니다.) 거부되는 모습을 보려면 `config/kkachi.conf` 에서 값을 비우고 서버를 다시 시작합니다.

```text
mynetworks =
```

```bash
swaks --to x@other.test --from s@other.test --server 127.0.0.1:2525
```

`554 5.7.1 <x@other.test>: Relay access denied` 로 거부되어야 합니다. 확인한 뒤에는 원래 값으로 되돌려 둡니다.

`mynetworks` 를 기본값으로 두고 다른 도메인으로 보내면 메일이 `data/queue/` 에 들어가고, 서버가 컴퓨터의 DNS 로 MX 를 찾습니다.
**실제 외부 메일 주소로는 보내지 마세요.** 다른 도메인으로 전달하는 모습은 아래 [Docker 로 두 동네 시험](#docker-로-두-동네-시험-v03) 에서
인터넷과 끊긴 네트워크 안에서 봅니다.

### 제출 포트 켜기 (v0.4)

제출 포트(기본 2587)는 STARTTLS 로 암호화한 뒤 AUTH 로 로그인한 사용자만 쓸 수 있습니다. 인증서가 없으면 이 포트는 **꺼진 채로** 시작합니다
(`submission disabled: smtpd_tls_keystore is not set` 로그). 받기 포트(2525)는 v0.3 그대로 동작합니다.

#### STARTTLS 인증서 (STARTTLS certificate)

`keytool` (JDK 에 들어 있음) 로 자체 서명 인증서를 만듭니다. 레포 루트에서 실행합니다. `./data/` 는 git 이 무시하므로 개인 키가 커밋되지 않습니다.
`CN` 과 `san=dns:` 에는 `config/kkachi.conf` 의 `myhostname` 을 씁니다. 비밀번호(`<비밀번호>`)는 **직접 골라** 두 곳에 같은 값으로 넣으세요.

```bash
mkdir -p data/tls
keytool -genkeypair -alias kkachi -keyalg EC -groupname secp256r1 \
  -dname "CN=mail.kkachi.test" -ext san=dns:mail.kkachi.test -validity 3650 \
  -storetype PKCS12 -keystore ./data/tls/kkachi.p12 \
  -storepass <비밀번호> -keypass <비밀번호>
```

그런 다음 `config/kkachi.conf` 끝의 두 줄 주석을 풀고 비밀번호를 적은 뒤 서버를 다시 시작합니다.
(레포에 커밋하는 예제 파일에는 비밀번호를 적지 않았습니다. 직접 만든 값을 적은 파일을 커밋하지 않도록 주의하세요.)

```text
smtpd_tls_keystore = ./data/tls/kkachi.p12
smtpd_tls_keystore_password = <비밀번호>
```

`started ...` 로그에 제출 포트(`submission=127.0.0.1:2587`)가 보이면 준비 끝입니다. swaks 로 확인합니다.
`<pw>` 는 `config/users` 에 해시를 만들어 둔 alice 의 비밀번호입니다. (시험용 `alice-pw`)

```bash
swaks --server 127.0.0.1:2587 -tls --auth PLAIN --auth-user alice@kkachi.test --auth-password <pw> \
  --from alice@kkachi.test --to bob@kkachi.test
```

자체 서명 인증서라 swaks 는 인증서를 검증하지 않고 진행합니다. 받는 쪽 `Received:` 헤더에 `with ESMTPSA` 가 붙고,
로그인한 본인이 아닌 주소(`--from` 이 alice 가 아닌 경우)는 `553 5.7.1` 로 거부됩니다.

- 비밀번호를 정할 때: 키스토어 비밀번호는 설정 파일에 평문으로 적히니 다른 곳에서 쓰는 비밀번호를 재사용하지 마세요. 그리고 이 파일(`config/kkachi.conf`)을 커밋하지 마세요.
- POP3(1110)는 **여전히 평문**입니다. 이번 버전에서 암호화한 것은 제출 포트뿐이고, 메일을 받는 쪽 비밀번호는 암호화 없이 오갑니다. `127.0.0.1` 에서만 쓰세요.
- **Docker 밖에서 띄운 Kkachi 로 Thunderbird 에서 외부 주소로 보내지 마세요.** 제출 포트로 로그인하면 다른 도메인 메일도 큐에 들어가고, 이때 서버는 실제 DNS 로 MX 를 찾아 실제 서버에 보내려 합니다.
  Thunderbird 로 보내 보는 확인은 아래 Docker 절의 네트워크 안에서만 하세요.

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

### POP3 로 메일 받아 보기

위에서 `alice@kkachi.test` 로 메일을 보냈다면 POP3 로 내려받을 수 있습니다.
시험용 비밀번호는 alice 가 `alice-pw`, bob 이 `bob-pw` 입니다. (`config/users` 에는 해시만 있습니다.)
로그인하면 서버가 `new/` 의 파일을 `cur/` 로 옮기고, `QUIT` 한 뒤에야 `DELE` 한 메일을 지웁니다.

로그인 전후에 폴더를 비교해 봅니다. (서버를 켠 채로 다른 터미널에서)

```text
$ ls data/maildir/kkachi.test/alice/new data/maildir/kkachi.test/alice/cur
data/maildir/kkachi.test/alice/cur:

data/maildir/kkachi.test/alice/new:
1797579433.M335618P26924Q1.mail.kkachi.test,S=423
1797579433.M483823P26924Q2.mail.kkachi.test,S=425
```

`nc` 로 직접 대화합니다. (`swaks` 로 메일 두 통을 보낸 뒤의 출력이고, 줄임표 `…` 는 줄여 쓴 곳입니다.
`RETR` 로 보이는 메일 머리(`Subject` 등)는 보낸 프로그램이 정하므로, 위 `swaks` 명령으로 보내면 아래와 조금 다를 수 있습니다.)

```text
$ nc -C 127.0.0.1 1110
+OK Kkachi POP3 ready
> USER alice@kkachi.test
+OK
> PASS alice-pw
+OK 2 messages
> STAT
+OK 2 848
> LIST
+OK
1 423
2 425
.
> UIDL
+OK
1 1797579433.M335618P26924Q1.mail.kkachi.test,S=423
2 1797579433.M483823P26924Q2.mail.kkachi.test,S=425
.
> RETR 1
+OK message follows
Return-Path: <s@other.test>
Received: from … ([127.0.0.1])
	by mail.kkachi.test (Kkachi) with ESMTP id …
	for <alice@kkachi.test>; Fri, 18 Dec 2026 16:37:13 +0900
Date: Fri, 18 Dec 2026 16:37:13 +0900
To: alice@kkachi.test
From: s@other.test
Subject: hello
Message-Id: <…>

hi alice


.
> DELE 2
+OK message 2 deleted
> QUIT
+OK bye
```

`QUIT` 뒤에 폴더를 다시 보면, 메일이 `cur/` 로 옮겨져 있고 파일 이름 끝에 빈 꼬리표 `2,` 가 붙었습니다.
지우기로 한 2번 메일은 사라졌습니다. (Windows 는 구분자가 `;` 라서 `;2,`, 그 밖에는 `:2,` 입니다.)

```text
$ ls data/maildir/kkachi.test/alice/new data/maildir/kkachi.test/alice/cur
data/maildir/kkachi.test/alice/cur:
1797579433.M335618P26924Q1.mail.kkachi.test,S=423;2,

data/maildir/kkachi.test/alice/new:
```

같은 메일함에 동시에 두 번 로그인하면 두 번째는 `-ERR [IN-USE] Mailbox is locked by another session` 입니다.
`DELE` 만 하고 `QUIT` 없이 끊으면 아무것도 지워지지 않습니다.

### Thunderbird 로 받기

계정 설정에서 수동으로 이렇게 넣습니다.

| 항목 | 값 |
|---|---|
| 받는 서버 | POP3, `127.0.0.1`, 포트 `1110`, 연결 보안 없음, 인증 방식 일반 비밀번호 |
| 사용자 이름 | `alice@kkachi.test` |
| 비밀번호 | `alice-pw` |
| 보내는 서버 | SMTP, `127.0.0.1`, 포트 `2525`, 연결 보안 없음, 인증 없음 |

연결 보안이 없어서 Thunderbird 가 "암호화되지 않은 연결" 경고를 보일 수 있습니다. 로컬 시험이니 그대로 진행합니다.
`kkachi.test` 사용자끼리는 보낼 수 있습니다. (v0.1 규칙)

### 비밀번호 만들기 (`pw`)

`config/users` 의 비밀번호 칸에는 해시를 넣습니다. `pw` 가 해시를 만들어 줍니다.

```bash
java -jar kkachi-server/build/libs/kkachi-server.jar pw
```

`Password:` 와 `Repeat password:` 를 (화면에 보이지 않게) 물어보고 해시 한 줄을 출력합니다.
출력을 `carol@kkachi.test:` 뒤에 붙여 넣으면 됩니다. 매번 소금이 달라서 같은 비밀번호라도 결과가 다릅니다.
비밀번호는 **ASCII 로 찍을 수 있는 문자(0x20~0x7E)만** 쓸 수 있습니다. 한글 등이 들어 있으면 `pw` 가 오류로 끝납니다.
(POP3 명령 줄을 ASCII 로만 읽기 때문에, 그런 비밀번호로는 로그인할 수 없습니다.)
파이프로 넣으면 표준 입력의 한 줄을 비밀번호로 씁니다: `echo carol-pw | java -jar kkachi-server/build/libs/kkachi-server.jar pw`.
비밀번호 칸이 비어 있는 사용자는 메일은 받지만 POP3 로그인은 못 합니다. (예제의 postmaster)

### Docker 로 두 동네 시험 (v0.3)

Kkachi 두 대(`a.test`, `b.test`)를 Docker 네트워크 안에 띄우고, 가짜 DNS 로 서로를 찾아 메일을 주고받게 합니다.
필요한 것: **실행 중인 Docker 엔진** (Docker Desktop 등), `docker compose`, 그리고 `PATH` 의 `java` 가 21 이상 (시험 진행 프로그램 `docker/DockerTest.java` 를 그 `java` 로 실행). 처음 한 번은 이미지(`eclipse-temurin`, `coredns/coredns`)를 내려받습니다.

```text
mailnet 네트워크 (172.30.0.0/24, internal: 인터넷과 끊김)

  dns     172.30.0.2    가짜 DNS (CoreDNS). a.test MX → mx.a.test → 172.30.0.10
                                           b.test MX → mx.b.test → 172.30.0.11
  a       172.30.0.10   Kkachi, 도메인 a.test (사용자 alice)
  b       172.30.0.11   Kkachi, 도메인 b.test (사용자 bob)
  tester  (자동 배정)   메일을 넣고 확인하는 컨테이너

  tester ──SMTP──▶ a ──(dns 에 b.test 의 MX 를 물음)──SMTP 25──▶ b ◀──POP3── tester
```

- 네트워크가 `internal: true` 라서 컨테이너는 바깥 인터넷에 닿지 못하고, 가짜 DNS 는 `.test` 말고는 답하지 않습니다.
- 내부 네트워크는 포트를 밖으로 내보낼 수 없어서 swaks 대신 **같은 네트워크의 `tester` 컨테이너**가 메일을 넣고 확인합니다.
  `tester` 는 `docker/tester/Scenario.java` (소켓으로 SMTP · POP3 를 직접 말하는 작은 프로그램)를 실행합니다.
- 두 서버의 설정은 `docker/a/kkachi.conf`, `docker/b/kkachi.conf` 입니다. 컨테이너 안에서는 실제 MX 처럼 `0.0.0.0:25` 와 `110` 을 쓰고,
  `mynetworks = 127.0.0.1/32, 172.30.0.0/24` 라서 같은 네트워크의 tester 와 상대 서버가 중계를 맡길 수 있습니다.
  재시도 간격은 시험용으로 2~4초로 줄였습니다.
- 사용자는 `alice@a.test` (비밀번호 `alice-pw`), `bob@b.test` (비밀번호 `bob-pw`) 입니다. 사용자 파일에는 `pw` 로 만든 해시만 있습니다.

**자동 시험**

```bash
./gradlew dockerTest       # Windows(PowerShell): .\gradlew.bat dockerTest
```

jar 를 만든 뒤 컨테이너를 띄우고 일곱 가지를 확인합니다. 끝나면 성공 · 실패와 상관없이 컨테이너와 볼륨을 지웁니다 (`down -v`).

1. `alice@a.test → bob@b.test` 가 b 에 도착 (tester 가 POP3 로 bob 으로 로그인해 `RETR`)
2. `bob@b.test → alice@a.test` 반대 방향도 도착
3. 없는 사용자 `nobody@b.test` 앞 메일 → alice 에게 반송(DSN)이 도착 (`Final-Recipient`, `Status: 5.1.1`)
4. b 를 멈춘 사이에 보낸 메일이 a 의 `/data/queue/deferred/` 에 들어가고, b 를 다시 켜면 배달됨
5. a 를 재시작해도 큐에 있던 메일이 배달됨
6. (v0.4) 제출 포트: STARTTLS → AUTH PLAIN 으로 alice 가 로그인해 bob 에게 보내면 b 에 도착하고, 받은 메일에 `ESMTPSA` 가 찍힘. 로그인 전 · TLS 전 · 남의 주소로 보내기는 거부됨
7. (v0.4) 받기 포트(25)는 여전히 `STARTTLS` · `AUTH` 를 `502 5.5.1` 로 거절하고, 로그인 없는 제출은 거부됨

확인 4 는 b 가 다시 켜질 때까지 최대 150초를 기다려서 전체 시험이 이전보다 조금 더 걸립니다.

모두 `PASS` 면 종료 코드 0, 하나라도 실패하면 a · b 의 로그를 출력하고 종료 코드 1 입니다.
Docker 엔진이 꺼져 있으면 `the Docker engine is not reachable` 를 출력하고 바로 실패합니다.
`./gradlew build` 는 Docker 를 쓰지 않습니다.

**손으로 해 보기** (레포 루트에서)

```bash
./gradlew :kkachi-server:jar
docker compose -f docker/compose.yaml up -d --build dns a b

# alice 가 bob 에게 보내기 (마지막 인자는 제목 · 본문에 넣을 글)
docker compose -f docker/compose.yaml run --rm tester java /tester/Scenario.java send alice@a.test bob@b.test mx.a.test hello-bob

# 두 서버의 로그: a 의 "smtp: <큐 번호>: to=<bob@b.test>, relay=mx.b.test[172.30.0.11]:25, ... status=sent" 와 b 의 수신 로그
docker compose -f docker/compose.yaml logs a b

# bob 의 메일함에서 찾기 (30초까지 기다림)
docker compose -f docker/compose.yaml run --rm tester java /tester/Scenario.java expect-retr mx.b.test bob@b.test bob-pw hello-bob 30
```

큐 폴더를 보려면 b 를 멈춘 채로 보내 봅니다. 첫 연결이 실패하면(몇 초) 재시도를 기다리는 봉투 `{큐 번호}.env` 가 `deferred/` 에 보입니다.
아직 비어 있으면 `ls` 를 한 번 더 실행해 보세요.

```bash
docker compose -f docker/compose.yaml stop b
docker compose -f docker/compose.yaml run --rm tester java /tester/Scenario.java send alice@a.test bob@b.test mx.a.test while-b-is-down
docker compose -f docker/compose.yaml exec a ls /data/queue/deferred /data/queue/body
docker compose -f docker/compose.yaml start b     # 몇 초 안에 배달되고 deferred/ 가 비워짐
```

다 봤으면 정리합니다: `docker compose -f docker/compose.yaml down -v`

**Thunderbird 로 확인하기** (v0.4, 수동)

Docker 네트워크 안의 a 에서 로그인해 b 의 bob 에게 보내 봅니다. 외부로는 나가지 않습니다 (가짜 DNS 는 `.test` 말고는 답하지 않음).

```bash
./gradlew :kkachi-server:jar
docker compose -f docker/compose.yaml -f docker/compose.thunderbird.yaml up -d --build dns a b
```

`docker/compose.thunderbird.yaml` 은 컨테이너의 포트를 이 컴퓨터의 `127.0.0.1` 에만 내보냅니다. Thunderbird 에 계정 두 개를 수동으로 넣습니다.

| 계정 | 항목 | 값 |
|---|---|---|
| alice | 보내는 서버 | SMTP, `127.0.0.1`, 포트 `12587`, 연결 보안 STARTTLS, 인증 방식 일반 비밀번호 |
| alice | 받는 서버 | POP3, `127.0.0.1`, 포트 `11110`, 연결 보안 없음, 인증 방식 일반 비밀번호 |
| alice | 사용자 이름 · 비밀번호 | `alice@a.test` / `alice-pw` |
| bob | 받는 서버 | POP3, `127.0.0.1`, 포트 `11111`, 연결 보안 없음, 인증 방식 일반 비밀번호 |
| bob | 사용자 이름 · 비밀번호 | `bob@b.test` / `bob-pw` |

- 인증서는 자체 서명이라 Thunderbird 가 경고를 띄웁니다. **보안 예외를 등록**하고 진행합니다. (인증서 이름은 `mx.a.test` 라서 `127.0.0.1` 과 이름이 다르다는 경고도 함께 나옵니다. 시험용이라 괜찮습니다.)
- alice 계정으로 `bob@b.test` 에게 메일을 보내고, bob 계정에서 받기를 눌러 도착을 확인합니다. 받은 메일 원본 보기에서 `ESMTPSA` 를 찾아 봅니다.
- 다 쓴 뒤에는 꼭 정리합니다: `docker compose -f docker/compose.yaml -f docker/compose.thunderbird.yaml down -v`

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
| `pop3_port` | `1110` | POP3 포트 (`smtpd_port` 와 달라야 함) |
| `pop3_timeout` | `10m` | POP3 에서 명령을 기다리는 최대 시간 (`10m` ~ `24h`) |
| `maildir_info_separator` | OS 기본값 | 파일 이름 꼬리표 구분자 (`:` `;` `!` 중 하나). Windows 기본 `;`, 그 밖 `:`. 메일이 `cur/` 에 들어간 뒤 바꾸면 UIDL 이 모두 바뀌어 클라이언트가 메일을 다시 내려받습니다 |
| `mail_root` | `./data/maildir` | Maildir 최상위 폴더 |
| `users_file` | `./config/users` | 사용자 파일 |
| `log_file` | (비움) | 지정하면 콘솔과 함께 이 파일에도 로그를 남김 |
| `mynetworks` | `127.0.0.1/32, ::1/128` | 다른 도메인 앞 메일을 맡길 수 있는 클라이언트 주소 (CIDR, 쉼표로 구분). 비우면 아무도 중계 못 함. `0.0.0.0/0` · `::/0` 은 오픈 릴레이라 시작 오류 |
| `queue_directory` | `./data/queue` | 보낼 메일을 담아 두는 큐 폴더 |
| `minimal_backoff_time` | `300s` | 처음 실패한 뒤 다시 시도할 때까지 기다리는 시간 (1s 이상) |
| `maximal_backoff_time` | `4000s` | 재시도 간격의 상한 (`minimal_backoff_time` 이상) |
| `maximal_queue_lifetime` | `5d` | 이 시간이 지나도 못 보내면 반송. `0` 이면 한 번만 시도 |
| `queue_run_delay` | `300s` | 다시 보낼 메일(`deferred/`)을 훑는 간격 (1s 이상) |
| `smtp_client_port` | `25` | 상대 메일 서버에 연결할 포트 |
| `default_process_limit` | `10` | 동시에 진행하는 외부 배달 수의 상한 |
| `hopcount_limit` | `50` | `Received:` 헤더가 이 수 이상이면 메일이 돈다고 보고 반송 |
| `submission_port` | `2587` | 제출 포트 (`smtpd_port` · `pop3_port` 와 달라야 함). 인증서가 없으면 꺼짐 |
| `smtpd_tls_keystore` | (비움) | STARTTLS 인증서와 개인 키 (`keytool` 로 만든 PKCS12 파일). 비우면 제출 포트가 꺼지고, 값이 있는데 파일이 없거나 열 수 없으면 시작 오류 |
| `smtpd_tls_keystore_password` | (비움) | 위 파일의 비밀번호. 로그와 오류 메시지에는 나오지 않음 |

Windows 에서도 경로에는 `/` 를 쓰세요. 역슬래시(`\`)가 있으면 시작할 때 오류가 납니다.
시간 값은 숫자만 쓰면 초이고, `300s` · `5m` · `1h` 처럼 단위를 붙일 수 있습니다 (큐 키는 `5d` 같은 일 단위도 됨).

`inet_interfaces` 를 `127.0.0.1` 밖으로 넓힐 때는 `mynetworks` 도 함께 확인하세요.
`mynetworks` 에 든 주소는 **누구에게나** 메일을 보낼 수 있습니다. 믿을 수 있는 주소만 넣습니다.

사용자는 `config/users` 에 한 줄에 하나씩 `주소:비밀번호해시` 로 적습니다. 비밀번호 칸을 비워 두면 메일만 받는 계정이 됩니다.
`mydestination` 의 **도메인마다 `postmaster@도메인` 이 꼭 있어야** 합니다. 없으면 서버가 시작되지 않습니다.

```text
alice@kkachi.test:{PBKDF2-SHA256}600000$…$…
bob@kkachi.test:{PBKDF2-SHA256}600000$…$…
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

- POP3 비밀번호는 암호화 없이 전송됩니다 (제출 포트만 STARTTLS 를 씁니다). `127.0.0.1` 에서만 쓰세요. ([보안 정책](SECURITY.md))
- Docker 밖에서 띄운 Kkachi 로 Thunderbird 에서 외부 주소로 보내지 마세요. 제출 포트로 로그인하면 실제 DNS 로 MX 를 찾아 실제 서버에 보내려 합니다.
- 로컬 또는 Docker 내부 네트워크에서만 실행하세요. 인터넷에 공개하면 스팸 릴레이 시도의 표적이 됩니다.
- 테스트 메일은 실제 외부 주소로 보내지 마세요.

## 라이선스

[MIT](LICENSE)
