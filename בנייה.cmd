@echo off
chcp 65001 >nul
rem בונה את שני הצדדים ומוציא לתיקייה הזו: BtBridge.exe (Windows) ו-BtBridge.apk (Android).
rem Android לא בונה מנתיב עם עברית - מעתיקים לנתיב באנגלית, בונים, ומחזירים את ה-APK לכאן.
rem לפני כל גרסה חדשה: להגדיל את versionCode ו-versionName בקובץ android\app\build.gradle.kts, ואת Version ב-windows\BtBridge\BtBridge.csproj
rem קודם Android: תוכנת Windows נושאת בתוכה את ה-APK, כדי לעדכן את הטלפון בלי אינטרנט, ואת הדף שיוצר אפליקציה מאתר (maker).
set "ROOT=%~dp0"
set "DST=C:\src\btbridge-build"
rem כשלצד תיקיית הקוד יש "גרסאות ישנות", הגרסה המוכנה מועתקת בסוף גם לתיקייה שמעליה. אחרת הכול נשאר כאן.
set "OUT=%ROOT%"
if exist "%ROOT%..\גרסאות ישנות\" for %%i in ("%ROOT%..") do set "OUT=%%~fi\"

echo === Android ===
robocopy "%ROOT%android\app" "%DST%\app" /MIR /XD build /NFL /NDL /NJH /NJS >nul
for %%m in (link sample chat mail gemini site inject) do robocopy "%ROOT%android\%%m" "%DST%\%%m" /MIR /XD build /NFL /NDL /NJH /NJS >nul
robocopy "%ROOT%android\signing" "%DST%\signing" /MIR /NFL /NDL /NJH /NJS >nul
for %%f in (build.gradle.kts settings.gradle.kts gradle.properties local.properties) do copy /Y "%ROOT%android\%%f" "%DST%\%%f" >nul
rem ה-Java של Android Studio, ותיקייה זמנית קצרה (אחרת Java בווינדוס נכשל ב-loopback)
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
set "JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Windows\Temp"
call "%USERPROFILE%\.gradle\wrapper\dists\gradle-8.13-bin\5xuhj0ry160q40clulazy9h7d\gradle-8.13\bin\gradle.bat" -p "%DST%" assembleRelease %*
if errorlevel 1 (echo בניית Android נכשלה & exit /b 1)
copy /Y "%DST%\app\build\outputs\apk\release\app-release.apk" "%ROOT%BtBridge.apk" >nul
copy /Y "%DST%\chat\build\outputs\apk\release\chat-release.apk" "%ROOT%BtBridge-Chat.apk" >nul
copy /Y "%DST%\mail\build\outputs\apk\release\mail-release.apk" "%ROOT%BtBridge-Mail.apk" >nul
copy /Y "%DST%\gemini\build\outputs\apk\release\gemini-release.apk" "%ROOT%BtBridge-Gemini.apk" >nul

echo === יצירת אפליקציה מאתר ===
if not exist "%ROOT%maker\dist" mkdir "%ROOT%maker\dist"
powershell -NoProfile -ExecutionPolicy Bypass -File "%ROOT%maker\build.ps1" -Template "%DST%\site\build\outputs\apk\release\site-release.apk" -Out "%ROOT%maker\dist\maker.html"
if errorlevel 1 (echo בניית הדף נכשלה & exit /b 1)
copy /Y "%ROOT%maker\dist\maker.html" "%ROOT%יצירת אפליקציה מאתר.html" >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%ROOT%maker\build.ps1" -Page edit.html -Template "%DST%\inject\build\outputs\apk\release\inject-release.apk" -Out "%ROOT%maker\dist\edit.html"
if errorlevel 1 (echo בניית דף העריכה נכשלה & exit /b 1)
copy /Y "%ROOT%maker\dist\edit.html" "%ROOT%אפליקציה דרך המחשב.html" >nul

echo === Windows ===
dotnet publish "%ROOT%windows\BtBridge\BtBridge.csproj" -c Release -r win-x64 --self-contained false -p:PublishSingleFile=true -o "%ROOT%windows\publish" -nologo -v q
if errorlevel 1 (echo בניית Windows נכשלה & exit /b 1)
copy /Y "%ROOT%windows\publish\BtBridge.exe" "%ROOT%BtBridge.exe" >nul
if errorlevel 1 (echo BtBridge.exe פתוח עכשיו ולכן לא הוחלף. סגור אותו: ליד השעון - יציאה, ואז הרץ שוב. הגרסה החדשה נמצאת ב-windows\publish & exit /b 1)

rem ה-EXE ראשון: אם הוא פתוח ולא הוחלף, גם שאר הקבצים נשארים מהגרסה הקודמת.
if not "%OUT%"=="%ROOT%" copy /Y "%ROOT%BtBridge.exe" "%OUT%BtBridge.exe" >nul
if errorlevel 1 (echo BtBridge.exe פתוח עכשיו, ולכן התיקייה הראשית לא עודכנה. סגור אותו: ליד השעון - יציאה, ואז הרץ שוב. הגרסה החדשה נמצאת בתיקיית הקוד & exit /b 1)
if not "%OUT%"=="%ROOT%" for %%f in (BtBridge.apk BtBridge-Chat.apk BtBridge-Mail.apk BtBridge-Gemini.apk "יצירת אפליקציה מאתר.html" "אפליקציה דרך המחשב.html") do copy /Y "%ROOT%%%~f" "%OUT%%%~f" >nul

echo.
echo מוכן:
echo   %OUT%BtBridge.exe
echo   %OUT%BtBridge.apk
echo   %OUT%BtBridge-Chat.apk
echo   %OUT%BtBridge-Mail.apk
echo   %OUT%BtBridge-Gemini.apk
echo   %OUT%יצירת אפליקציה מאתר.html
echo   %OUT%אפליקציה דרך המחשב.html
