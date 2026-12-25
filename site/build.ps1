# בונה את האתר לתיקייה אחת, מוכנה להעלאה לענף gh-pages.
#   powershell -ExecutionPolicy Bypass -File site\build.ps1 -Maker <הדף הבנוי של maker> [-Editor <הדף הבנוי של עריכת APK>] [-Out <תיקייה>]
# בלי -Editor, החלק של העריכה לא מופיע באתר.
param([Parameter(Mandatory)][string]$Maker, [string]$Editor, [string]$Out)
$ErrorActionPreference = 'Stop'
if (-not $Out) { $Out = Join-Path $PSScriptRoot 'dist' }
$utf8 = New-Object System.Text.UTF8Encoding($false)
New-Item -ItemType Directory -Force $Out | Out-Null
$Out = (Resolve-Path -LiteralPath $Out).ProviderPath

$version = ([xml][IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\windows\BtBridge\BtBridge.csproj'))).SelectSingleNode('//Version').InnerText
$page = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'index.html'), $utf8).Replace('@@version@@', $version)
if (-not $Editor) { $page = [regex]::Replace($page, '(?s)\s*<!--edit-->.*?<!--/edit-->', '') }
# האפליקציה SMS ימות לא נמצאת במאגר: הקובץ שלה מונח ב-site\SMS-Yemot.apk במחשב הזה בלבד.
$sms = Join-Path $PSScriptRoot 'SMS-Yemot.apk'
if (Test-Path -LiteralPath $sms) { Copy-Item -LiteralPath $sms $Out -Force }
else {
    Write-Warning 'site\SMS-Yemot.apk חסר, ולכן SMS ימות לא מופיעה באתר'
    $page = [regex]::Replace($page, '(?s)\s*<!--sms-->.*?<!--/sms-->', '')
}
if ($page.Contains('@@')) { throw 'site: נשאר סימון שלא הוחלף' }
[IO.File]::WriteAllText((Join-Path $Out 'index.html'), $page, $utf8)

# הכלים הם אותם קבצים שנפתחים מהתוכנה. באתר נוסף להם רק קישור חזרה.
function Add-Tool([string]$from, [string]$name) {
    $parts = [IO.File]::ReadAllText((Resolve-Path -LiteralPath $from).ProviderPath, $utf8).Split([string[]]@('<main>'), [StringSplitOptions]::None)
    if ($parts.Length -ne 2) { throw "site: <main> ב-$from - $($parts.Length - 1)" }
    [IO.File]::WriteAllText((Join-Path $Out $name), $parts[0] + "<main>`n  <p><a href=`"./`" style=`"color:var(--blue)`">חזרה לאתר גשר בלוטוס</a></p>" + $parts[1], $utf8)
}
Add-Tool $Maker 'make.html'
if ($Editor) { Add-Tool $Editor 'edit.html' }

foreach ($f in 'style.css', 'site.js', 'icon.svg', 'chat.svg', 'mail.svg', 'sms.svg') { Copy-Item (Join-Path $PSScriptRoot $f) $Out -Force }
Copy-Item (Join-Path $PSScriptRoot 'fonts') $Out -Recurse -Force
# בלי זה גיטהאב מעביר את הקבצים דרך Jekyll
[IO.File]::WriteAllText((Join-Path $Out '.nojekyll'), '', $utf8)
"האתר, גרסה ${version}: $Out"
