#Requires -Version 7.0
<# HUY ONLY: running this contacts Supabase Auth and your running backend.
   Creates one persistent disposable consultation, then cancels it. May send request/state pushes.
   No agent should execute this file. Credentials and response bodies are not printed or saved.
   Covers basic API smoke checks only, not hosted ACLs/races, real eligibility, expiry or device delivery.
#>
param(
    [string]$BaseUrl = 'http://localhost:8080',
    [string]$SupabaseUrl,
    [string]$PublishableKey
)
$ErrorActionPreference = 'Stop'
$BaseUrl = $BaseUrl.TrimEnd('/')
if ([uri]$BaseUrl -and ([uri]$BaseUrl).Scheme -ne 'https' -and ([uri]$BaseUrl).Host -notin @('localhost','127.0.0.1','::1')) {
    throw 'Use HTTPS for a remote backend, or HTTP on localhost.'
}

function Invoke-CheckRequest {
    param([string]$Url, [string]$Method = 'GET', [hashtable]$Headers = @{}, [object]$Body = $null)
    $options = @{ Uri=$Url; Method=$Method; Headers=$Headers; SkipHttpErrorCheck=$true; TimeoutSec=90 }
    if ($null -ne $Body) {
        $options.ContentType = 'application/json'
        $options.Body = $Body | ConvertTo-Json -Depth 10 -Compress
    }
    try { $response = Invoke-WebRequest @options }
    catch { throw 'HTTP connection failed. Check the backend terminal and URL; do not share credentials or response bodies.' }
    $data = $null
    if ($response.Content) {
        try { $data = $response.Content | ConvertFrom-Json } catch { }
    }
    return @{ Status=[int]$response.StatusCode; Data=$data }
}
function Assert-Status {
    param([string]$Label, [hashtable]$Response, [int]$Expected)
    if ($Response.Status -ne $Expected) {
        $safeCode = if ($null -ne $Response.Data) { $Response.Data.code } else { $null }
        throw "$Label failed: HTTP $($Response.Status), expected $Expected, feature code $safeCode. Response body withheld."
    }
    Write-Host "PASS $Label (HTTP $Expected)"
}

Write-Host 'Manual test: creates and cancels ONE real disposable consultation; notifications may be sent.'
Write-Host 'Use your local dev backend, with migration063 applied and an approved On-Duty test pharmacist.'
if ([string]::IsNullOrWhiteSpace($SupabaseUrl)) { $SupabaseUrl = Read-Host 'Supabase project URL (https://...supabase.co)' }
$SupabaseUrl = $SupabaseUrl.TrimEnd('/')
if (([uri]$SupabaseUrl).Scheme -ne 'https') { throw 'Supabase Auth URL must use HTTPS.' }
if ([string]::IsNullOrWhiteSpace($PublishableKey)) { $PublishableKey = Read-Host 'Supabase publishable/anon key (NOT the backend secret)' }
if ($PublishableKey.StartsWith('sb_secret_')) { throw 'Use the publishable/anon key for test login, never the backend secret.' }
$pharmacistText = Read-Host 'Approved On-Duty test pharmacist user UUID'
$pharmacist = [guid]::Empty
if (-not [guid]::TryParseExact($pharmacistText,'D',[ref]$pharmacist)) { throw 'Canonical pharmacist UUID required.' }
$email = Read-Host 'Existing test PATIENT email'
$passwordSecure = Read-Host 'Test patient password (hidden)' -AsSecureString
$patientToken = $null
try {
    $passwordPlain = [System.Net.NetworkCredential]::new('', $passwordSecure).Password
    $login = Invoke-CheckRequest -Url "$SupabaseUrl/auth/v1/token?grant_type=password" -Method POST `
        -Headers @{apikey=$PublishableKey} -Body @{email=$email;password=$passwordPlain}
    $passwordPlain = $null
    Assert-Status 'test patient sign-in' $login 200
    $patientToken = $login.Data.access_token
    $patientId = $login.Data.user.id
    $login = $null
    if ([string]::IsNullOrWhiteSpace($patientToken)) { throw 'Sign-in returned no access token.' }
    $patientHeaders = @{Authorization="Bearer $patientToken"}

    Assert-Status 'no bearer rejected' (Invoke-CheckRequest "$BaseUrl/api/v1/consultations") 401
    Assert-Status 'invalid bearer rejected' (Invoke-CheckRequest "$BaseUrl/api/v1/consultations" -Headers @{Authorization='Bearer invalid'}) 401
    Assert-Status 'invalid limit rejected' (Invoke-CheckRequest "$BaseUrl/api/v1/consultations?limit=0" -Headers $patientHeaders) 400
    $directory = Invoke-CheckRequest "$BaseUrl/api/v1/consultations/pharmacists?limit=100" -Headers $patientHeaders
    Assert-Status 'directory' $directory 200
    if ($null -eq $directory.Data.data.items) { throw 'Directory response missing items.' }
    $chosen = @($directory.Data.data.items | Where-Object { $_.id -eq $pharmacist.ToString() })
    if ($chosen.Count -eq 0) { throw 'Pharmacist absent from first directory page. Check approval/suspension, or pagination if there are more than 100 entries.' }
    if (-not $chosen[0].onDuty) { throw 'Selected test pharmacist is Off Duty. Switch that disposable pharmacist On Duty and retry.' }
    $directory = $null

    $created = Invoke-CheckRequest "$BaseUrl/api/v1/consultations" -Method POST -Headers $patientHeaders `
        -Body @{pharmacistId=$pharmacist.ToString();topic='DFOI-235 manual API test';requestNote='Disposable test only'}
    Assert-Status 'create' $created 201
    $sid = $created.Data.data.session.id
    if ([string]::IsNullOrWhiteSpace($sid)) { throw 'Creation response missing session ID; do not blindly retry creation.' }
    if ($created.Data.data.session.status -ne 'PENDING' -or $created.Data.data.session.patientId -ne $patientId) {
        throw "Creation state/owner mismatch. Test session ID: $sid"
    }
    Write-Host "Test session ID: $sid (retain locally for follow-up; this is a persisted fixture)"
    $created = $null
    Assert-Status 'own detail' (Invoke-CheckRequest "$BaseUrl/api/v1/consultations/$sid" -Headers $patientHeaders) 200
    Assert-Status 'own pending list' (Invoke-CheckRequest "$BaseUrl/api/v1/consultations?status=PENDING" -Headers $patientHeaders) 200
    $cancelled = Invoke-CheckRequest "$BaseUrl/api/v1/consultations/$sid/cancel" -Method POST -Headers $patientHeaders
    Assert-Status 'patient cancel' $cancelled 200
    if ($cancelled.Data.data.session.status -ne 'CANCELLED' -or $cancelled.Data.data.session.cancelledBy -ne $patientId) {
        throw 'Cancellation state/owner mismatch.'
    }
    $repeat = Invoke-CheckRequest "$BaseUrl/api/v1/consultations/$sid/cancel" -Method POST -Headers $patientHeaders
    Assert-Status 'repeat cancel' $repeat 200
    if ($repeat.Data.data.session.status -ne 'CANCELLED') { throw 'Repeat cancel changed terminal state.' }
    Write-Host 'Basic API checks passed. Fixture remains CANCELLED; no database deletion performed.'
    Write-Host 'Pending: outsider/pharmacist ownership, stale duty, direct-client ACLs, races, real eligibility, expiry/job and physical FCM/device checks.'
} finally {
    $passwordPlain = $null; $passwordSecure = $null; $patientToken = $null
    $patientHeaders = $null; $login = $null; $created = $null; $cancelled = $null; $repeat = $null
}
