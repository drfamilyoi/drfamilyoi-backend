"""Authorized DFOI-342 live fixtures/API races. No DDL, migrations, jobs or real data.
Credentials live only in ignored target/dfoi342-state.json and are erased at cleanup.
Commands: setup, test, ui-empty, ui-full, cleanup. Existing directories only.
"""
from pathlib import Path
import concurrent.futures as futures
import datetime as dt
import hashlib
import json
import secrets
import sys
import threading
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
STATE = ROOT / 'target/dfoi342-state.json'
RESULT = ROOT / 'target/dfoi342-results.json'
CFG = {}
for line in (ROOT / '.env').read_text(encoding='utf-8-sig').splitlines():
    if '=' in line and not line.lstrip().startswith('#'):
        k, v = line.split('=', 1)
        CFG[k.strip()] = v.strip().strip('\"\'')
URL = CFG['SUPABASE_URL'].rstrip('/')
KEY = CFG.get('SUPABASE_SECRET_KEY') or CFG.get('SUPABASE_SERVICE_ROLE_KEY')
PUBLIC = CFG['SUPABASE_PUBLISHABLE_KEY']
ADMIN = {'apikey': KEY}
if not KEY.startswith('sb_secret_'):
    ADMIN['Authorization'] = 'Bearer ' + KEY
S = json.loads(STATE.read_text()) if STATE.exists() else {'tag': 'qa342-' + secrets.token_hex(5), 'users': [], 'results': []}


def save():
    STATE.write_text(json.dumps(S), encoding='utf-8')


def request(path, method='GET', body=None, user=None, admin=False, backend=False):
    headers = dict(ADMIN) if admin else {'apikey': PUBLIC}
    if user is not None:
        headers['Authorization'] = 'Bearer ' + user['token']
    if backend:
        headers.pop('apikey', None)
    headers.update({'Content-Type': 'application/json', 'Prefer': 'return=representation'})
    url = ('http://127.0.0.1:8080' if backend else URL) + path
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data, headers, method=method), timeout=45) as r:
            status, raw = r.status, r.read()
    except urllib.error.HTTPError as e:
        status, raw = e.code, e.read()
    try:
        result = json.loads(raw)
    except ValueError:
        result = None
    return status, result


def check(name, condition):
    if not condition:
        raise AssertionError(name)
    S['results'].append(name)
    save()
    print('PASS ' + name, flush=True)


def ok(response):
    status, data = response
    if not 200 <= status < 300:
        raise RuntimeError('Unexpected HTTP %s code=%s message=%s' % (
            status, data.get('code') if isinstance(data, dict) else '',
            data.get('message') if isinstance(data, dict) else ''))
    return data


def rpc(user, name, **body):
    return request('/rest/v1/rpc/' + name, 'POST', body, user)


def error(name, response, message=None):
    status, data = response
    check(name, status >= 400 and (message is None or data.get('message') == message))


def create(user, name='Family fixture'):
    return ok(rpc(user, 'create_family_group', p_name=S['tag'] + ' ' + name))


def invite(host, group, recipient=None, expires=None):
    token = 'DFOI-' + secrets.token_hex(16).upper()
    payload = {'caregiver_id': host['id'], 'group_id': group, 'token': token,
               'expires_at': expires or (dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=1)).isoformat()}
    if recipient:
        payload['invitee_id'] = recipient['id']
    row = ok(request('/rest/v1/family_invites', 'POST', payload, host if not recipient else None, admin=bool(recipient)))[0]
    return row


def accept(user, token):
    return rpc(user, 'accept_family_invite', invite_token=token, patient_relationship='Người thân')


def context(user):
    return ok(rpc(user, 'my_family_context'))


def clear_groups():
    for user in S['users']:
        rows = ok(request('/rest/v1/family_groups?select=id&host_id=eq.' + user['id'], admin=True))
        for row in rows:
            ok(rpc(user, 'disband_family_group', p_group=row['id']))


def race(*actions):
    barrier = threading.Barrier(len(actions))
    def go(fn):
        barrier.wait()
        return fn()
    with futures.ThreadPoolExecutor(max_workers=len(actions)) as pool:
        return list(pool.map(go, actions))


