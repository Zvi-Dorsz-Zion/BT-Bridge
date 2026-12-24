<#
  אוסף את ההצעות לרשימת האתרים המשותפת, ומכניס לרשימה רק את מה שאושר.

  שלב 1, איסוף. קורא את הפניות הפתוחות וסופר כמה ביקשו כל אתר. לא משנה כלום בגיטהאב:
    .\collect.ps1 -Repo שם-החשבון/שם-המאגר
  נוצר הקובץ "הצעות לאתרים.csv" בתיקייה הנוכחית. בעמודה "לאשר" כותבים כן בכל שורה שנכנסת.

  שלב 2, עדכון sites.json מתוך השורות שאושרו:
    .\collect.ps1 -Apply
#>
param([string]$Repo, [switch]$Apply, [string]$File = 'הצעות לאתרים.csv')
$ErrorActionPreference = 'Stop'
$list = Join-Path $PSScriptRoot 'sites.json'
$now = [IO.File]::ReadAllText($list) | ConvertFrom-Json
$sites = @{}
foreach ($p in $now.sites.PSObject.Properties) { $sites[$p.Name] = $p.Value }
$ways = @{ live = 'העתק חי'; picture = 'תמונה'; fast = 'מצב מהיר' }
$good = '^[\p{L}\p{N}._-]{1,253}$'

if ($Apply) {
    $added = 0
    foreach ($r in Import-Csv -LiteralPath $File -Encoding UTF8) {
        if ($r.'לאשר'.Trim() -ne 'כן') { continue }
        if ($r.'אתר' -notmatch $good -or -not $ways.ContainsKey($r.'קוד')) { throw "שורה לא תקינה: $($r.'אתר') $($r.'קוד')" }
        $sites[$r.'אתר'] = $r.'קוד'
        $added++
    }
    if ($added -eq 0) { Write-Host 'אין שורות שאושרו. הרשימה לא השתנתה.'; exit }
    $names = [string[]]@($sites.Keys)
    [Array]::Sort($names, [StringComparer]::Ordinal)
    $lines = $names | ForEach-Object { '    "{0}": "{1}"' -f $_, $sites[$_] }
    $text = "{`n  ""date"": ""$(Get-Date -Format 'yyyy-MM-dd')"",`n  ""sites"": {`n" + ($lines -join ",`n") + "`n  }`n}`n"
    $null = $text | ConvertFrom-Json
    [IO.File]::WriteAllText($list, $text, (New-Object Text.UTF8Encoding $false))
    Write-Host "אושרו $added. ברשימה יש עכשיו $($names.Count) אתרים. כדי שתגיע למשתמשים צריך להעלות את sites.json לענף הראשי."
    exit
}

if (-not $Repo) { throw 'חסר שם המאגר של הפניות: -Repo חשבון/מאגר' }
[Console]::OutputEncoding = [Text.Encoding]::UTF8
# שורה לכל פנייה: המספר שלה והתוכן, כ-JSON.
$raw = gh api --paginate "repos/$Repo/issues?state=open&per_page=100" --jq '.[] | {n: .number, b: .body} | @json'
if ($LASTEXITCODE -ne 0) { throw 'הקריאה מגיטהאב נכשלה' }
$count = @{}
$issues = 0
foreach ($line in $raw) {
    $issues++
    # אתר נספר פעם אחת בכל פנייה.
    $seen = @{}
    foreach ($l in (($line | ConvertFrom-Json).b -split "`n")) {
        $site, $way, $more = $l.Trim() -split ' '
        if ($more -or $site -notmatch $good -or -not $way -or -not $ways.ContainsKey($way) -or $seen[$site]) { continue }
        $seen[$site] = $true
        $count["$site $way"]++
    }
}
$rows = foreach ($k in $count.Keys) {
    $site, $way = $k -split ' '
    $old = $sites[$site]
    if ($old -eq $way) { continue }
    [pscustomobject]@{ 'לאשר' = ''; 'אתר' = $site; 'דרך' = $ways[$way]; 'כמה ביקשו' = $count[$k]; 'ברשימה עכשיו' = $(if ($old) { $ways[$old] } else { '' }); 'קוד' = $way }
}
if (-not $rows) { Write-Host "נקראו $issues פניות. אין בהן הצעות חדשות."; exit }
$rows | Sort-Object @{ e = 'כמה ביקשו'; Descending = $true }, 'אתר' | Export-Csv -LiteralPath $File -Encoding UTF8 -NoTypeInformation
Write-Host "נקראו $issues פניות, ובהן $(@($rows).Count) הצעות חדשות. הקובץ: $File"
