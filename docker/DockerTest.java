import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Docker two-domain test (spec 11.2). Run from the repo root: {@code java docker/DockerTest.java}
 * (or {@code ./gradlew dockerTest}, which builds the jar first).
 *
 * <p>Starts dns, a.test and b.test on an internal Docker network, runs the seven checks through the tester
 * container, and always tears everything down ({@code down -v}). On failure it prints the logs of a and b
 * and exits with 1. Nothing here talks to the internet: the network is {@code internal: true} and the fake
 * DNS answers only {@code .test}.
 */
public final class DockerTest {

    private static final String COMPOSE_FILE = "docker/compose.yaml";
    private static final String JAR = "kkachi-server/build/libs/kkachi-server.jar";

    // Plaintext test passwords: allowed in test code (the users files only hold pw-made hashes).
    private static final String ALICE = "alice@a.test";
    private static final String ALICE_PW = "alice-pw";
    private static final String BOB = "bob@b.test";
    private static final String BOB_PW = "bob-pw";
    private static final String MX_A = "mx.a.test";
    private static final String MX_B = "mx.b.test";
    private static final String SUBMISSION_PORT = "587";

    private static final Duration UP_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration STEP_TIMEOUT = Duration.ofMinutes(3);
    private static final int DELIVERY_TIMEOUT_SEC = 60;
    // While b is stopped its address answers nothing, so a's connect hangs until the kernel gives up
    // ("No route to host" after ARP / SYN retries, seen 15 to 90 s on Docker Desktop; Linux stops SYN retries
    // after about 127 s). The envelope reaches deferred/ only after that, so this wait is longer.
    private static final int DEFERRED_TIMEOUT_SEC = 150;

    public static void main(String[] args) throws Exception {
        String problem = preflight();
        if (problem != null) {
            System.err.println("dockerTest: " + problem);
            System.exit(1);
            return;
        }

        boolean ok = false;
        List<String> results = new ArrayList<>();
        try {
            // The tester image is in the inactive "tools" profile, so "up" does not pull it; pull it here with
            // the long timeout instead of inside the first (shorter) tester run.
            require(compose(UP_TIMEOUT, "--profile", "tools", "pull", "tester") == 0, "pulling the tester image failed");
            require(compose(UP_TIMEOUT, "up", "-d", "--build", "dns", "a", "b") == 0, "docker compose up failed");
            boolean all = true;
            all &= check(results, "1. alice@a.test -> bob@b.test arrives in b's Maildir", DockerTest::aliceToBob);
            all &= check(results, "2. bob@b.test -> alice@a.test arrives in a's Maildir", DockerTest::bobToAlice);
            all &= check(results, "3. nobody@b.test bounces to alice (Final-Recipient, Status: 5.1.1)",
                    DockerTest::unknownUserBounces);
            all &= check(results, "4. b stopped: mail waits in a's deferred/, delivered after b starts",
                    DockerTest::deferredWhileBStopped);
            all &= check(results, "5. a restarted: queued mail is still delivered", DockerTest::survivesRestartOfA);
            all &= check(results,
                    "6. alice logs in on a's submission port (STARTTLS + AUTH) and mail reaches bob@b.test",
                    DockerTest::aliceSubmitsToBob);
            all &= check(results, "7. a's submission port refuses MAIL before AUTH (530)",
                    DockerTest::submissionNeedsAuth);
            ok = all;
        } catch (Exception e) {
            results.add("FAIL setup: " + e.getMessage());
        } finally {
            System.out.println();
            System.out.println("==== dockerTest results ====");
            results.forEach(System.out::println);
            if (!ok) {
                System.out.println("==== logs of a and b ====");
                compose(STEP_TIMEOUT, "logs", "--no-color", "a", "b");
            }
            // --profile tools and --remove-orphans also remove a tester container left by a killed "run --rm".
            compose(STEP_TIMEOUT, "--profile", "tools", "down", "-v", "--remove-orphans");
        }
        System.out.println(ok ? "dockerTest: all checks passed" : "dockerTest: FAILED");
        System.exit(ok ? 0 : 1);
    }

    // ---- checks 1 to 5 (v0.3 spec 11.2), 6 and 7 (v0.4 spec 10.1) ----

    private static void aliceToBob() throws Exception {
        String token = token("a2b");
        send(ALICE, BOB, MX_A, token);
        expectRetr(MX_B, BOB, BOB_PW, token);
    }

    private static void bobToAlice() throws Exception {
        String token = token("b2a");
        send(BOB, ALICE, MX_B, token);
        expectRetr(MX_A, ALICE, ALICE_PW, token);
    }

    private static void unknownUserBounces() throws Exception {
        String token = token("bounce");
        send(ALICE, "nobody@b.test", MX_A, token);
        // The DSN carries the original header section (text/rfc822-headers), so the token finds it.
        expectRetr(MX_A, ALICE, ALICE_PW, token);
        expectRetr(MX_A, ALICE, ALICE_PW, "Final-Recipient: rfc822; nobody@b.test");
        expectRetr(MX_A, ALICE, ALICE_PW, "Status: 5.1.1");
    }

    private static void deferredWhileBStopped() throws Exception {
        String token = token("deferred");
        require(compose(STEP_TIMEOUT, "stop", "b") == 0, "stop b failed");
        try {
            send(ALICE, BOB, MX_A, token);
            awaitDeferred();
        } finally {
            compose(STEP_TIMEOUT, "start", "b"); // a failure here shows up as the delivery check failing
        }
        expectRetr(MX_B, BOB, BOB_PW, token);
    }

