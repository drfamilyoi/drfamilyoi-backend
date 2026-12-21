-- Run after 13_admin_order_and_complaint_operations.sql.
begin;

create or replace function private.guard_clinical_assessment_revision() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
  v_status text;
begin
  -- The existing report finalization trigger can still stamp locked_at.
  if tg_op = 'UPDATE' and (to_jsonb(new) - 'locked_at') is not distinct from (to_jsonb(old) - 'locked_at')
     and (new.locked_at is not distinct from old.locked_at
       or (old.locked_at is null and new.locked_at is not null)) then
    return new;
  end if;
  if tg_op = 'UPDATE' and old.locked_at is not null then
    raise sqlstate 'PT409' using message = 'Đánh giá đã bị khóa sau khi Admin ra quyết định';
  end if;

  -- The assessment write already holds the child row. If finalization has
  -- the report lock, fail the revision instead of waiting on each other.
  begin
    select status into v_status from public.reports where id = new.report_id for update nowait;
  exception when lock_not_available then
    raise sqlstate 'PT409' using message = 'Khiếu nại đang được cập nhật. Hãy tải lại trước khi lưu';
  end;
  if v_status in ('RESOLVED','DISMISSED') then
    raise sqlstate 'PT409' using message = 'Đánh giá đã bị khóa sau khi Admin ra quyết định';
  end if;
  -- Admin decisions compare the parent version, so a draft opened before a
  -- newer review must be refreshed before it can be used to make a decision.
  update public.reports set updated_at = clock_timestamp() where id = new.report_id;
  return new;
end;
$$;
revoke all on function private.guard_clinical_assessment_revision() from public, anon, authenticated;
drop trigger if exists guard_clinical_assessment_revision on public.report_assessments;
create trigger guard_clinical_assessment_revision before insert or update on public.report_assessments
  for each row execute function private.guard_clinical_assessment_revision();
commit;

-- Kiểm: update một report_assessments của khiếu nại RESOLVED → lỗi PT409.
