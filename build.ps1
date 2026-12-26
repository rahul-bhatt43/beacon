# Builds Beacon with the toolchain in D:\random\buzz-tools.
#   .\build.ps1                 run tests and build the installable APK
#   .\build.ps1 <gradle task>   run any Gradle task
#   .\build.ps1 -Install        build, then install on the phone connected by USB
param([switch]$Install, [Parameter(ValueFromRemainingArguments)][string[]]$Tasks)

$tools = 'D:\random\buzz-tools'
$env:JAVA_HOME = (Get-ChildItem "$tools\jdk" -Directory | Select-Object -First 1).FullName
$env:ANDROID_HOME = "$tools\sdk"

if (-not $Tasks) { $Tasks = @('testDebugUnitTest', 'assembleRelease') }
& "$tools\gradle-8.11.1\bin\gradle.bat" -p $PSScriptRoot --no-daemon --console=plain @Tasks
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$apk = "$PSScriptRoot\app\build\outputs\apk\release\app-release.apk"
if ($Install) { & "$tools\sdk\platform-tools\adb.exe" install -r $apk; exit $LASTEXITCODE }
