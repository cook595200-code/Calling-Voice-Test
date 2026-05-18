@echo off
title Calling Voice PC Receiver
echo Starting Calling Voice PC Receiver...
python pc_receiver.py
if %errorlevel% neq 0 (
    echo.
    echo [ERROR] Python is not installed or not in PATH, or another program is using port 8888.
    echo.
    pause
)
