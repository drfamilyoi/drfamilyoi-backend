-- WARNING: This schema is for context only and is not meant to be run.
-- Table order and constraints may not be valid for execution.

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS vector;

SELECT uuid_generate_v4();


CREATE TABLE public.users (
                              id uuid NOT NULL DEFAULT uuid_generate_v4(),
                              email character varying NOT NULL UNIQUE,
                              full_name character varying NOT NULL,
                              role character varying DEFAULT 'PATIENT'::character varying,
                              fcm_token character varying,
                              avatar_url text,
                              created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                              updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                              phone character varying UNIQUE,
                              address character varying,
                              deleted_at timestamp with time zone,
                              rating_avg numeric DEFAULT 0.0,
                              rating_count integer DEFAULT 0,
                              CONSTRAINT users_pkey PRIMARY KEY (id)
);
CREATE TABLE public.family_relationships (
                                             id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                             caregiver_id uuid,
                                             patient_id uuid,
                                             relationship character varying,
                                             can_edit boolean DEFAULT false,
                                             created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                             CONSTRAINT family_relationships_pkey PRIMARY KEY (id),
                                             CONSTRAINT family_relationships_caregiver_id_fkey FOREIGN KEY (caregiver_id) REFERENCES public.users(id),
                                             CONSTRAINT family_relationships_patient_id_fkey FOREIGN KEY (patient_id) REFERENCES public.users(id)
);
CREATE TABLE public.health_profiles (
                                        id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                        user_id uuid,
                                        date_of_birth date,
                                        gender character varying,
                                        blood_type character varying,
                                        weight_kg numeric,
                                        height_cm numeric,
                                        medical_data jsonb DEFAULT '{}'::jsonb,
                                        created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                        CONSTRAINT health_profiles_pkey PRIMARY KEY (id),
                                        CONSTRAINT health_profiles_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id)
);
CREATE TABLE public.clinical_monographs (
                                            id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                            active_ingredient_name character varying NOT NULL UNIQUE,
                                            pharmacological_class character varying,
                                            indications text,
                                            contraindications text,
                                            side_effects text,
                                            interactions text,
                                            created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                            CONSTRAINT clinical_monographs_pkey PRIMARY KEY (id)
);
CREATE TABLE public.commercial_drugs (
                                         id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                         monograph_id uuid,
                                         ten_thuoc character varying NOT NULL,
                                         hoat_chat_chinh character varying,
                                         dang_bao_che character varying,
                                         duong_dung character varying,
                                         dong_goi character varying,
                                         ham_luong character varying,
                                         tieu_chuan character varying,
                                         tuoi_tho character varying,
                                         ghi_chu character varying,
                                         so_dang_ky character varying,
                                         so_dang_ky_cu character varying,
                                         so_quyet_dinh character varying,
                                         ngay_cap_so_dang_ky timestamp with time zone,
                                         cong_ty_dang_ky character varying,
                                         nuoc_dang_ky character varying,
                                         cong_ty_san_xuat character varying,
                                         nuoc_san_xuat character varying,
                                         phan_loai_thuoc_enum integer,
                                         is_active boolean DEFAULT true,
                                         is_da_rut_so_dang_ky boolean DEFAULT false,
                                         created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                         dia_chi_dang_ky character varying,
                                         dia_chi_san_xuat character varying,
                                         dot_cap character varying,
                                         is_duoc_phep boolean DEFAULT false,
                                         is_het_han boolean DEFAULT false,
                                         ma_so_ho_so_gia_han character varying,
                                         ngay_gia_han_so_dang_ky timestamp with time zone,
                                         ngay_het_han_so_dang_ky timestamp with time zone,
                                         ngay_tiep_nhan_hs_gia_han timestamp with time zone,
                                         CONSTRAINT commercial_drugs_pkey PRIMARY KEY (id),
                                         CONSTRAINT commercial_drugs_monograph_id_fkey FOREIGN KEY (monograph_id) REFERENCES public.clinical_monographs(id)
);
CREATE TABLE public.medicine_knowledge_vectors (
                                                   id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                                   monograph_id uuid,
                                                   section_name character varying,
                                                   chunk_text text NOT NULL,
                                                   embedding vector(384),
                                                   created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                                   CONSTRAINT medicine_knowledge_vectors_pkey PRIMARY KEY (id),
                                                   CONSTRAINT medicine_knowledge_vectors_monograph_id_fkey FOREIGN KEY (monograph_id) REFERENCES public.clinical_monographs(id)
);
CREATE TABLE public.prescriptions (
                                      id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                      patient_id uuid,
                                      created_by uuid,
                                      image_url text,
                                      diagnose text,
                                      ocr_status character varying DEFAULT 'PENDING'::character varying,
                                      ocr_raw_text text,
                                      created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                      CONSTRAINT prescriptions_pkey PRIMARY KEY (id),
                                      CONSTRAINT prescriptions_patient_id_fkey FOREIGN KEY (patient_id) REFERENCES public.users(id),
                                      CONSTRAINT prescriptions_created_by_fkey FOREIGN KEY (created_by) REFERENCES public.users(id)
);
CREATE TABLE public.medication_plans (
                                         id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                         patient_id uuid,
                                         prescription_id uuid,
                                         commercial_drug_id uuid,
                                         custom_medicine_name character varying,
                                         dosage character varying NOT NULL,
                                         instructions text,
                                         frequency_type character varying DEFAULT 'DAILY'::character varying,
                                         stock_quantity integer DEFAULT 0,
                                         start_date date NOT NULL,
                                         end_date date NOT NULL,
                                         status character varying DEFAULT 'ACTIVE'::character varying,
                                         created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                         CONSTRAINT medication_plans_pkey PRIMARY KEY (id),
                                         CONSTRAINT medication_plans_patient_id_fkey FOREIGN KEY (patient_id) REFERENCES public.users(id),
                                         CONSTRAINT medication_plans_prescription_id_fkey FOREIGN KEY (prescription_id) REFERENCES public.prescriptions(id),
                                         CONSTRAINT medication_plans_commercial_drug_id_fkey FOREIGN KEY (commercial_drug_id) REFERENCES public.commercial_drugs(id)
);
CREATE TABLE public.medication_schedules (
                                             id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                             plan_id uuid,
                                             reminder_time time without time zone NOT NULL,
                                             created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                             CONSTRAINT medication_schedules_pkey PRIMARY KEY (id),
                                             CONSTRAINT medication_schedules_plan_id_fkey FOREIGN KEY (plan_id) REFERENCES public.medication_plans(id)
);
CREATE TABLE public.medication_logs (
                                        id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                        schedule_id uuid,
                                        scheduled_date date NOT NULL,
                                        scheduled_time time without time zone NOT NULL,
                                        status character varying DEFAULT 'PENDING'::character varying,
                                        taken_at timestamp with time zone,
                                        notes text,
                                        created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                        CONSTRAINT medication_logs_pkey PRIMARY KEY (id),
                                        CONSTRAINT medication_logs_schedule_id_fkey FOREIGN KEY (schedule_id) REFERENCES public.medication_schedules(id),
                                        CONSTRAINT medication_logs_schedule_date_time_key UNIQUE (schedule_id, scheduled_date, scheduled_time)
);
CREATE TABLE public.consultation_sessions (
                                              id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                              patient_id uuid,
                                              pharmacist_id uuid,
                                              topic character varying,
                                              status character varying DEFAULT 'WAITING'::character varying,
                                              rating integer CHECK (rating >= 1 AND rating <= 5),
                                              feedback text,
                                              created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                              ended_at timestamp with time zone,
                                              cancelled_by uuid,
                                              cancellation_reason text,
                                              CONSTRAINT consultation_sessions_pkey PRIMARY KEY (id),
                                              CONSTRAINT consultation_sessions_patient_id_fkey FOREIGN KEY (patient_id) REFERENCES public.users(id),
                                              CONSTRAINT consultation_sessions_pharmacist_id_fkey FOREIGN KEY (pharmacist_id) REFERENCES public.users(id),
                                              CONSTRAINT consultation_sessions_cancelled_by_fkey FOREIGN KEY (cancelled_by) REFERENCES public.users(id)
);
CREATE TABLE public.payments (
                                 id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                 patient_id uuid,
                                 session_id uuid,
                                 amount numeric NOT NULL,
                                 currency character varying DEFAULT 'VND'::character varying,
                                 payment_method character varying,
                                 transaction_id character varying,
                                 status character varying DEFAULT 'PENDING'::character varying,
                                 created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                 paid_at timestamp with time zone,
                                 CONSTRAINT payments_pkey PRIMARY KEY (id),
                                 CONSTRAINT payments_patient_id_fkey FOREIGN KEY (patient_id) REFERENCES public.users(id),
                                 CONSTRAINT payments_session_id_fkey FOREIGN KEY (session_id) REFERENCES public.consultation_sessions(id)
);
CREATE TABLE public.wallets (
                                id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                pharmacist_id uuid UNIQUE,
                                balance numeric DEFAULT 0.00,
                                total_earned numeric DEFAULT 0.00,
                                updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                version bigint DEFAULT 0,
                                CONSTRAINT wallets_pkey PRIMARY KEY (id),
                                CONSTRAINT wallets_pharmacist_id_fkey FOREIGN KEY (pharmacist_id) REFERENCES public.users(id)
);
CREATE TABLE public.withdraw_requests (
                                          id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                          pharmacist_id uuid,
                                          amount numeric NOT NULL,
                                          bank_name character varying NOT NULL,
                                          bank_account_number character varying NOT NULL,
                                          bank_account_name character varying NOT NULL,
                                          status character varying DEFAULT 'PENDING'::character varying,
                                          admin_notes text,
                                          created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                          processed_at timestamp with time zone,
                                          CONSTRAINT withdraw_requests_pkey PRIMARY KEY (id),
                                          CONSTRAINT withdraw_requests_pharmacist_id_fkey FOREIGN KEY (pharmacist_id) REFERENCES public.users(id)
);
CREATE TABLE public.chat_messages (
                                      id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                      session_id uuid,
                                      sender_id uuid,
                                      message_type character varying DEFAULT 'TEXT'::character varying,
                                      content text NOT NULL,
                                      is_read boolean DEFAULT false,
                                      created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                      CONSTRAINT chat_messages_pkey PRIMARY KEY (id),
                                      CONSTRAINT chat_messages_session_id_fkey FOREIGN KEY (session_id) REFERENCES public.consultation_sessions(id),
                                      CONSTRAINT chat_messages_sender_id_fkey FOREIGN KEY (sender_id) REFERENCES public.users(id)
);
CREATE TABLE public.reports (
                                id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                reporter_id uuid,
                                session_id uuid,
                                reason text NOT NULL,
                                status character varying DEFAULT 'PENDING'::character varying,
                                admin_notes text,
                                created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                CONSTRAINT reports_pkey PRIMARY KEY (id),
                                CONSTRAINT reports_reporter_id_fkey FOREIGN KEY (reporter_id) REFERENCES public.users(id),
                                CONSTRAINT reports_session_id_fkey FOREIGN KEY (session_id) REFERENCES public.consultation_sessions(id)
);
CREATE TABLE public.daily_tips (
                                   id uuid NOT NULL DEFAULT uuid_generate_v4(),
                                   title character varying NOT NULL,
                                   content text NOT NULL,
                                   image_url text,
                                   is_active boolean DEFAULT true,
                                   created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
                                   CONSTRAINT daily_tips_pkey PRIMARY KEY (id)
);