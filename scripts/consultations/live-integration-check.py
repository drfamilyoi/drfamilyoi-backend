"""Explicitly authorized live integration test, 2026-10-11.

Contacts real Supabase Auth/PostgREST and local Spring Boot. No secret output/files.
Fixtures are created through Auth Admin API. All writes target those new IDs.
A fixture-ID marker checkpoint permits private-outbox verification/cleanup through the Supabase plugin.
No deployment, schedule provisioning, real health data, Storage or physical push.
"""
from pathlib import Path
import concurrent.futures as futures
import datetime as dt
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
CFG = {}
for line in (ROOT / '.env').read_text(encoding='utf-8-sig').splitlines():
    if line.strip() and not line.lstrip().startswith('#') and '=' in line:
        key, value = line.split('=', 1)
        CFG[key.strip()] = value.strip().strip('"\'')
SUPABASE = CFG['SUPABASE_URL'].rstrip('/')
SECRET = CFG.get('SUPABASE_SECRET_KEY') or CFG.get('SUPABASE_SERVICE_ROLE_KEY')
PUBLIC = CFG['SUPABASE_PUBLISHABLE_KEY']
ADMIN = {'apikey': SECRET}
if not SECRET.startswith('sb_secret_'):
    ADMIN['Authorization'] = 'Bearer ' + SECRET
BASE = 'http://127.0.0.1:18080'
CP = str(ROOT/'target/classes') + os.pathsep + (ROOT/'target/live-classpath.txt').read_text().strip() + os.pathsep + str(ROOT/'target/live-test')
USERS = []
SESSIONS = []
RESULTS = []
PROCESS = None
JAVA = os.environ.get('DFOI235_TEST_JAVA', r'C:\Program Files\Java\jdk-21.0.12.1\bin\java.exe')


def wait_for_db_cleanup():
    """Reviewer writes this marker only after deleting SQL fixtures for exactly these users."""
    marker = ROOT/'target/dfoi235-db-cleaned.json'
    expected = sorted(u['id'] for u in USERS)
    print('Waiting for target/dfoi235-db-cleaned.json with matching users after SQL cleanup.',flush=True)
    while True:
        if marker.exists():
            try:
                if sorted(json.loads(marker.read_text()).get('users',[])) == expected:
                    marker.unlink()
                    return
            except (ValueError, OSError):
                pass
        time.sleep(0.5)


def request(url, method='GET', headers=None, body=None):
    data = None if body is None else json.dumps(body).encode()
    h = dict(headers or {})
    if data is not None:
        h['Content-Type'] = 'application/json'
    start = time.perf_counter()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method=method), timeout=60) as response:
            status, raw = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, raw = error.code, error.read()
    except Exception:
        raise RuntimeError('connection unavailable (details withheld)') from None
    try:
        payload = json.loads(raw)
    except Exception:
        payload = None
    return status, payload, round((time.perf_counter()-start)*1000, 1)


def check(label, response, expected, code=None):
    status, data, latency = response
    if status != expected or (code is not None and (not isinstance(data, dict) or data.get('code') != code)):
        safe = data.get('code') if isinstance(data, dict) else None
        raise RuntimeError(f'{label}: HTTP {status}, feature code {safe}; expected HTTP {expected}, code {code}')
    RESULTS.append({'test': label, 'http': status, 'milliseconds': latency})
    print(f'PASS {label}: HTTP {status}, {latency}ms', flush=True)
    return data


def api(user, path, method='GET', body=None):
    headers = {} if user is None else {'Authorization': 'Bearer ' + user['token']}
    return request(BASE+path, method, headers, body)


def db(table, query='', method='GET', body=None):
    return request(SUPABASE+'/rest/v1/'+table+query, method, {**ADMIN, 'Prefer': 'return=representation'}, body)


