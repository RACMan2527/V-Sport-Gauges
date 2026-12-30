package com.aatorque.stats;

import android.os.IBinder;

/** Read-only snapshot access. The local binder identifies the acquisition epoch. */
public interface TelemetrySource {
    IBinder asBinder();
    boolean isConnectedToECU();
    double[] getPIDValuesAsDouble(String[] ids);
    long[] getPIDUpdateTime(String[] ids);
    String[] getPIDInformation(String[] ids);
    String[] listAllPIDs();
    String[] listActivePIDs();
    int getProtocolNumber();
    int getDataErrorCount();
    double getPIDReadSpeed();
}