    private static void survivesRestartOfA() throws Exception {
        String token = token("restart");
        require(compose(STEP_TIMEOUT, "stop", "b") == 0, "stop b failed");
        try {
            send(ALICE, BOB, MX_A, token);
            awaitDeferred();
            require(compose(STEP_TIMEOUT, "restart", "a") == 0, "restart a failed");
            awaitDeferred(); // still queued after the restart (b is still down)
        } finally {
            compose(STEP_TIMEOUT, "start", "b"); // a failure here shows up as the delivery check failing
        }
        expectRetr(MX_B, BOB, BOB_PW, token);
    }

    private static void aliceSubmitsToBob() throws Exception {
        String token = token("submit");
        require(tester("submit", MX_A, SUBMISSION_PORT, ALICE, ALICE_PW, ALICE, BOB, token) == 0,
                "submit " + ALICE + " -> " + BOB + " via " + MX_A + ":" + SUBMISSION_PORT + " failed");
        expectRetr(MX_B, BOB, BOB_PW, token);
    }

    private static void submissionNeedsAuth() throws Exception {
        require(tester("expect-auth-required", MX_A, SUBMISSION_PORT) == 0,
                MX_A + ":" + SUBMISSION_PORT + " did not answer MAIL before AUTH with 530");
    }

    // ---- helpers ----

    /** Returns null when everything needed is there, otherwise a message for the user. */
    private static String preflight() throws Exception {
        if (!Files.isRegularFile(Path.of(COMPOSE_FILE))) {
            return COMPOSE_FILE + " not found (run from the repo root)";
        }
        if (!Files.isRegularFile(Path.of(JAR))) {
            return JAR + " not found (run ./gradlew :kkachi-server:jar or ./gradlew dockerTest)";
        }
        Result info = run(Duration.ofSeconds(30), true, "docker", "info", "--format", "{{.ServerVersion}}");
        if (info.code() != 0) {
            return "the Docker engine is not reachable; start Docker and try again\n" + info.output().strip();
        }
        return null;
    }

    private interface Check {
        void run() throws Exception;
    }

    private static boolean check(List<String> results, String name, Check check) {
        System.out.println();
        System.out.println("==== " + name + " ====");
        try {
            check.run();
            results.add("PASS " + name);
            System.out.println("PASS " + name);
            return true;
        } catch (Exception e) {
            results.add("FAIL " + name + ": " + e.getMessage());
            System.out.println("FAIL " + name + ": " + e.getMessage());
            return false;
        }
    }

    private static void send(String from, String to, String host, String token) throws Exception {
        require(tester("send", from, to, host, token) == 0, "send " + from + " -> " + to + " via " + host + " failed");
    }

    private static void expectRetr(String host, String user, String password, String text) throws Exception {
        require(tester("expect-retr", host, user, password, text, String.valueOf(DELIVERY_TIMEOUT_SEC)) == 0,
                "\"" + text + "\" did not reach " + user);
    }

    /** Waits until a's deferred/ holds an envelope (spec 8.1: deferred/{id}.env). */
    private static void awaitDeferred() throws Exception {
        Instant deadline = Instant.now().plusSeconds(DEFERRED_TIMEOUT_SEC);
        while (Instant.now().isBefore(deadline)) {
            Result ls = run(STEP_TIMEOUT, true, composeCommand("exec", "-T", "a", "ls", "/data/queue/deferred"));
            if (ls.code() == 0 && ls.output().contains(".env")) {
                System.out.println("a deferred/: " + ls.output().strip());
                return;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("no envelope appeared in a's /data/queue/deferred");
    }

    private static int tester(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("run", "--rm", "-T", "tester", "java", "/tester/Scenario.java"));
        command.addAll(List.of(args));
        return compose(STEP_TIMEOUT, command.toArray(String[]::new));
    }

    private static String token(String what) {
        return "kkachi-" + what + "-" + UUID.randomUUID();
    }

    private static int compose(Duration timeout, String... args) {
        try {
            return run(timeout, false, composeCommand(args)).code();
        } catch (Exception e) {
            System.err.println("dockerTest: " + e.getMessage());
            return -1;
        }
    }

    private static String[] composeCommand(String... args) {
        List<String> command = new ArrayList<>(List.of("docker", "compose", "-f", COMPOSE_FILE));
        command.addAll(List.of(args));
        return command.toArray(String[]::new);
    }

    private record Result(int code, String output) {}

    /** Runs a command; prints its output unless captured. A command that outlives the timeout is killed. */
    private static Result run(Duration timeout, boolean capture, String... command) throws Exception {
        if (!capture) {
            System.out.println("$ " + String.join(" ", command));
        }
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (!capture) {
            builder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
        }
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            return new Result(-1, "cannot run " + command[0] + ": " + e.getMessage());
        }
        process.getOutputStream().close();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream in = process.getInputStream()) {
                in.transferTo(output);
            } catch (IOException ignored) {
                // process gone
            }
        });
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            reader.join(Duration.ofSeconds(5));
            return new Result(-1, "timed out after " + timeout.toSeconds() + "s: " + String.join(" ", command));
        }
        reader.join(Duration.ofSeconds(5));
        return new Result(process.exitValue(), output.toString(StandardCharsets.UTF_8));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
