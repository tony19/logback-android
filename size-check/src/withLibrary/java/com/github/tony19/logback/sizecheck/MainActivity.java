package com.github.tony19.logback.sizecheck;

import android.app.Activity;
import android.os.Bundle;

import org.slf4j.LoggerFactory;

/**
 * The app with logback-android. The first SLF4J call initializes logback,
 * which reads assets/logback.xml.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LoggerFactory.getLogger(MainActivity.class).info("created");
    }
}
