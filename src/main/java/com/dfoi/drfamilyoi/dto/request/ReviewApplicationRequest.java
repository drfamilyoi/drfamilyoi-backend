package com.dfoi.drfamilyoi.dto.request;

/**
 * {@code POST /pharmacist/applications/{id}/review}. The reviewer is the token
 * holder, never a field here. {@code approve} is an {@link Object} so that only
 * a JSON boolean is accepted — not {@code "true"}, not {@code 1}.
 * {@code acknowledged}: the Admin confirmed approval, including when automated checks have not passed.
 */
public record ReviewApplicationRequest(Object approve, String notes, Boolean acknowledged) {
}
