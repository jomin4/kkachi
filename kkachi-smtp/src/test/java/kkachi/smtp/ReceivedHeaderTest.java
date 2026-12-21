package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZonedDateTime;
import kkachi.common.MailAddress;
import org.junit.jupiter.api.Test;

class ReceivedHeaderTest {

    @Test
    void formatsReceived() {
        String header = ReceivedHeader.build("c.test", "127.0.0.1", "mail.kkachi.test", "ESMTP", "ABC",
                new MailAddress("alice", "kkachi.test"),
                ZonedDateTime.parse("2026-12-17T20:00:00+09:00"));
        assertThat(header).isEqualTo("Received: from c.test ([127.0.0.1])\r\n"
                + "\tby mail.kkachi.test (Kkachi) with ESMTP id ABC\r\n"
                + "\tfor <alice@kkachi.test>; Thu, 17 Dec 2026 20:00:00 +0900\r\n");
    }

    @Test
    void usesSmtpKeywordForHelo() {
        String header = ReceivedHeader.build("c.test", "127.0.0.1", "mail.kkachi.test", "SMTP", "ABC",
                new MailAddress("alice", "kkachi.test"),
                ZonedDateTime.parse("2026-12-17T20:00:00+09:00"));
        assertThat(header).contains("with SMTP id ABC");
    }

    @Test
    void nullRecipientOmitsForLine() {
        String header = ReceivedHeader.build("c.test", "127.0.0.1", "mail.kkachi.test", "ESMTP", "Q1",
                null, ZonedDateTime.parse("2026-12-17T20:00:00+09:00"));
        assertThat(header).isEqualTo("Received: from c.test ([127.0.0.1])\r\n"
                + "\tby mail.kkachi.test (Kkachi) with ESMTP id Q1; Thu, 17 Dec 2026 20:00:00 +0900\r\n");
    }

    @Test
    void writesGivenWithKeyword() {
        String header = ReceivedHeader.build("c.test", "127.0.0.1", "mail.kkachi.test", "ESMTPSA", "ABC",
                null, ZonedDateTime.parse("2026-12-17T20:00:00+09:00"));
        assertThat(header).contains("with ESMTPSA id ABC");
    }

    @Test
    void withKeywordFollowsRfc3848() {
        assertThat(ReceivedHeader.withKeyword(true, false, false)).isEqualTo("ESMTP");
        assertThat(ReceivedHeader.withKeyword(true, true, false)).isEqualTo("ESMTPS");
        assertThat(ReceivedHeader.withKeyword(true, true, true)).isEqualTo("ESMTPSA");
        assertThat(ReceivedHeader.withKeyword(true, false, true)).isEqualTo("ESMTPA");
        assertThat(ReceivedHeader.withKeyword(false, false, false)).isEqualTo("SMTP");
        assertThat(ReceivedHeader.withKeyword(false, true, false)).isEqualTo("SMTP");
        assertThat(ReceivedHeader.withKeyword(false, true, true)).isEqualTo("SMTP");
    }
}
