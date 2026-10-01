# DFOI-169 + DFOI-170 — trạng thái dược sĩ và nộp hồ sơ qua Spring Boot

Thực hiện quyết định SDD 3.1.2 (17/09/2026): mọi thứ trừ danh tính đi qua Spring
Boot. Chỉ phía BE; đổi app sang gọi hai endpoint này là DFOI-197.

Chốt với Khoa ngày 01/10/2026.

## `GET /api/v1/auth/pharmacist/session` (DFOI-169)

Luôn **200** khi token hợp lệ (401 thì filter JWKS sẵn có lo):

```json
{ "user": { "id": "…", "role": "PATIENT|PHARMACIST|ADMIN",
            "pharmacistStatus": "NONE|PENDING|REJECTED|APPROVED|SUSPENDED",
            "fullName": "…", "email": "…", "avatarUrl": null, "reason": null } }
```

- Lệch ticket có chủ ý: ticket ghi 403 cho chờ duyệt / tạm ngưng, nhưng SDD
  3.1.5.2 nói người chờ duyệt vẫn đăng nhập rồi được đưa tới p05/p49 — app cần
  trạng thái và lý do. 403 thuộc về **gate** `requireApproved(jwt)`: `Pending
  approval` / `Suspended` / `Not a pharmacist`, cho các endpoint tư vấn (chưa có
  endpoint nào; gate có test, chưa gắn).
- Thứ tự quy về trạng thái giống `Auth.resolve()` của app (SDD 3.1.6): PHARMACIST
  + suspended → SUSPENDED; PHARMACIST → APPROVED; hồ sơ mới nhất PENDING /
  REJECTED; còn lại NONE. Lấy hồ sơ **mới nhất** (`order=created_at.desc`,
  `limit=1`) — app hiện lấy hàng đầu tiên bất kỳ.
- `reason`: `rejection_reason` khi REJECTED; `my_suspension_reason()` (020) khi
  SUSPENDED.
- Đọc bằng token người dùng (`asUser`) — cùng RLS như app.
- Không đăng ký FCM token ở đây (lệch ticket): `users.fcm_token` là cột app tự
  ghi, và app đã ghi lúc đăng nhập.

## `POST /api/v1/pharmacist-applications` (DFOI-170), multipart

Trường theo schema 013/019 thật, không theo ticket (ticket còn `paymentQrImage`
— 019 bỏ tải QR, lưu `bank_bin` và dựng QR lại):

| Trường | Luật |
|---|---|
| `certificateName` | bắt buộc |
| `licenceNumber` | bắt buộc, cùng regex `isValidLicenceNumber` của app |
| `licenceIssuer`, `workplace` | tuỳ chọn |
| `licenceYear` | tuỳ chọn, số nguyên 1950–năm sau |
| `specialties` (lặp) | ≥ 1 |
| `yearsExperience` | tuỳ chọn, số nguyên 0–80 |
| `termsVersion` | bắt buộc (= đã đồng ý điều khoản); BE đóng dấu `terms_accepted_at` |
| `bankBin` | 6 chữ số (ràng buộc 019) |
| `bankName` | bắt buộc (tên ngắn, cho Admin đọc) |
| `accountNumber` | bỏ khoảng trắng/./-, rồi 4–19 chữ/số |
| `accountHolderName` | bắt buộc; **BR-14**: trùng `certificateName` sau `normalizeName` (cùng cách app: bỏ DS./Dr./BS., bỏ dấu, viết hoa) |
| `certificateFile` | bắt buộc |
| `idDocumentFiles` (lặp) | ≥ 1 |
| `portraitPhoto` | bắt buộc |
| `extraCertificateFiles` (lặp) | tuỳ chọn |

Tệp: nhận dạng theo byte đầu (JPG/PNG/WEBP/PDF như `PickedDoc` của app), mỗi tệp
≤ 5 MB (Spring chặn, 413), cả request ≤ 40 MB.

Thứ tự — **không tải gì lên khi còn lỗi**:

1. Kiểm mọi trường + BR-14 + loại tệp → 400.
2. Đã có hồ sơ chưa bị từ chối → 409 `An application already exists for this account`.
3. Tải từng tệp lên `pharmacist-docs/<uid>/<slug>-<ms>.<ext>` bằng token người nộp.
4. Ghi `pharmacist_applications` (PENDING) bằng token người nộp → 201
   `{applicationId, status}`. Trigger tự duyệt của 013 vẫn chạy trên dev.
5. Bước 3 hoặc 4 hỏng → xoá các tệp đã tải bằng secret key (người nộp không có
   quyền xoá), best-effort, rồi trả lỗi; unique violation ở bước 4 → 409. Vá
   "known gap" tệp mồ côi của SDD 3.1.5.1.

RLS vẫn là lớp thứ hai: mọi ghi đi bằng token người nộp, `applications_own_insert`
và `docs_own_upload` của 013 vẫn áp dụng.

## Dọn

- Xoá `POST /pharmacist/apply` + `PharmacistApplyRequest` + `ownsPath` (hỏng từ 013).
- Thông báo 413 chung: `File exceeds 5 MB` (trước ghi "PDF").
- CLAUDE.md / README của BE. CLAUDE.md của app cập nhật cùng DFOI-197.

## Kiểm thử

- `PharmacistServiceTest` (thuần): `normalizeName`/BR-14 bằng đúng các ca trong
  `test/rules_test.dart` của app, regex số CCHN, thứ tự trạng thái, gate, nhận
  dạng tệp.
- `PharmacistControllerTest` (MockMvc + PostgREST/Storage giả bằng
  `MockRestServiceServer`, như `AiControllerTest`): 401; từng lỗi 400 không chạm
  Supabase; 409 trước khi tải; đường đúng (tải đủ tệp, ghi hàng, 201); unique
  violation → xoá tệp + 409; session cho từng trạng thái + lý do.
- Thử thật bằng tài khoản test sau khi deploy.

## Tasks

1. Test thuần + hàm thuần (`normalizeName`, `namesMatch`, `isValidLicenceNumber`, `status`, `gate`, `sniff`).
2. Session endpoint + test.
3. Submit endpoint + test; xoá `/pharmacist/apply`; yaml + 413.
4. Docs, `./mvnw test`, PR, Jira.
