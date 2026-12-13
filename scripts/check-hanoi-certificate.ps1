# Run a read-only lookup using the same checker as the admin pre-check.
param(
    [Parameter(Mandatory)][ValidateNotNullOrEmpty()][string]$LicenceNumber,
    [Parameter(Mandatory)][ValidateNotNullOrEmpty()][string]$CertificateName
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Text.UTF8Encoding]::new($false)
Push-Location (Join-Path $PSScriptRoot '..')
try {
    @($LicenceNumber, $CertificateName) | .\mvnw.cmd -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=com.dfoi.drfamilyoi.service.HanoiCertificateLookup'
    if ($LASTEXITCODE -ne 0) { throw "Certificate lookup failed to run (Maven exit $LASTEXITCODE)." }
} finally {
    Pop-Location
}
