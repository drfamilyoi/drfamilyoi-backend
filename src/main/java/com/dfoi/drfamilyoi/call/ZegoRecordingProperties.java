package com.dfoi.drfamilyoi.call;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * fix #3 — ghi âm cuộc gọi tư vấn qua ZegoCloud Cloud Recording, tải thẳng lên bucket riêng tư {@code call-recordings}
 * của Supabase qua cổng S3 (Storage → S3 Connection). Thiếu endpoint / khoá thì không ghi âm; cuộc gọi vẫn chạy.
 *
 * @param s3Endpoint        {@code https://<ref>.storage.supabase.co/storage/v1/s3}
 * @param s3Region          vùng của project (vd. {@code ap-southeast-1})
 * @param s3AccessKeyId     khoá S3 tạo trong dashboard
 * @param s3SecretAccessKey bí mật của khoá đó
 * @param bucket            mặc định {@code call-recordings} (migration 119)
 * @param callbackUrl       nơi Zego báo tải tệp xong, mặc định {@code https://drfamilyoi-backend.onrender.com/zego/recording-callback}
 * @param audioBitrate      bps của tệp trộn, mặc định 32000 (mono, ~240 KB/phút)
 */
@ConfigurationProperties(prefix = "zego.recording")
public record ZegoRecordingProperties(String s3Endpoint, String s3Region, String s3AccessKeyId, String s3SecretAccessKey,
                                      String bucket, String callbackUrl, Integer audioBitrate) {

    public boolean configured() {
        return notBlank(s3Endpoint) && notBlank(s3Region) && notBlank(s3AccessKeyId) && notBlank(s3SecretAccessKey);
    }

    public String bucketName() {
        return notBlank(bucket) ? bucket : "call-recordings";
    }

    public String callback() {
        return notBlank(callbackUrl) ? callbackUrl : "https://drfamilyoi-backend.onrender.com/zego/recording-callback";
    }

    public int bitrate() {
        return audioBitrate == null || audioBitrate < 16000 ? 32000 : audioBitrate;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
