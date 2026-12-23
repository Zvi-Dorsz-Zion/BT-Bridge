# מאחד את הדף שיוצר אפליקציה מאתר לקובץ אחד, עם התבנית בתוכו. בנייה.cmd מריץ את זה אחרי שהתבנית נבנתה.
#   powershell -ExecutionPolicy Bypass -File maker\build.ps1 -Template <site-release.apk> -Out <קובץ html>
param([Parameter(Mandatory)][string]$Template, [Parameter(Mandatory)][string]$Out)
$ErrorActionPreference = 'Stop'
$utf8 = New-Object System.Text.UTF8Encoding($false)
function Read-Part([string]$name) { [IO.File]::ReadAllText((Join-Path $PSScriptRoot $name), $utf8) }
$page = Read-Part 'index.html'
# בלי ביטויים רגולריים בצד המוחלף: בקוד יש סימני דולר
function Set-Part([string]$from, [string]$to) {
    $script:parts = $page.Split([string[]]@($from), [StringSplitOptions]::None)
    if ($parts.Length -ne 2) { throw "maker: '$from' - $($parts.Length - 1)" }
    $script:page = $parts[0] + $to + $parts[1]
}
Set-Part '<link rel="stylesheet" href="style.css">' ("<style>`n" + (Read-Part 'style.css') + '</style>')
foreach ($js in 'keys.js', 'apk.js', 'rules.js', 'page.js') { Set-Part "<script src=`"$js`"></script>" ("<script>`n" + (Read-Part $js) + '</script>') }
$apk = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $Template).ProviderPath))
Set-Part '<script id="template" type="text/plain"></script>' ('<script id="template" type="text/plain">' + $apk + '</script>')
[IO.File]::WriteAllText($Out, $page, $utf8)
