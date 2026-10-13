package com.dfoi.drfamilyoi.consultation;

import java.util.UUID;

/** DFOI-51 integration seam. Implementations must check subscriber OR covered family membership. */
public interface ConsultationEligibility {
    enum Decision { ALLOWED, DENIED, UNAVAILABLE }
    Decision check(UUID patient);
}
