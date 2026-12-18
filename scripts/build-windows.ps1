param([string] $OutputDirectory = "")
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (!$OutputDirectory) {
  $OutputDirectory = Join-Path $root ('artifacts/windows-x64-' + [Guid]::NewGuid().ToString('N'))
}
$out = [System.IO.Path]::GetFullPath($OutputDirectory)
if (Test-Path -LiteralPath $out) { throw 'Use a new output directory; this script does not overwrite a deployment.' }
if ((& go version) -notmatch '^go version go1\.27\.5 ') { throw 'Expected Go 1.27.5.' }
$previous = @{}
foreach ($name in @('GOOS','GOARCH','GOAMD64','CGO_ENABLED','GOTOOLCHAIN')) {
  $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
try {
  $env:GOOS='windows';$env:GOARCH='amd64';$env:GOAMD64='v1';$env:CGO_ENABLED='0';$env:GOTOOLCHAIN='local'
  $stagedHelper = Join-Path ([IO.Path]::GetTempPath()) ('RuveSftp-'+[Guid]::NewGuid().ToString('N')+'.exe')
  Push-Location (Join-Path $root 'sftp')
  try {
    & go build -mod=vendor -trimpath -buildvcs=false -o $stagedHelper .
    if ($LASTEXITCODE -ne 0) { throw 'Go SFTP helper build failed.' }
  } finally { Pop-Location }
  $hash = (Get-FileHash -LiteralPath $stagedHelper -Algorithm SHA256).Hash
  Push-Location $root
  try {
    & dotnet publish 'windows/windows/RuveMedia.csproj' -c Release -r win-x64 --self-contained true `
      -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true `
      -p:ContinuousIntegrationBuild=true -p:DebugType=None -p:DebugSymbols=false "-p:RuveSftpSha256=$hash" -o $out
    if ($LASTEXITCODE -ne 0) { throw 'Bridge build failed.' }
  } finally { Pop-Location }
  Copy-Item -LiteralPath $stagedHelper -Destination (Join-Path $out 'RuveSftp.exe')
  Copy-Item -LiteralPath (Join-Path $root 'windows/README-WINDOWS-034.md') -Destination $out
  Get-FileHash -LiteralPath @((Join-Path $out 'RuveMedia.exe'),(Join-Path $out 'RuveSftp.exe')) -Algorithm SHA256
} finally {
  if ($stagedHelper -and (Test-Path -LiteralPath $stagedHelper)) { Remove-Item -LiteralPath $stagedHelper }
  foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name,$previous[$name],'Process') }
}
