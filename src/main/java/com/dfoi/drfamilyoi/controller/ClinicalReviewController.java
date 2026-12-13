package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.request.ClinicalAssessmentRequest;
import com.dfoi.drfamilyoi.dto.request.RequestInfoRequest;
import com.dfoi.drfamilyoi.service.ClinicalReviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "Clinical Review", description = "Hàng chờ và thẩm định khiếu nại chuyên môn cho Dược sĩ kiểm duyệt (UC-93, UC-94)")
@RestController
@RequestMapping("/api/v1/clinical-reviews")
public class ClinicalReviewController {

    private final ClinicalReviewService clinicalReviews;

    public ClinicalReviewController(ClinicalReviewService clinicalReviews) {
        this.clinicalReviews = clinicalReviews;
    }

    @Operation(summary = "Xem hàng chờ khiếu nại chuyên môn (tabs: unclaimed / mine / assessed)")
    @GetMapping
    public Map<String, Object> getQueue(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false, defaultValue = "unclaimed") String tab,
            @RequestParam(required = false, defaultValue = "1") Integer page,
            @RequestParam(required = false, defaultValue = "10") Integer size) {
        clinicalReviews.requireReviewer(jwt.getSubject());
        return clinicalReviews.getQueue(jwt.getSubject(), tab, page, size);
    }

    @Operation(summary = "Xem chi tiết ca khiếu nại (đã ẩn danh bệnh nhân, chỉ hiển thị dữ liệu tối thiểu)")
    @GetMapping("/{id}")
    public Map<String, Object> getCaseDetail(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        clinicalReviews.requireReviewer(jwt.getSubject());
        return clinicalReviews.getCaseDetail(jwt.getSubject(), id);
    }

    @Operation(summary = "Dược sĩ nhận ca khiếu nại để thẩm định (Claim)")
    @PostMapping("/{id}/claim")
    public Map<String, Object> claimCase(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        clinicalReviews.requireReviewer(jwt.getSubject());
        return clinicalReviews.claimCase(jwt.getSubject(), id);
    }

    @Operation(summary = "Nộp kết luận đánh giá chuyên môn (APPROPRIATE, MINOR_ISSUE, INAPPROPRIATE, UNSAFE, INSUFFICIENT_EVIDENCE)")
    @PostMapping("/{id}/assessment")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> submitAssessment(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) ClinicalAssessmentRequest body) {
        clinicalReviews.requireReviewer(jwt.getSubject());
        return clinicalReviews.submitAssessment(jwt.getSubject(), id, body);
    }

    @Operation(summary = "Đề nghị Admin hỏi thêm thông tin (không liên hệ trực tiếp người dùng)")
    @PostMapping("/{id}/request-info")
    public Map<String, Object> requestMoreInfo(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) RequestInfoRequest body) {
        clinicalReviews.requireReviewer(jwt.getSubject());
        return clinicalReviews.requestMoreInfo(jwt.getSubject(), id, body);
    }
}
