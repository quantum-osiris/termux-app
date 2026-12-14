package com.termux.app.osiris;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.TermuxService;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;

import java.io.File;
import java.util.HashMap;

/**
 * ACT-03: launches a native "OSIRIS Console" terminal session.
 *
 * The session runs the actual installed canonical OSIRIS executable (resolved through
 * validated runtime configuration, never a hardcoded path and never a script from
 * /sdcard) inside the upstream Termux PTY. The child environment is constructed
 * explicitly by {@link OsirisRuntimeConfig#buildChildEnvironment()} so the restrictive
 * acquisition/autostart settings apply regardless of .bashrc or login-shell behavior.
 */
public final class OsirisSessionLauncher {

    public static final String SESSION_LABEL = "OSIRIS Console";

    private OsirisSessionLauncher() {
    }

    /** Load and validate the runtime configuration from private application storage. */
    @NonNull
    public static OsirisRuntimeConfig loadConfig(@NonNull Context context)
        throws OsirisRuntimeConfig.ConfigException {
        File filesDir = context.getFilesDir();
        if (filesDir == null)
            throw new OsirisRuntimeConfig.ConfigException("private application storage is unavailable");
        File configFile = new File(filesDir, OsirisRuntimeConfig.CONFIG_RELATIVE_PATH);
        File confinementRoot = new File(TermuxConstants.TERMUX_FILES_DIR_PATH);
        return OsirisRuntimeConfig.load(configFile, confinementRoot);
    }

    /**
     * Create the OSIRIS Console session in the given service.
     *
     * @param workingDirectory directory the session starts in (the current session's cwd)
     * @return the new session, or null if the service could not start it
     */
    @Nullable
    public static TermuxSession createSession(@NonNull TermuxService service, @NonNull Context context,
                                              @Nullable String workingDirectory)
        throws OsirisRuntimeConfig.ConfigException {
        OsirisRuntimeConfig config = loadConfig(context);
        ExecutionCommand executionCommand = new ExecutionCommand(TermuxShellManager.getNextShellId(),
            config.getOsirisExecutable().getAbsolutePath(), null, null, workingDirectory,
            ExecutionCommand.Runner.TERMINAL_SESSION.getName(), false);
        executionCommand.commandLabel = SESSION_LABEL;
        executionCommand.shellName = SESSION_LABEL;
        return service.createTermuxSession(executionCommand,
            new HashMap<>(config.buildChildEnvironment()));
    }
}