def winner(name, responses, expected):
    check(name, sum(200 <= r[0] < 300 for r in responses) == 1 and
          sum(r[0] >= 400 and isinstance(r[1], dict) and r[1].get('message') == expected for r in responses) == len(responses)-1)


def protected():
    fixture_ids = {u['id'] for u in S['users']}
    result = {}
    for table, actor in [('users', 'id'), ('health_profiles', 'user_id'), ('medication_plans', 'patient_id'),
                         ('subscriptions', 'user_id'), ('payments', 'patient_id')]:
        rows = ok(request('/rest/v1/' + table + '?select=*&order=id', admin=True))
        rows = [r for r in rows if r.get(actor) not in fixture_ids]
        result[table] = {'count': len(rows), 'sha256': hashlib.sha256(json.dumps(rows, sort_keys=True).encode()).hexdigest()}
    return result


def setup():
    if S['users']:
        raise RuntimeError('Existing fixture run; resume instead of creating duplicates')
    S['baseline'] = protected()
    save()
    for i in range(11):
        email = S['tag'] + '-' + str(i) + '@example.com'
        password = secrets.token_urlsafe(24) + 'aA1!'
        row = ok(request('/auth/v1/admin/users', 'POST', {
            'email': email, 'password': password, 'email_confirm': True,
            'user_metadata': {'full_name': 'QA Family ' + str(i), 'terms_accepted_at': dt.datetime.now(dt.timezone.utc).isoformat()}
        }, admin=True))
        user = {'id': row['id'], 'email': email, 'password': password}
        S['users'].append(user)
        save()
        session = ok(request('/auth/v1/token?grant_type=password', 'POST', {'email': email, 'password': password}))
        user['token'] = session['access_token']
        save()
    check('eleven exact disposable Auth accounts created', len(S['users']) == 11)


