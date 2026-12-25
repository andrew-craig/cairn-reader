package com.cairnapp.cairnreader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.support.context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CairnReaderAppTests {
    @Test
    fun applicationIdMatchesTheStoreListing() {
        assertEquals("com.cairnapp.cairnreader", context.packageName)
    }
}
