package me.zhanghai.android.files.app

import android.content.SharedPreferences
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`

class AppUpgraderTest {
    private val preferences = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val key = "ly_files_version_code"

    private fun expectOnlyVersionWritten(previous: Int, current: Int) {
        `when`(preferences.getInt(key, 0)).thenReturn(previous)
        `when`(preferences.edit()).thenReturn(editor)
        recordAppVersion(preferences, current)
        verify(preferences).getInt(key, 0)
        verify(preferences).edit()
        verify(editor).putInt(key, current)
        verify(editor).apply()
        verifyNoMoreInteractions(preferences, editor)
    }

    @Test
    fun freshInstallOnlyRecordsTheIndependentVersion() {
        expectOnlyVersionWritten(0, 1)
    }

    @Test
    fun restoredPreferencesWithoutTheNewMarkerAreNotScannedOrConverted() {
        `when`(preferences.contains("key_version_code")).thenReturn(true)
        `when`(preferences.getInt("key_version_code", 0)).thenReturn(40)
        expectOnlyVersionWritten(0, 1)
    }

    @Test
    fun upgradingAnIndependentInstallPreservesOtherPreferences() {
        expectOnlyVersionWritten(1, 2)
    }

    @Test
    fun sameVersionOrNewerRestoredMarkerIsNeverRewritten() {
        `when`(preferences.getInt(key, 0)).thenReturn(1, 3)
        recordAppVersion(preferences, 1)
        recordAppVersion(preferences, 1)
        verify(preferences, org.mockito.Mockito.times(2)).getInt(key, 0)
        verifyNoMoreInteractions(preferences)
        verifyNoInteractions(editor)
    }
}
