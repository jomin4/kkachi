package kkachi.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import kkachi.common.MailAddress;
import kkachi.store.BodyType;
import org.junit.jupiter.api.Test;

class PathParserTest {

    private static void assertKind(String arg, PathSyntaxException.Kind kind) {
        assertThatThrownBy(() -> PathParser.parseMailFrom(arg))
                .isInstanceOfSatisfying(PathSyntaxException.class, e -> assertThat(e.kind()).isEqualTo(kind));
    }

    private static void assertRcptSyntax(String arg) {
        assertThatThrownBy(() -> PathParser.parseRcptTo(arg, "kkachi.test"))
                .isInstanceOfSatisfying(
                        PathSyntaxException.class,
                        e -> assertThat(e.kind()).isEqualTo(PathSyntaxException.Kind.SYNTAX));
    }

    @Test
    void bodyKeywordIsKept() throws Exception {
        assertThat(PathParser.parseMailFrom("FROM:<a@b.test> BODY=8bitmime").body())
                .isEqualTo(BodyType.EIGHT_BIT_MIME);
        assertThat(PathParser.parseMailFrom("FROM:<a@b.test> BODY=7BIT").body())
                .isEqualTo(BodyType.SEVEN_BIT);
        assertThat(PathParser.parseMailFrom("FROM:<a@b.test>").body()).isEqualTo(BodyType.SEVEN_BIT);
    }

    @Test
    void mailFromWithSizeAndBody() throws Exception {
        MailFromArgs a = PathParser.parseMailFrom("FROM:<s@other.test> SIZE=512 BODY=8BITMIME");
        assertThat(a.reversePath()).isEqualTo("s@other.test");
        assertThat(a.size()).hasValue(512);
    }

    @Test
    void mailFromWithoutSize() throws Exception {
        assertThat(PathParser.parseMailFrom("FROM:<s@other.test> BODY=7BIT").size()).isEmpty();
    }

    @Test
    void mailFromNullSender() throws Exception {
        assertThat(PathParser.parseMailFrom("FROM:<>").reversePath()).isEmpty();
    }

    @Test
    void mailFromSpaceAfterColon() throws Exception {
        assertThat(PathParser.parseMailFrom("from: <s@other.test>").reversePath()).isEqualTo("s@other.test");
    }

    @Test
    void mailFromUnknownParam() {
        assertKind("FROM:<s@other.test> FOO=1", PathSyntaxException.Kind.UNKNOWN_PARAMETER);
        assertKind("FROM:<s@other.test> BODY=BINARYMIME", PathSyntaxException.Kind.UNKNOWN_PARAMETER);
    }

    @Test
    void mailFromMissingBrackets() {
        assertKind("FROM:s@other.test", PathSyntaxException.Kind.SYNTAX);
        assertKind("FROM:<s@other.test", PathSyntaxException.Kind.SYNTAX);
        assertKind("", PathSyntaxException.Kind.SYNTAX);
    }

    @Test
    void mailFromBadSize() {
        assertKind("FROM:<s@other.test> SIZE=abc", PathSyntaxException.Kind.SYNTAX);
        assertKind("FROM:<s@other.test> SIZE=-1", PathSyntaxException.Kind.SYNTAX);
        assertKind("FROM:<s@other.test> SIZE=", PathSyntaxException.Kind.SYNTAX);
    }

    @Test
    void mailFromBadAddress() {
        assertKind("FROM:<a b@other.test>", PathSyntaxException.Kind.SYNTAX);
    }

    @Test
    void rcptSimple() throws Exception {
        MailAddress a = PathParser.parseRcptTo("TO:<alice@kkachi.test>", "kkachi.test");
        assertThat(a.key()).isEqualTo("alice@kkachi.test");
    }

    @Test
    void rcptStripsSourceRoute() throws Exception {
        MailAddress a = PathParser.parseRcptTo("TO:<@a.test,@b.test:alice@kkachi.test>", "kkachi.test");
        assertThat(a.key()).isEqualTo("alice@kkachi.test");
    }

    @Test
    void rcptBarePostmaster() throws Exception {
        MailAddress a = PathParser.parseRcptTo("TO:<Postmaster>", "kkachi.test");
        assertThat(a.key()).isEqualTo("postmaster@kkachi.test");
    }

    @Test
    void rcptRejectsGarbage() {
        assertRcptSyntax("TO:<>");
        assertRcptSyntax("TO:alice@kkachi.test");
        assertRcptSyntax("TO:<a b@kkachi.test>");
        assertRcptSyntax("TO:<alice>");
    }

    @Test
    void rcptParametersAreUnknown() {
        assertThatThrownBy(() -> PathParser.parseRcptTo("TO:<alice@kkachi.test> NOTIFY=NEVER", "kkachi.test"))
                .isInstanceOfSatisfying(
                        PathSyntaxException.class,
                        e -> assertThat(e.kind()).isEqualTo(PathSyntaxException.Kind.UNKNOWN_PARAMETER));
    }
}
