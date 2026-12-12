# Run from the repository root, once per profile in separate terminals.
param(
    [ValidateSet("host", "primary", "browser", "fresh", "swt", "studio", "defaults")]
    [string] $Name = "host",
    [string] $BiglyBT = "C:\Program Files\BiglyBT"
)
$ErrorActionPreference = "Stop"
$ports = @{host = 29831; primary = 29832; browser = 29834; fresh = 29835; swt = 29836; studio = 29837; defaults = 29838}
$root = Join-Path (Get-Location) ".verification/$Name"
if ((Test-Path -LiteralPath $root) -and !(Test-Path -LiteralPath "$root/isolated")) {
    throw "Expected an empty or isolated profile directory"
}
$jar = Get-ChildItem -LiteralPath "build/libs" -Filter "qbtwebui_*.jar" -File |
    Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
if (!$jar) { throw "Build the plugin with Gradle first" }
$hostJar = (Resolve-Path ".deps/host.jar").Path
$cli = (Resolve-Path "$BiglyBT/commons-cli.jar").Path
$plug = "$root/profile/plugins/qbtwebui"
New-Item -ItemType Directory -Path "$root/app","$root/docs","$root/downloads","$root/harness","$plug/state" -Force | Out-Null
New-Item -ItemType File -Path "$root/isolated" -Force | Out-Null
if (!(Test-Path "$root/pass")) {
    Set-Content -LiteralPath "$root/pass" -Value ([Guid]::NewGuid().ToString('N')) -Encoding ascii
}
if (!(Test-Path "$plug/state/settings.json")) {
    $language = if ($Name -eq "defaults") {"zh_CN"} else {"en"}
    $json = @{web_ui_port = $ports[$Name]; locale = $language; web_ui_address = "127.0.0.1"} | ConvertTo-Json
    Set-Content -LiteralPath "$plug/state/settings.json" -Value $json -Encoding ascii
}
Copy-Item -LiteralPath $jar.FullName -Destination $plug -Force
$sources = @("tools/Host.java")
if ($Name -in "swt","studio","defaults") {
    $hostJar += ";" + (Resolve-Path ".deps/swt.jar").Path
    $sources += "tools/SwtFixture.java"
}
javac --release 17 -encoding UTF-8 -cp "$hostJar" -d "$root/harness" @sources
if ($LASTEXITCODE -ne 0) { throw "Unable to compile the integration host" }
$javaOptions = @(
    "-Xmx512m", "--add-opens=java.base/java.net=ALL-UNNAMED",
    "-Dbiglybt.config.path=$root/profile", "-Dbiglybt.install.path=$root/app",
    "-Dazureus.config.path=$root/profile", "-Dazureus.install.path=$root/app",
    "-Duser.home=$root/docs", "-DMULTI_INSTANCE=true", "-Djava.awt.headless=true",
    "-Dfile.encoding=UTF-8", "-cp", "$hostJar;$root/harness;$cli", "Host", "$root"
)
Write-Output "Waiting for 'Fixture ready' in $root/session.log. Stop via Set-Content .verification/$Name/cmd stop"
if ($Name -eq "studio") {
    py -3 tools/studio.py @javaOptions *> "$root/session.log"
} else {
    java @javaOptions *> "$root/session.log"
}
if ($LASTEXITCODE -ne 0) { throw "Isolated host stopped unexpectedly. See $root/session.log" }
