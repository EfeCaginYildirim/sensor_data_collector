package io.github.efecaginyildirim.collector.credential;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a command-line program of the operating system. What has to stay secret goes to its input, never to its
 * arguments, which every other program can see.
 */
@FunctionalInterface
interface SystemTool {

    /**
     * What a program answered.
     *
     * @param exitCode its exit code
     * @param output   its standard output
     * @param errors   its error output
     */
    record Result(int exitCode, String output, String errors) {
        /** Without the output, which can contain a password. */
        @Override
        public String toString() {
            return "Result[exitCode=" + exitCode + "]";
        }
    }

    /**
     * @param command the program and its arguments
     * @param input   what it can read from its standard input
     * @return its answer, whatever the exit code
     * @throws CredentialException if it cannot be started, does not end in time or the thread is interrupted
     */
    Result run(List<String> command, String input);

    /** @return runs programs as processes and ends those that take longer than this */
    static SystemTool withTimeLimit(Duration limit) {
        return (command, input) -> {
            String program = command.get(0);
            Process process;
            try {
                process = new ProcessBuilder(command).start();
            } catch (IOException e) {
                throw new CredentialException(program + " could not be started", e);
            }
            try {
                Thread.startVirtualThread(() -> write(input, process.getOutputStream())); // which waits until the program reads
                if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) { // the answers are short enough to wait in the pipe
                    throw new CredentialException(program + " did not answer within " + limit.toSeconds() + " seconds");
                }
                return new Result(process.exitValue(), read(process.getInputStream()), read(process.getErrorStream()));
            } catch (IOException e) {
                throw new CredentialException(program + " ended unexpectedly", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CredentialException("interrupted while waiting for " + program, e);
            } finally {
                process.destroyForcibly();
            }
        };
    }

    private static void write(String input, OutputStream stream) {
        try (stream) {
            stream.write(input.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // the program has ended without reading everything, and its exit code says more about that
        }
    }

    private static String read(InputStream stream) throws IOException {
        return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
}
