package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.ui.CameraPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/** U9: the camera decision. */
class CameraPolicyTest {
    @Test fun `trace opening fits the trace once`() = assertEquals(Action.FIT_TRACE, CameraPolicy.decide(true, true, false))
    @Test fun `trace mode and a new point does not move the camera, panned or not`() {
        assertEquals(Action.NONE, CameraPolicy.decide(true, false, false))
        assertEquals(Action.NONE, CameraPolicy.decide(true, false, true))
    }
    @Test fun `live mode follows a new point when the owner has not moved the map`() = assertEquals(Action.FOLLOW, CameraPolicy.decide(false, false, false))
    @Test fun `live mode does not follow once the owner moved the map`() = assertEquals(Action.NONE, CameraPolicy.decide(false, false, true))
    @Test fun `a pending fit never applies in live mode`() = assertEquals(Action.FOLLOW, CameraPolicy.decide(false, true, false))
}
