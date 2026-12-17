@echo off
setlocal
if /i "%VSCMD_ARG_TGT_ARCH%"=="x64" goto compile
for /f "usebackq tokens=*" %%i in (`"%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "VSROOT=%%i"
if not defined VSROOT exit /b 1
call "%VSROOT%\VC\Auxiliary\Build\vcvars64.bat"
if errorlevel 1 exit /b 1
:compile
pushd "%~1" || exit /b 1
rc /nologo /fo Maintenance.res "%~dp0Maintenance.rc"
if errorlevel 1 exit /b 1
cl /nologo /W4 /O2 /MT /LD /DUNICODE /D_UNICODE "%~dp0Maintenance.cpp" Maintenance.res msi.lib user32.lib /link /out:Maintenance.dll
set "RESULT=%ERRORLEVEL%"
popd
exit /b %RESULT%
