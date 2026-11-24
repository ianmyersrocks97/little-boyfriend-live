@echo off
rem Builds the host harness from the app's exact native DSP (needs VS 2022 Build Tools).
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul 2>nul
cd /d %~dp0
set CPP=..\..\app\src\main\cpp
cl /nologo /O2 /std:c++17 /EHsc /bigobj /D_USE_MATH_DEFINES /I %CPP% /I %CPP%\third_party\signalsmith-stretch\include /I %CPP%\third_party\signalsmith-linear\include harness.cpp /Fe:harness.exe
