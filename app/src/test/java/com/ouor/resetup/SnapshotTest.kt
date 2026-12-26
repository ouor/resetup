package com.ouor.resetup

import org.junit.Assert.*
import org.junit.Test

class SnapshotTest {
    @Test fun roundTrip() {
        val app = AppEntry("a.b", "앱 \"이름\"", 5_000_000_000, "1.0", 22, listOf(ApkFile("a.b__0.apk", 9)), listOf("p"), listOf("PROJECT_MEDIA"), listOf("a.b/.A"), emptyList(), true, Group.Offline)
        val s = Snapshot("LG V50", "15", 1, listOf(app), listOf("internet", "custom(a.b/.T)"), mapOf("night" to "yes"), mapOf("SMS" to "a.b"), listOf("k/.I"), "k/.I", listOf("wallpaper-home"), listOf(Sound("ringtone", "Orion", "Orion.ogg"), Sound("alarm", "", "")), listOf("com.x"))
        assertEquals(s.toJson(), Snapshot.parse(s.toJson()).toJson())
        assertEquals(Group.Offline, Snapshot.parse(s.toJson()).apps.single().group)
    }

    @Test fun readsOlderSaves() {
        val old = """{"format":1,"device":"d","android":"15","time":1,"apps":[]}"""
        assertTrue(Snapshot.parse(old).run { sounds.isEmpty() && disabled.isEmpty() })
    }

    @Test fun ops() = assertEquals(
        listOf("SYSTEM_ALERT_WINDOW", "MANAGE_EXTERNAL_STORAGE"),
        parseOps("Uid mode: COARSE_LOCATION: ignore\nCAMERA: allow\nSYSTEM_ALERT_WINDOW: allow; time=+1h\nUid mode: MANAGE_EXTERNAL_STORAGE: allow\nWRITE_SETTINGS: deny"),
    )

    @Test fun requested() = assertEquals(
        listOf("MANAGE_EXTERNAL_STORAGE", "GET_USAGE_STATS"),
        requestedOps(listOf("android.permission.READ_SMS", "android.permission.MANAGE_EXTERNAL_STORAGE", "android.permission.PACKAGE_USAGE_STATS")),
    )

    @Test fun tiles() {
        assertEquals("com.x.y", tilePackage("custom(com.x.y/.Tile)"))
        assertNull(tilePackage("internet"))
    }

    @Test fun quoting() = assertEquals("'a'\\''; rm -rf /'", q("a'; rm -rf /"))

    @Test fun reasons() {
        assertTrue("오래된" in explain(Output(1, "Failure [INSTALL_FAILED_DEPRECATED_SDK_VERSION: App package must target at least SDK version 24]")))
        assertEquals("INSTALL_FAILED_WEIRD", explain(Output(1, "Failure [INSTALL_FAILED_WEIRD]")))
        assertTrue("1" in explain(Output(1, "")))
    }
}
