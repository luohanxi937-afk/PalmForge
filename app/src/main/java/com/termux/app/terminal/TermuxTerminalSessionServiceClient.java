package app.pforge.app.terminal;

import android.app.Service;

import androidx.annotation.NonNull;

import app.pforge.app.TermuxService;
import app.pforge.shared.termux.shell.command.runner.terminal.TermuxSession;
import app.pforge.shared.termux.terminal.TermuxTerminalSessionClientBase;
import app.pforge.terminal.TerminalSession;
import app.pforge.terminal.TerminalSessionClient;

/** The {@link TerminalSessionClient} implementation that may require a {@link Service} for its interface methods. */
public class TermuxTerminalSessionServiceClient extends TermuxTerminalSessionClientBase {

    private static final String LOG_TAG = "TermuxTerminalSessionServiceClient";

    private final TermuxService mService;

    public TermuxTerminalSessionServiceClient(TermuxService service) {
        this.mService = service;
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxSession termuxSession = mService.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }

}
