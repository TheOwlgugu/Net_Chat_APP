package com.example.netchat;

import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/**
 * ===== 仪器化测试占位类（Android Studio 自动生成，未改动） =====
 *
 * <p>运行位置：真机或模拟器上（会装一个测试 APK），因此可以访问 Android API。
 *
 * <p>它现在只做一件事：拿到被测应用的 Context 并断言包名正确，
 * 本质是"环境自检"——如果这条测试都跑不过，说明设备连接或 Gradle 配置有问题，
 * 后面写更复杂的测试也没意义。
 *
 * <p>注意 {@code getTargetContext()} 返回的是<b>被测应用</b>的 Context（包名 com.example.netchat），
 * 而不是测试 APK 自己的 Context（那要用 {@code getContext()}）。
 */
@RunWith(AndroidJUnit4.class)
public class ExampleInstrumentedTest {

    /**
     * 断言被测应用的包名与 build.gradle 里配置的 namespace 一致。
     * <p>这类测试在改包名/搬家目录时能第一时间发现遗漏，
     * 因为 AndroidManifest 与 applicationId 不一致会导致运行时找不到类。
     */
    @Test
    public void useAppContext() {
        // 被测应用的 Context。
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.example.netchat", appContext.getPackageName());
    }
}
