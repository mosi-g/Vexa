@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.cluvex.zedsecure.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cluvex.zedsecure.domain.model.AppLanguage
import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.domain.model.RoutingPresets
import dev.cluvex.zedsecure.domain.model.RulesetItem
import dev.cluvex.zedsecure.domain.model.ThemeMode
import dev.cluvex.zedsecure.platform.isoCountries
import dev.cluvex.zedsecure.platform.systemRegion
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import dev.cluvex.zedsecure.ui.glass.Glass
import dev.cluvex.zedsecure.ui.glass.GlassSegmented
import dev.cluvex.zedsecure.ui.glass.GlassShapes
import dev.cluvex.zedsecure.ui.glass.GlassSwitch
import dev.cluvex.zedsecure.ui.glass.GlassType
import dev.cluvex.zedsecure.ui.glass.GlassVMark
import dev.cluvex.zedsecure.ui.glass.drawGlassWallpaper
import dev.cluvex.zedsecure.ui.glass.glassFacets
import dev.cluvex.zedsecure.ui.glass.glassModule
import dev.cluvex.zedsecure.ui.glass.glassRim
import dev.cluvex.zedsecure.domain.model.GlassTint
import dev.cluvex.zedsecure.ui.glass.GlassFlag
import dev.cluvex.zedsecure.ui.glass.IosColors
import dev.cluvex.zedsecure.ui.glass.tintName
import dev.cluvex.zedsecure.ui.platform.appVerticalScroll
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

const val ONBOARDING_VERSION = 2

private const val LAST_STEP = 4

private enum class RegionSource { Sim, MobileNetwork, Network, Language }

private data class RegionGuess(val code: String, val source: RegionSource)

private fun localGuesses(platform: dev.cluvex.zedsecure.ui.platform.Platform): List<RegionGuess> = buildList {
    platform.simCountry?.let { add(RegionGuess(it, RegionSource.Sim)) }
    platform.mobileNetworkCountry?.let { add(RegionGuess(it, RegionSource.MobileNetwork)) }
    systemRegion().uppercase()
        .takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
        ?.let { add(RegionGuess(it, RegionSource.Language)) }
}

@Composable
private fun rememberRegionGuesses(enabled: Boolean): List<RegionGuess> {
    val platform = dev.cluvex.zedsecure.ui.platform.LocalPlatform.current
    return remember(platform, enabled) { if (enabled) localGuesses(platform) else emptyList() }
}

/**
 * First-run setup in the Vexa Liquid Glass look: dark aurora wallpaper,
 * translucent glass cards with the shiny teal-to-violet rim and facet seams
 * of the app icon. Setup only — there is no guided tour.
 */
