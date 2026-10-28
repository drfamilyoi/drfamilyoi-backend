package com.dfoi.drfamilyoi.payment;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** D16: the simulated transfer. Env {@code PAYOUTS_SANDBOX_FAIL=true} forces failures to demo the retry ladder. */
@Component
public class SandboxPayoutGateway implements PayoutGateway {

    private final boolean fail;

    @Autowired
    public SandboxPayoutGateway(PaymentProperties props) {
        this(props.sandboxPayoutFail());
    }

    SandboxPayoutGateway(boolean fail) {
        this.fail = fail;
    }

    @Override
    public Transfer transfer(Request request) {
        if (fail) throw new PayoutFailedException("sandbox transfer configured to fail");
        return new Transfer("SBPO-" + request.payoutId());
    }
}
