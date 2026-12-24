package com.example.netchat;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * ===== 本地单元测试占位类（Android Studio 自动生成，未改动） =====
 *
 * <p>运行位置：开发机的 JVM 上（不启动模拟器），所以不能用任何 Android API，
 * 只能测纯 Java 逻辑。
 *
 * <p>本项目目前<b>没有真正的单元测试</b>：网络与状态机逻辑都依赖 WebSocket 与
 * Android 运行时，要测就得先做"接口抽象 + 依赖注入"，属于重构范畴。
 * 如果要补测试，性价比最高的三个目标见项目说明文档第 14 章：
 * <ol>
 *   <li>{@code ImageUtils} 的压缩算法（给定尺寸/大小，输出是否满足约束）；</li>
 *   <li>{@code Protocol} 的报文构造/解析往返；</li>
 *   <li>{@code NetUtils} 的 IP 计算（子网广播地址、网段判断）。</li>
 * </ol>
 */
public class ExampleUnitTest {

    /**
     * 模板自带的示例断言：验证 JUnit 本身跑得通。
     * <p>保留它是为了确认测试框架可用；它不验证任何业务逻辑。
     */
    @Test
    public void addition_isCorrect() {
        assertEquals(4, 2 + 2);
    }
}
