@echo off
rem Compiles and runs Wingman's tests against your game (build first: build.bat). Same as the Linux test run.
rem Usage: test.bat   or   test.bat "D:\Games\Starsector\starsector-core"
setlocal EnableDelayedExpansion
set "CORE=C:\Program Files (x86)\Fractal Softworks\Starsector\starsector-core"
if not "%~1"=="" set "CORE=%~1"
if not exist build\classes\wingman ( echo Build first: build.bat & goto :end )
if exist build\test rmdir /s /q build\test
mkdir build\test
set "CP=build\classes;build\test;%CORE%\*"
rem every test but BridgeTest (needs LunaLib) and LaneTest (out of date), and not the preview tool
dir /s /b test\*.java | findstr /v /i /l "preview modfakes BridgeTest.java LaneTest.java" > build\tests.txt
javac -nowarn -encoding UTF-8 -d build\test -cp "%CP%;test\modfakes" @build\tests.txt || ( echo TESTS DID NOT COMPILE & goto :end )
set FAILED=0
for %%T in (DataTest NetTest MotionTest LinkWatchTest AttackTest wingman.JumpTest wingman.SlotTest wingman.StatsTest wingman.StateTest wingman.FatesTest wingman.GuardTest wingman.TapTest wingman.net.GuessTest wingman.net.StallTest wingman.net.MeasureTest wingman.net.PartsTest wingman.net.PacerTest wingman.net.UdpStreamTest wingman.net.SecureTest wingman.net.HudTest wingman.net.NudgeTest wingman.DivisionsTest) do (
  java -cp "%CP%" %%T "%CORE%" > build\test\last.txt 2>&1
  if errorlevel 1 ( echo FAILED: %%T & type build\test\last.txt & set FAILED=1 ) else ( echo ok: %%T )
)
java -noverify -cp "%CP%" InternalsCheck "%CORE%" > build\test\last.txt 2>&1
if errorlevel 1 ( echo FAILED: InternalsCheck - the game's internals Wingman reaches have changed & type build\test\last.txt & set FAILED=1 ) else ( echo ok: InternalsCheck )
if !FAILED!==0 ( echo ALL TESTS PASSED ) else ( echo SOME TESTS FAILED, see above )
:end
if "%~1"=="" pause
