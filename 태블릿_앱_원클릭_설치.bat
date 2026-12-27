@echo off
chcp 65001 > nul
title 고기처럼 0819 보이스콜벨 태블릿 설치기
echo ====================================================
echo  [고기처럼 0819] 보이스콜벨 최신앱 태블릿 원클릭 설치
echo ====================================================
echo.

set ADB="C:\Users\USER\AppData\Local\Android\Sdk\platform-tools\adb.exe"
set APK="d:\Calling Voice Button\app\build\outputs\apk\debug\app-debug.apk"

echo 1. 태블릿 연결 상태를 확인하고 있습니다...
%ADB% devices
echo.

echo 2. 태블릿에 최신 앱을 설치하고 있습니다. 잠시만 기다려 주세요...
%ADB% install -r %APK%

if %ERRORLEVEL% EQU 0 (
    echo.
    echo ====================================================
    echo  [성공!] 태블릿에 최신 앱 설치가 완료되었습니다!
    echo ====================================================
    echo.
    echo 앱을 자동으로 실행합니다...
    %ADB% shell am start -n com.experiment.callingvoicetest/.MainActivity
) else (
    echo.
    echo [주의] 설치에 실패했습니다. 아래 사항을 확인해 주세요:
    echo  1. 태블릿과 PC가 USB 케이블로 잘 연결되어 있나요?
    echo  2. 태블릿 화면에 'USB 디버깅을 허용하시겠습니까?' 창이 뜨면 [허용]을 눌러주세요.
)

echo.
pause