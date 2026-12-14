package com.termux.app.osiris;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * ACT-03: validated OSIRIS runtime configuration for the native "OSIRIS Console" session type.
 *
 * The configuration lives in private application storage (never /sdcard) as a simple
 * key=value properties file. All runtime paths must be canonically confined under the
 * Termux files directory. The child-process environment is constructed explicitly here so
 * the restrictive model-acquisition settings apply independently of .bashrc, login shells
 * or any inherited environment. These variables are configuration controls only; they never
 * create execution authorization.
 *
 * This class is pure JVM (no Android imports) so it is unit-testable on the desktop.
 */
public final class OsirisRuntimeConfig {

    public static final String CONFIG_RELATIVE_PATH = "osiris/runtime.properties";

    public static final String KEY_HOME = "home";
    public static final String KEY_PREFIX = "prefix";
    public static final String KEY_VENV = "venv";
    public static final String KEY_MODELS = "models";

    public static final String ENV_HOME = "HOME";
    public static final String ENV_PREFIX = "PREFIX";
    public static final String ENV_VIRTUAL_ENV = "VIRTUAL_ENV";
    public static final String ENV_PATH = "PATH";
    public static final String ENV_OSIRIS_OLLAMA_AUTOPULL = "OSIRIS_OLLAMA_AUTOPULL";
    public static final String ENV_OSIRIS_OLLAMA_AUTOSTART = "OSIRIS_OLLAMA_AUTOSTART";
    public static final String ENV_OSIRIS_OLLAMA_MODELS = "OSIRIS_OLLAMA_MODELS";

    /** The authorized installed inventory on Node Alpha; used when the config omits models. */
    public static final String DEFAULT_MODEL_ALLOWLIST = "llama3.2:3b";

    public static final String AUTOPULL_DENIED = "0";
    public static final String AUTOSTART_DENIED = "0";

    private static final Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    private static final String FORBIDDEN_MOUNT = "/sdcard";

    /** Controlled configuration failure; the message is safe to show to the operator. */
    public static final class ConfigException extends Exception {
        public ConfigException(String message) {
            super(message);
        }
    }

    private final File home;
    private final File prefix;
    private final File venv;
    private final File osirisExecutable;
    private final List<String> modelAllowlist;

    private OsirisRuntimeConfig(File home, File prefix, File venv, File osirisExecutable,
                                List<String> modelAllowlist) {
        this.home = home;
        this.prefix = prefix;
        this.venv = venv;
        this.osirisExecutable = osirisExecutable;
        this.modelAllowlist = modelAllowlist;
    }

    public File getHome() { return home; }

    public File getPrefix() { return prefix; }

    public File getVenv() { return venv; }

    public File getOsirisExecutable() { return osirisExecutable; }

    public List<String> getModelAllowlist() { return modelAllowlist; }

    /**
     * Load and validate the runtime configuration.
     *
     * @param configFile      the properties file, must be canonically confined under {@code confinementRoot}
     * @param confinementRoot the Termux files directory root that all configured paths must live under
     */
    public static OsirisRuntimeConfig load(File configFile, File confinementRoot) throws ConfigException {
        if (configFile == null || confinementRoot == null)
            throw new ConfigException("missing configuration path");
        File root = canonical(confinementRoot);
        if (!isConfined(canonical(configFile), root))
            throw new ConfigException("runtime configuration must live in private application storage: " + configFile);
        if (configFile.isFile() && isUnder(configFile, new File(FORBIDDEN_MOUNT)))
            throw new ConfigException("runtime configuration may not be read from /sdcard");
        if (!configFile.isFile())
            throw new ConfigException("no OSIRIS runtime configuration at " + configFile
                + " (expected " + CONFIG_RELATIVE_PATH + " in private app storage)");

        Map<String, String> props = readPropertiesStrict(configFile);

        File home = requireConfinedDir(props, KEY_HOME, root, "home directory");
        File prefix = requireConfinedDir(props, KEY_PREFIX, root, "termux prefix");
        File venv = requireConfinedDir(props, KEY_VENV, root, "OSIRIS virtual environment");

        File venvBin = new File(venv, "bin");
        if (!venvBin.isDirectory())
            throw new ConfigException("invalid virtual environment (missing bin/): " + venv);

        File osiris = new File(venvBin, "osiris");
        if (!isConfined(canonical(osiris), canonical(venv)))
            throw new ConfigException("OSIRIS executable escapes the virtual environment: " + osiris);
        if (!osiris.isFile())
            throw new ConfigException("OSIRIS executable not found: " + osiris);
        if (!isExecutable(osiris))
            throw new ConfigException("OSIRIS executable is not executable: " + osiris);

        List<String> models = parseModels(props.get(KEY_MODELS));

        return new OsirisRuntimeConfig(home, prefix, venv, osiris, models);
    }