def start_backend(profile, allow):
    global PROCESS
    stop_backend()
    readiness = ROOT/'target/live-test-state.json'
    readiness.unlink(missing_ok=True)
    environment = dict(os.environ)
    # Explicitly avoid host-provided profile/opt-in overrides. Credentials stay in inherited ignored .env.
    environment['SPRING_PROFILES_ACTIVE'] = profile
    environment['CONSULTATION_ALLOW_IN_DEV'] = 'true' if allow else 'false'
    PROCESS = subprocess.Popen([JAVA,'-cp',CP,'LiveConsultationBackend','--server.port=18080',
        '--spring.profiles.active='+profile, '--consultations.allow-in-dev='+str(allow).lower()],
        cwd=ROOT, env=environment, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
    for _ in range(100):
        if PROCESS.poll() is not None:
            raise RuntimeError('local backend startup failed; output suppressed to avoid accidental secret disclosure')
        try:
            state = json.loads(readiness.read_text()) if readiness.exists() else {}
            if state.get('pid') != PROCESS.pid or state.get('profiles') != profile:
                time.sleep(0.3)
                continue
            response = request(BASE+'/health')
            if response[0] == 200:
                expected = 'ALLOWED' if profile == 'dev' and allow else 'UNAVAILABLE'
                if state.get('eligibility') != expected:
                    raise RuntimeError('test process eligibility configuration mismatch')
                print('BACKEND_READY '+profile+' eligibility='+state['eligibility'], flush=True)
                return
        except RuntimeError:
            pass
        time.sleep(0.3)
    raise RuntimeError('local backend startup timed out')


def stop_backend():
    global PROCESS
    if PROCESS is not None:
        PROCESS.terminate()
        try: PROCESS.wait(timeout=10)
        except subprocess.TimeoutExpired: PROCESS.kill(); PROCESS.wait(timeout=10)
        PROCESS = None


def create_user(label):
    email = 'dfoi235-live-'+secrets.token_hex(12)+'@example.invalid'
    password = secrets.token_urlsafe(36)
    data = check('create disposable Auth '+label,
        request(SUPABASE+'/auth/v1/admin/users','POST',ADMIN,
            {'email':email,'password':password,'email_confirm':True,
             'user_metadata':{'full_name':'TEST DO NOT USE DFOI235 '+label}}),200)
    uid = data.get('id') or (data.get('user') or {}).get('id')
    if not uid: raise RuntimeError('Auth create response missing fixture ID')
    user = {'id':uid,'token':None}
    USERS.append(user)
    login = check('Supabase password login '+label,
        request(SUPABASE+'/auth/v1/token?grant_type=password','POST',{'apikey':PUBLIC},
            {'email':email,'password':password}),200)
    user['token'] = login['access_token']
    # Password/email never saved or output. Real signed JWT remains only in this process.
    return user


def pharmacist_fixture(user):
    uid = user['id']
    status, data, latency = db('pharmacist_applications',method='POST',body={
        'user_id':uid,'status':'PENDING','certificate_name':'TEST ONLY','licence_number':'DFOI235-LIVE-'+uid,
        'certificate_path':uid+'/test-certificate','id_document_paths':[uid+'/test-id'],
        'portrait_path':uid+'/test-portrait','bank_bin':'000000','bank_name':'TEST ONLY',
        'account_number':'TEST ONLY','account_holder_name':'TEST ONLY','payment_qr_path':uid+'/test-qr',
        'specialties':['TEST ONLY']})
    check('pharmacist application fixture',(status,data,latency),201)
    aid = data[0]['id']
    check('fixture approval trigger',db('pharmacist_applications','?id=eq.'+aid,'PATCH',{'status':'APPROVED'}),200)
    duty(user, True)


def duty(user, on, suspended=False):
    check('fixture duty/suspension setup',db('pharmacist_profiles','?user_id=eq.'+user['id'],
        'PATCH',{'on_duty':on,'suspended':suspended}),200)


def create(patient, pharmacist, label='create targeted request'):
    data = check(label,api(patient,'/api/v1/consultations','POST',
        {'pharmacistId':pharmacist['id'],'topic':'DFOI235 live disposable test','requestNote':'TEST ONLY'}),201,0)
    session = data['data']['session']
    SESSIONS.append(session['id'])
    if session['patientId'] != patient['id'] or session['pharmacistId'] != pharmacist['id'] or session['status'] != 'PENDING':
        raise RuntimeError('targeted request DTO mismatch')
    return session['id']


def age_fixture(sid):
    age = (dt.datetime.now(dt.timezone.utc)-dt.timedelta(seconds=901)).isoformat()
    check('age only disposable session',db('consultation_sessions','?id=eq.'+sid,'PATCH',{'created_at':age}),200)


def check_client_acl(user):
    credentials = [('authenticated', {'apikey':PUBLIC,'Authorization':'Bearer '+user['token']}),('anonymous',{'apikey':PUBLIC})]
    for label, headers in credentials:
        for table in ['consultation_sessions','chat_messages']:
            response = request(SUPABASE+'/rest/v1/'+table+'?select=id&limit=1',headers=headers)
            check(label+' direct '+table+' read denied',response,403 if label=='authenticated' else 401)
        check(label+' forged-actor RPC denied',request(SUPABASE+'/rest/v1/rpc/consultation_request_api','POST',headers,
            {'p_operation':'list','p_actor':user['id'],'p_arguments':{}}),403 if label=='authenticated' else 401)


def main():
    start_backend('dev',True)
    patient = create_user('patient')
    outsider = create_user('outsider')
    pharmacist = create_user('pharmacist')
    pharmacist_fixture(pharmacist)
    print('FIXTURE_IDS '+json.dumps({'users':[u['id'] for u in USERS]}),flush=True)
    check('no bearer',api(None,'/api/v1/consultations'),401)
    check('invalid bearer',request(BASE+'/api/v1/consultations',headers={'Authorization':'Bearer invalid'}),401)
    check('invalid limit',api(patient,'/api/v1/consultations?limit=0'),400,4001)
    check('invalid status',api(patient,'/api/v1/consultations?status=WAITING'),400,4001)
    check('invalid UUID',api(patient,'/api/v1/consultations/not-a-uuid'),400,4001)
    directory = check('approved directory',api(patient,'/api/v1/consultations/pharmacists?limit=100'),200,0)
    entry = next((x for x in directory['data']['items'] if x['id']==pharmacist['id']),None)
    if not entry or not entry['onDuty'] or set(entry) != {'id','name','specialties','rating','ratingCount','onDuty'}:
        raise RuntimeError('directory allowlist or fixture mismatch')
    first = create(patient,pharmacist)
    check('own detail',api(patient,'/api/v1/consultations/'+first),200,0)
    check('own pending list',api(patient,'/api/v1/consultations?status=PENDING'),200,0)
    check('foreign detail',api(outsider,'/api/v1/consultations/'+first),404,4005)
    check('foreign cancellation',api(outsider,'/api/v1/consultations/'+first+'/cancel','POST'),404,4005)
    check('pharmacist patient-cancel',api(pharmacist,'/api/v1/consultations/'+first+'/cancel','POST'),403,4007)
    cancelled = check('patient cancellation',api(patient,'/api/v1/consultations/'+first+'/cancel','POST'),200,0)
    if cancelled['data']['session']['status']!='CANCELLED' or cancelled['data']['session']['cancelledBy']!=patient['id']:
        raise RuntimeError('cancelled DTO mismatch')
    check('repeat cancellation',api(patient,'/api/v1/consultations/'+first+'/cancel','POST'),200,0)
    duty(pharmacist,False)
    listing = check('Off-Duty directory',api(patient,'/api/v1/consultations/pharmacists?limit=100'),200,0)
    if not any(x['id']==pharmacist['id'] and not x['onDuty'] for x in listing['data']['items']):
        raise RuntimeError('directory dropped Off-Duty pharmacist')
    check('stale duty create refused',api(patient,'/api/v1/consultations','POST',{'pharmacistId':pharmacist['id'],'topic':'TEST'}),409,4004)
    duty(pharmacist,True,True)
    check('suspended create refused',api(patient,'/api/v1/consultations','POST',{'pharmacistId':pharmacist['id'],'topic':'TEST'}),409,4004)
    listing = check('suspended directory',api(patient,'/api/v1/consultations/pharmacists?limit=100'),200,0)
    if any(x['id']==pharmacist['id'] for x in listing['data']['items']): raise RuntimeError('suspended fixture still listed')
    duty(pharmacist,True)
    second = create(patient,pharmacist,'first concurrent-pending fixture')
    create(patient,pharmacist,'second concurrent-pending fixture')
    # Missing FCM credentials must not invalidate a durable create, even with a device token.
    check('set disposable fake device token',db('users','?id=eq.'+pharmacist['id'],'PATCH',{'fcm_token':'DFOI235-NOT-A-REAL-DEVICE-'+pharmacist['id']}),200)
    failed_push = create(patient,pharmacist,'durable creation despite missing FCM configuration')
    check('clear disposable device token',db('users','?id=eq.'+pharmacist['id'],'PATCH',{'fcm_token':None}),200)
    age_fixture(second)
    pending = check('expired fixture excluded from pending filter',api(patient,'/api/v1/consultations?status=PENDING'),200,0)
    if any(x['id']==second for x in pending['data']['items']): raise RuntimeError('expired fixture returned PENDING')
    check('expired cancel conflict',api(patient,'/api/v1/consultations/'+second+'/cancel','POST'),409,4006)
    detail = check('durable expiry detail',api(patient,'/api/v1/consultations/'+second),200,0)
    if detail['data']['session']['status']!='EXPIRED': raise RuntimeError('expiry not persisted')
    check_client_acl(patient)
    race = create(patient,pharmacist,'cancel race fixture')
    with futures.ThreadPoolExecutor(max_workers=4) as pool:
        raced = list(pool.map(lambda _: api(patient,'/api/v1/consultations/'+race+'/cancel','POST'),range(4)))
    for response in raced: check('concurrent cancel idempotent',response,200,0)
    sweep_fixture = create(patient,pharmacist,'external expiry hook fixture')
    age_fixture(sweep_fixture)
    check('missing cron secret',request(BASE+'/jobs/consultations/expiry','POST'),401,1101)
    check('wrong cron secret',request(BASE+'/jobs/consultations/expiry','POST',{'X-Cron-Secret':'wrong'}),401,1101)
    # Do not sweep unrelated pre-existing overdue requests; report any as an external gate.
    due = db('consultation_sessions','?select=id&status=eq.PENDING&created_at=lte.'+
        urllib.parse.quote((dt.datetime.now(dt.timezone.utc)-dt.timedelta(minutes=15)).isoformat(),safe=''))
    check('pre-sweep isolated due-row inspection',due,200)
    if any(x['id'] not in SESSIONS for x in due[1]):
        raise RuntimeError('unrelated expired requests found; global expiry hook test not executed')
    job = check('authenticated external expiry hook',request(BASE+'/jobs/consultations/expiry','POST',
        {'X-Cron-Secret':CFG['CRON_SECRET']}),200,0)
    if job['data']['expired']<1: raise RuntimeError('external hook did not expire test fixture')
    # One cancel vs detail race after ageing: all operations must converge to EXPIRED.
    race_expiry = create(patient,pharmacist,'expiry race fixture')
    age_fixture(race_expiry)
    with futures.ThreadPoolExecutor(max_workers=2) as pool:
        a = pool.submit(api,patient,'/api/v1/consultations/'+race_expiry+'/cancel','POST')
        b = pool.submit(api,patient,'/api/v1/consultations/'+race_expiry)
        check('cancel racing read at expiry',a.result(),409,4006)
        result = check('read racing cancel at expiry',b.result(),200,0)
        if result['data']['session']['status']!='EXPIRED': raise RuntimeError('expiry race reactivated request')
    # Restart confirms committed sessions survive process restart, then verify production guard.
    start_backend('prod',True)
    check('committed session survives backend restart',api(patient,'/api/v1/consultations/'+first),200,0)
    check('production fails closed even with allow flag',api(patient,'/api/v1/consultations','POST',
        {'pharmacistId':pharmacist['id'],'topic':'TEST'}),503,4003)
    stop_backend()
    report = {'results':RESULTS,'missing':['FCM_SERVICE_ACCOUNT_JSON','real ConsultationEligibility bean',
        'verified durable external schedule','later mobile consultation push dispatcher/device evidence'],
        'fixture_users':[u['id'] for u in USERS], 'fixture_sessions':SESSIONS,
        'failed_push_session':failed_push,'cancel_race_session':race,'expiry_race_session':race_expiry}
    (ROOT/'target/dfoi235-live-evidence.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    print('CHECKPOINT_VERIFY_AND_CLEAN_SQL '+json.dumps({'users':[u['id'] for u in USERS],'sessions':SESSIONS,
        'failed_push':failed_push,'cancel_race':race,'expiry_race':race_expiry}),flush=True)
    wait_for_db_cleanup()
    for user in reversed(USERS):
        check('delete disposable Auth account',request(SUPABASE+'/auth/v1/admin/users/'+user['id'],'DELETE',ADMIN,
            {'should_soft_delete':False}),200)
    report['results'] = RESULTS
    report['cleanup'] = 'Auth and SQL fixtures deleted'
    (ROOT/'target/dfoi235-live-evidence.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    print('LIVE_CHECKS_COMPLETE '+str(len(RESULTS))+' checks; fixture Auth accounts deleted',flush=True)


if __name__=='__main__':
    try: main()
    except Exception as error:
        (ROOT/'target/dfoi235-live-partial-evidence.json').write_text(json.dumps({'results':RESULTS},indent=2),encoding='utf-8')
        # Only controlled RuntimeError messages are emitted; no raw provider body, key, password or JWT.
        print('FAILED '+(str(error) if isinstance(error,RuntimeError) else type(error).__name__),flush=True)
        print('CLEANUP_REQUIRED '+json.dumps({'users':[u['id'] for u in USERS],'sessions':SESSIONS}),flush=True)
        if USERS:
            stop_backend()
            wait_for_db_cleanup()
            for user in reversed(USERS):
                response=request(SUPABASE+'/auth/v1/admin/users/'+user['id'],'DELETE',ADMIN,{'should_soft_delete':False})
                print('AUTH_CLEANUP_STATUS '+str(response[0]),flush=True)
        sys.exit(1)
    finally: stop_backend()