def test():
    h, other, *members = S['users']
    clear_groups()
    # Independent HTTP connections, simultaneously released by a thread barrier.
    for i in range(3):
        u = members[-1]
        winner('concurrent create/create ' + str(i), race(lambda: rpc(u, 'create_family_group', p_name='Race A'), lambda: rpc(u, 'create_family_group', p_name='Race B')), 'ALREADY_IN_GROUP')
        clear_groups()
    g = create(h)
    q = invite(h, g)
    for i in range(3):
        u = members[-1]
        winner('concurrent create/accept ' + str(i), race(lambda: rpc(u, 'create_family_group', p_name='Race create'), lambda: accept(u, q['token'])), 'ALREADY_IN_GROUP')
        c = context(u)
        if c['role'] == 'HOST':
            ok(rpc(u, 'disband_family_group', p_group=c['id']))
        else:
            rel = ok(request('/rest/v1/family_relationships?select=id&patient_id=eq.'+u['id'], user=u))[0]
            ok(request('/rest/v1/family_relationships?id=eq.'+rel['id'], 'DELETE', user=u))
    g2 = create(other)
    q2 = invite(other, g2)
    for i in range(3):
        u = members[-1]
        winner('concurrent accept across two groups ' + str(i), race(lambda: accept(u, q['token']), lambda: accept(u, q2['token'])), 'ALREADY_IN_GROUP')
        rel = ok(request('/rest/v1/family_relationships?select=id&patient_id=eq.'+u['id'], user=u))[0]
        ok(request('/rest/v1/family_relationships?id=eq.'+rel['id'], 'DELETE', user=u))
    error('host cannot create second group', rpc(h, 'create_family_group', p_name='Second'), 'ALREADY_IN_GROUP')
    error('host cannot join another host group', accept(h, q2['token']), 'ALREADY_IN_GROUP')
    error('anonymous create denied', request('/rest/v1/rpc/create_family_group', 'POST', {'p_name':'Anonymous'}))
    error('nonhost email invitation denied', rpc(members[0], 'invite_family_member_by_email', p_email=members[1]['email'], p_group=g), 'INVALID_GROUP')
    error('nonhost exact disband denied', rpc(members[0], 'disband_family_group', p_group=g), 'INVALID_GROUP')
    error('legacy zero-argument disband denied', rpc(h, 'disband_family_group'))
    error('direct host transfer denied', request('/rest/v1/family_groups?id=eq.'+g, 'PATCH', {'host_id':members[0]['id']}, admin=True), 'HOST_TRANSFER_FORBIDDEN')
    email_id = ok(rpc(h, 'invite_family_member_by_email', p_email=members[0]['email'], p_group=g))
    email_inv = ok(request('/rest/v1/family_invites?select=*&id=eq.'+email_id, admin=True))[0]
    check('backend invitation route rejects unrelated actor', request('/family/invites/'+email_id+'/notify', 'POST', user=other, backend=True)[0] == 404)
    error('wrong email recipient denied', accept(members[1], email_inv['token']), 'INVITE_INVALID')
    ok(accept(members[0], email_inv['token']))
    error('email invite replay denied', accept(members[0], email_inv['token']), 'INVITE_INVALID')
    error('member cannot create', rpc(members[0], 'create_family_group', p_name='Other'), 'ALREADY_IN_GROUP')
    error('member cannot join another group', accept(members[0], q2['token']), 'ALREADY_IN_GROUP')
    for m in members[1:4]:
        ok(accept(m, q['token']))
    check('five people includes host', context(h)['member_count'] == 5)
    inv1 = invite(h,g,members[4]); inv2 = invite(h,g,members[5])
    check('pending invitations do not reserve seats', context(h)['member_count']==5)
    winner('simultaneous final-seat acceptance', race(lambda:accept(members[4],inv1['token']),lambda:accept(members[5],inv2['token'])), 'GROUP_FULL')
    check('six is authoritative capacity', context(h)['member_count']==6 and context(h)['capacity']==6)
    error('full QR issuance denied', request('/rest/v1/family_invites','POST', {'caregiver_id':h['id'],'group_id':g,'token':'DFOI-'+secrets.token_hex(16),'expires_at':(dt.datetime.now(dt.timezone.utc)+dt.timedelta(days=1)).isoformat()}, user=h), 'GROUP_FULL')
    error('full email issuance denied', rpc(h,'invite_family_member_by_email',p_email=members[6]['email'],p_group=g),'GROUP_FULL')
    error('service direct capacity bypass denied', request('/rest/v1/family_relationships','POST', {'caregiver_id':h['id'],'patient_id':members[6]['id'],'group_id':g},admin=True),'GROUP_FULL')
    rel=ok(request('/rest/v1/family_relationships?select=id&patient_id=eq.'+members[0]['id'],user=h))[0]
    error('membership identity change denied',request('/rest/v1/family_relationships?id=eq.'+rel['id'],'PATCH',{'group_id':g2},admin=True),'MEMBERSHIP_IDENTITY_IMMUTABLE')
    plan=ok(request('/rest/v1/medication_plans','POST',{'patient_id':members[0]['id'],'custom_medicine_name':S['tag'],'dosage':'Synthetic 1','start_date':'2026-01-01','end_date':'2026-01-02','status':'COMPLETED'},admin=True))[0]
    hp=ok(request('/rest/v1/health_profiles','POST',{'user_id':members[0]['id'],'height_cm':170,'weight_kg':60},admin=True))[0]
    check('caregiver can read linked synthetic medication',len(ok(request('/rest/v1/medication_plans?select=id&id=eq.'+plan['id'],user=h)))==1)
    ok(request('/rest/v1/family_relationships?id=eq.'+rel['id'],'PATCH',{'leave_requested':True},user=members[0]))
    check('legacy leave request immediately removes membership',context(members[0]) is None)
    check('caregiver medication access revoked immediately',ok(request('/rest/v1/medication_plans?select=id&id=eq.'+plan['id'],user=h))==[])
    check('departing member retains own medication',len(ok(request('/rest/v1/medication_plans?select=id&id=eq.'+plan['id'],user=members[0])))==1)
    check('departing member retains own health profile',len(ok(request('/rest/v1/health_profiles?select=id&id=eq.'+hp['id'],user=members[0])))==1)
    check('host departure notice exists',len(ok(request('/rest/v1/notifications?select=id&user_id=eq.'+h['id']+'&type=eq.FAMILY_MEMBER_LEFT',user=h)))>=1)
    check('leave frees one seat',context(h)['member_count']==5)
    ok(accept(members[0],q2['token']))
    check('departed member can join elsewhere',context(members[0])['id']==g2)
    revoked=invite(other,g2)
    ok(request('/rest/v1/family_invites?id=eq.'+revoked['id'],'PATCH',{'status':'revoked'},user=other))
    error('revoked QR denied',accept(members[6],revoked['token']),'INVITE_INVALID')
    error('invite cannot be resurrected by service',request('/rest/v1/family_invites?id=eq.'+revoked['id'],'PATCH',{'status':'pending'},admin=True),'INVITE_IMMUTABLE')
    expired=invite(other,g2,expires=(dt.datetime.now(dt.timezone.utc)+dt.timedelta(seconds=2)).isoformat())
    time.sleep(2.1)
    error('expired QR denied',accept(members[6],expired['token']),'INVITE_INVALID')
    error('malformed QR denied',accept(members[6],'garbage'),'INVITE_INVALID')
    # Race revocation/disband against acceptance; both serialization orders are valid.
    r=invite(other,g2)
    out=race(lambda:accept(members[6],r['token']),lambda:request('/rest/v1/family_invites?id=eq.'+r['id'],'PATCH',{'status':'revoked'},user=other))
    check('revoke versus acceptance is consistent',out[1][0]<300 and (out[0][0]<300 or out[0][1].get('message')=='INVITE_INVALID'))
    rd=invite(other,g2)
    out=race(lambda:accept(members[7],rd['token']),lambda:rpc(other,'disband_family_group',p_group=g2))
    check('disband versus acceptance completes safely',out[1][0]<300 and (out[0][0]<300 or out[0][1].get('message')=='INVITE_INVALID'))
    check('disband clears every former membership',context(other) is None and context(members[0]) is None and context(members[7]) is None)
    check('disband affects exact group only',context(h)['id']==g)
    create(other)
    check('host can recreate after disband',context(other)['role']=='HOST')
    check('pre-existing protected data fingerprints unchanged',protected()==S['baseline'])
    clear_groups()
    save()
    print('LIVE API/RACE CHECKS COMPLETE',len(S['results']),flush=True)


