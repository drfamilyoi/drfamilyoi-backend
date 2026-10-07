-- RPC: get_member_adherence
-- Parameters:
--   p_member_id: UUID of the patient
--   p_days: Number of days to look back (e.g., 7, 30, 90)

CREATE OR REPLACE FUNCTION public.get_member_adherence(p_member_id UUID, p_days INT)
RETURNS jsonb
LANGUAGE plpgsql
AS $$
DECLARE
    v_start_date DATE;
    v_on_time INT := 0;
    v_late INT := 0;
    v_missed INT := 0;
    v_skipped INT := 0;
    v_recent_missed jsonb := '[]'::jsonb;
    v_weekly_trend jsonb := '[]'::jsonb;
BEGIN
    v_start_date := CURRENT_DATE - p_days;

    -- Calculate stats
    SELECT 
        COALESCE(SUM(CASE WHEN l.status = 'TAKEN' AND l.taken_at <= (l.scheduled_date + l.scheduled_time) + INTERVAL '30 minutes' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN l.status = 'TAKEN' AND l.taken_at > (l.scheduled_date + l.scheduled_time) + INTERVAL '30 minutes' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN l.status = 'MISSED' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN l.status = 'SKIPPED' THEN 1 ELSE 0 END), 0)
    INTO 
        v_on_time, v_late, v_missed, v_skipped
    FROM public.medication_logs l
    JOIN public.medication_schedules s ON l.schedule_id = s.id
    JOIN public.medication_plans p ON s.plan_id = p.id
    WHERE p.patient_id = p_member_id
      AND l.scheduled_date >= v_start_date
      AND l.scheduled_date <= CURRENT_DATE;

    -- Get recent missed/skipped (last 3)
    WITH missed_logs AS (
        SELECT l.scheduled_time, l.scheduled_date, l.status, s.plan_id
        FROM public.medication_logs l
        JOIN public.medication_schedules s ON l.schedule_id = s.id
        JOIN public.medication_plans p ON s.plan_id = p.id
        WHERE p.patient_id = p_member_id
          AND l.status IN ('MISSED', 'SKIPPED')
          AND l.scheduled_date >= v_start_date
          AND l.scheduled_date <= CURRENT_DATE
        ORDER BY l.scheduled_date DESC, l.scheduled_time DESC
        LIMIT 3
    )
    SELECT COALESCE(jsonb_agg(
        jsonb_build_object(
            'drug_name', COALESCE(p.custom_medicine_name, 'Thuốc'),
            'scheduled_time', ml.scheduled_time,
            'scheduled_date', ml.scheduled_date,
            'status', ml.status
        )
    ), '[]'::jsonb)
    INTO v_recent_missed
    FROM missed_logs ml
    JOIN public.medication_plans p ON ml.plan_id = p.id;

    -- Calculate weekly trend (last 5 weeks)
    WITH weeks AS (
        SELECT generate_series(0, 4) AS week_idx
    ),
    week_stats AS (
        SELECT 
            (CURRENT_DATE - l.scheduled_date) / 7 AS week_idx,
            COUNT(*) AS total_doses,
            SUM(CASE WHEN l.status = 'TAKEN' AND l.taken_at <= (l.scheduled_date + l.scheduled_time) + INTERVAL '30 minutes' THEN 1 ELSE 0 END) AS on_time_doses
        FROM public.medication_logs l
        JOIN public.medication_schedules s ON l.schedule_id = s.id
        JOIN public.medication_plans p ON s.plan_id = p.id
        WHERE p.patient_id = p_member_id
          AND l.scheduled_date >= CURRENT_DATE - 34
          AND l.scheduled_date <= CURRENT_DATE
        GROUP BY (CURRENT_DATE - l.scheduled_date) / 7
    )
    SELECT COALESCE(jsonb_agg(
        COALESCE(
            CASE WHEN ws.total_doses > 0 THEN (ws.on_time_doses * 100) / ws.total_doses ELSE 0 END, 
            0
        ) ORDER BY w.week_idx DESC
    ), '[]'::jsonb)
    INTO v_weekly_trend
    FROM weeks w
    LEFT JOIN week_stats ws ON w.week_idx = ws.week_idx;

    RETURN jsonb_build_object(
        'on_time', v_on_time,
        'late', v_late,
        'missed', v_missed,
        'skipped', v_skipped,
        'recent_missed', v_recent_missed,
        'weekly_trend', v_weekly_trend
    );
