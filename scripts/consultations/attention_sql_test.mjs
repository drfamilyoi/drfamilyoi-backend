// Offline disposable PostgreSQL (PGlite). Never connects to Supabase.
// node attention_sql_test.mjs <optional file:// path to PGlite's dist/index.js>
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const { PGlite } = await import(process.argv[2] ?? '@electric-sql/pglite');
const db = await PGlite.create();
let checks = 0;
const check = (actual, expected) => { assert.deepEqual(actual, expected); checks++; };
const p='00000000-0000-0000-0000-000000000001', d='00000000-0000-0000-0000-000000000002',
      outsider='00000000-0000-0000-0000-000000000003', s='00000000-0000-0000-0000-000000000004',
      b='00000000-0000-0000-0000-000000000005';
const api = async (op, actor, args={}) => (await db.query(
  'select public.consultation_attention_api($1,$2,$3::jsonb) as result',[op,actor,JSON.stringify(args)]
)).rows[0].result;
const summary = async (actor) => (await api('summary',actor)).data;
const enter = async (actor, sequence='0') => api('entered',actor,{sessionId:s,sequence});
try {
  await db.exec(`create role anon; create role authenticated; create role service_role;
    create schema dfoi_consultation;
    create function dfoi_consultation.request_expired(p_created timestamptz,p_now timestamptz) returns boolean language sql immutable as 'select p_created + interval ''15 minutes'' <= p_now';
    create table public.users(id uuid primary key,deleted_at timestamptz,fcm_token text,role text default 'PATIENT');
    create table public.consultation_sessions(id uuid primary key,patient_id uuid,pharmacist_id uuid,status text,created_at timestamptz default now());
    create table public.chat_messages(id uuid primary key default gen_random_uuid(),session_id uuid,sender_id uuid,message_sequence bigint);
    create table public.consultation_bookings(id uuid primary key,patient_id uuid,pharmacist_id uuid,session_id uuid,status text,starts_at timestamptz,ends_at timestamptz);
    insert into public.users(id,deleted_at,fcm_token) values('${p}',null,'patient-token'),('${d}',null,'pharmacist-token'),('${outsider}',null,null);
    insert into public.consultation_sessions(id,patient_id,pharmacist_id,status) values('${s}','${p}','${d}','ACTIVE');
    insert into public.consultation_bookings values('${b}','${p}','${d}','${s}','CONFIRMED',now()+interval '10 minutes',now()+interval '40 minutes');`);
  const sql = await readFile(new URL('../../../drfamilyoi-mobile/migrations/074_consultation_attention.sql',import.meta.url),'utf8');
  await db.exec(sql);
  await db.exec(sql); // repeat deployment is harmless
  await db.exec(`update public.users set role='PHARMACIST' where id='${d}';`);
  const recipientSql=await readFile(new URL('../../../drfamilyoi-mobile/migrations/076_consultation_recipient_attention.sql',import.meta.url),'utf8');
  await db.exec(recipientSql);
  await db.exec(recipientSql);
  const countsSql=await readFile(new URL('../../../drfamilyoi-mobile/migrations/077_consultation_unread_counts.sql',import.meta.url),'utf8');
  await db.exec(countsSql);
  await db.exec(countsSql);
  check((await summary(p)).appointmentDue,false);
  check(typeof (await summary(p)).nextAppointmentAt,'string');
  check((await api('claim_due',null)).data.items.length,0);
  await db.exec(`update public.consultation_bookings set starts_at=now()-interval '1 minute';`);
  check((await summary(p)).appointmentDue,true);
  check((await summary(d)).appointmentDue,true);
  check((await summary(outsider)).appointmentDue,false);
  check((await api('summary',null)).code,4007);
  const claimed=(await api('claim_due',null)).data.items;
  check(claimed.length,2);
  check(claimed.map(x=>x.role).sort(),['PATIENT','PHARMACIST']);
  check((await api('claim_due',null)).data.items.length,0);
  await api('finish_due',null,{...claimed[0],success:true});
  await api('finish_due',null,{...claimed[1],success:false});
  check((await api('claim_due',null)).data.items.length,0);
  await db.exec(`update dfoi_consultation.booking_due_notifications set next_attempt_at=now()-interval '1 second' where sent_at is null;`);
  const retry=(await api('claim_due',null)).data.items;
  check(retry.length,1);
  check(retry[0].recipientId,claimed[1].recipientId);
  await api('finish_due',null,{...retry[0],leaseId:claimed[0].leaseId,success:true});
  check((await db.query('select count(*)::int as n from dfoi_consultation.booking_due_notifications where sent_at is not null')).rows[0].n,1);
  await api('finish_due',null,{...retry[0],success:true});
  check((await api('claim_due',null)).data.items.length,0);
  check((await enter(outsider)).code,4005);
  check((await enter(p,'1')).code,4001);
  check((await enter(p)).code,0);
  check((await summary(p)).appointmentDue,false); // own entry clears own appointment
  check((await summary(d)).appointmentDue,true); // other participant remains alerted
  check((await enter(d)).code,0);
  check((await summary(p)).appointmentDue,false);
  check((await summary(d)).appointmentDue,false);
  check((await summary(d)).pharmacistMessage,false);
  await db.exec(`insert into public.chat_messages(session_id,sender_id,message_sequence) values('${s}','${p}',1);`);
  check((await summary(d)).pharmacistMessage,true);
  check((await summary(d)).unreadBySession,{[s]:1});
  check((await summary(p)).unreadBySession,{});
  await enter(d,'1');
  check((await summary(d)).unreadBySession,{});
  check((await summary(d)).pharmacistMessage,false); // recipient reading is sufficient
  check((await summary(p)).patientMessage,false); // own outgoing message is not unread
  await enter(p,'1');
  check((await summary(d)).pharmacistMessage,false);
  await enter(p,'0');
  check((await summary(d)).pharmacistMessage,false); // old cursor never regresses
  await db.exec(`insert into public.chat_messages(session_id,sender_id,message_sequence) values('${s}','${p}',2);`);
  check((await summary(d)).pharmacistMessage,true);
  await enter(p,'2');
  check((await summary(d)).pharmacistMessage,true); // sender activity cannot clear recipient unread
  await enter(d,'2');
  await db.exec(`insert into public.chat_messages(session_id,sender_id,message_sequence) values('${s}','${d}',3);`);
  check((await summary(d)).pharmacistMessage,false); // own outgoing message does not flag
  check((await summary(p)).patientMessage,true);
  check((await summary(p)).unreadBySession,{[s]:1});
  await enter(p,'3');
  check((await summary(p)).unreadBySession,{});
  check((await summary(p)).patientMessage,false);
  await db.exec(`insert into public.chat_messages(session_id,sender_id,message_sequence) values('${s}','${p}',4),('${s}','${d}',5);`);
  check((await summary(d)).pharmacistMessage,true);
  check((await summary(p)).patientMessage,true);
  check((await summary(outsider)).pharmacistMessage,false);
  await db.exec(`update public.consultation_sessions set status='COMPLETED';`);
  check((await summary(p)).appointmentDue,false);
  check((await summary(d)).pharmacistMessage,false);
  check((await summary(p)).patientMessage,false);
  check((await summary(p)).unreadBySession,{});
  check((await summary(d)).unreadBySession,{});
  await db.exec(`update public.consultation_sessions set status='PENDING';`);
  check((await summary(d)).pharmacistMessage,true);
  await db.exec(`update public.consultation_sessions set created_at=now()-interval '16 minutes';`);
  check((await summary(d)).pharmacistMessage,false);
  await db.exec(`update public.consultation_sessions set status='REJECTED';`);
  check((await summary(d)).pharmacistMessage,false);
  const second='00000000-0000-0000-0000-000000000006';
  await db.exec(`update public.consultation_sessions set status='ACTIVE',created_at=now() where id='${s}';
    insert into public.consultation_sessions(id,patient_id,pharmacist_id,status) values('${second}','${p}','${d}','ACTIVE');
    insert into public.chat_messages(session_id,sender_id,message_sequence) values('${second}','${p}',1),('${second}','${p}',2);`);
  check((await summary(d)).unreadBySession,{[s]:1,[second]:2});
  check((await summary(outsider)).unreadBySession,{});
  await enter(d,'5');
  check((await summary(d)).unreadBySession,{[second]:2});
  await db.exec(`update public.consultation_sessions set status='COMPLETED' where id='${second}';`);
  check((await summary(d)).unreadBySession,{});
  const grants=(await db.query(`select
    has_function_privilege('anon','public.consultation_attention_api(text,uuid,jsonb)','execute') as anon,
    has_function_privilege('authenticated','public.consultation_attention_api(text,uuid,jsonb)','execute') as authenticated,
    has_function_privilege('service_role','public.consultation_attention_api(text,uuid,jsonb)','execute') as service`)).rows[0];
  check(grants,{anon:false,authenticated:false,service:true});
  check((await db.query(`select count(*)::int as n from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='dfoi_consultation' and c.relrowsecurity`)).rows[0].n,2);
  console.log(`PASS ${checks} offline SQL assertions (no live database writes)`);
} finally { await db.close(); }
