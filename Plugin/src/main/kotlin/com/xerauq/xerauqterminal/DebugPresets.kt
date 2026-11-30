package com.xerauq.xerauqterminal

internal data class DebugPreset(val name: String, val command: String)

internal val debugPresets = listOf(
    DebugPreset(
        "Local: latest Java exceptions",
        "/system/bin/logcat -b crash -d -s AndroidRuntime:E | grep -A 20 'FATAL EXCEPTION' | tail -n 100"
    ),
    DebugPreset("Local: complete crash buffer", "/system/bin/logcat -b crash -d -v threadtime"),
    DebugPreset("Local: latest 80 crash lines", "/system/bin/logcat -b crash -d -t 80"),
    DebugPreset("Local: live crash monitoring", "/system/bin/logcat -b crash -v threadtime -T 1"),
    DebugPreset("Local: recent errors", "/system/bin/logcat -b main -d -t 200 '*:E'"),
    DebugPreset("Local: CodeAssist/plugin processes", "ps -A | grep -E 'com.tyron.code|com.xerauq'"),
    DebugPreset("Local: ADB system properties", "getprop | grep -i adb"),
    DebugPreset("Local: Android build version", "getprop ro.build.version.release; getprop ro.build.version.sdk"),
    DebugPreset("Local: memory information", "cat /proc/meminfo | head -n 12"),
    DebugPreset("Local: disk space", "df -h ."),
    DebugPreset("Local: project files", "pwd; ls -la"),
    DebugPreset("Local: failed D8 stripped JARs", "find . -name '*.stripped.jar' -print"),
    DebugPreset("Local: incompatible cached JARs", "terminal_doctor"),
    DebugPreset("Git: repository status", "git status"),
    DebugPreset("ADB: connected devices", "adb devices"),
    DebugPreset("ADB: reconnect saved endpoint", "adb reconnect"),
    DebugPreset("ADB: Java crash logs", "adb logcat -d -s AndroidRuntime:E"),
    DebugPreset("ADB: live crash logs", "adb logcat -b crash -v threadtime -T 1"),
    DebugPreset("ADB: installed package names", "adb shell pm list packages"),
    DebugPreset("ADB: device memory", "adb shell dumpsys meminfo")
)
internal val commonCommands = listOf(
    "ls",
    "ls -la",
    "cd ",
    "pwd",
    "cat ",
    "grep ",
    "find ",
    "git status",
    "git help",
    "adb devices",
    "adb reconnect",
    "adb help",
    "python --version",
    "terminal_help"
) + debugPresets.map { it.command }
