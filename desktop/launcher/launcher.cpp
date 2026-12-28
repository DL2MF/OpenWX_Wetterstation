// Wetterstation.exe: the Windows launcher of the portable / installed app.
// Starts the bundled Java runtime without a console window:
//   <dir>\runtime\bin\javaw.exe -Djava.library.path=<dir>\native -cp <dir>\lib\* de.wetterstation.desktop.MainKt
// Extra arguments are passed on (e.g. -Dphoenixsdr.debug=true is not, Java options go before the class).
#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#include <string>

static std::wstring exeDir() {
    wchar_t path[MAX_PATH * 4];
    DWORD n = GetModuleFileNameW(nullptr, path, static_cast<DWORD>(sizeof(path) / sizeof(path[0])));
    std::wstring p(path, n);
    return p.substr(0, p.find_last_of(L"\\/"));
}

static bool exists(const std::wstring& p) { return GetFileAttributesW(p.c_str()) != INVALID_FILE_ATTRIBUTES; }

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR args, int) {
    const std::wstring dir = exeDir();
    const std::wstring java = dir + L"\\runtime\\bin\\javaw.exe";
    if (!exists(java)) {
        MessageBoxW(nullptr, (L"Java runtime not found:\n" + java).c_str(), L"Wetterstation", MB_ICONERROR);
        return 1;
    }
    std::wstring cmd = L"\"" + java + L"\" -Xmx2g -Dfile.encoding=UTF-8 -Dsun.java2d.uiScale.enabled=true"
        L" \"-Djava.library.path=" + dir + L"\\native\""
        L" -cp \"" + dir + L"\\lib\\*\" de.wetterstation.desktop.MainKt";
    if (args && *args) cmd += L" " + std::wstring(args);

    STARTUPINFOW si{};
    si.cb = sizeof si;
    PROCESS_INFORMATION pi{};
    if (!CreateProcessW(nullptr, cmd.data(), nullptr, nullptr, FALSE, 0, nullptr, dir.c_str(), &si, &pi)) {
        MessageBoxW(nullptr, L"Wetterstation could not be started.", L"Wetterstation", MB_ICONERROR);
        return 1;
    }
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return 0;
}
