# Run from the repository root, once per profile in separate terminals.
param(
    [ValidateSet("host", "primary", "browser", "fresh")]
    [string] $Name = "host",
    [string] $BiglyBT = "C:\Program Files\BiglyBT"
)
$ErrorActionPreference = "Stop"
$ports = @{host = 29831; primary = 29832; browser = 29834; fresh = 29835}
$root = Join-Path (Get-Location) ".verification/$Name"
if ((Test-Path -LiteralPath $root) -and !(Test-Path -LiteralPath "$root/isolated")) {
    throw "Expected an empty or isolated profile directory"
}
$jar = (Resolve-Path "target/biglybt-qbtwebui-0.1.0.jar").Path
$hostJar = (Resolve-Path ".deps/host.jar").Path
$cli = (Resolve-Path "$BiglyBT/commons-cli.jar").Path
$plug = "$root/profile/plugins/qbtwebui"
New-Item -ItemType Directory -Path "$root/app","$root/docs","$root/downloads","$root/harness","$plug/state" -Force | Out-Null
New-Item -ItemType File -Path "$root/isolated" -Force | Out-Null
if (!(Test-Path "$root/pass")) {
    Set-Content -LiteralPath "$root/pass" -Value ([Guid]::NewGuid().ToString('N')) -Encoding ascii
}
if (!(Test-Path "$plug/state/settings.json")) {
    $json = @{web_ui_port = $ports[$Name]; locale = "en"; web_ui_address = "127.0.0.1"} | ConvertTo-Json
    Set-Content -LiteralPath "$plug/state/settings.json" -Value $json -Encoding ascii
}
Copy-Item -LiteralPath $jar -Destination "$plug/qbtwebui_0.1.0.jar" -Force
javac --release 17 -encoding UTF-8 -cp "$hostJar" -d "$root/harness" tools/Host.java
if ($LASTEXITCODE -ne 0) { throw "Unable to compile the integration host" }
$javaOptions = @(
    "-Xmx512m", "--add-opens=java.base/java.net=ALL-UNNAMED",
    "-Dbiglybt.config.path=$root/profile", "-Dbiglybt.install.path=$root/app",
    "-Dazureus.config.path=$root/profile", "-Dazureus.install.path=$root/app",
    "-Duser.home=$root/docs", "-DMULTI_INSTANCE=true", "-Djava.awt.headless=true",
    "-Dfile.encoding=UTF-8", "-cp", "$hostJar;$root/harness;$cli", "Host", "$root"
)
Write-Output "Waiting for 'Fixture ready' in $root/session.log. Stop via Set-Content .verification/$Name/cmd stop"
java @javaOptions *> "$root/session.log"
if ($LASTEXITCODE -ne 0) { throw "Isolated host stopped unexpectedly. See $root/session.log" }