END;
$$;


-- ==========================================
-- SEED DATA
-- ==========================================

DO $$
DECLARE
    v_patient_id uuid := '10000000-0000-0000-0000-000000000001'; -- Mock user id
    v_plan_id uuid := '20000000-0000-0000-0000-000000000002';
    v_schedule_1_id uuid := '30000000-0000-0000-0000-000000000003';
    v_schedule_2_id uuid := '40000000-0000-0000-0000-000000000004';
BEGIN
    -- 1. Create a mock user if not exists
    IF NOT EXISTS (SELECT 1 FROM public.users WHERE id = v_patient_id) THEN
        INSERT INTO public.users (id, email, full_name, role)
        VALUES (v_patient_id, 'tranvanhung@example.com', 'Trần Văn Hùng', 'PATIENT');
    END IF;

    -- 2. Create a medication plan
    IF NOT EXISTS (SELECT 1 FROM public.medication_plans WHERE id = v_plan_id) THEN
        INSERT INTO public.medication_plans (id, patient_id, custom_medicine_name, dosage, start_date, end_date)
        VALUES (v_plan_id, v_patient_id, 'Paracetamol 500mg', '1 viên', CURRENT_DATE - 60, CURRENT_DATE + 30);
    END IF;

    -- 3. Create schedules
    IF NOT EXISTS (SELECT 1 FROM public.medication_schedules WHERE id = v_schedule_1_id) THEN
        INSERT INTO public.medication_schedules (id, plan_id, reminder_time)
        VALUES (v_schedule_1_id, v_plan_id, '08:00:00');
    END IF;

    IF NOT EXISTS (SELECT 1 FROM public.medication_schedules WHERE id = v_schedule_2_id) THEN
        INSERT INTO public.medication_schedules (id, plan_id, reminder_time)
        VALUES (v_schedule_2_id, v_plan_id, '20:00:00');
    END IF;

    -- 4. Insert some medication logs for the past 35 days
    DELETE FROM public.medication_logs WHERE schedule_id IN (v_schedule_1_id, v_schedule_2_id);

    -- Insert daily logs (mostly on time, some late, some missed)
    FOR i IN 0..34 LOOP
        -- Morning dose
        IF (i % 7 = 0) THEN
            -- Missed
            INSERT INTO public.medication_logs (schedule_id, scheduled_date, scheduled_time, status)
            VALUES (v_schedule_1_id, CURRENT_DATE - i, '08:00:00', 'MISSED');
        ELSIF (i % 5 = 0) THEN
            -- Late
            INSERT INTO public.medication_logs (schedule_id, scheduled_date, scheduled_time, status, taken_at)
            VALUES (v_schedule_1_id, CURRENT_DATE - i, '08:00:00', 'TAKEN', (CURRENT_DATE - i) + TIME '09:00:00');
        ELSE
            -- On time
            INSERT INTO public.medication_logs (schedule_id, scheduled_date, scheduled_time, status, taken_at)
            VALUES (v_schedule_1_id, CURRENT_DATE - i, '08:00:00', 'TAKEN', (CURRENT_DATE - i) + TIME '08:15:00');
        END IF;

        -- Evening dose
        IF (i % 8 = 0) THEN
            -- Skipped
            INSERT INTO public.medication_logs (schedule_id, scheduled_date, scheduled_time, status)
            VALUES (v_schedule_2_id, CURRENT_DATE - i, '20:00:00', 'SKIPPED');
        ELSE
            -- On time
            INSERT INTO public.medication_logs (schedule_id, scheduled_date, scheduled_time, status, taken_at)
            VALUES (v_schedule_2_id, CURRENT_DATE - i, '20:00:00', 'TAKEN', (CURRENT_DATE - i) + TIME '20:05:00');
        END IF;
    END LOOP;
END $$;
