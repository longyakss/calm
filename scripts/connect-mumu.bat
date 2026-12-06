@echo off
rem 只连模拟器 + 装已构建好的 APK + 启动(不重新构建)
rem 用法: connect-mumu.bat
rem 适合: 调试时反复重装,不想等 gradle 的场景;构建+迭代用 run-mumu.bat
rem 端口由 scripts\mumu-adb.ps1 自动发现,不写死。
setlocal
set PROJ=%~dp0..
set ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe
set PKG=com.example.calm
set APK=%PROJ%\app\build\outputs\apk\debug\app-debug.apk

if not exist "%ADB%" (
    echo [错误] 找不到 adb: %ADB%
    exit /b 1
)
if not exist "%APK%" (
    echo [错误] 还没有构建产物: %APK%
    echo        先跑一次 run-mumu.bat 或 gradlew :app:assembleDebug
    exit /b 1
)

echo [1/3] 自动发现 MuMu ...
for /f "delims=" %%i in ('powershell -NoProfile -ExecutionPolicy Bypass -File "%PROJ%\scripts\mumu-adb.ps1" -Quiet') do set DEV=%%i
if not defined DEV (
    echo [错误] 未发现可用的 MuMu 模拟器,请确认模拟器已启动
    exit /b 1
)
echo     设备: %DEV%

echo [2/3] install -r ...
"%ADB%" -s %DEV% install -r "%APK%"
if errorlevel 1 exit /b 1

echo [3/3] 启动 %PKG% ...
"%ADB%" -s %DEV% shell am force-stop %PKG%
"%ADB%" -s %DEV% shell monkey -p %PKG% -c android.intent.category.LAUNCHER 1 >nul
echo 完成。设备序列号: %DEV%
