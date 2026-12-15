package com.havi.musiclink.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.havi.musiclink.R
import com.havi.musiclink.ui.components.AppleText
import com.havi.musiclink.ui.components.GroupedRow
import com.havi.musiclink.ui.components.GroupedSection
import com.havi.musiclink.ui.components.IOSSheet
import com.havi.musiclink.ui.components.SectionHeader
import com.havi.musiclink.ui.components.groupedHorizontalMargin
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** The licence texts shown, in order: (header, asset). The full ONNX Runtime third-party notices
 *  ship as assets/licenses/onnxruntime-ThirdPartyNotices.txt (too long to show here). */
private val LicenseAssets = listOf(
    R.string.acknowledgements_license_header to "licenses/Inter-OFL.txt",
    R.string.acknowledgements_mit_header to "licenses/onnxruntime-MIT.txt",
    R.string.acknowledgements_apache_header to "licenses/Apache-2.0.txt",
)

/** Settings ▸ Acknowledgements: third-party notices, presented as a card-style sheet. */
@Composable
fun AcknowledgementsSheet(visible: Boolean, onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    val licenseTexts by produceState(initialValue = emptyList<Pair<Int, String>>(), context) {
        value = withContext(Dispatchers.IO) {
            LicenseAssets.mapNotNull { (header, asset) ->
                try {
                    header to context.assets.open(asset).bufferedReader().use { it.readText() }
                } catch (e: IOException) {
                    null
                }
            }
        }
    }
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    IOSSheet(
        visible = visible,
        title = stringResource(R.string.acknowledgements_title),
        doneLabel = stringResource(R.string.common_done),
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = navigationBarBottom + 24.dp),
        ) {
            GroupedSection(header = stringResource(R.string.acknowledgements_fonts_header)) {
                GroupedRow(
                    title = stringResource(R.string.acknowledgements_inter),
                    subtitle = stringResource(R.string.acknowledgements_inter_detail),
                )
            }
            GroupedSection(header = stringResource(R.string.acknowledgements_live_covers_header)) {
                GroupedRow(
                    title = stringResource(R.string.acknowledgements_onnxruntime),
                    subtitle = stringResource(R.string.acknowledgements_onnxruntime_detail),
                )
                GroupedRow(
                    title = stringResource(R.string.acknowledgements_depth_anything),
                    subtitle = stringResource(R.string.acknowledgements_depth_anything_detail),
                )
            }
            for ((header, text) in licenseTexts) {
                Column(Modifier.padding(horizontal = groupedHorizontalMargin()).padding(top = 17.dp)) {
                    SectionHeader(text = stringResource(header))
                    AppleText(
                        text = text.trim(),
                        style = AppleTheme.typography.monoCaption,
                        color = AppleTheme.colors.secondaryLabel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AppleShapes.groupedSection)
                            .background(AppleTheme.colors.secondarySystemGroupedBackground)
                            .padding(16.dp),
                    )
                }
            }
        }
    }
}
