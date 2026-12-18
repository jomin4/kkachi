package kkachi.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class MaildirFileNamesTest {

    @Test
    void withInfoAppendsEmptyInfo() {
        assertThat(MaildirFileNames.withInfo("1.M1P1Q1.h,S=5", ';')).isEqualTo("1.M1P1Q1.h,S=5;2,");
        assertThat(MaildirFileNames.withInfo("1.M1P1Q1.h,S=5", ':')).isEqualTo("1.M1P1Q1.h,S=5:2,");
    }

    @Test
    void baseNameStripsInfo() {
        assertThat(MaildirFileNames.baseName("1734420000.M1P2Q1.mail.kkachi.test,S=812:2,", ':'))
                .isEqualTo("1734420000.M1P2Q1.mail.kkachi.test,S=812");
        assertThat(MaildirFileNames.baseName("1734420000.M1P2Q1.h,S=812;2,", ';'))
                .isEqualTo("1734420000.M1P2Q1.h,S=812");
        assertThat(MaildirFileNames.baseName("1734420000.M1P2Q1.h,S=812", ';'))
                .isEqualTo("1734420000.M1P2Q1.h,S=812");
        assertThat(MaildirFileNames.baseName("a:2,b;2,", ';')).isEqualTo("a:2,b");
    }

    @Test
    void uidlKeepsShortPrintableNames() {
        assertThat(MaildirFileNames.uidl("1734420000.M1P2Q1.h,S=812")).isEqualTo("1734420000.M1P2Q1.h,S=812");
    }

    @Test
    void uidlHashesLongOrNonPrintable() {
        String longName = "1734420000.M482913P5124Q1." + "h".repeat(50) + ",S=812";
        assertThat(MaildirFileNames.uidl(longName))
                .hasSize(40)
                .matches("[0-9a-f]{40}")
                .isEqualTo(MaildirFileNames.uidl(longName));
        assertThat(MaildirFileNames.uidl("메일 1")).hasSize(40);
    }

    @Test
    void sizeFromName() {
        assertThat(MaildirFileNames.sizeFromName("1.M1P1Q1.h,S=2048")).hasValue(2048);
        assertThat(MaildirFileNames.sizeFromName("1.M1P1Q1.h,S=2048,W=2100")).hasValue(2048);
        assertThat(MaildirFileNames.sizeFromName("handmade")).isEmpty();
    }

    @Test
    void deliveryOrder() {
        assertThat(Stream.of("1734420077.b", "x-handmade", "1734410000.z", "1734420000.a")
                        .sorted(MaildirFileNames.deliveryOrder())
                        .toList())
                .containsExactly("1734410000.z", "1734420000.a", "1734420077.b", "x-handmade");
    }
}
