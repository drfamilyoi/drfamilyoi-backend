"""DFOI-237 live checks. Run only with explicit user authorization.

Real hosted Auth/PostgREST and local Spring backend; synthetic exact-ID fixtures only.
Tokens/passwords stay in memory. Private SQL checks/locks/cleanup use reviewed plugin checkpoints.
No migrations, storage, real push, cron provisioning or production eligibility implementation.
"""
from pathlib import Path
import importlib.util
import concurrent.futures as futures
import datetime as dt
import json
import os
import secrets
import subprocess
import sys
import threading
import time

spec = importlib.util.spec_from_file_location('foundation', Path(__file__).with_name('live-integration-check.py'))
h = importlib.util.module_from_spec(spec)
spec.loader.exec_module(h)  # Helpers/config only: predecessor main is never executed.
ROOT = h.ROOT
STATE = ROOT/'target/dfoi237-checkpoint.json'
REPLY = ROOT/'target/dfoi237-continue.json'
EVIDENCE = ROOT/'target/dfoi237-live-evidence.json'
USERS = []
SESSIONS = []
EXPECT = []
PROCESS = None


def save(extra=None):
    report = {'results': h.RESULTS, 'users': [u['id'] for u in USERS], 'sessions': SESSIONS,
              'expected_states': EXPECT, 'real_fcm': 'NOT TESTED'}
    report.update(extra or {})
    EVIDENCE.write_text(json.dumps(report, indent=2), encoding='utf-8')


def checkpoint(kind, **data):
    marker = secrets.token_hex(12)
    REPLY.unlink(missing_ok=True)
    save()
    STATE.write_text(json.dumps({'marker': marker, 'kind': kind, 'users': [u['id'] for u in USERS],
                                 'sessions': SESSIONS, **data}), encoding='utf-8')
    print('CHECKPOINT '+kind, flush=True)
    deadline = time.monotonic()+600
    while time.monotonic()<deadline:
        if REPLY.exists():
            reply = json.loads(REPLY.read_text())
            if reply.get('marker') == marker:
                REPLY.unlink()
                STATE.unlink(missing_ok=True)
                if not reply.get('ok'):
                    raise RuntimeError('reviewed checkpoint failed: '+kind)
                delay = reply.get('delaySeconds', 0)
                if delay:
                    print('SCHEDULED API after '+str(delay)+' seconds for '+kind, flush=True)
                    time.sleep(delay)
                return
        time.sleep(.25)
    raise RuntimeError('checkpoint timed out: '+kind)


