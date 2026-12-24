package hudson.remoting;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.xml.parsers.ParserConfigurationException;
import org.jenkinsci.remoting.protocol.cert.RSAKeyPairExtension;
import org.jenkinsci.remoting.protocol.cert.X509CertificateExtension;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.kohsuke.args4j.CmdLineException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

class LauncherTest {

    @Order(0)
    @RegisterExtension
    private static final RSAKeyPairExtension ROOT_KEY = new RSAKeyPairExtension("root");

    @Order(0)
    @RegisterExtension
    private static final RSAKeyPairExtension INTERMEDIATE_KEY = new RSAKeyPairExtension("intermediate");

    @Order(1)
    @RegisterExtension
    private static final X509CertificateExtension ROOT_CERT = X509CertificateExtension.selfSigned("root", ROOT_KEY);

    @Order(2)
    @RegisterExtension
    private static final X509CertificateExtension INTERMEDIATE_CERT =
            X509CertificateExtension.create("intermediate", INTERMEDIATE_KEY, ROOT_KEY, ROOT_CERT);

    @Test
    void loadDom_Standard() throws IOException, SAXException, ParserConfigurationException {
        // An example of a standard, regular JNLP file.
        FileInputStream jnlpFile = new FileInputStream("src/test/resources/hudson/remoting/test.jnlp");
        Document document = Launcher.loadDom(jnlpFile);
        Element documentElement = document.getDocumentElement();
        assertThat(documentElement.getNodeName(), is("jnlp"));
        assertThat(documentElement.getChildNodes().getLength(), is(9));
    }

    @Test
    void loadDom_Lol() throws IOException {
        // A JNLP containing the Billion Laughs DTD
        FileInputStream jnlpFile = new FileInputStream("src/test/resources/hudson/remoting/lol.jnlp");
        shouldFailWithDoctype(jnlpFile);
    }

    @Test
    void loadDom_XxeFile() throws IOException {
        // A JNLP containing an file-type XXE
        FileInputStream jnlpFile = new FileInputStream("src/test/resources/hudson/remoting/xxe_file.jnlp");
        shouldFailWithDoctype(jnlpFile);
    }

    @Test
    void loadDom_XxeHttp() throws IOException {
        // A JNLP containing an http-type XXE
        FileInputStream jnlpFile = new FileInputStream("src/test/resources/hudson/remoting/xxe_http.jnlp");
        shouldFailWithDoctype(jnlpFile);
    }

    @Test
    void loadDom_EmbeddedDoctype() throws IOException {
        // A JNLP containing an embedded doctype
        FileInputStream jnlpFile = new FileInputStream("src/test/resources/hudson/remoting/embedded_doctype.jnlp");
        shouldFailWithDoctype(jnlpFile);
    }

    private void shouldFailWithDoctype(FileInputStream jnlpFile) {
        final SAXParseException spe = assertThrows(
                SAXParseException.class, () -> Launcher.loadDom(jnlpFile), "Dom loading should have failed.");
        assertThat(spe.getMessage(), containsString("\"http://apache.org/xml/features/disallow-doctype-decl\""));
    }

    @Test
    void parseArguments_certAtFileAndSecretAtFile(@TempDir Path tempDir) throws Exception {
        Path secretFile = Files.writeString(tempDir.resolve("secret"), "deadbeef\n", StandardCharsets.UTF_8);
        Path rootPem =
                Files.writeString(tempDir.resolve("root.pem"), toPem(ROOT_CERT.certificate()), StandardCharsets.UTF_8);
        Path intermediatePem = Files.writeString(
                tempDir.resolve("intermediate.pem"), toPem(INTERMEDIATE_CERT.certificate()), StandardCharsets.UTF_8);

        Launcher launcher = new Launcher();
        Launcher.parseArguments(
                launcher,
                "-url",
                "https://jenkins.example.com/",
                "-secret",
                "@" + secretFile,
                "-name",
                "agent1",
                "-cert",
                "@" + rootPem,
                "-cert",
                "@" + intermediatePem);
        launcher.createX509Certificates();

        assertThat(launcher.secret, is("deadbeef"));
        assertThat(launcher.name, is("agent1"));
        assertThat(launcher.candidateCertificates, contains("@" + rootPem, "@" + intermediatePem));
        assertThat(launcher.getX509Certificates(), contains(ROOT_CERT.certificate(), INTERMEDIATE_CERT.certificate()));
    }

