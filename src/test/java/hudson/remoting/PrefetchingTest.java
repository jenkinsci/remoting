package hudson.remoting;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * @author Kohsuke Kawaguchi
 */
class PrefetchingTest implements Serializable {

    private static Path jarDir;
    private static Path jar1Path;
    private static Path jar2Path;

    private transient URLClassLoader cl;
    private File dir;

    // checksum of the jar files to force loading
    private Checksum sum1, sum2;

    @BeforeAll
    static void createTestJars() throws IOException {
        jarDir = Files.createTempDirectory("remoting-test-client");
        Path srcDir = jarDir.resolve("src");
        Path classesDir = jarDir.resolve("classes");
        Files.createDirectories(classesDir);

        Map<String, String> sources = Map.of(
                "test/ClassLoadingFromJarTester.java",
                """
                package test;

                import hudson.remoting.Callable;
                import java.util.function.Function;
                import org.jenkinsci.remoting.RoleChecker;

                public class ClassLoadingFromJarTester implements Callable<Object, Exception>, Function<Function, Void> {
                    public Function verifier;

                    @Override
                    public Object call() throws Exception {
                        return verifier.apply(this);
                    }

                    @Override
                    public Void apply(Function function) {
                        this.verifier = function;
                        return null;
                    }

                    @Override
                    public void checkRoles(RoleChecker checker) throws SecurityException {
                        throw new UnsupportedOperationException();
                    }
                }
                """,
                "test/Foo.java",
                """
                package test;

                import java.io.Serializable;
                import java.util.Objects;
                import java.util.function.Predicate;

                public class Foo implements Predicate<Void>, Serializable {
                    Foo1 one = new Foo1();
                    Foo2 two = new Foo2();

                    public static class Foo1 implements Serializable {
                        public static class Foo11 implements Serializable {}
                        public static class Foo12 implements Serializable {}

                        Foo11 one = new Foo11();
                        Foo12 two = new Foo12();

                        public void validate() {
                            Objects.requireNonNull(one);
                            Objects.requireNonNull(two);
                        }
                    }

                    public static class Foo2 implements Serializable {
                        public static class Foo21 implements Serializable {}
                        public class Foo22 implements Serializable {}

                        Foo21 one = new Foo21();
                        Foo22 two = new Foo22();

                        public void validate() {
                            Objects.requireNonNull(one);
                            Objects.requireNonNull(two);
                        }
                    }

                    @Override
                    public boolean test(Void aVoid) {
                        one.validate();
                        two.validate();
                        return true;
                    }
                }
                """,
                "test/HelloGetResource.java",
                """
                package test;

                import hudson.remoting.Callable;
                import java.io.IOException;
                import java.io.InputStream;
                import java.net.URL;
                import java.net.URLConnection;
                import java.nio.charset.StandardCharsets;
                import org.jenkinsci.remoting.RoleChecker;

                public class HelloGetResource implements Callable<String, IOException> {
                    final boolean useCaches;

                    public HelloGetResource() {
                        this(true);
                    }

                    public HelloGetResource(boolean useCaches) {
                        this.useCaches = useCaches;
                    }

                    @Override
                    public String call() throws IOException {
                        URL u = getClass().getResource("hello.txt");
                        URLConnection connection = u.openConnection();
                        if (!useCaches) {
                            connection.setUseCaches(false);
                        }
                        try (InputStream istream = connection.getInputStream()) {
                            return u + "::" + new String(istream.readAllBytes(), StandardCharsets.UTF_8);
                        }
                    }

                    @Override
                    public void checkRoles(RoleChecker checker) throws SecurityException {
                        throw new UnsupportedOperationException();
                    }
                }
                """,
                "test/HelloGetResourceAsStream.java",
                """
                package test;

                import hudson.remoting.Callable;
                import java.io.IOException;
                import java.io.InputStream;
                import java.nio.charset.StandardCharsets;
                import org.jenkinsci.remoting.RoleChecker;

                public class HelloGetResourceAsStream implements Callable<String, IOException> {
                    @Override
                    public String call() throws IOException {
                        try (InputStream istream = getClass().getResourceAsStream("hello.txt")) {
                            return new String(istream.readAllBytes(), StandardCharsets.UTF_8);
                        }
                    }

                    @Override
                    public void checkRoles(RoleChecker checker) throws SecurityException {
                        throw new UnsupportedOperationException();
                    }
                }
                """,
                "test/HelloGetResources.java",
                """
                package test;

                import hudson.remoting.Callable;
                import java.io.IOException;
                import java.io.InputStream;
                import java.net.URL;
                import java.net.URLConnection;
                import java.nio.charset.StandardCharsets;
                import java.util.Enumeration;
                import org.jenkinsci.remoting.RoleChecker;

                public class HelloGetResources implements Callable<String, IOException> {
                    final boolean useCaches;

                    public HelloGetResources() {
                        this(true);
                    }

                    public HelloGetResources(boolean useCaches) {
                        this.useCaches = useCaches;
                    }

                    @Override
                    public String call() throws IOException {
                        Enumeration<URL> e = getClass().getClassLoader().getResources("test/hello.txt");
                        StringBuilder b = new StringBuilder();
                        while (e.hasMoreElements()) {
                            URL u = e.nextElement();
                            URLConnection connection = u.openConnection();
                            if (!useCaches) {
                                connection.setUseCaches(false);
                            }
                            b.append(u);
                            b.append("::");
                            try (InputStream istream = connection.getInputStream()) {
                                b.append(new String(istream.readAllBytes(), StandardCharsets.UTF_8));
                            }
                            b.append('\\n');
                        }
                        return b.toString();
                    }

                    @Override
                    public void checkRoles(RoleChecker checker) throws SecurityException {
                        throw new UnsupportedOperationException();
                    }
                }
                """);

        List<Path> sourceFiles = sources.entrySet().stream()
                .map(entry -> {
                    Path file = srcDir.resolve(entry.getKey());
                    try {
                        Files.createDirectories(file.getParent());
                        return Files.writeString(file, entry.getValue(), StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .toList();

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK JavaCompiler is required to compile test helper JARs");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            Iterable<? extends JavaFileObject> compilationUnits = fileManager.getJavaFileObjectsFromPaths(sourceFiles);
            List<String> options =
                    List.of("-d", classesDir.toString(), "-classpath", System.getProperty("java.class.path"));
            boolean compiled = Boolean.TRUE.equals(
                    compiler.getTask(null, fileManager, diagnostics, options, null, compilationUnits)
                            .call());
            assertTrue(compiled, () -> "Failed to compile test helper classes: " + diagnostics.getDiagnostics());
        }

        jar1Path = jarDir.resolve("remoting-test-client.jar");
        try (OutputStream os = Files.newOutputStream(jar1Path);
                JarOutputStream jos = new JarOutputStream(os);
                Stream<Path> classFiles = Files.walk(classesDir)) {
            for (Path p : classFiles.filter(Files::isRegularFile).toList()) {
                String entryName = classesDir.relativize(p).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(entryName));
                Files.copy(p, jos);
                jos.closeEntry();
            }
            jos.putNextEntry(new JarEntry("test/hello.txt"));
            jos.write("hello".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        jar2Path = jarDir.resolve("remoting-test-client-tests.jar");
        try (OutputStream os = Files.newOutputStream(jar2Path);
                JarOutputStream jos = new JarOutputStream(os)) {
            jos.putNextEntry(new JarEntry("test/hello.txt"));
            jos.write("hello2".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
    }

    @AfterAll
    static void deleteTestJars() throws IOException {
        if (jarDir == null) {
            return;
        }
        if (Launcher.isWindows()) {
            FileUtils.deleteQuietly(jarDir.toFile());
        } else {
            FileUtils.deleteDirectory(jarDir.toFile());
        }
    }

    void withChannel(ChannelRunner channelRunner, ChannelRunner.ConsumerThrowable<Channel, Exception> f)
            throws Exception {
        channelRunner.withChannel(((ChannelRunner.ConsumerThrowable<Channel, Exception>) this::setUp).andThen(f));
    }

    protected void setUp(Channel channel) throws Exception {
        URI jar1 = jar1Path.toUri();
        URI jar2 = jar2Path.toUri();

        cl = new URLClassLoader(
                new URL[] {jar1.toURL(), jar2.toURL()}, this.getClass().getClassLoader());

        dir = Files.createTempDirectory("remoting-cache").toFile();

        channel.setJarCache(new FileSystemJarCache(dir, true));
        channel.call(new JarCacherCallable());
        sum1 = channel.jarLoader.calcChecksum(jar1);
        sum2 = channel.jarLoader.calcChecksum(jar2);
    }

    @AfterEach
    void afterEach() throws Exception {
        if (cl != null) {
            cl.close();
            cl = null;
        }

        if (Launcher.isWindows()) {
            // Current Resource loader implementation keep files open even if we close the classloader.
            // This check has been never working correctly in Windows.
            // TODO: Fix it as a part of JENKINS-38696
            return;
        }

        // because the dir is used by FIleSystemJarCache to asynchronously load stuff
        // we might fail to shut it down right away
        if (dir != null) {
            for (int i = 0; ; i++) {
                try {
                    FileUtils.deleteDirectory(dir);
                    return;
                } catch (IOException e) {
                    if (i == 3) {
                        throw e;
                    }
                    Thread.sleep(1000);
                }
            }
        }
    }

    /**
     * This should cause the jar file to be sent to the other side
     */
    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testJarLoadingTest(ChannelRunner channelRunner) throws Exception {
        assumeFalse(channelRunner instanceof InProcessCompatibilityRunner);
        withChannel(channelRunner, channel -> {
            channel.call(new ForceJarLoad(sum1));
            channel.call(new ForceJarLoad(sum2));

            Callable<Void, IOException> sc =
                    (Callable<Void, IOException>) cl.loadClass("test.ClassLoadingFromJarTester")
                            .getDeclaredConstructor()
                            .newInstance();
            ((Function<Function<Object, Object>, Void>) sc).apply(new Verifier());
            assertNull(channel.call(sc));
        });
    }

    private static class Verifier implements Function<Object, Object>, Serializable {
        @Override
        public Object apply(Object o) {
            try {
                // verify that 'o' is loaded from a jar file
                String loc = Which.classFileUrl(o.getClass()).toExternalForm();
                System.out.println(loc);
                assertTrue(loc.startsWith("jar:"), loc);
                return null;
            } catch (IOException e) {
                throw new Error(e);
            }
        }

        private static final long serialVersionUID = 1L;
    }

    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testGetResource(ChannelRunner channelRunner) throws Exception {
        assumeFalse(channelRunner instanceof InProcessCompatibilityRunner);
        withChannel(channelRunner, channel -> {
            channel.call(new ForceJarLoad(sum1));
            channel.call(new ForceJarLoad(sum2));

            Callable<String, IOException> c = (Callable<String, IOException>) cl.loadClass("test.HelloGetResource")
                    .getDeclaredConstructor()
                    .newInstance();
            String v = channel.call(c);
            System.out.println(v);

            verifyResource(v);
        });
    }

    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testGetResource_precache(ChannelRunner channelRunner) throws Exception {
        withChannel(channelRunner, channel -> {
            Callable<String, IOException> c = (Callable<String, IOException>) cl.loadClass("test.HelloGetResource")
                    .getDeclaredConstructor()
                    .newInstance();
            String v = channel.call(c);
            System.out.println(v);

            verifyResourcePrecache(v);
        });
    }

    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testGetResourceAsStream(ChannelRunner channelRunner) throws Exception {
        withChannel(channelRunner, channel -> {
            Callable<String, IOException> c =
                    (Callable<String, IOException>) cl.loadClass("test.HelloGetResourceAsStream")
                            .getDeclaredConstructor()
                            .newInstance();
            String v = channel.call(c);
            assertEquals("hello", v);
        });
    }

    /**
     * Validates that the resource is coming from a jar.
     */
    private void verifyResource(String v) {
        assertThat(v, allOf(startsWith("jar:file:"), containsString(dir.toURI().getPath()), endsWith("::hello")));
    }

    /**
     * Validates that the resource is coming from a file path.
     */
    private void verifyResourcePrecache(String v) {
        assertTrue(v.startsWith("file:"), v);
        assertTrue(v.endsWith("::hello"), v);
    }

    /**
     * Once the jar files are cached, ClassLoader.getResources() should return jar URLs.
     */
    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testGetResources(ChannelRunner channelRunner) throws Exception {
        assumeFalse(channelRunner instanceof InProcessCompatibilityRunner);
        withChannel(channelRunner, channel -> {
            channel.call(new ForceJarLoad(sum1));
            channel.call(new ForceJarLoad(sum2));

            Callable<String, IOException> c = (Callable<String, IOException>) cl.loadClass("test.HelloGetResources")
                    .getDeclaredConstructor()
                    .newInstance();
            String v = channel.call(c);
            System.out.println(v); // should find two resources

            String[] lines = v.split("\n");

            verifyResource(lines[0]);

            assertThat(
                    lines[1],
                    allOf(startsWith("jar:file:"), containsString(dir.toURI().getPath()), endsWith("::hello2")));
        });
    }

    /**
     * Unlike {@link #testGetResources(ChannelRunner)}, the URL should begin with file:... before the jar file gets cached
     */
    @Disabled(
            "TODO flakes: jar:file:/tmp/remoting-cache….jar!/test/hello.txt::hello ==> expected: <true> but was: <false>")
    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testGetResources_precache(ChannelRunner channelRunner) throws Exception {
        withChannel(channelRunner, channel -> {
            Callable<String, IOException> c = (Callable<String, IOException>) cl.loadClass("test.HelloGetResources")
                    .getDeclaredConstructor()
                    .newInstance();
            String v = channel.call(c);
            System.out.println(v); // should find two resources

            String[] lines = v.split("\n");

            assertTrue(lines[0].startsWith("file:"), lines[0]);
            assertTrue(lines[1].startsWith("file:"), lines[1]);
            assertTrue(lines[0].endsWith("::hello"), lines[0]);
            assertTrue(lines[1].endsWith("::hello2"), lines[1]);
        });
    }

    @ParameterizedTest
    @MethodSource(ChannelRunners.PROVIDER_METHOD)
    void testInnerClass(ChannelRunner channelRunner) throws Exception {
        assumeFalse(channelRunner instanceof InProcessCompatibilityRunner);
        withChannel(channelRunner, channel -> {
            Echo<Object> e = new Echo<>();
            e.value = cl.loadClass("test.Foo").getDeclaredConstructor().newInstance();
            Object r = channel.call(e);

            ((Predicate<Void>) r).test(null); // this verifies that the object is still in a good state
        });
    }

    private static final class Echo<V> extends CallableBase<V, IOException> implements Serializable {
        V value;

        @Override
        public V call() {
            return value;
        }

        private static final long serialVersionUID = 1L;
    }

    /**
     * Force the remote side to fetch the retrieval of the specific jar file.
     */
    private static final class ForceJarLoad extends CallableBase<Void, IOException> implements Serializable {
        private final long sum1, sum2;

        private ForceJarLoad(Checksum sum) {
            this.sum1 = sum.sum1;
            this.sum2 = sum.sum2;
        }

        @Override
        public Void call() throws IOException {
            try {
                final Channel ch = Channel.currentOrFail();
                final JarCache jarCache = ch.getJarCache();
                if (jarCache == null) {
                    throw new IOException("Cannot Force JAR load, JAR cache is disabled");
                }
                jarCache.resolve(ch, sum1, sum2).get();
                return null;
            } catch (InterruptedException | ExecutionException e) {
                throw new IOException(e);
            }
        }

        private static final long serialVersionUID = 1L;
    }

    private class JarCacherCallable extends CallableBase<Void, IOException> {
        @Override
        public Void call() {
            Channel.currentOrFail().setJarCache(new FileSystemJarCache(dir, true));
            return null;
        }

        private static final long serialVersionUID = 1L;
    }

    private static final long serialVersionUID = 1L;
}
