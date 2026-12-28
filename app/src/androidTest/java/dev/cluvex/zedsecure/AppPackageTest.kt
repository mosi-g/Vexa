package dev.cluvex.zedsecure

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Package/manifest contract tests. These verify the declarations the key
 * flows depend on (launcher entry, VPN service) without starting the VPN,
 * asking for consent, or touching the network.
 */
@RunWith(AndroidJUnit4::class)
@SmallTest
class AppPackageTest {

    private val targetContext
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun appLabelIsVexa() {
        assertEquals("Vexa", targetContext.getString(R.string.app_name))
    }

    @Test
    fun mainActivityIsTheLauncherEntry() {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(targetContext.packageName)
        val entries = targetContext.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_ALL)
        assertTrue(
            "no launcher entry for ${targetContext.packageName}",
            entries.any { it.activityInfo.name == MainActivity::class.java.name },
        )
    }

    @Test
    fun vpnServiceIsDeclaredWithBindPermission() {
        val component = ComponentName(
            targetContext.packageName,
            "dev.cluvex.zedsecure.core.ZedVpnService",
        )
        val info = targetContext.packageManager.getServiceInfo(component, 0)
        assertNotNull(info)
        assertEquals("android.permission.BIND_VPN_SERVICE", info.permission)
        assertTrue("VPN service must not be exported", !info.exported)
    }
}