    @Test
    void parseArguments_certEqualsAtFileAndInlinePem(@TempDir Path tempDir) throws Exception {
        Path rootPem =
                Files.writeString(tempDir.resolve("root.pem"), toPem(ROOT_CERT.certificate()), StandardCharsets.UTF_8);
        String intermediatePem = toPem(INTERMEDIATE_CERT.certificate());

        Launcher launcher = new Launcher();
        Launcher.parseArguments(launcher, "-cert=@" + rootPem, "-cert", intermediatePem);
        launcher.createX509Certificates();

        assertThat(launcher.getX509Certificates(), contains(ROOT_CERT.certificate(), INTERMEDIATE_CERT.certificate()));
    }

    @Test
    void parseArguments_atArgsFileWithCertAtFile(@TempDir Path tempDir) throws Exception {
        Path rootPem =
                Files.writeString(tempDir.resolve("root.pem"), toPem(ROOT_CERT.certificate()), StandardCharsets.UTF_8);
        Path argsFile = tempDir.resolve("args.txt");
        Files.write(
                argsFile,
                List.of(
                        "-url",
                        "https://jenkins.example.com/",
                        "-secret",
                        "deadbeef",
                        "-name",
                        "agent1",
                        "-cert",
                        "@" + rootPem),
                StandardCharsets.UTF_8);

        Launcher launcher = new Launcher();
        Launcher.parseArguments(launcher, "@" + argsFile);
        launcher.createX509Certificates();

        assertThat(launcher.secret, is("deadbeef"));
        assertThat(launcher.name, is("agent1"));
        assertThat(launcher.candidateCertificates, contains("@" + rootPem));
        assertThat(launcher.getX509Certificates(), contains(ROOT_CERT.certificate()));
    }

    @Test
    void parseArguments_missingAtFiles(@TempDir Path tempDir) throws Exception {
        Path missingSecret = tempDir.resolve("missing-secret");
        CmdLineException ex = assertThrows(
                CmdLineException.class, () -> Launcher.parseArguments(new Launcher(), "-secret", "@" + missingSecret));
        assertThat(ex.getMessage(), containsString("No such file:"));

        Path missingCert = tempDir.resolve("missing-cert.pem");
        Launcher launcher = new Launcher();
        Launcher.parseArguments(launcher, "-cert", "@" + missingCert);
        launcher.createX509Certificates();
        assertThat(launcher.candidateCertificates, contains("@" + missingCert));
        assertThat(launcher.getX509Certificates(), is(empty()));
    }

    @Test
    void parseArguments_certSplitAcrossResponseFileBoundaryAndNonRecursive(@TempDir Path tempDir) throws Exception {
        Path rootPem =
                Files.writeString(tempDir.resolve("root.pem"), toPem(ROOT_CERT.certificate()), StandardCharsets.UTF_8);
        Path intermediatePem = Files.writeString(
                tempDir.resolve("intermediate.pem"), toPem(INTERMEDIATE_CERT.certificate()), StandardCharsets.UTF_8);
        Path optionsFile = tempDir.resolve("options.txt");
        Files.write(
                optionsFile,
                List.of(
                        "-url",
                        "https://jenkins.example.com/",
                        "-secret",
                        "@nested-not-expanded",
                        "-name",
                        "--",
                        "-cert"),
                StandardCharsets.UTF_8);
        Path tailOptionsFile = tempDir.resolve("tail.txt");
        Files.write(tailOptionsFile, List.of("-cert", "@" + intermediatePem), StandardCharsets.UTF_8);

        Launcher launcher = new Launcher();
        Launcher.parseArguments(launcher, "@" + optionsFile, "@" + rootPem, "@" + tailOptionsFile);
        launcher.createX509Certificates();

        assertThat(launcher.secret, is("@nested-not-expanded"));
        assertThat(launcher.name, is("--"));
        assertThat(launcher.candidateCertificates, contains("@" + rootPem, "@" + intermediatePem));
        assertThat(launcher.getX509Certificates(), contains(ROOT_CERT.certificate(), INTERMEDIATE_CERT.certificate()));
    }

    @Test
    void parseArguments_responseFileUsesPlatformCharset(@TempDir Path tempDir) throws Exception {
        Path rootPem =
                Files.writeString(tempDir.resolve("root.pem"), toPem(ROOT_CERT.certificate()), StandardCharsets.UTF_8);
        Path argsFile = tempDir.resolve("options-latin1.txt");
        Files.write(
                argsFile,
                List.of("-name", "caf\u00e9", "-workDir", "dir-\u00fc", "-cert"),
                StandardCharsets.ISO_8859_1);

        Path probeOutput = tempDir.resolve("probe.log");
        Path javaExecutable =
                Path.of(System.getProperty("java.home"), "bin", Launcher.isWindows() ? "java.exe" : "java");
        Process process = new ProcessBuilder(
                        javaExecutable.toString(),
                        "-Dfile.encoding=ISO-8859-1",
                        "-cp",
                        System.getProperty("java.class.path"),
                        PlatformCharsetProbe.class.getName(),
                        argsFile.toString(),
                        rootPem.toString())
                .redirectErrorStream(true)
                .redirectOutput(probeOutput.toFile())
                .start();
        process.getOutputStream().close();
        boolean finished;
        try {
            finished = process.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        } finally {
            process.destroyForcibly();
        }
        String output = Files.readString(probeOutput, StandardCharsets.ISO_8859_1);
        assertTrue(finished, "Timed out waiting for probe JVM:\n" + output);
        assertEquals(0, process.exitValue(), "Probe JVM failed:\n" + output);
    }

