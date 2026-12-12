package com.example.exec;

interface IShellService {
    void destroy() = 16777114;
    String runPackageCommand(String action, String packageName) = 1;
}
