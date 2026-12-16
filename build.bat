@echo off
rem Rebuilds jars\Wingman.jar against YOUR copy of the game: the same steps as build.sh. Needs a JDK (javac, jar) on PATH.
rem Usage: build.bat                 (uses the CORE folder below)
rem        build.bat "D:\Games\Starsector\starsector-core"
setlocal EnableDelayedExpansion
set "CORE=C:\Program Files (x86)\Fractal Softworks\Starsector\starsector-core"
if not "%~1"=="" set "CORE=%~1"
if not exist "%CORE%\starfarer.api.jar" (
  echo Cannot find starfarer.api.jar in "%CORE%" - pass the starsector-core folder, or edit CORE in build.bat
  goto :fail
)
if exist build rmdir /s /q build
mkdir build\stub build\tools build\classes build\agent build\gen\wingman

rem Stand-ins for a few game classes whose names Java source cannot spell (see tools\PatchPackage.java).
dir /s /b tools\stub\*.java > build\stubs.txt
javac -nowarn --release 8 -cp "%CORE%\*" -d build\stub @build\stubs.txt || goto :fail
javac -nowarn -d build\tools tools\PatchPackage.java tools\GameNames.java || goto :fail

rem The battle's message feed and its line class, as this game build names them (MessageSpy extends the feed).
set FEED=
set LINE=
set FEEDCALL=
set n=0
for /f "usebackq delims=" %%L in (`java -noverify -cp build\tools GameNames "%CORE%" 2^>nul`) do (
  set /a n+=1
  if !n!==1 set "FEED=%%L"
  if !n!==2 set "LINE=%%L"
  if !n!==3 set "FEEDCALL=%%L"
)
if not defined FEEDCALL (
  echo Cannot read the message feed's names from "%CORE%"
  goto :fail
)

rem The optional agent (jars\WingmanAgent.jar, see docs\TECHNICAL.md section 9): its own jar.
dir /s /b agent\src\*.java > build\agentsources.txt
javac -nowarn -encoding UTF-8 --release 8 -cp "%CORE%\*" -d build\agent @build\agentsources.txt || goto :fail
jar cfm jars\WingmanAgent.jar agent\MANIFEST.MF -C build\agent wingman || goto :fail

rem The build stamp in the log ("Wingman: build ..."): this version and when it was built.
set VER=unknown
for /f "tokens=2 delims=:" %%V in ('findstr /r /c:"^ *.version.:" mod_info.json') do for %%W in (%%V) do set "VER=%%~W"
for /f "usebackq delims=" %%D in (`powershell -NoProfile -Command "(Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mmZ')"`) do set "STAMP=%%D"
> build\gen\wingman\Build.java echo package wingman;
>> build\gen\wingman\Build.java echo.
>> build\gen\wingman\Build.java echo /** Which build of the jar this is (written by build.bat), for the log: zips of one version differ. */
>> build\gen\wingman\Build.java echo final class Build {
>> build\gen\wingman\Build.java echo     private Build() {}
>> build\gen\wingman\Build.java echo     static final String ID = "%VER% %STAMP%";
>> build\gen\wingman\Build.java echo }

rem Every source file but src\wingman\Build.java (that one is only for editors), plus the stamp above.
dir /s /b src\*.java | findstr /v /i /e /l "Build.java" > build\sources.txt
echo %CD%\build\gen\wingman\Build.java>> build\sources.txt
javac -nowarn -encoding UTF-8 --release 8 -cp "build\agent;build\stub;%CORE%\*" -d build\classes @build\sources.txt || goto :fail
java -cp build\tools PatchPackage build\classes\wingman\MessageSpy.class com/fs/starfarer/klass/Object/O0OO "%LINE%" || goto :fail
java -cp build\tools PatchPackage build\classes\wingman\MessageSpy.class com/fs/starfarer/klass/C "%FEED%" || goto :fail
if not "%FEEDCALL%"=="o00000" (
  java -cp build\tools PatchPackage build\classes\wingman\MessageSpy.class o00000 "%FEEDCALL%" || goto :fail
)
jar cf jars\Wingman.jar -C build\classes wingman || goto :fail

rem Classes the game's script sandbox would refuse to load (java.lang.reflect, file access): fail now, not in game.
python -c "pass" >nul 2>nul
if errorlevel 1 (
  echo WARNING: python not found, the script sandbox check was skipped ^(test\sandbox_check.py^)
) else (
  python test\sandbox_check.py jars\Wingman.jar || goto :fail
)
echo Built jars\Wingman.jar and jars\WingmanAgent.jar
if "%~1"=="" pause
exit /b 0

:fail
echo BUILD FAILED
if "%~1"=="" pause
exit /b 1
