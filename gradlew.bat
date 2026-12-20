@echo off
setlocal
set "GRADLE_BIN=%USERPROFILE%\.gradle\wrapper\dists\gradle-8.2.1-all\g17bst9dm2hetrgm9wo7pmwi\gradle-8.2.1\bin\gradle.bat"
if exist "%GRADLE_BIN%" (
    call "%GRADLE_BIN%" %*
    exit /b %ERRORLEVEL%
)
where gradle >nul 2>nul
if %ERRORLEVEL%==0 (
    gradle %*
    exit /b %ERRORLEVEL%
)
echo Gradle 8.2.1 not found. Install Gradle or open in Android Studio to generate the wrapper.
exit /b 1
