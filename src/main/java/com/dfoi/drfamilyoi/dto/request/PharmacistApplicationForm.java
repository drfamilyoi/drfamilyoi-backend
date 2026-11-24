package com.dfoi.drfamilyoi.dto.request;

import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * The multipart form of {@code POST /api/v1/pharmacist-applications} (DFOI-170),
 * shaped after the 013/019 columns rather than the ticket (no QR image since 019).
 * Numbers arrive as text and are parsed in the service, so a bad value gets a
 * readable 400 instead of a binding error.
 */
public record PharmacistApplicationForm(
        String certificateName,
        String licenceNumber,
        String licenceIssuer,
        /** Ngày cấp CCHN, {@code yyyy-MM-dd}, bắt buộc. licence_year được suy ra từ đây, không nhận từ client. */
        String licenceIssuedOn,
        List<String> specialties,
        String workplace,
        String pharmacyName,
        String pharmacyAddress,
        String pharmacyPhone,
        String pharmacyGppNumber,
        MultipartFile pharmacyLogo,
        String yearsExperience,
        String proposedFeeVnd,
        String termsVersion,
        String bankBin,
        String bankName,
        String accountNumber,
        String accountHolderName,
        MultipartFile certificateFile,
        List<MultipartFile> idDocumentFiles,
        MultipartFile portraitPhoto,
        List<MultipartFile> extraCertificateFiles) {
}
