package com.hebi.quickcut.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorToolLayoutTest {
    @Test fun phoneKeepsEveryToolInTwoRowsAtDefaultTextSize() {
        // Widths are measured inside the editor's horizontal padding.
        assertEquals(4, EditorToolLayout.columns(304.dp, 1f))
        assertEquals(4, EditorToolLayout.columns(395.dp, 1f))
    }

    @Test fun largerLabelsWrapOntoMoreRowsInsteadOfClippingOrScrollingSideways() {
        assertEquals(2, EditorToolLayout.columns(304.dp, 2f))
        assertEquals(1, EditorToolLayout.columns(220.dp, 2f))
        assertEquals(4, EditorToolLayout.columns(650.dp, 2f))
    }

    @Test fun singleRowNeedsRoomForAllEightTouchTargetsAndLabels() {
        assertEquals(8, EditorToolLayout.columns(680.dp, 1f))
        assertEquals(4, EditorToolLayout.columns(530.dp, 1f))
        assertEquals(4, EditorToolLayout.columns(680.dp, 1.5f))
    }
}
