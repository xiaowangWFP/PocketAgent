package com.pocketagent.tools.system;

interface IShizukuShellService {
    void destroy() = 16777114;
    int getUid() = 1;
    String execCommand(String command, String workingDir, int timeoutSec, int maxOutputChars) = 2;
}