def start():
    global PROCESS
    readiness = ROOT/'target/live-test-state.json'
    readiness.unlink(missing_ok=True)
    environment = dict(os.environ)
    environment['SPRING_PROFILES_ACTIVE'] = 'dev'
    environment['CONSULTATION_ALLOW_IN_DEV'] = 'true'
    environment['FCM_SERVICE_ACCOUNT_JSON'] = ''
    # Command-line empty FCM configuration overrides dotenv/environment; no real provider send possible.
    PROCESS = subprocess.Popen([h.JAVA, '-cp', h.CP, 'LiveConsultationBackend', '--server.port=18080',
        '--spring.profiles.active=dev', '--consultations.allow-in-dev=true',
        '--jobs.fcm-service-account-json='], cwd=ROOT, env=environment,
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    for _ in range(120):
        if PROCESS.poll() is not None:
            raise RuntimeError('isolated live backend failed to start; details suppressed')
        try:
            state = json.loads(readiness.read_text()) if readiness.exists() else {}
            if state.get('pid') == PROCESS.pid and state.get('profiles') == 'dev' and state.get('eligibility') == 'ALLOWED':
                if h.request(h.BASE+'/health')[0] == 200:
                    print('BACKEND_READY dev; real FCM disabled', flush=True)
                    return
        except (ValueError, RuntimeError):
            pass
        time.sleep(.25)
    raise RuntimeError('isolated live backend readiness timeout')


def stop():
    global PROCESS
    if PROCESS:
        PROCESS.terminate()
        try:
            PROCESS.wait(timeout=10)
        except subprocess.TimeoutExpired:
            PROCESS.kill()
            PROCESS.wait(timeout=10)
        PROCESS = None


def user(label):
    email = 'dfoi237-live-'+secrets.token_hex(12)+'@example.invalid'
    password = secrets.token_urlsafe(36)
    data = h.check('237 Auth fixture '+label,
        h.request(h.SUPABASE+'/auth/v1/admin/users', 'POST', h.ADMIN,
          {'email': email, 'password': password, 'email_confirm': True,
           'user_metadata': {'full_name': 'DFOI237 TEST ONLY '+label}}), 200)
    uid = data.get('id') or (data.get('user') or {}).get('id')
    if not uid:
        raise RuntimeError('fixture Auth ID missing')
    row = {'id': uid, 'token': None}
    USERS.append(row)
    save()  # Exact IDs checkpointed before login; never email/password/JWT.
    data = h.check('237 signed JWT login '+label, h.request(h.SUPABASE+'/auth/v1/token?grant_type=password',
        'POST', {'apikey': h.PUBLIC}, {'email': email, 'password': password}), 200)
    row['token'] = data['access_token']
    return row


def pharmacist(row):
    uid = row['id']
    data = h.check('237 pharmacist application', h.db('pharmacist_applications', method='POST', body={
        'user_id': uid, 'status': 'PENDING', 'certificate_name': 'DFOI237 TEST ONLY',
        'licence_number': 'DFOI237-LIVE-'+uid, 'certificate_path': uid+'/test-certificate',
        'id_document_paths': [uid+'/test-id'], 'portrait_path': uid+'/test-portrait',
        'bank_bin': '000000', 'bank_name': 'TEST ONLY', 'account_number': 'TEST ONLY',
        'account_holder_name': 'TEST ONLY', 'payment_qr_path': uid+'/test-qr', 'specialties': ['TEST ONLY']}), 201)
    h.check('237 approval fixture', h.db('pharmacist_applications', '?id=eq.'+data[0]['id'],
        'PATCH', {'status': 'APPROVED'}), 200)
    h.duty(row, True)


def create(patient, assigned, label):
    data = h.check(label+' create', h.api(patient, '/api/v1/consultations', 'POST', {
        'pharmacistId': assigned['id'], 'topic': 'DFOI237 live synthetic test', 'requestNote': 'TEST ONLY'}), 201, 0)
    sid = data['data']['session']['id']
    SESSIONS.append(sid)
    save()
    return sid


def action(row, sid, op):
    return h.api(row, '/api/v1/consultations/'+sid+'/'+op, 'POST')


def expect(sid, state):
    EXPECT.append({'id': sid, 'status': state})
    save()


def race(label, sid, actions):
    barrier = threading.Barrier(len(actions))
    def one(args):
        barrier.wait(timeout=10)
        return action(args[0], sid, args[1])
    with futures.ThreadPoolExecutor(max_workers=len(actions)) as pool:
        responses = list(pool.map(one, actions))
    winners = [r for r in responses if r[0] == 200]
    if len(winners) != 1:
        raise RuntimeError(label+': expected one successful transition')
    for response in responses:
        code = 0 if response[0] == 200 else 4006 if label == 'accept-cancel' and response[1].get('code') == 4006 else 4010
        h.check(label+' competing request', response, 200 if code == 0 else 409, code)
    state = winners[0][1]['data']['session']['status']
    allowed = {'ACTIVE', 'CANCELLED'} if label == 'accept-cancel' else {'ACTIVE', 'REJECTED'} if label == 'accept-reject' else {'ACTIVE'}
    if state not in allowed:
        raise RuntimeError(label+': unexpected winning state')
    expect(sid, state)


def main():
    start()
    patient, assigned, other, outsider = [user(x) for x in ['patient', 'assigned pharmacist', 'other pharmacist', 'outsider']]
    pharmacist(assigned)
    pharmacist(other)
    for path, method in [('/api/v1/consultations/pending', 'GET'),
                         ('/api/v1/consultations/'+secrets.token_hex(16)+'/accept', 'POST')]:
        h.check('237 missing bearer', h.api(None, path, method), 401)
    h.check('237 malformed ID', action(assigned, 'bad', 'accept'), 400, 4001)
    h.check('237 malformed cursor', h.api(assigned, '/api/v1/consultations/pending?afterId='+assigned['id']), 400, 4001)
    h.check('237 ordinary account queue', h.api(outsider, '/api/v1/consultations/pending'), 403, 4009)

    sid = create(patient, assigned, 'authorization fixture')
    for op in ['accept', 'reject']:
        h.check('237 wrong pharmacist '+op, action(other, sid, op), 409, 4010)
        h.check('237 ordinary account '+op, action(outsider, sid, op), 403, 4009)
    h.duty(assigned, True, True)
    h.check('237 suspended queue', h.api(assigned, '/api/v1/consultations/pending'), 403, 4009)
    for op in ['accept', 'reject']:
        h.check('237 suspended '+op, action(assigned, sid, op), 403, 4009)
    h.duty(assigned, False)
    h.check('237 Off Duty accept', action(assigned, sid, 'accept'), 409, 4011)
    h.check('237 Off Duty inbox', h.api(assigned, '/api/v1/consultations/pending'), 200, 0)
    data = h.check('237 Off Duty reject', action(assigned, sid, 'reject'), 200, 0)
    if data['data']['session']['endedBy'] != assigned['id'] or not data['data']['session']['endedAt']:
        raise RuntimeError('rejected timestamps or actor mismatch')
    expect(sid, 'REJECTED')
    h.check('237 repeated rejection', action(assigned, sid, 'reject'), 409, 4010)
    h.duty(assigned, True)

    for iteration in range(3):
        sid = create(patient, assigned, 'double accept')
        race('double-accept', sid, [(assigned, 'accept')]*4)
        sid = create(patient, assigned, 'accept reject')
        race('accept-reject', sid, [(assigned, 'accept'), (assigned, 'reject')])
        sid = create(patient, assigned, 'accept cancel')
        race('accept-cancel', sid, [(assigned, 'accept'), (patient, 'cancel')])

    # Reviewer schedules API start before the plugin begins its lock transaction.
    # HTTP latency below must establish actual blocking; tool-call scheduling alone is not proof.
    for case, code in [('expiry', 4010), ('duty', 4011), ('suspension', 4009)]:
        sid = create(patient, assigned, 'lock '+case)
        checkpoint('hold_'+case, session=sid, pharmacist=assigned['id'])
        response = action(assigned, sid, 'accept')
        h.check('237 accept waits on '+case+' lock', response, 403 if case == 'suspension' else 409, code)
        if response[2] < 1000:
            raise RuntimeError('lock case did not demonstrate a blocked API request: '+case)
        if case == 'expiry':
            expect(sid, 'EXPIRED')
        else:
            h.duty(assigned, True)
            h.check('237 refused request still available after '+case, action(assigned, sid, 'reject'), 200, 0)
            expect(sid, 'REJECTED')

    # Oldest-first/tied cursor HTTP behavior uses only fixture timestamps, patched via the narrow setup checkpoint.
    a = create(patient, assigned, 'inbox first')
    b = create(patient, assigned, 'inbox second')
    checkpoint('inbox_times', first=a, second=b)
    data = h.check('237 oldest-first API inbox', h.api(assigned, '/api/v1/consultations/pending?limit=1'), 200, 0)['data']
    if len(data['items']) != 1 or data['items'][0]['id'] != a or data['items'][0]['waitingSeconds'] < 600:
        raise RuntimeError('oldest-first API inbox mismatch')
    cursor = data['nextCursor']
    import urllib.parse
    query = urllib.parse.urlencode({'limit': 1, 'afterCreatedAt': cursor['createdAt'], 'afterId': cursor['id']})
    page = h.check('237 second cursor page', h.api(assigned, '/api/v1/consultations/pending?'+query), 200, 0)['data']
    if len(page['items']) != 1 or page['items'][0]['id'] != b or page['nextCursor'] is not None:
        raise RuntimeError('createdAt/id HTTP cursor mismatch')
    for sid in [a,b]:
        h.check('237 reject inbox fixture', action(assigned, sid, 'reject'), 200, 0)
        expect(sid, 'REJECTED')

    sid = create(patient, assigned, 'expiry sweep race')
    checkpoint('prepare_sweep', session=sid)
    barrier = threading.Barrier(2)
    def accept_expired():
        barrier.wait()
        return action(assigned, sid, 'accept')
    def sweep():
        barrier.wait()
        return h.request(h.BASE+'/jobs/consultations/expiry', 'POST', {'X-Cron-Secret': h.CFG['CRON_SECRET']})
    with futures.ThreadPoolExecutor(max_workers=2) as pool:
        accept_future, sweep_future = pool.submit(accept_expired), pool.submit(sweep)
        h.check('237 accept versus sweep', accept_future.result(), 409, 4010)
        h.check('237 sweep versus accept', sweep_future.result(), 200, 0)
    expect(sid, 'EXPIRED')

    h.check_client_acl(patient)
    # Process restart only: retains dev stub, checks persisted ACTIVE state; no production provider call.
    active = next(x['id'] for x in EXPECT if x['status'] == 'ACTIVE')
    stop()
    start()
    data = h.check('237 ACTIVE persists across backend restart', h.api(assigned, '/api/v1/consultations/'+active), 200, 0)
    if data['data']['session']['status'] != 'ACTIVE' or not data['data']['session']['acceptedAt']:
        raise RuntimeError('accepted state did not survive process restart')
    stop()
    checkpoint('verify_and_cleanup', expected=EXPECT)
    delete_auth()
    save({'cleanup': 'Exact fixture SQL cleanup verified; all disposable Auth accounts deleted', 'completed': True})
    print('COMPLETE '+str(len(h.RESULTS))+' HTTP checks; backend stopped', flush=True)


def delete_auth():
    for row in reversed(USERS):
        # Sign out fixture sessions before deletion; never print their tokens.
        if row['token']:
            h.check('237 fixture session revocation', h.request(h.SUPABASE+'/auth/v1/logout?scope=global', 'POST',
                {'apikey': h.PUBLIC, 'Authorization': 'Bearer '+row['token']}), 204)
        h.check('237 Auth fixture deletion', h.request(h.SUPABASE+'/auth/v1/admin/users/'+row['id'],
            'DELETE', h.ADMIN, {'should_soft_delete': False}), 200)


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        stop()
        # Controlled assertion messages only; external errors never include provider response or secrets.
        message = str(error) if isinstance(error, RuntimeError) else type(error).__name__
        save({'failure': message, 'completed': False})
        print('FAILED '+message, flush=True)
        if USERS:
            try:
                checkpoint('cleanup_after_failure')
                delete_auth()
            except Exception:
                print('EXACT FIXTURE CLEANUP STILL REQUIRED; consult target/dfoi237-live-evidence.json', flush=True)
        sys.exit(1)
    finally:
        stop()
