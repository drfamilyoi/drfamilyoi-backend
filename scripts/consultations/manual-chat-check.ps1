# HUY-RUN ONLY. This script executes authenticated HTTP calls against Supabase through Spring.
# Agent must never run it. Synthetic ACTIVE fixture only, with no registered device tokens.
# POST (including exact replay) can change notification leases/outcomes and attempt FCM when configured.
# Requires PowerShell7, existing synthetic patient/pharmacist/outsider JWTs, manual066 applied.
param(
    [Parameter(Mandatory=$true)][uri]$BaseUrl,
    [Parameter(Mandatory=$true)][guid]$SessionId
)
$ErrorActionPreference='Stop'
$patientSecret=Read-Host 'Synthetic patient access JWT (hidden)' -AsSecureString
$peerSecret=Read-Host 'Synthetic assigned pharmacist access JWT (hidden)' -AsSecureString
$outsiderSecret=Read-Host 'Synthetic outsider access JWT (hidden)' -AsSecureString
$patientToken=[System.Net.NetworkCredential]::new('', $patientSecret).Password
$peerToken=[System.Net.NetworkCredential]::new('', $peerSecret).Password
$outsiderToken=[System.Net.NetworkCredential]::new('', $outsiderSecret).Password
$checks=0
function Assert-Check([bool]$Condition,[string]$Label) {
    if(-not $Condition) { throw "FAIL: $Label (no upstream body printed)" }
    $script:checks++
}
function Call-Api([string]$Method,[string]$Path,[string]$ActorToken,$Payload=$null) {
    $options=@{Method=$Method;Uri=($BaseUrl.AbsoluteUri.TrimEnd('/')+$Path);
        Headers=@{Authorization="Bearer $ActorToken"};SkipHttpErrorCheck=$true;TimeoutSec=60}
    if($null -ne $Payload) { $options.ContentType='application/json';$options.Body=ConvertTo-Json $Payload -Compress }
    $response=Invoke-WebRequest @options
    try { $data=$response.Content | ConvertFrom-Json } catch { throw 'FAIL: non-JSON API response (body withheld)' }
    return @{Status=[int]$response.StatusCode;Reply=$data}
}
try {
    $path="/api/v1/consultations/$SessionId"
    $detail=Call-Api GET $path $patientToken
    Assert-Check ($detail.Status -eq 200 -and $detail.Reply.data.session.status -eq 'ACTIVE' -and
        $detail.Reply.data.session.topic -eq 'DFOI239 manual HTTP fixture') 'synthetic ACTIVE fixture marker'
    $messageId=[guid]::NewGuid().ToString()
    $payload=@{id=$messageId;content='DFOI239 synthetic HTTP text';messageType='TEXT'}
    $first=Call-Api POST "$path/messages" $patientToken $payload
    Assert-Check ($first.Status -eq 200 -and $first.Reply.code -eq 0 -and $first.Reply.data.duplicate -eq $false) 'first save'
    $retry=Call-Api POST "$path/messages" $patientToken $payload
    Assert-Check ($retry.Status -eq 200 -and $retry.Reply.data.duplicate -eq $true -and
        $retry.Reply.data.message.id -eq $messageId -and
        $retry.Reply.data.message.sequence -eq $first.Reply.data.message.sequence) 'exact UUID retry'
    $changed=@{id=$messageId;content='DFOI239 changed synthetic HTTP text'}
    $conflict=Call-Api POST "$path/messages" $patientToken $changed
    Assert-Check ($conflict.Status -eq 409 -and $conflict.Reply.code -eq 4014 -and $null -eq $conflict.Reply.data) 'content conflict'
    $conflict=Call-Api POST "$path/messages" $peerToken $payload
    Assert-Check ($conflict.Status -eq 409 -and $conflict.Reply.code -eq 4014) 'sender conflict'
    $foreign=Call-Api GET "$path/messages" $outsiderToken
    Assert-Check ($foreign.Status -eq 403 -and $foreign.Reply.code -eq 4012) 'outsider GET forbidden'
    $foreign=Call-Api POST "$path/messages" $outsiderToken $payload
    Assert-Check ($foreign.Status -eq 403 -and $foreign.Reply.code -eq 4012) 'outsider POST forbidden'
    $cursor='0';$seen=[System.Collections.Generic.HashSet[string]]::new();$found=0
    do {
        $page=Call-Api GET "$path/messages?after=$cursor&limit=1" $peerToken
        Assert-Check ($page.Status -eq 200 -and $page.Reply.code -eq 0) 'participant history page'
        foreach($item in $page.Reply.data.items) {
            Assert-Check ($seen.Add([string]$item.id) -and [long]$item.sequence -gt [long]$cursor) 'ordered unique message'
            if($item.id -eq $messageId) { $found++ }
        }
        $cursor=[string]$page.Reply.data.nextAfter
    } while($page.Reply.data.hasMore)
    Assert-Check ($found -eq 1) 'one saved UUID in history'
    $empty=Call-Api GET "$path/messages?after=$cursor" $patientToken
    Assert-Check ($empty.Status -eq 200 -and $empty.Reply.data.items.Count -eq 0 -and
        $empty.Reply.data.nextAfter -eq $cursor -and $empty.Reply.data.session.status -eq 'ACTIVE') 'empty cursor and authoritative state'
    Write-Output "PASS: $checks manual HTTP assertions; synthetic saved message retained for Huy cleanup. No device/latency claim."
} finally {
    $patientToken=$null;$peerToken=$null;$outsiderToken=$null
    $patientSecret.Dispose();$peerSecret.Dispose();$outsiderSecret.Dispose()
}
