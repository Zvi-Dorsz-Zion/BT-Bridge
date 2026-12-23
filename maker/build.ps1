# מאחד דף לקובץ אחד, עם מה שנבנה בשבילו באנדרואיד בתוכו. בנייה.cmd מריץ את זה אחרי הבנייה של אנדרואיד.
# יצירת אפליקציה מאתר:  powershell -ExecutionPolicy Bypass -File maker\build.ps1 -Template <site-release.apk> -Out <קובץ html>
# עריכת אפליקציה קיימת:  powershell -ExecutionPolicy Bypass -File maker\build.ps1 -Page edit.html -Template <inject-release.apk> -Out <קובץ html>
param([Parameter(Mandatory)][string]$Template, [Parameter(Mandatory)][string]$Out, [string]$Page = 'index.html')
$ErrorActionPreference = 'Stop'
$utf8 = New-Object System.Text.UTF8Encoding($false)
function Read-Part([string]$name) { [IO.File]::ReadAllText((Join-Path $PSScriptRoot $name), $utf8) }
$html = Read-Part $Page
# בלי ביטויים רגולריים בצד המוחלף: בקוד יש סימני דולר
function Set-Part([string]$from, [string]$to) {
    $script:parts = $html.Split([string[]]@($from), [StringSplitOptions]::None)
    if ($parts.Length -ne 2) { throw "maker: '$from' - $($parts.Length - 1)" }
    $script:html = $parts[0] + $to + $parts[1]
}
Set-Part '<link rel="stylesheet" href="style.css">' ("<style>`n" + (Read-Part 'style.css') + '</style>')
foreach ($js in [regex]::Matches($html, '<script src="([\w-]+\.js)"></script>') | ForEach-Object { $_.Groups[1].Value }) { Set-Part "<script src=`"$js`"></script>" ("<script>`n" + (Read-Part $js) + '</script>') }
$apk = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $Template).ProviderPath))
Set-Part '<script id="template" type="text/plain"></script>' ('<script id="template" type="text/plain">' + $apk + '</script>')
[IO.File]::WriteAllText($Out, $html, $utf8)
