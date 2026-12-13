-- ============================================================================
-- Migration: 10_broadcast_scheduling_and_inbox.sql
-- Purpose  : Support scheduled broadcasts (DFOI-22) and inbox delivery into
--            public.notifications (DFOI-361 / AC11).
-- Order    : Run after 04_broadcasts.sql and after public.notifications exists.
--            Safe to re-run multiple times (idempotent).
-- ============================================================================

-- 1. Extend public.broadcasts for scheduling & cancellation
alter table public.broadcasts
    add column if not exists scheduled_at timestamptz null,
    add column if not exists updated_at   timestamptz null,
    add column if not exists cancelled_at timestamptz null,
    add column if not exists cancelled_by uuid null references public.users(id);

alter table public.broadcasts
    drop constraint if exists broadcasts_status_check;

alter table public.broadcasts
    add constraint broadcasts_status_check
    check (status in ('SCHEDULED', 'SENDING', 'COMPLETED', 'FAILED', 'CANCELLED'));

create index if not exists idx_broadcasts_status_scheduled_at
    on public.broadcasts (status, scheduled_at);

-- 2. Guarantee at most 1 inbox row per (broadcast_id, user_id) (AC11)
create unique index if not exists uq_notifications_broadcast_user
    on public.notifications (broadcast_id, user_id)
    where broadcast_id is not null;

-- 3. Atomic claim RPC for @Scheduled job (FOR UPDATE SKIP LOCKED)
create or replace function public.claim_due_scheduled_broadcast()
returns setof public.broadcasts
language plpgsql
security definer
set search_path to ''
as $$
declare
    v_id uuid;
begin
    -- Respect uq_broadcasts_single_sending: skip if another broadcast is currently SENDING
    if exists (select 1 from public.broadcasts where status = 'SENDING') then
        return;
    end if;

    select b.id
      into v_id
      from public.broadcasts b
     where b.status = 'SCHEDULED'
       and b.scheduled_at is not null
       and b.scheduled_at <= now()
     order by b.scheduled_at asc, b.created_at asc
     limit 1
       for update skip locked;

    if v_id is null then
        return;
    end if;

    return query
    update public.broadcasts b
       set status = 'SENDING',
           updated_at = now()
     where b.id = v_id
       and b.status = 'SCHEDULED'
    returning b.*;
exception
    when unique_violation then
        -- Another immediate send claimed SENDING concurrently; retry next tick
        return;
end;
$$;

revoke all on function public.claim_due_scheduled_broadcast() from public, anon, authenticated;
grant execute on function public.claim_due_scheduled_broadcast() to service_role;

-- 4. Bulk insert into public.notifications via single INSERT ... SELECT
--    Includes users without fcm_token and ignores notification preferences.
create or replace function public.insert_broadcast_notifications(
    p_broadcast_id uuid,
    p_audience text,
    p_title text,
    p_body text
)
returns integer
language plpgsql
security definer
set search_path to ''
as $$
declare
    v_inserted integer := 0;
begin
    if p_broadcast_id is null then
        raise exception 'p_broadcast_id is required';
    end if;
    if p_audience not in ('ALL', 'PATIENT', 'PHARMACIST') then
        raise exception 'Invalid p_audience: %', p_audience;
    end if;

    insert into public.notifications (
        user_id,
        category,
        type,
        title,
        body,
        data,
        broadcast_id
    )
    select
        u.id,
        'GENERAL',
        'BROADCAST',
        p_title,
        p_body,
        jsonb_build_object(
            'type', 'BROADCAST',
            'category', 'SYSTEM_ANNOUNCEMENT',
            'broadcast_id', p_broadcast_id::text
        ),
        p_broadcast_id
    from public.users u
    where u.role <> 'ADMIN'
      and u.banned_at is null
      and u.deleted_at is null
      and (p_audience = 'ALL' or u.role = p_audience)
    on conflict (broadcast_id, user_id) where broadcast_id is not null do nothing;

    get diagnostics v_inserted = row_count;
    return v_inserted;
end;
$$;

revoke all on function public.insert_broadcast_notifications(uuid, text, text, text) from public, anon, authenticated;
grant execute on function public.insert_broadcast_notifications(uuid, text, text, text) to service_role;

-- ============================================================================
-- Optional length constraints (run ONLY after verifying legacy rows fit <= 65 / <= 240):
--   select id, char_length(title) as title_len, char_length(body) as body_len
--   from public.broadcasts
--   where char_length(title) > 65 or char_length(body) > 240;
--
-- alter table public.broadcasts
--     drop constraint if exists broadcasts_title_length_check,
--     add constraint broadcasts_title_length_check check (char_length(title) <= 65),
--     drop constraint if exists broadcasts_body_length_check,
--     add constraint broadcasts_body_length_check check (char_length(body) <= 240);
-- ============================================================================

-- Post-check queries:
-- select column_name, data_type from information_schema.columns
--  where table_schema = 'public' and table_name = 'broadcasts'
--    and column_name in ('scheduled_at', 'updated_at', 'cancelled_at', 'cancelled_by');
-- select indexname from pg_indexes
--  where schemaname = 'public'
--    and indexname in ('idx_broadcasts_status_scheduled_at', 'uq_notifications_broadcast_user');
-- select proname from pg_proc
--  where proname in ('claim_due_scheduled_broadcast', 'insert_broadcast_notifications');