@Composable
fun OnboardingFlow(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLanguage: (AppLanguage) -> Unit,
    onFinish: () -> Unit,
    replay: Boolean = false,
) {
    val c = Glass.colors
    var step by rememberSaveable { mutableIntStateOf(0) }
    var region by rememberSaveable { mutableStateOf(settings.regionCode) }
    var picked by rememberSaveable { mutableStateOf(settings.regionCode.isNotBlank()) }
    // Auto-geolocation off: no SIM/network/language region guess.
    val guesses = rememberRegionGuesses(settings.autoGeolocation)
    val best = guesses.minByOrNull { it.source.ordinal }
    androidx.compose.runtime.LaunchedEffect(best) {
        if (!picked && best != null) region = best.code
    }
    var directLocal by rememberSaveable { mutableStateOf(true) }
    var blockAds by rememberSaveable { mutableStateOf(true) }
    var blockQuic by rememberSaveable { mutableStateOf(true) }
    var directTorrent by rememberSaveable { mutableStateOf(true) }
    var proxyAll by rememberSaveable { mutableStateOf(false) }
    var applyRules by rememberSaveable { mutableStateOf(!replay) }

    val options = RoutingPresets.RegionOptions(directLocal, blockAds, blockQuic, directTorrent, proxyAll)
    val preview = remember(region, options) { RoutingPresets.forRegion(region, options) }

    fun commit() {
        onUpdate {
            val next = it.copy(
                regionCode = region,
                geoFilesSource = if (it.regionCode.equals(region, ignoreCase = true)) it.geoFilesSource
                else dev.cluvex.zedsecure.domain.model.GeoFilesSource.forCountry(region),
                geoSourceMatched = true,
            )
            if (!applyRules) next
            else next.copy(
                rulesets = RoutingPresets.apply(it.rulesets, RoutingPresets.forRegion(region, options)),
                routingSeeded = true,
                routingMigrated = true,
            )
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawGlassWallpaper(c.wallpaper, c.dark) },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 12.dp, bottom = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                StepTrail(step, LAST_STEP + 1, Modifier.weight(1f))
                if (step < LAST_STEP) {
                    Text(
                        stringResource(Res.string.onb_skip),
                        style = GlassType.subhead().copy(fontWeight = FontWeight.SemiBold),
                        color = c.label2,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(role = Role.Button, onClick = onFinish)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally { w -> if (forward) w / 5 else -w / 5 } + fadeIn()) togetherWith
                        (slideOutHorizontally { w -> if (forward) -w / 5 else w / 5 } + fadeOut())
                },
                label = "onboarding-step",
                modifier = Modifier.weight(1f),
            ) { current ->
                when (current) {
                    0 -> WelcomeStep(settings, onLanguage)
                    1 -> RegionStep(
                        region = region,
                        detectedBy = if (picked) null else guesses.filter { it.code == region }.minByOrNull { it.source.ordinal }?.source,
                        guesses = guesses,
                    ) {
                        region = it
                        picked = true
                    }
                    2 -> RulesStep(
                        region = region,
                        preview = preview,
                        replay = replay,
                        applyRules = applyRules,
                        onApplyRules = { applyRules = it },
                        directLocal = directLocal,
                        onDirectLocal = { directLocal = it },
                        blockAds = blockAds,
                        onBlockAds = { blockAds = it },
                        blockQuic = blockQuic,
                        onBlockQuic = { blockQuic = it },
                        directTorrent = directTorrent,
                        onDirectTorrent = { directTorrent = it },
                        proxyAll = proxyAll,
                        onProxyAll = { proxyAll = it },
                    )
                    3 -> LookStep(settings, onUpdate)
                    else -> ReadyStep(region, applyRules, preview.size)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (step > 0) {
                    FlowButton(stringResource(Res.string.onb_back), primary = false) { step-- }
                }
                Spacer(Modifier.weight(1f))
                if (step == LAST_STEP) {
                    FlowButton(stringResource(Res.string.onb_finish), primary = true) {
                        commit()
                        onFinish()
                    }
                } else {
                    FlowButton(stringResource(Res.string.onb_next), primary = true, enabled = step != 1 || region.isNotBlank()) { step++ }
                }
            }
        }
    }
}

@Composable
private fun StepTrail(current: Int, total: Int, modifier: Modifier) {
    val c = Glass.colors
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(total) { i ->
            val width by animateDpAsState(if (i == current) 34.dp else 10.dp, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow), label = "trail-width")
            Box(
                Modifier
                    .height(10.dp)
                    .width(width)
                    .clip(RoundedCornerShape(5.dp))
                    .then(
                        if (i <= current) {
                            Modifier.background(Brush.horizontalGradient(listOf(c.neonTeal, c.neonViolet)))
                        } else {
                            Modifier.background(c.fill).border(1.dp, c.separator, RoundedCornerShape(5.dp))
                        },
                    ),
            )
        }
    }
}

