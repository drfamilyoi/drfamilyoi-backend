-- Apply after backend SQL 05, 09, 11 and mobile migrations 136, 159, 162, 166.
begin;

alter table public.reports
  add column if not exists decision_by uuid references public.users(id) on delete set null,
  add column if not exists decision_at timestamptz;

create table if not exists public.order_payout_reversals (
  payout_id uuid primary key references public.order_payouts(id),
  created_at timestamptz not null default clock_timestamp()
);
alter table public.order_payout_reversals enable row level security;
revoke all on public.order_payout_reversals from public, anon, authenticated;
grant select on public.order_payout_reversals to service_role;

create or replace function private.record_order_payout_reversal()
returns trigger language plpgsql security definer set search_path = '' as $$
declare
  v_session uuid;
  v_now timestamptz := clock_timestamp();
begin
  if new.purpose = 'ORDER' and new.status = 'REFUNDED' and old.status is distinct from new.status then
    insert into public.order_payout_reversals (payout_id)
      select id from public.order_payouts where payment_id = new.id
      on conflict do nothing;
    update public.orders set status = 'CANCELLED', updated_at = v_now,
        cancel_reason = 'Đã hoàn tiền theo khiếu nại'
      where id = new.order_id and status = 'SHIPPING' and new.refund_reason = 'COMPLAINT'
      returning session_id into v_session;
    if found then
      update public.order_pharmacy_history set closed_at = v_now, outcome = 'CANCELLED'
        where order_id = new.order_id and closed_at is null;
      perform private.end_order_chat(v_session, v_now);
    end if;
  end if;
  return new;
end;
$$;
drop trigger if exists record_order_payout_reversal on public.payments;
create trigger record_order_payout_reversal after update of status on public.payments
  for each row execute function private.record_order_payout_reversal();

create or replace function private.guard_order_receipt_during_refund()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  if new.status = 'DELIVERED' and new.status is distinct from old.status and exists (
    select 1 from public.order_payouts ledger
      join public.payments pay on pay.id = ledger.payment_id
      where ledger.order_id = new.id and pay.status in ('REFUND_PENDING', 'REFUNDED')
  ) then
    raise exception 'conflict: Đơn đang được hoàn tiền';
  end if;
  return new;
end;
$$;
drop trigger if exists guard_order_receipt_during_refund on public.orders;
create trigger guard_order_receipt_during_refund before update of status on public.orders
  for each row execute function private.guard_order_receipt_during_refund();

create or replace function public.admin_decide_report(
  p_admin uuid, p_report uuid, p_status text, p_notes text, p_refund boolean, p_expected_updated_at timestamptz
)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  r public.reports%rowtype;
  p public.payments%rowtype;
  result jsonb;
  clinical boolean;
begin
  perform private.require_admin(p_admin);
  select * into r from public.reports where id = p_report for update;
  if not found then raise exception 'not found: Không tìm thấy khiếu nại'; end if;
  if r.assigned_to is distinct from p_admin then
    raise exception 'forbidden: Chỉ Admin đang phụ trách mới được lưu kết quả';
  end if;
  if r.status in ('RESOLVED', 'DISMISSED') then
    raise exception 'conflict: Khiếu nại đã đóng';
  end if;
  if p_expected_updated_at is not null and r.updated_at is distinct from p_expected_updated_at then
    raise exception 'conflict: Khiếu nại vừa thay đổi. Hãy tải lại trước khi lưu';
  end if;
  if p_refund and p_status is distinct from 'RESOLVED' then
    raise exception 'invalid: Cần chốt khiếu nại để hoàn tiền';
  end if;

  clinical := case when nullif(btrim(r.queue), '') is not null then r.queue in ('CLINICAL', 'SAFETY')
                   else r.topic = 'CONSULTATION' or r.category in ('CONSULTATION_QUALITY', 'PHARMACIST_CONDUCT', 'SAFETY') end;
  if p_status = 'RESOLVED' then
    if nullif(btrim(p_notes), '') is null then
      raise exception 'invalid: Cần ghi kết luận trước khi chốt khiếu nại';
    end if;
    if clinical and not exists (
      select 1 from public.report_assessments where report_id = r.id and status = 'COMPLETED'
    ) then
      raise exception 'conflict: Đang chờ dược sĩ hoàn tất thẩm định';
    end if;
  end if;

  if p_refund and r.order_id is not null then
    select pay.* into p from public.order_payouts ledger
      join public.payments pay on pay.id = ledger.payment_id
      where ledger.order_id = r.order_id and pay.order_id = r.order_id and pay.purpose = 'ORDER'
      for update of pay;
    if not found or p.status <> 'PAID' then
      raise exception 'conflict: Đơn thuốc không có khoản thanh toán đủ điều kiện hoàn';
    end if;
    perform 1 from public.orders where id = r.order_id for update;
    if not private.request_refund(p.id, 'COMPLAINT', r.id) then
      raise exception 'conflict: Không thể tạo lệnh hoàn tiền đơn thuốc';
    end if;
    result := public.admin_update_report(p_admin, p_report, p_status, p_notes)
      || jsonb_build_object('payment', jsonb_build_object('id', p.id, 'status', 'REFUND_PENDING', 'purpose', 'ORDER'));
  elsif p_refund then
    result := public.admin_resolve_report_with_refund(p_admin, p_report, p_notes);
    result := (result -> 'report') || jsonb_build_object('payment', result -> 'payment');
  else
    result := public.admin_update_report(p_admin, p_report, p_status, p_notes);
  end if;

  if p_status = 'RESOLVED' then
    update public.reports set decision_by = p_admin, decision_at = clock_timestamp()
      where id = p_report returning * into r;
    result := result || jsonb_build_object('decision_by', r.decision_by, 'decision_at', r.decision_at);
  end if;
  return result;
