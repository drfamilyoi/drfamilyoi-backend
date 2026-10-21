// Offline exact-function/migration check; never connects to Supabase.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const { PGlite } = await import(process.argv[2] ?? '@electric-sql/pglite');
const db = await PGlite.create();
let checks=0;
const check=(a,b)=>{assert.deepEqual(a,b);checks++;};
const id=n=>`00000000-0000-0000-0000-${String(n).padStart(12,'0')}`;
try {
  await db.exec(`create role anon; create role authenticated; create role service_role;
    create schema dfoi_consultation;
    create table public.users(id uuid primary key,role text,full_name text,deleted_at timestamptz,rating_avg numeric,rating_count integer);
    create table public.pharmacist_profiles(user_id uuid primary key,application_id uuid,specialties text[],on_duty boolean,suspended boolean,years_experience integer);
    create table public.pharmacist_applications(id uuid primary key,user_id uuid,status text);
    create table public.consultation_sessions(id uuid,patient_id uuid,pharmacist_id uuid,status text,created_at timestamptz,accepted_at timestamptz,ended_at timestamptz,ended_by uuid,cancelled_by uuid,topic text,request_note text);
    insert into public.users values('${id(1)}','PATIENT','Patient',null,0,0);
    insert into public.users select ('00000000-0000-0000-0000-'||lpad(n::text,12,'0'))::uuid,'PHARMACIST','Pharmacist '||n,null,4.5,2 from generate_series(2,5) n;
    insert into public.pharmacist_applications select id,id,case when full_name='Pharmacist 5' then 'PENDING' else 'APPROVED' end from public.users where role='PHARMACIST';
    insert into public.pharmacist_profiles select id,id,array['Clinical'],true,false,case when full_name='Pharmacist 2' then 6 when full_name='Pharmacist 3' then 0 else null end from public.users where role='PHARMACIST';`);
  const predecessor=await readFile(new URL('../../../drfamilyoi-mobile/migrations/064_consultation_pharmacist_decisions.sql',import.meta.url),'utf8');
  const start=predecessor.indexOf('create or replace function dfoi_consultation.request_api(');
  const end=predecessor.indexOf('\n$$;',start)+4;
  await db.exec(predecessor.slice(start,end));
  await db.exec('revoke all on function dfoi_consultation.request_api(text,uuid,jsonb) from public; grant execute on function dfoi_consultation.request_api(text,uuid,jsonb) to service_role;');
  const api=async(actor=id(1),args={})=>(await db.query('select dfoi_consultation.request_api($1,$2,$3::jsonb) r',['directory',actor,JSON.stringify(args)])).rows[0].r;
  const before=await api();
  const migration=await readFile(new URL('../../../drfamilyoi-mobile/migrations/078_consultation_pharmacist_experience.sql',import.meta.url),'utf8');
  await db.exec(migration);
  await db.exec(migration);
  const after=await api();
  check(after.code,0);
  check(after.data.items.map(p=>p.yearsExperience),[6,0,null]);
  check(after.data.items.map(({yearsExperience,...rest})=>rest),before.data.items);
  check(after.data.nextAfterId,before.data.nextAfterId);
  check(after.data.items.some(p=>p.id===id(5)),false); // pending application stays hidden
  const page=await api(id(1),{limit:1});
  check(page.data.items.length,1);
  check(page.data.items[0].yearsExperience,6);
  check(page.data.nextAfterId,id(2));
  check((await api(id(1),{limit:1,afterId:id(2)})).data.items[0].yearsExperience,0);
  check((await api(id(99))).code,4007);
  check((await api(id(1),{limit:0})).code,4001);
  const privileges=(await db.query(`select has_function_privilege('anon','dfoi_consultation.request_api(text,uuid,jsonb)','execute') a,has_function_privilege('service_role','dfoi_consultation.request_api(text,uuid,jsonb)','execute') s`)).rows[0];
  check(privileges,{a:false,s:true});
  console.log(`PASS ${checks} offline directory experience assertions (no live database writes)`);
} finally {await db.close();}
