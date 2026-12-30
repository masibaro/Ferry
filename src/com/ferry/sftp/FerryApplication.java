package com.ferry.sftp;

import android.app.Application;

/** Initializes lightweight safety hooks for every entry point, including background services. */
public final class FerryApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        App.initialize(this);
    }
}
