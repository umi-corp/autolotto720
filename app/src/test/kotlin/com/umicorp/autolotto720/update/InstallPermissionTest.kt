package com.umicorp.autolotto720.update

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class InstallPermissionTest {

    @Test fun manifestDoesNotRequestInstallPackages() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES"))
    }
}
