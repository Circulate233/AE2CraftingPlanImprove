package com.ae2cpi.force;

public interface ForceCraftConfirmMenu {
    default void ae2cpi$startJob(boolean forceStart) {
        ae2cpi$startJob(forceStart, false);
    }

    void ae2cpi$startJob(boolean forceStart, boolean skipMerge);

    boolean ae2cpi$canMerge();
}
