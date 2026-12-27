package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.i18n.StringsXml
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopAppLinksTest {
    private val strings = StringsXml("values").strings

    /** Only pre-releases exist: the whole releases page, never /releases/latest, a version or a file name. */
    @Test fun addressesAreTheReleasesPageAndTheProject() {
        assertEquals("https://github.com/vipemee/hopmap-viewer/releases", DesktopAppLinks.url(strings.getValue("desktop_releases_address")))
        assertEquals("https://github.com/vipemee/hopmap-viewer", DesktopAppLinks.url(strings.getValue("desktop_project_address")))
    }
}
