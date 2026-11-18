package com.acme.ledger.constants;

import java.time.LocalDate;

public final class LedgerConstants {
    private LedgerConstants() {
    }

    public static final String SYSTEM_KEY_PREFIX = "sys:";
    public static final LocalDate MIN_DATE = LocalDate.of(1900, 1, 1);
    public static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    public static final int MONEY_SCALE = 4;
    public static final int MAX_BODY_BYTES = 16_000;


    /*Mock data*/

    public static final String BANK_ACCOUNT = "1000-BANK";
    public static final String REVENUE_ACCOUNT = "4000-SALES";

}