    /**
     * The explicit child-process environment for an OSIRIS Console session. Returned as an
     * insertion-ordered map; {@code TermuxSession.execute} applies it after the base shell
     * environment, so these values always win over inherited configuration.
     */
    public Map<String, String> buildChildEnvironment() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put(ENV_HOME, home.getAbsolutePath());
        env.put(ENV_PREFIX, prefix.getAbsolutePath());
        env.put(ENV_VIRTUAL_ENV, venv.getAbsolutePath());
        env.put(ENV_PATH, new File(venv, "bin").getAbsolutePath() + File.pathSeparator
            + new File(prefix, "bin").getAbsolutePath());
        env.put(ENV_OSIRIS_OLLAMA_AUTOPULL, AUTOPULL_DENIED);
        env.put(ENV_OSIRIS_OLLAMA_AUTOSTART, AUTOSTART_DENIED);
        env.put(ENV_OSIRIS_OLLAMA_MODELS, String.join(",", modelAllowlist));
        return Collections.unmodifiableMap(env);
    }

    private static Map<String, String> readPropertiesStrict(File file) throws ConfigException {
        List<String> lines;
        try {
            lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ConfigException("cannot read runtime configuration: " + e.getMessage());
        }
        Map<String, String> props = new LinkedHashMap<>();
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) throw new ConfigException("malformed configuration line: " + line);
            String key = line.substring(0, eq).trim();
            if (props.containsKey(key))
                throw new ConfigException("duplicate configuration key: " + key);
            props.put(key, line.substring(eq + 1).trim());
        }
        return props;
    }

    private static File requireConfinedDir(Map<String, String> props, String key, File root, String label)
        throws ConfigException {
        String value = props.get(key);
        if (value == null || value.isEmpty())
            throw new ConfigException("missing required configuration key: " + key);
        if (!new File(value).isAbsolute())
            throw new ConfigException(label + " must be an absolute path: " + value);
        File dir = canonical(new File(value));
        if (isUnder(dir, new File(FORBIDDEN_MOUNT)))
            throw new ConfigException(label + " may not live under /sdcard: " + value);
        if (!isConfined(dir, root))
            throw new ConfigException(label + " escapes the Termux files directory: " + value);
        if (!dir.isDirectory())
            throw new ConfigException(label + " is not a directory: " + value);
        return dir;
    }

    private static List<String> parseModels(String raw) throws ConfigException {
        if (raw == null || raw.trim().isEmpty()) {
            if (raw != null && raw.trim().isEmpty())
                throw new ConfigException("model allowlist is empty; refusing to launch without an explicit allowlist");
            return Collections.singletonList(DEFAULT_MODEL_ALLOWLIST);
        }
        List<String> models = new ArrayList<>();
        for (String part : raw.split(",")) {
            String model = part.trim();
            if (model.isEmpty()) continue;
            if (!MODEL_NAME.matcher(model).matches())
                throw new ConfigException("invalid model name in allowlist: " + model);
            if (!models.contains(model)) models.add(model);
        }
        if (models.isEmpty())
            throw new ConfigException("model allowlist is empty; refusing to launch without an explicit allowlist");
        return Collections.unmodifiableList(models);
    }

    private static File canonical(File file) throws ConfigException {
        try {
            return file.getCanonicalFile();
        } catch (IOException e) {
            throw new ConfigException("cannot resolve path " + file + ": " + e.getMessage());
        }
    }

    private static boolean isExecutable(File file) throws ConfigException {
        if (!file.canExecute()) return false;
        try {
            return java.nio.file.Files.getPosixFilePermissions(file.toPath())
                .contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);
        } catch (UnsupportedOperationException | IOException e) {
            // Non-POSIX filesystem (e.g. Windows dev host): canExecute() is the best available check.
            return true;
        }
    }

    private static boolean isConfined(File path, File root) {
        return path.equals(root) || path.getPath().startsWith(root.getPath() + File.separator);
    }

    private static boolean isUnder(File path, File ancestor) {
        return isConfined(path, ancestor);
    }
}
