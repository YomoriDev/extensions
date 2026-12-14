@echo off
title Yomori - Publicar fuentes
cd /d "%~dp0"

echo ======================================================================
echo   Publicar RN Scanlation y Manhwa Latino
echo ======================================================================
echo.
echo 1. Compilando...
call gradlew.bat :rnscanlation:assembleRelease :manhwalatino:assembleRelease -q
if errorlevel 1 goto fail

echo.
echo 2. Firmando y subiendo...
python publish_batch.py
if errorlevel 1 goto fail

echo.
echo ======================================================================
echo   LISTO. En ZENTU: Mas ^> Extensiones ^> Actualizar todo.
echo ======================================================================
pause
exit /b 0

:fail
echo.
echo Algo fallo. Revisa el mensaje de arriba.
pause
exit /b 1
