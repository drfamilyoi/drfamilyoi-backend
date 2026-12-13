package com.dfoi.drfamilyoi.payment;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** D16: the simulated transfer. Env {@code PAYOUTS_SANDBOX_FAIL=true} forces failures to demo the retry ladder. */
@Component
public class SandboxPayoutGateway implements PayoutGateway {

    private final boolean fail;
    private final boolean simulate;

    @Autowired
    public SandboxPayoutGateway(PaymentProperties props,
                                @Value("${payments.simulate-settlement:true}") boolean simulate) {
        this(props.sandboxPayoutFail(), simulate);
    }

    SandboxPayoutGateway(boolean fail) {
        this(fail, true);
    }

    SandboxPayoutGateway(boolean fail, boolean simulate) {
        this.fail = fail;
        this.simulate = simulate;
    }

    @Override
    public Transfer transfer(Request request) {
        // PAYMENTS_SIMULATE_SETTLEMENT=false and no real gateway: fail_payout retries, then escalates to Admin.
        if (!simulate) throw new PayoutFailedException("Chưa cấu hình cổng chi trả");
        if (fail) throw new PayoutFailedException("sandbox transfer configured to fail");
        return new Transfer("SBPO-" + request.payoutId());
    }
}
