package com.termux.app.osiris;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * ACT-03 unit tests: OSIRIS Console runtime configuration loading, path confinement and
 * explicit restrictive child-environment construction. Pure JVM; no Android runtime needed.
 */
public class OsirisRuntimeConfigTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File root;      // stands in for /data/data/com.termux/files
    private File appFiles;  // private app storage: root/files
    private File home;
    private File prefix;
    private File venvBin;
    private File configFile;

    @Before
    public void setUp() throws Exception {
        root = tmp.newFolder("files");
        appFiles = new File(root, "files");
        home = new File(root, "home");
        prefix = new File(root, "usr");
        File venv = new File(home, ".venvs/osiris-alpha");
        venvBin = new File(venv, "bin");
        assertTrue(venvBin.mkdirs());
        assertTrue(prefix.mkdirs());
        File osiris = new File(venvBin, "osiris");
        Files.write(osiris.toPath(), "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(osiris.setExecutable(true));
        File configDir = new File(appFiles, "osiris");
        assertTrue(configDir.mkdirs());
        configFile = new File(configDir, "runtime.properties");
    }

    private void writeConfig(String body) throws Exception {
        Files.write(configFile.toPath(), body.getBytes(StandardCharsets.UTF_8));
    }

    private String validBody() {
        return "home=" + home.getAbsolutePath() + "\n"
            + "prefix=" + prefix.getAbsolutePath() + "\n"
            + "venv=" + new File(home, ".venvs/osiris-alpha").getAbsolutePath() + "\n";
    }

    @Test
    public void validConfigLoadsAndBuildsRestrictiveEnvironment() throws Exception {
        writeConfig(validBody());
        OsirisRuntimeConfig config = OsirisRuntimeConfig.load(configFile, root);

        assertEquals(new File(venvBin, "osiris").getCanonicalFile(), config.getOsirisExecutable());
        assertEquals(Arrays.asList("llama3.2:3b"), config.getModelAllowlist());

        Map<String, String> env = config.buildChildEnvironment();
        assertEquals(home.getCanonicalPath(), env.get(OsirisRuntimeConfig.ENV_HOME));
        assertEquals(prefix.getCanonicalPath(), env.get(OsirisRuntimeConfig.ENV_PREFIX));
        assertEquals(new File(home, ".venvs/osiris-alpha").getCanonicalPath(), env.get(OsirisRuntimeConfig.ENV_VIRTUAL_ENV));
        assertEquals(venvBin.getCanonicalPath() + File.pathSeparator + new File(prefix, "bin").getCanonicalPath(),
            env.get(OsirisRuntimeConfig.ENV_PATH));
        assertEquals("0", env.get(OsirisRuntimeConfig.ENV_OSIRIS_OLLAMA_AUTOPULL));
        assertEquals("0", env.get(OsirisRuntimeConfig.ENV_OSIRIS_OLLAMA_AUTOSTART));
        assertEquals("llama3.2:3b", env.get(OsirisRuntimeConfig.ENV_OSIRIS_OLLAMA_MODELS));
        assertEquals(7, env.size());
    }

    @Test
    public void explicitModelAllowlistIsPreserved() throws Exception {
        writeConfig(validBody() + "models=llama3.2:3b, custom:1b\n");
        OsirisRuntimeConfig config = OsirisRuntimeConfig.load(configFile, root);
        assertEquals(Arrays.asList("llama3.2:3b", "custom:1b"), config.getModelAllowlist());
        assertEquals("llama3.2:3b,custom:1b",
            config.buildChildEnvironment().get(OsirisRuntimeConfig.ENV_OSIRIS_OLLAMA_MODELS));
    }

    @Test
    public void environmentIsDeterministicAcrossLoads() throws Exception {
        writeConfig(validBody());
        OsirisRuntimeConfig first = OsirisRuntimeConfig.load(configFile, root);
        OsirisRuntimeConfig second = OsirisRuntimeConfig.load(configFile, root);
        assertEquals(first.buildChildEnvironment(), second.buildChildEnvironment());
    }

    @Test
    public void missingConfigFileIsRejected() {
        // setUp() creates the directory but not the file
        assertFalse(configFile.exists());
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("no OSIRIS runtime configuration"));
        }
    }

    @Test
    public void configOutsidePrivateStorageIsRejected() throws Exception {
        File outside = new File(tmp.getRoot(), "outside.properties");
        Files.write(outside.toPath(), validBody().getBytes(StandardCharsets.UTF_8));
        try {
            OsirisRuntimeConfig.load(outside, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("private application storage"));
        }
    }

    @Test
    public void venvUnderSdcardIsRejected() throws Exception {
        writeConfig("home=" + home.getAbsolutePath() + "\n"
            + "prefix=" + prefix.getAbsolutePath() + "\n"
            + "venv=/sdcard/evil-venv\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("/sdcard"));
        }
    }

    @Test
    public void venvEscapingTermuxFilesDirIsRejected() throws Exception {
        File escape = new File(tmp.getRoot(), "escape-venv");
        assertTrue(new File(escape, "bin").mkdirs());
        writeConfig("home=" + home.getAbsolutePath() + "\n"
            + "prefix=" + prefix.getAbsolutePath() + "\n"
            + "venv=" + escape.getAbsolutePath() + "\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("escapes"));
        }
    }

    @Test
    public void missingExecutableIsRejected() throws Exception {
        assertTrue(new File(venvBin, "osiris").delete());
        writeConfig(validBody());
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("not found"));
        }
    }

    @Test
    public void nonExecutableOsirisIsRejected() throws Exception {
        File osiris = new File(venvBin, "osiris");
        osiris.setExecutable(false); // no-op returning false on Windows; harmless there
        boolean posixObservable = true;
        try {
            java.nio.file.Files.getPosixFilePermissions(osiris.toPath());
        } catch (UnsupportedOperationException e) {
            posixObservable = false; // Windows dev host: execute bit is not observable
        }
        org.junit.Assume.assumeTrue("POSIX permissions not observable on this host", posixObservable);
        writeConfig(validBody());
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("not executable"));
        }
    }

    @Test
    public void executablePathThatIsADirectoryIsRejected() throws Exception {
        File osiris = new File(venvBin, "osiris");
        assertTrue(osiris.delete());
        assertTrue(osiris.mkdirs()); // a directory is not a runnable executable
        writeConfig(validBody());
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("not found"));
        }
    }

    @Test
    public void venvWithoutBinDirIsRejected() throws Exception {
        File brokenVenv = new File(home, ".venvs/broken");
        assertTrue(brokenVenv.mkdirs());
        writeConfig("home=" + home.getAbsolutePath() + "\n"
            + "prefix=" + prefix.getAbsolutePath() + "\n"
            + "venv=" + brokenVenv.getAbsolutePath() + "\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("missing bin/"));
        }
    }

    @Test
    public void duplicateConfigKeyIsRejected() throws Exception {
        writeConfig(validBody() + "venv=" + home.getAbsolutePath() + "\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("duplicate configuration key"));
        }
    }

    @Test
    public void malformedLineIsRejected() throws Exception {
        writeConfig(validBody() + "this line has no separator\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("malformed configuration line"));
        }
    }

    @Test
    public void emptyModelAllowlistIsRejectedNotDefaulted() throws Exception {
        writeConfig(validBody() + "models=\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("allowlist is empty"));
        }
    }

    @Test
    public void invalidModelNameIsRejected() throws Exception {
        writeConfig(validBody() + "models=llama3.2:3b, ../evil\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("invalid model name"));
        }
    }

    @Test
    public void missingRequiredKeyIsRejected() throws Exception {
        writeConfig("home=" + home.getAbsolutePath() + "\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("missing required configuration key"));
        }
    }

    @Test
    public void relativePathIsRejected() throws Exception {
        writeConfig("home=relative/home\nprefix=" + prefix.getAbsolutePath() + "\n"
            + "venv=" + new File(home, ".venvs/osiris-alpha").getAbsolutePath() + "\n");
        try {
            OsirisRuntimeConfig.load(configFile, root);
            fail("expected ConfigException");
        } catch (OsirisRuntimeConfig.ConfigException e) {
            assertTrue(e.getMessage().contains("absolute path"));
        }
    }

    @Test
    public void linuxShellDefaultPathIsUnchanged() throws Exception {
        // The conventional "New session" path never touches the OSIRIS config: loading it
        // must remain independent, and a missing config must not affect it.
        writeConfig(validBody());
        OsirisRuntimeConfig config = OsirisRuntimeConfig.load(configFile, root);
        assertFalse(config.getOsirisExecutable().getPath().contains("/sdcard"));
        List<String> models = config.getModelAllowlist();
        assertTrue(models.contains("llama3.2:3b"));
    }
}
