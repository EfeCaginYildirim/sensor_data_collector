package io.github.efecaginyildirim.collector.credential;

import io.github.efecaginyildirim.collector.credential.SystemTool.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Runs real programs: Java itself, with one of the two small ones below. */
@Timeout(30)
class SystemToolTest {

    private static final SystemTool PATIENT = SystemTool.withTimeLimit(Duration.ofSeconds(20));

    /** What this Java has started before the test; on Windows, its console can be one of them. */
    private final List<ProcessHandle> others = children();

    /** Repeats its input, warns, and ends with exit code 3. */
    static final class Repeater {
        public static void main(String[] args) throws IOException {
            System.out.write(System.in.readAllBytes());
            System.out.flush();
            System.err.print("a warning");
            System.exit(3);
        }
    }

    /** Never answers, like a system that waits for its user to unlock something. */
    static final class Waiter {
        public static void main(String[] args) throws InterruptedException {
            Thread.currentThread().join();
        }
    }

    @Test
    void aToolGetsItsInputAndAnswersWithItsOutputAndExitCode() {
        String input = "žłΩ \"quoted\"\nsecond line";

        assertEquals(new Result(3, input, "a warning"), PATIENT.run(java(Repeater.class), input));
    }

    @Test
    void theOutputOfAToolIsNeverPartOfALogEntry() {
        assertEquals("Result[exitCode=0]", new Result(0, "s3cret", "password: \"s3cret\"").toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1_000_000}) // the second one is more than a tool can get without reading it
    void aToolThatDoesNotAnswerIsEnded(int inputLength) throws Exception {
        CredentialException e = assertThrows(CredentialException.class,
            () -> SystemTool.withTimeLimit(Duration.ofMillis(200)).run(java(Waiter.class), "x".repeat(inputLength)));

        assertTrue(e.getMessage().contains("did not answer"), e.getMessage());
        awaitTheEndOfTheTool();
    }

    @Test
    void waitingForAToolEndsWhenTheAppCloses() throws Exception {
        CompletableFuture<CredentialException> failure = new CompletableFuture<>();
        Thread waiting = Thread.ofPlatform().start(() -> {
            CredentialException e = assertThrows(CredentialException.class, () -> PATIENT.run(java(Waiter.class), ""));
            failure.complete(Thread.currentThread().isInterrupted() ? e : null);
        });
        while (tools().isEmpty()) {
            Thread.sleep(5);
        }

        waiting.interrupt();

        assertNotNull(failure.get(), "the thread still knows that it was interrupted");
        awaitTheEndOfTheTool();
    }

    @Test
    void aToolThatIsNotThereIsAProblemOfTheStore() {
        CredentialException e = assertThrows(CredentialException.class, () -> PATIENT.run(List.of("no-such-tool"), ""));

        assertTrue(e.getMessage().contains("no-such-tool"), e.getMessage());
    }

    /** A tool that has been given up must not stay behind. */
    private void awaitTheEndOfTheTool() throws InterruptedException {
        while (!tools().isEmpty()) {
            Thread.sleep(5);
        }
    }

    private List<ProcessHandle> tools() {
        return children().stream().filter(child -> !others.contains(child)).toList();
    }

    private static List<ProcessHandle> children() {
        return ProcessHandle.current().children().filter(ProcessHandle::isAlive).toList();
    }

    private static List<String> java(Class<?> program) {
        Path classes = Path.of("target", "test-classes").toAbsolutePath();
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Dstdout.encoding=" + StandardCharsets.UTF_8, "-cp", classes.toString(), program.getName());
    }
}