end;
$$;

create or replace function public.admin_update_order_commission(p_admin uuid, p_rate numeric)
returns jsonb language plpgsql security definer set search_path = '' as $$
begin
  perform private.require_admin(p_admin);
  if p_rate is null or not (p_rate >= 0 and p_rate < 1) or round(p_rate, 4) <> p_rate then
    raise exception 'invalid: Hoa hồng từ 0 đến 99,99 phần trăm';
  end if;
  update public.platform_settings set order_commission_rate = p_rate,
      updated_at = clock_timestamp(), updated_by = p_admin where id = true;
  if not found then raise exception 'not found: Không tìm thấy cấu hình phí'; end if;
  return jsonb_build_object('commissionRate', p_rate);
end;
$$;

create or replace function public.admin_retry_order_payout(p_admin uuid, p_order uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_status text;
  ledger public.order_payouts%rowtype;
  account public.payout_accounts%rowtype;
begin
  perform private.require_admin(p_admin);
  select pay.status into v_status from public.payments pay
    join public.order_payouts op on op.payment_id = pay.id where op.order_id = p_order
    for update of pay;
  if not found then raise exception 'not found: Chưa có khoản chi trả'; end if;
  if v_status <> 'PAID' then raise exception 'conflict: Giao dịch không còn đủ điều kiện chi trả'; end if;

  select * into ledger from public.order_payouts where order_id = p_order for update;
  if ledger.status = 'PAID' then return to_jsonb(ledger); end if;
  select * into account from public.payout_accounts where user_id = ledger.pharmacist_id and status = 'VERIFIED'
    order by verified_at desc nulls last limit 1;
  if not found then raise exception 'conflict: Dược sĩ chưa có tài khoản nhận đã xác minh'; end if;

  update public.order_payouts set status = 'PAID', payout_account_id = account.id,
      bank_name = account.bank_name, account_last4 = right(account.account_number, 4)
    where id = ledger.id returning * into ledger;
  return to_jsonb(ledger);
end;
$$;

create or replace function public.admin_prescription_purchase_queue(p_admin uuid, p_status text, p_page integer, p_size integer)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
  result jsonb;
begin
  perform private.require_admin(p_admin);
  with matches as (
    select r.id, r.status, r.created_at, patient.full_name as customer,
        pharmacist.full_name as pharmacist, o.id as order_id
    from private.prescription_purchase_requests r
    join public.users patient on patient.id = r.patient_id
    left join public.users pharmacist on pharmacist.id = r.pharmacist_id
    left join lateral (
      select id from public.orders where prescription_id = r.id order by created_at desc limit 1
    ) o on true
    where p_status is null or r.status = p_status
  ), items as (
    select * from matches order by created_at desc, id desc limit p_size offset (p_page::bigint * p_size)
  )
  select jsonb_build_object('content', coalesce(jsonb_agg(to_jsonb(items) order by created_at desc, id desc), '[]'::jsonb),
    'total', (select count(*) from matches)) into result from items;
  return result;
end;
$$;

revoke all on function private.record_order_payout_reversal(), private.guard_order_receipt_during_refund()
  from public, anon, authenticated;
revoke execute on function public.admin_update_report(uuid, uuid, text, text),
  public.admin_resolve_report_with_refund(uuid, uuid, text) from service_role;
revoke all on function public.admin_decide_report(uuid, uuid, text, text, boolean, timestamptz),
  public.admin_update_order_commission(uuid, numeric), public.admin_retry_order_payout(uuid, uuid),
  public.admin_prescription_purchase_queue(uuid, text, integer, integer) from public, anon, authenticated;
grant execute on function public.admin_decide_report(uuid, uuid, text, text, boolean, timestamptz),
  public.admin_update_order_commission(uuid, numeric), public.admin_retry_order_payout(uuid, uuid),
  public.admin_prescription_purchase_queue(uuid, text, integer, integer) to service_role;

notify pgrst, 'reload schema';
commit;
