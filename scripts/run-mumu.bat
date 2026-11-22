@echo off
rem 一键迭代:构建 -> 连 MuMu -> 安装 -> 启动 -> logcat
rem 用法: run-mumu.bat [yt]
rem   yt = 额外做 adb reverse + 模拟器代理(YouTube 测试,需宿主机 Clash 7897)
setlocal
set PROJ=%~dp0..
set ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe
set PKG=com.example.calm
set DEV=127.0.0.1:16384
set APK=%PROJ%\app\build\outputs\apk\debug\app-debug.apk

if not exist "%ADB%" (
    echo [错误] 找不到 adb: %ADB%
    exit /b 1
)

echo [1/5] assembleDebug ...
pushd "%PROJ%"
call gradlew.bat :app:assembleDebug
if errorlevel 1 goto :fail
popd

echo [2/5] adb connect %DEV% ...
"%ADB%" connect %DEV%
"%ADB%" -s %DEV% get-state >nul 2>&1
if errorlevel 1 (
    echo [错误] MuMu 未连上,确认模拟器已启动(端口 %DEV%)
    goto :fail
)

echo [3/5] install -r ...
"%ADB%" -s %DEV% install -r "%APK%"
if errorlevel 1 goto :fail

if /i "%~1"=="yt" (
    echo [--] YouTube 代理模式: reverse tcp:7897 + 模拟器 http_proxy
    "%ADB%" -s %DEV% reverse tcp:7897 tcp:7897
    "%ADB%" -s %DEV% shell settings put global http_proxy 127.0.0.1:7897
)

echo [4/5] 启动 %PKG% ...
"%ADB%" -s %DEV% shell am force-stop %PKG%
"%ADB%" -s %DEV% shell monkey -p %PKG% -c android.intent.category.LAUNCHER 1 >nul

echo [5/5] logcat 按 pid 过滤(Ctrl+C 停止)...
"%ADB%" -s %DEV% logcat -c
for /f "delims=" %%i in ('"%ADB%" -s %DEV% shell pidof %PKG%') do set APPPID=%%i
if defined APPPID (
    "%ADB%" -s %DEV% logcat --pid=%APPPID%
) else (
    echo [--] 未取到 pid,输出全量 logcat
    "%ADB%" -s %DEV% logcat
)
goto :eof

:fail
popd 2>nul
echo [失败] 中止。
exit /b 1