@Composable
private fun FlowButton(label: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Glass.colors
    val shape = RoundedCornerShape(percent = 50)
    Box(
        Modifier
            .height(54.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .then(
                if (primary) {
                    Modifier
                        .clip(shape)
                        .background(Brush.linearGradient(listOf(c.neonTeal, c.neonViolet)))
                        .glassFacets(shape, c, intensity = 0.8f)
                        .glassRim(shape, c, 1.2.dp)
                } else {
                    Modifier.glassModule(c, shape)
                },
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = GlassType.headline(),
            color = if (primary) Color.White else c.label,
            maxLines = 1,
        )
    }
}

@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(10.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Glass.colors
    Column(
        modifier.glassModule(c).padding(contentPadding),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

@Composable
private fun Eyebrow(text: String) {
    Text(
        text.uppercase(),
        style = GlassType.footnote().copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
        color = Glass.colors.neonTeal.copy(alpha = 0.92f),
    )
}

@Composable
private fun StepTitle(title: String, body: String) {
    val c = Glass.colors
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = GlassType.largeTitle(), color = c.label)
        Text(body, style = GlassType.subhead(), color = c.label2)
    }
}

@Composable
private fun WelcomeStep(settings: AppSettings, onLanguage: (AppLanguage) -> Unit) {
    val c = Glass.colors
    Column(
        Modifier.fillMaxSize().appVerticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        GlassCard(contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF050A1E))
                    .glassFacets(RoundedCornerShape(22.dp), c)
                    .glassRim(RoundedCornerShape(22.dp), c, 1.2.dp),
                contentAlignment = Alignment.Center,
            ) {
                GlassVMark(Modifier.size(46.dp))
            }
            Text(
                stringResource(Res.string.app_name),
                style = GlassType.largeTitle().copy(fontSize = 40.sp, lineHeight = 46.sp),
                color = c.label,
            )
            Text(stringResource(Res.string.onb_welcome_body), style = GlassType.subhead(), color = c.label2)
        }
        Eyebrow(stringResource(Res.string.onb_lang_title))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
            listOf(
                AppLanguage.System to stringResource(Res.string.settings_language_system),
                AppLanguage.Persian to "فارسی",
                AppLanguage.English to "English",
                AppLanguage.Chinese to "中文",
                AppLanguage.Russian to "Русский",
                AppLanguage.Spanish to "Español",
            ).forEach { (lang, label) ->
                ChoiceTile(label, settings.language == lang, Modifier.weight(1f)) {
                    if (settings.language != lang) onLanguage(lang)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ChoiceTile(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Glass.colors
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .heightIn(min = 58.dp)
            .then(
                if (selected) {
                    Modifier
                        .clip(shape)
                        .background(Brush.linearGradient(listOf(c.neonTeal.copy(alpha = 0.85f), c.neonViolet.copy(alpha = 0.85f))))
                        .glassFacets(shape, c, intensity = 0.7f)
                        .glassRim(shape, c, 1.2.dp)
                } else {
                    Modifier.glassModule(c, shape)
                },
            )
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            label,
            style = GlassType.headline(),
            color = if (selected) Color.White else c.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun regionSourceLabel(source: RegionSource): String = stringResource(
    when (source) {
        RegionSource.Sim -> Res.string.onb_region_from_sim
        RegionSource.MobileNetwork -> Res.string.onb_region_from_mobile
        RegionSource.Network -> Res.string.onb_region_from_network
        RegionSource.Language -> Res.string.onb_region_from_language
    },
)

@Composable
private fun RegionStep(region: String, detectedBy: RegionSource?, guesses: List<RegionGuess>, onPick: (String) -> Unit) {
    val c = Glass.colors
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember { isoCountries() }
    val named = remember(all) { all.map { it to dev.cluvex.zedsecure.ui.servers.countryName(it) }.sortedBy { it.second.lowercase() } }
    val needle = query.trim().lowercase()
    val shown = if (needle.isEmpty()) named else named.filter { (code, name) -> name.lowercase().contains(needle) || code.lowercase() == needle }
    Column(Modifier.fillMaxSize()) {
        StepTitle(stringResource(Res.string.onb_region_title), stringResource(Res.string.onb_region_body))
        Spacer(Modifier.height(12.dp))
        if (region.isBlank()) {
            Text(
                stringResource(Res.string.onb_region_needed),
                style = GlassType.subhead(),
                color = c.neonTeal,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(10.dp))
        } else {
            GlassCard(
                modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth(),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlassFlag(region, size = 46.dp, corner = 46.dp / 2, container = c.fill2, content = c.label2)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            detectedBy?.let { stringResource(Res.string.onb_region_detected, regionSourceLabel(it)) }
                                ?: stringResource(Res.string.onb_region_picked),
                            style = GlassType.caption(),
                            color = c.label2,
                        )
                        Text(
                            dev.cluvex.zedsecure.ui.servers.countryName(region),
                            style = GlassType.title2(),
                            color = c.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (detectedBy != null) {
                            Text(stringResource(Res.string.onb_region_change_hint), style = GlassType.footnote(), color = c.label2)
                        }
                    }
                    Box(
                        Modifier
                            .clip(GlassShapes.badge)
                            .background(Brush.linearGradient(listOf(c.neonTeal, c.neonViolet)))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(region, style = GlassType.caption().copy(fontWeight = FontWeight.Bold), color = Color.White)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        val others = guesses.distinctBy { it.code }.filter { it.code != region }
        if (others.isNotEmpty()) {
            FlowRow(
                Modifier.padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                others.forEach { guess ->
                    Row(
                        Modifier
                            .glassModule(c, RoundedCornerShape(18.dp))
                            .clickable(role = Role.Button) { onPick(guess.code) }
                            .padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassFlag(guess.code, size = 26.dp, corner = 26.dp / 2, container = c.fill2, content = c.label2)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(dev.cluvex.zedsecure.ui.servers.countryName(guess.code), style = GlassType.subhead().copy(fontWeight = FontWeight.SemiBold), color = c.label, maxLines = 1)
                            Text(regionSourceLabel(guess.source), style = GlassType.caption(), color = c.label2, maxLines = 1)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        GlassSearchField(query, { query = it }, stringResource(Res.string.onb_region_search), Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(8.dp))
        val list = rememberLazyListState()
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(shown, key = { it.first }) { (code, name) ->
                val active = code == region
                val shape = RoundedCornerShape(18.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (active) {
                                Modifier
                                    .clip(shape)
                                    .background(Brush.linearGradient(listOf(c.neonTeal.copy(alpha = 0.30f), c.neonViolet.copy(alpha = 0.30f))))
                                    .glassFacets(shape, c, intensity = 0.6f)
                                    .glassRim(shape, c, 1.2.dp)
                            } else {
                                Modifier.glassModule(c, shape)
                            },
                        )
                        .semantics { selected = active }
                        .clickable(role = Role.RadioButton) { onPick(code) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassFlag(code, size = 34.dp, corner = 34.dp / 2, container = c.fill2, content = c.label2)
                    Spacer(Modifier.width(12.dp))
                    Text(name, style = GlassType.subhead(), color = c.label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(code, style = GlassType.footnote(), color = if (active) c.neonTeal else c.label2)
                }
            }
        }
    }
}

@Composable
private fun GlassSearchField(value: String, onValue: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val c = Glass.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .glassModule(c, RoundedCornerShape(percent = 50))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(Res.drawable.ic_search), contentDescription = null, tint = c.neonTeal, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = GlassType.subhead(), color = c.label3, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValue,
                singleLine = true,
                textStyle = GlassType.subhead().copy(color = c.label),
                cursorBrush = SolidColor(c.neonTeal),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                painterResource(Res.drawable.ic_close),
                contentDescription = stringResource(Res.string.action_clear),
                tint = c.label2,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onValue("") },
            )
        }
    }
}

@Composable
private fun RulesStep(
    region: String,
    preview: List<RulesetItem>,
    replay: Boolean,
    applyRules: Boolean,
    onApplyRules: (Boolean) -> Unit,
    directLocal: Boolean,
    onDirectLocal: (Boolean) -> Unit,
    blockAds: Boolean,
    onBlockAds: (Boolean) -> Unit,
    blockQuic: Boolean,
    onBlockQuic: (Boolean) -> Unit,
    directTorrent: Boolean,
    onDirectTorrent: (Boolean) -> Unit,
    proxyAll: Boolean,
    onProxyAll: (Boolean) -> Unit,
) {
    val c = Glass.colors
    val country = if (region.isBlank()) "" else dev.cluvex.zedsecure.ui.servers.countryName(region)
    Column(
        Modifier.fillMaxSize().appVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StepTitle(stringResource(Res.string.onb_rules_title), stringResource(Res.string.onb_rules_body))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (replay) {
                RuleSwitch(stringResource(Res.string.onb_rules_apply), stringResource(Res.string.onb_rules_apply_sum), applyRules, true, onApplyRules)
            }
            val live = applyRules
            RuleSwitch(
                stringResource(Res.string.onb_rules_proxy_all),
                stringResource(Res.string.onb_rules_proxy_all_sum),
                proxyAll,
                live,
                onProxyAll,
            )
            if (region.isNotBlank()) {
                RuleSwitch(
                    stringResource(Res.string.onb_rules_local, country),
                    stringResource(Res.string.onb_rules_local_sum),
                    directLocal && !proxyAll,
                    live && !proxyAll,
                    onDirectLocal,
                    flag = region,
                )
            }
            RuleSwitch(stringResource(Res.string.onb_rules_ads), stringResource(Res.string.onb_rules_ads_sum), blockAds, live, onBlockAds)
            RuleSwitch(stringResource(Res.string.onb_rules_quic), stringResource(Res.string.onb_rules_quic_sum), blockQuic, live, onBlockQuic)
            RuleSwitch(stringResource(Res.string.onb_rules_torrent), stringResource(Res.string.onb_rules_torrent_sum), directTorrent && !proxyAll, live && !proxyAll, onDirectTorrent)
            if (live) {
                GlassCard(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.onb_rules_preview, preview.size), style = GlassType.caption(), color = c.label2)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        preview.forEach { rule ->
                            val fg = when (rule.outboundTag) {
                                RulesetItem.OUTBOUND_BLOCK -> c.red
                                RulesetItem.OUTBOUND_DIRECT -> c.neonGreen
                                else -> c.neonTeal
                            }
                            Box(
                                Modifier
                                    .clip(GlassShapes.badge)
                                    .background(fg.copy(alpha = 0.16f))
                                    .border(1.dp, fg.copy(alpha = 0.45f), GlassShapes.badge)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(rule.remarks, style = GlassType.caption().copy(fontWeight = FontWeight.SemiBold), color = fg)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RuleSwitch(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    flag: String? = null,
) {
    val c = Glass.colors
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .glassModule(c, RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (flag != null) {
            GlassFlag(flag, size = 36.dp, corner = 36.dp / 2, container = c.fill2, content = c.label2)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = GlassType.headline(), color = c.label)
            Text(summary, style = GlassType.footnote(), color = c.label2)
        }
        Spacer(Modifier.width(8.dp))
        GlassSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun LookStep(settings: AppSettings, onUpdate: ((AppSettings) -> AppSettings) -> Unit) {
    val modes = listOf(ThemeMode.System, ThemeMode.Light, ThemeMode.Dark)
    Column(
        Modifier.fillMaxSize().appVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StepTitle(stringResource(Res.string.onb_look_title), stringResource(Res.string.onb_look_body))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Eyebrow(stringResource(Res.string.onb_theme_title))
            GlassSegmented(
                options = listOf(
                    stringResource(Res.string.settings_theme_system),
                    stringResource(Res.string.settings_theme_light),
                    stringResource(Res.string.settings_theme_dark),
                ),
                selected = modes.indexOf(settings.themeMode).coerceAtLeast(0),
                onSelect = { index -> onUpdate { it.copy(themeMode = modes[index]) } },
            )
        }
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Eyebrow(stringResource(Res.string.glass_accent))
            GlassCard(contentPadding = PaddingValues(14.dp)) {
                FlowRow(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val c = Glass.colors
                    GlassTint.entries.forEach { tint ->
                        val color = IosColors.tint(tint, c.dark)
                        val selected = settings.glass.tint == tint
                        val name = stringResource(tintName(tint))
                        Box(
                            Modifier
                                .size(48.dp)
                                .semantics { contentDescription = name }
                                .clickable(role = Role.RadioButton) {
                                    onUpdate { it.copy(glass = it.glass.copy(tint = tint)) }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .size(30.dp)
                                    .then(if (selected) Modifier.border(2.5.dp, color, CircleShape) else Modifier)
                                    .padding(4.dp)
                                    .clip(CircleShape)
                                    .background(color),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ReadyStep(region: String, applyRules: Boolean, rules: Int) {
    val c = Glass.colors
    Column(
        Modifier.fillMaxSize().appVerticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GlassCard(contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(c.neonTeal, c.neonViolet)))
                    .glassFacets(CircleShape, c, intensity = 0.8f)
                    .glassRim(CircleShape, c, 1.2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(Res.drawable.ic_check), contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Text(stringResource(Res.string.onb_ready_title), style = GlassType.largeTitle(), color = c.label)
            Text(stringResource(Res.string.onb_ready_body), style = GlassType.subhead(), color = c.label2)
        }
        if (region.isNotBlank()) {
            GlassCard(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlassFlag(region, size = 40.dp, corner = 40.dp / 2, container = c.fill2, content = c.label2)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(dev.cluvex.zedsecure.ui.servers.countryName(region), style = GlassType.headline(), color = c.label)
                        Text(
                            if (applyRules) stringResource(Res.string.onb_ready_rules, rules) else stringResource(Res.string.onb_ready_kept),
                            style = GlassType.subhead(),
                            color = c.label2,
                        )
                    }
                }
            }
        }
        Text(stringResource(Res.string.onb_ready_note), style = GlassType.subhead(), color = c.label2)
    }
}