    @Test
    void parseArguments_certAsOptionOperandDoesNotSuppressAtFileExpansion(@TempDir Path tempDir) throws Exception {
        Path rootPem =
                Files.writeString(tempDir.resolve("root.pem"), toPem(ROOT_CERT.certificate()), StandardCharsets.UTF_8);
        Path intermediatePem = Files.writeString(
                tempDir.resolve("intermediate.pem"), toPem(INTERMEDIATE_CERT.certificate()), StandardCharsets.UTF_8);
        Path optionsFile = tempDir.resolve("options.txt");
        Files.write(
                optionsFile,
                List.of("-url", "https://jenkins.example.com/", "-secret", "deadbeef", "-cert", "@" + rootPem),
                StandardCharsets.UTF_8);

        Launcher launcher = new Launcher();
        Launcher.parseArguments(launcher, "-name", "-cert", "@" + optionsFile, "-cert", "@" + intermediatePem);
        launcher.createX509Certificates();

        assertThat(launcher.name, is("-cert"));
        assertThat(launcher.secret, is("deadbeef"));
        assertThat(launcher.candidateCertificates, contains("@" + rootPem, "@" + intermediatePem));
        assertThat(launcher.getX509Certificates(), contains(ROOT_CERT.certificate(), INTERMEDIATE_CERT.certificate()));

        Path prefixFile = tempDir.resolve("prefix.txt");
        Files.write(
                prefixFile,
                List.of("-webSocket", "-url", "https://jenkins.example.com/", "-name"),
                StandardCharsets.UTF_8);
        Path tailFile = tempDir.resolve("tail.txt");
        Files.write(tailFile, List.of("-secret", "s3cr3t", "-cert", "@" + rootPem), StandardCharsets.UTF_8);

        Launcher splitOperand = new Launcher();
        Launcher.parseArguments(splitOperand, "@" + prefixFile, "-cert", "@" + tailFile);
        splitOperand.createX509Certificates();

        assertThat(splitOperand.webSocket, is(true));
        assertThat(splitOperand.name, is("-cert"));
        assertThat(splitOperand.secret, is("s3cr3t"));
        assertThat(splitOperand.getX509Certificates(), contains(ROOT_CERT.certificate()));

        Launcher inlineAndFlag = new Launcher();
        Launcher.parseArguments(
                inlineAndFlag,
                "-name=-cert",
                "@" + tailFile,
                "-webSocket",
                "-url",
                "https://jenkins.example.com/",
                "-cert",
                "@" + intermediatePem);
        inlineAndFlag.createX509Certificates();

        assertThat(inlineAndFlag.name, is("-cert"));
        assertThat(inlineAndFlag.webSocket, is(true));
        assertThat(
                inlineAndFlag.getX509Certificates(),
                contains(ROOT_CERT.certificate(), INTERMEDIATE_CERT.certificate()));
    }

    public static final class PlatformCharsetProbe {
        public static void main(String[] args) throws Exception {
            if (!StandardCharsets.ISO_8859_1.equals(Charset.defaultCharset())) {
                throw new AssertionError("Expected ISO-8859-1 default charset, got " + Charset.defaultCharset());
            }
            Launcher launcher = new Launcher();
            Launcher.parseArguments(launcher, "@" + args[0], "@" + args[1]);
            launcher.createX509Certificates();
            if (!"caf\u00e9".equals(launcher.name)) {
                throw new AssertionError("Unexpected name: " + launcher.name);
            }
            if (!new File("dir-\u00fc").equals(launcher.workDir)) {
                throw new AssertionError("Unexpected workDir: " + launcher.workDir);
            }
            if (launcher.getX509Certificates().size() != 1) {
                throw new AssertionError("Unexpected certificates: " + launcher.getX509Certificates());
            }
        }
    }

    private static String toPem(X509Certificate cert) throws CertificateEncodingException {
        return "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(cert.getEncoded())
                + "\n-----END CERTIFICATE-----\n";
    }
}
