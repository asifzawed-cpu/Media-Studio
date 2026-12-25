package com.aetheria.tv;

import android.app.Activity;

/** Individual-use build: every feature is open, no trial, no purchase screen. Same API as the Play build. */
public class ProAccess {
    interface Listener { void onChanged(); }

    ProAccess(Activity activity, Listener listener) { }

    boolean isUnlocked() { return true; }
    String statusJson() {
        return "{\"unlocked\":true,\"daysLeft\":0,\"expired\":false,\"price\":\"\",\"requestCode\":\"\",\"ownerApproval\":false,\"playBuild\":false}";
    }
    boolean useUnlockCode(String code) { return false; }
    void buy() { }
    void restore(boolean notifyIfNone) { }
}
