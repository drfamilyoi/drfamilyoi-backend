// Offline PGlite verification of exact079; no Supabase credentials or live data.
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
const {PGlite}=await import(process.argv[2]??'@electric-sql/pglite');
const db=await PGlite.create();let checks=0;
const check=(a,b)=>{assert.deepEqual(a,b);checks++;};
const id=n=>`00000000-0000-0000-0000-${String(n).padStart(12,'0')}`;
try{
await db.exec(`create role anon;create role authenticated;create role service_role;
create table public.users(id uuid primary key,role text,full_name text,avatar_url text,deleted_at timestamptz,email text);
create table public.pharmacist_profiles(user_id uuid primary key,application_id uuid,bio text,workplace text,specialties text[],languages text[],years_experience integer,on_duty boolean,suspended boolean,bank_account text);
create table public.pharmacist_applications(id uuid primary key,user_id uuid,status text);
create table public.consultation_sessions(id uuid primary key,patient_id uuid,pharmacist_id uuid,status text,rating integer,feedback text,rated_at timestamptz,topic text,request_note text);
insert into public.users values('${id(1)}','PATIENT','PRIVATE PATIENT',null,null,'PRIVATE EMAIL'),('${id(2)}','PHARMACIST','Public pharmacist',null,null,'PRIVATE PHARM EMAIL');
insert into public.pharmacist_applications values('${id(2)}','${id(2)}','APPROVED');
insert into public.pharmacist_profiles values('${id(2)}','${id(2)}','Public biography','Public pharmacy',array['Clinical'],array['Vietnamese'],6,true,false,'PRIVATE BANK');
insert into public.consultation_sessions select ('00000000-0000-0000-0000-'||lpad(n::text,12,'0'))::uuid,'${id(1)}','${id(2)}','COMPLETED',5,'Helpful advice '||n,now()-n*interval '1 minute','PRIVATE TOPIC','PRIVATE NOTE' from generate_series(100,121) n;
insert into public.consultation_sessions values('${id(122)}','${id(1)}','${id(2)}','ACTIVE',1,'PRIVATE ACTIVE FEEDBACK',now(),'PRIVATE TOPIC',null);`);
const sql=await readFile(new URL('../../../drfamilyoi-mobile/migrations/079_customer_pharmacist_profile.sql',import.meta.url),'utf8');await db.exec(sql);await db.exec(sql);
const call=async(actor=id(1),args={id:id(2)},op='profile')=>(await db.query('select public.consultation_profile_api($1,$2,$3::jsonb) r',[op,actor,JSON.stringify(args)])).rows[0].r;
const first=await call();check(first.code,0);check(first.data.name,'Public pharmacist');check(first.data.yearsExperience,6);
check(first.data.ratingCount,22);check(first.data.rating,5);check(first.data.histogram['5'],22);check(first.data.reviews.length,20);check(first.data.nextOffset,20);
check(Object.keys(first.data.reviews[0]).sort(),['feedback','ratedAt','rating']);check(first.data.reviews[0].feedback,'Helpful advice 100');
const last=await call(id(1),{id:id(2),offset:20});check(last.data.reviews.length,2);check(last.data.nextOffset,null);
check(JSON.stringify(first).includes('PRIVATE'),false);check(JSON.stringify(first).includes(id(1)),false);check(JSON.stringify(first).includes(id(100)),false);
check((await call(id(99))).code,4007);check((await call(id(2))).code,4007);check((await call(id(1),{id:id(99)})).code,4005);
check((await call(id(1),{id:id(2),offset:-1})).code,4001);check((await call(id(1),{id:id(2)},'users')).code,4001);
await db.exec('update public.pharmacist_profiles set on_duty=false;');check((await call()).data.onDuty,false);
await db.exec('update public.pharmacist_profiles set suspended=true;');check((await call()).code,4005);
await db.exec("update public.pharmacist_profiles set suspended=false;update public.pharmacist_applications set status='PENDING';");check((await call()).code,4005);
await db.exec("update public.pharmacist_applications set status='APPROVED';delete from public.consultation_sessions;");const empty=(await call()).data;check(empty.ratingCount,0);check(empty.rating,0);check(empty.reviews,[]);check(empty.nextOffset,null);
const grants=(await db.query(`select has_function_privilege('anon','public.consultation_profile_api(text,uuid,jsonb)','execute') a,has_function_privilege('authenticated','public.consultation_profile_api(text,uuid,jsonb)','execute') u,has_function_privilege('service_role','public.consultation_profile_api(text,uuid,jsonb)','execute') s`)).rows[0];check(grants,{a:false,u:false,s:true});
console.log(`PASS ${checks} offline profile/privacy SQL assertions (no live writes)`);
}finally{await db.close();}