def ui(full=False):
    clear_groups()
    if full:
        host=S['users'][0]; g=create(host,'Emulator family'); q=invite(host,g)
        for m in S['users'][2:7]: ok(accept(m,q['token']))
    print('UI fixture state ready: '+('full host group' if full else 'no groups'))


def cleanup():
    clear_groups()
    ids=[u['id'] for u in S['users']]
    # Only owned fixture IDs. Clinical synthetic rows/notifications are removed before profiles/Auth.
    for table,column in [('medication_plans','patient_id'),('health_profiles','user_id'),('notifications','user_id')]:
        for uid in ids: ok(request('/rest/v1/'+table+'?'+column+'=eq.'+uid,'DELETE',admin=True))
    check('pre-existing protected data unchanged before fixture deletion',protected()==S['baseline'])
    for user in S['users']:
        logout = request('/auth/v1/logout?scope=global','POST',user=user)
        if logout[0] not in (200, 204, 401, 403): ok(logout)
        ok(request('/rest/v1/users?id=eq.'+user['id'],'DELETE',admin=True))
        ok(request('/auth/v1/admin/users/'+user['id'],'DELETE',admin=True))
    for table,column in [('users','id'),('family_groups','host_id'),('family_relationships','patient_id'),('family_invites','caregiver_id'),('health_profiles','user_id'),('medication_plans','patient_id'),('notifications','user_id'),('notification_preferences','user_id'),('user_devices','user_id')]:
        rows=ok(request('/rest/v1/'+table+'?select='+column+'&'+column+'=in.('+','.join(ids)+')',admin=True))
        check('zero residual fixture '+table,rows==[])
    for uid in ids: check('fixture Auth identity removed '+uid,request('/auth/v1/admin/users/'+uid,admin=True)[0]==404)
    RESULT.write_text(json.dumps({'run':S['tag'],'assertions':S['results'],'fixture_ids':ids,'cleaned':True},indent=2),encoding='utf-8')
    STATE.unlink()
    print('CLEANED; credentials erased; sanitized receipt saved')


if __name__=='__main__':
    {'setup':setup,'test':test,'ui-empty':ui,'ui-full':lambda:ui(True),'cleanup':cleanup}[sys.argv[1]]()
