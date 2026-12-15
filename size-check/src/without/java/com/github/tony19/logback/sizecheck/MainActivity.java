package com.github.tony19.logback.sizecheck;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/**
 * The app without a logging library. It does the same work as the other
 * flavors' Activity, with android.util.Log, so that the difference between
 * the APKs is the library.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.i("MainActivity", "created");
    }
}
