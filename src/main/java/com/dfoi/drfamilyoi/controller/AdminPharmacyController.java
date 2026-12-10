package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.AdminPharmacyService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.OrderService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/admin")
public class AdminPharmacyController {
    private final AdminPharmacyService service;
    private final PharmacistService pharmacists;
    private final OrderService orders;

    public AdminPharmacyController(AdminPharmacyService service, PharmacistService pharmacists, OrderService orders) {
        this.service = service;
        this.pharmacists = pharmacists;
        this.orders = orders;
    }

    @GetMapping("/pharmacies")
    public AdminPharmacyService.Page pharmacies(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Boolean active, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        return service.pharmacies(active, page, size);
    }

    @GetMapping("/pharmacies/summary")
    public JsonNode pharmacySummary(@AuthenticationPrincipal Jwt jwt) {
        admin(jwt);
        return service.pharmacySummary();
    }

    @GetMapping("/pharmacies/{id}")
    public JsonNode pharmacy(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        admin(jwt);
        return service.pharmacy(id);
    }

    @PutMapping(path = "/pharmacies/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public JsonNode update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestParam(required = false) String name,
            @RequestParam(required = false) String address, @RequestParam(required = false) String phone, @RequestParam(required = false) String gppNumber,
            @RequestParam(required = false) MultipartFile logo) {
        admin(jwt);
        return service.update(id, name, address, phone, gppNumber, logo);
    }

    @PatchMapping("/pharmacies/{id}/deactivate")
    public JsonNode deactivate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        admin(jwt);
        return service.deactivate(id);
    }

    @PatchMapping("/pharmacies/{id}/activate")
    public JsonNode activate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        admin(jwt);
        return service.activate(id);
    }

    @PutMapping("/pharmacists/{id}/pharmacy")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void move(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody PharmacyMove body) {
        admin(jwt);
        if (body.pharmacyId() == null) throw HttpError.badRequest("Cần chọn nhà thuốc đích");
        service.move(id, body.pharmacyId());
    }

    @GetMapping("/orders")
    public AdminPharmacyService.Page orders(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID pharmacyId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Boolean prescription, @RequestParam(required = false) String attention) {
        admin(jwt);
        return service.orders(status, pharmacyId, from, to, page, size, prescription, attention);
    }

    @GetMapping("/orders/summary")
    public JsonNode orderSummary(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) UUID pharmacyId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        admin(jwt);
        return service.orderSummary(pharmacyId, from, to);
    }

    @GetMapping("/orders/{id}")
    public JsonNode order(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        admin(jwt);
        return service.order(id);
    }

    @PostMapping("/orders/{id}/delivery-resolution")
    public JsonNode resolveDelivery(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                    @RequestBody DeliveryResolution body) {
        admin(jwt);
        if (!"RETRY".equals(body.action()) && !"REFUND".equals(body.action())) {
            throw HttpError.badRequest("Thao tác giao hàng không hợp lệ");
        }
        return orders.deliveryIssue(jwt.getSubject(), id.toString(), body.action(), body.reason());
    }

    public record DeliveryResolution(String action, String reason) { }

    @PostMapping("/orders/{id}/payout-retry")
    public JsonNode retryOrderPayout(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        admin(jwt);
        return service.retryOrderPayout(jwt.getSubject(), id);
    }

    @GetMapping("/prescription-purchases")
    public JsonNode prescriptions(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        return service.prescriptions(jwt.getSubject(), status, page, size);
    }

    @GetMapping("/consultations")
    public AdminPharmacyService.Page consultations(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String status, @RequestParam(required = false) String mode,
            @RequestParam(required = false) UUID pharmacist, @RequestParam(required = false) Integer maxRating,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        return service.consultations(status, mode, pharmacist, maxRating, page, size);
    }

    private void admin(Jwt jwt) {
        if (jwt == null) throw new HttpError(HttpStatus.UNAUTHORIZED, "Unauthorized");
        if (!pharmacists.isAdmin(jwt.getSubject())) throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
    }

    public record PharmacyMove(UUID pharmacyId) { }
}
