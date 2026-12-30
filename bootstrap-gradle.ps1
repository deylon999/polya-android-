# Run from the project directory after installing Android Studio and JDK 17.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$version = '8.13'
$url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"
$dir = Join-Path $PSScriptRoot '.gradle-bootstrap'
$archive = Join-Path $dir "gradle-$version-bin.zip"
$launcher = Join-Path $dir "gradle-$version\bin\gradle.bat"
New-Item -ItemType Directory -Force $dir | Out-Null
if (!(Test-Path $launcher)) {
    Invoke-WebRequest $url -OutFile $archive
    $expected = ((Invoke-WebRequest "$url.sha256").Content.ToString().Trim() -split '\s+')[0].ToLowerInvariant()
    $actual = (Get-FileHash $archive -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($expected -ne $actual) { throw 'Gradle SHA-256 verification failed.' }
    Expand-Archive -Path $archive -DestinationPath $dir -Force
}
& $launcher wrapper --gradle-version $version
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Write-Host 'Gradle wrapper generated. Open this folder in Android Studio.'
