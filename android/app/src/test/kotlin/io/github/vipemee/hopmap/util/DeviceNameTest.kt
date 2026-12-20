package io.github.vipemee.hopmap.util

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNameTest {
    @Test fun makerAndModel() = assertEquals("Samsung SM-G973F", DeviceName.default("samsung", "SM-G973F"))
    @Test fun makerNotRepeated() = assertEquals("Fairphone FP6", DeviceName.default("Fairphone", "Fairphone FP6"))
    @Test fun emptyBuildFallsBack() = assertEquals("Android phone", DeviceName.default("", " "))
    @Test fun modelOnly() = assertEquals("Pixel 8", DeviceName.default(null, "Pixel 8"))
    @Test fun customWinsAndIsCleaned() = assertEquals("My phone", DeviceName.effective("  My \n  phone\u0007 ", "samsung", "SM-G973F"))
    @Test fun blankCustomUsesDefault() = assertEquals("Samsung SM-G973F", DeviceName.effective("   ", "samsung", "SM-G973F"))
    @Test fun cutAtLimit() = assertEquals(DeviceName.MAX_LEN, DeviceName.clean("x".repeat(100)).length)
}
