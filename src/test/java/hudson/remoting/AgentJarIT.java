package hudson.remoting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class AgentJarIT {

    @Test
    @Timeout(60)
    void startsStdioChannel(@TempDir Path workDir) throws Exception {
        Process agent = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-jar",
                        System.getProperty("agentJar"),
                        "-workDir",
                        workDir.toString(),
                        "-jar-cache",
                        workDir.resolve("jarCache").toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        ExecutorService executor = Executors.newCachedThreadPool();
        try {
            Channel channel = executor.submit(() -> new ChannelBuilder("packaged agent", executor)
                            .build(agent.getInputStream(), agent.getOutputStream()))
                    .get(20, TimeUnit.SECONDS);
            channel.close();
            channel.join(10000);
            assertTrue(agent.waitFor(10, TimeUnit.SECONDS), "agent did not exit");
            assertEquals(0, agent.exitValue());
        } finally {
            agent.destroyForcibly();
            executor.shutdownNow();
        }
    }
}
