package dev.omadesk.ui

import android.content.Context
import android.content.res.Configuration

/**
 * One desktop colour scheme: the Omarchy themes as shipped, plus "Dynamic", which takes
 * Android's Material You palette from the OS.
 *
 * Every colour is ARGB (including alpha) so the palette can be tinted as well as solid.
 */
data class Theme(
    val id: String,
    val name: String,
    val dark: Boolean,
    val bg: Long,
    val bar: Long,
    val surface: Long,
    val card: Long,
    val code: Long,
    val field: Long,
    val hover: Long,
    val active: Long,
    val stroke: Long,
    val tip: Long,
    val preview: Long,
    val accent: Long,
    val text: Long,
    val dim: Long,
    val danger: Long,
    val ok: Long,
)

/**
 * The Omarchy themes, converted from their `themes/<id>/colors.toml` (background, foreground,
 * accent, selection and the semantic colours), plus one that follows the Android OS.
 */
object Themes {
    const val DYNAMIC = "dynamic"
    const val DEFAULT = DYNAMIC
    /** Static palette used before a Context is available to resolve [DYNAMIC]. */
    const val FALLBACK = "tokyo-night"

    val all: List<Theme> = listOf(
        Theme(
            "anduril-bluechip", "Anduril Bluechip", dark = true,
            bg = 0xFF0A0B0CL, bar = 0xFF060707L, surface = 0xFF1A1C1EL, card = 0xFF1A1C1EL,
            code = 0xFF020202L, field = 0x5512254DL, hover = 0x14EFEEEAL, active = 0x28EFEEEAL,
            stroke = 0x26EFEEEAL, tip = 0xFF1A1C1EL, preview = 0xFF020202L, accent = 0xFF3D7BFFL,
            text = 0xFFEFEEEAL, dim = 0xFF77787AL, danger = 0xFFF05D6BL, ok = 0xFF8FA67AL,
        ),
        Theme(
            "catppuccin", "Catppuccin", dark = true,
            bg = 0xFF1E1E2EL, bar = 0xFF161622L, surface = 0xFF313244L, card = 0xFF313244L,
            code = 0xFF101019L, field = 0x5545475AL, hover = 0x14CDD6F4L, active = 0x28CDD6F4L,
            stroke = 0x26CDD6F4L, tip = 0xFF313244L, preview = 0xFF101019L, accent = 0xFF89B4FAL,
            text = 0xFFCDD6F4L, dim = 0xFF6C7086L, danger = 0xFFF38BA8L, ok = 0xFFA6E3A1L,
        ),
        Theme(
            "catppuccin-latte", "Catppuccin Latte", dark = false,
            bg = 0xFFEFF1F5L, bar = 0xFFE3E4E8L, surface = 0xFFE9ECF1L, card = 0xFFE9ECF1L,
            code = 0xFFE3E4E8L, field = 0x55CCD0DAL, hover = 0x144C4F69L, active = 0x284C4F69L,
            stroke = 0x264C4F69L, tip = 0xFFE9ECF1L, preview = 0xFFE3E4E8L, accent = 0xFF1E66F5L,
            text = 0xFF4C4F69L, dim = 0xFF9CA0B0L, danger = 0xFFD20F39L, ok = 0xFF40A02BL,
        ),
        Theme(
            "ethereal", "Ethereal", dark = true,
            bg = 0xFF060B1EL, bar = 0xFF040816L, surface = 0xFF131A3AL, card = 0xFF131A3AL,
            code = 0xFF030610L, field = 0x55252E56L, hover = 0x14FFCEADL, active = 0x28FFCEADL,
            stroke = 0x26FFCEADL, tip = 0xFF131A3AL, preview = 0xFF030610L, accent = 0xFF7D82D9L,
            text = 0xFFFFCEADL, dim = 0xFF6D7DB6L, danger = 0xFFFAAAA9L, ok = 0xFF92A593L,
        ),
        Theme(
            "everforest", "Everforest", dark = true,
            bg = 0xFF2D353BL, bar = 0xFF21272CL, surface = 0xFF343F44L, card = 0xFF343F44L,
            code = 0xFF181D20L, field = 0x553D484DL, hover = 0x14D3C6AAL, active = 0x28D3C6AAL,
            stroke = 0x26D3C6AAL, tip = 0xFF343F44L, preview = 0xFF181D20L, accent = 0xFF7FBBB3L,
            text = 0xFFD3C6AAL, dim = 0xFF4F585EL, danger = 0xFFE67E80L, ok = 0xFFA7C080L,
        ),
        Theme(
            "flexoki-light", "Flexoki Light", dark = false,
            bg = 0xFFFFFCF0L, bar = 0xFFF2EFE4L, surface = 0xFFF8F5E9L, card = 0xFFF8F5E9L,
            code = 0xFFF2EFE4L, field = 0x55CECDC3L, hover = 0x14100F0FL, active = 0x28100F0FL,
            stroke = 0x26100F0FL, tip = 0xFFF8F5E9L, preview = 0xFFF2EFE4L, accent = 0xFF205EA6L,
            text = 0xFF100F0FL, dim = 0xFF878580L, danger = 0xFFD14D41L, ok = 0xFF879A39L,
        ),
        Theme(
            "gruvbox", "Gruvbox", dark = true,
            bg = 0xFF282828L, bar = 0xFF1E1E1EL, surface = 0xFF3C3836L, card = 0xFF3C3836L,
            code = 0xFF161616L, field = 0x55504945L, hover = 0x14D4BE98L, active = 0x28D4BE98L,
            stroke = 0x26D4BE98L, tip = 0xFF3C3836L, preview = 0xFF161616L, accent = 0xFF7DAEA3L,
            text = 0xFFD4BE98L, dim = 0xFF7C6F64L, danger = 0xFFEA6962L, ok = 0xFFA9B665L,
        ),
        Theme(
            "hackerman", "Hackerman", dark = true,
            bg = 0xFF0B0C16L, bar = 0xFF080910L, surface = 0xFF151828L, card = 0xFF151828L,
            code = 0xFF06060CL, field = 0x551F253AL, hover = 0x14DDF7FFL, active = 0x28DDF7FFL,
            stroke = 0x26DDF7FFL, tip = 0xFF151828L, preview = 0xFF06060CL, accent = 0xFF82FB9CL,
            text = 0xFFDDF7FFL, dim = 0xFF6A6E95L, danger = 0xFF85FF9DL, ok = 0xFF4FE88FL,
        ),
        Theme(
            "jade-horse", "Jade Horse", dark = true,
            bg = 0xFF142620L, bar = 0xFF0F1E19L, surface = 0xFF203B31L, card = 0xFF203B31L,
            code = 0xFF0A1713L, field = 0x552B5147L, hover = 0x14F0FAF4L, active = 0x28F0FAF4L,
            stroke = 0x26F0FAF4L, tip = 0xFF203B31L, preview = 0xFF0A1713L, accent = 0xFF8BCBB1L,
            text = 0xFFF0FAF4L, dim = 0xFF91AD9FL, danger = 0xFFE6A6AAL, ok = 0xFF8BCBB1L,
        ),
        Theme(
            "kanagawa", "Kanagawa", dark = true,
            bg = 0xFF1F1F28L, bar = 0xFF17171EL, surface = 0xFF223249L, card = 0xFF223249L,
            code = 0xFF111116L, field = 0x55363646L, hover = 0x14DCD7BAL, active = 0x28DCD7BAL,
            stroke = 0x26DCD7BAL, tip = 0xFF223249L, preview = 0xFF111116L, accent = 0xFFDCD7BAL,
            text = 0xFFDCD7BAL, dim = 0xFF727169L, danger = 0xFFE82424L, ok = 0xFF76946AL,
        ),
        Theme(
            "last-horizon", "Last Horizon", dark = true,
            bg = 0xFF0C0B0CL, bar = 0xFF090809L, surface = 0xFF0C0B0CL, card = 0xFF0C0B0CL,
            code = 0xFF060606L, field = 0x55584E51L, hover = 0x14E2DDDCL, active = 0x28E2DDDCL,
            stroke = 0x26E2DDDCL, tip = 0xFF0C0B0CL, preview = 0xFF060606L, accent = 0xFFB59790L,
            text = 0xFFE2DDDCL, dim = 0xFF584E51L, danger = 0xFFC38B7BL, ok = 0xFF87A9B0L,
        ),
        Theme(
            "lumon", "Lumon", dark = true,
            bg = 0xFF16242DL, bar = 0xFF101B21L, surface = 0xFF1B2D40L, card = 0xFF1B2D40L,
            code = 0xFF0B1216L, field = 0x55243D56L, hover = 0x14F2FCFFL, active = 0x28F2FCFFL,
            stroke = 0x26F2FCFFL, tip = 0xFF1B2D40L, preview = 0xFF0B1216L, accent = 0xFF8BC9EBL,
            text = 0xFFF2FCFFL, dim = 0xFF4D86B0L, danger = 0xFF73A6CBL, ok = 0xFF5E95BCL,
        ),
        Theme(
            "lupine", "Lupine", dark = false,
            bg = 0xFFFAFAFAL, bar = 0xFFECECECL, surface = 0xFFF8F8F8L, card = 0xFFF8F8F8L,
            code = 0xFFECECECL, field = 0x55D0D0D0L, hover = 0x14212121L, active = 0x28212121L,
            stroke = 0x26212121L, tip = 0xFFF8F8F8L, preview = 0xFFECECECL, accent = 0xFF3264EBL,
            text = 0xFF212121L, dim = 0xFF757575L, danger = 0xFFC900C4L, ok = 0xFF4A2FD0L,
        ),
        Theme(
            "matte-black", "Matte Black", dark = true,
            bg = 0xFF121212L, bar = 0xFF0D0D0DL, surface = 0xFF1E1E1EL, card = 0xFF1E1E1EL,
            code = 0xFF090909L, field = 0x552A2A2AL, hover = 0x14BEBEBEL, active = 0x28BEBEBEL,
            stroke = 0x26BEBEBEL, tip = 0xFF1E1E1EL, preview = 0xFF090909L, accent = 0xFFE68E0DL,
            text = 0xFFBEBEBEL, dim = 0xFF555555L, danger = 0xFFB91C1CL, ok = 0xFFFFC107L,
        ),
        Theme(
            "miasma", "Miasma", dark = true,
            bg = 0xFF222222L, bar = 0xFF191919L, surface = 0xFF2C2C2CL, card = 0xFF2C2C2CL,
            code = 0xFF121212L, field = 0x55383838L, hover = 0x14C2C2B0L, active = 0x28C2C2B0L,
            stroke = 0x26C2C2B0L, tip = 0xFF2C2C2CL, preview = 0xFF121212L, accent = 0xFF78824BL,
            text = 0xFFC2C2B0L, dim = 0xFF555555L, danger = 0xFF685742L, ok = 0xFF5F875FL,
        ),
        Theme(
            "nord", "Nord", dark = true,
            bg = 0xFF2E3440L, bar = 0xFF222730L, surface = 0xFF3B4252L, card = 0xFF3B4252L,
            code = 0xFF191C23L, field = 0x55434C5EL, hover = 0x14D8DEE9L, active = 0x28D8DEE9L,
            stroke = 0x26D8DEE9L, tip = 0xFF3B4252L, preview = 0xFF191C23L, accent = 0xFF81A1C1L,
            text = 0xFFD8DEE9L, dim = 0xFF667080L, danger = 0xFFBF616AL, ok = 0xFFA3BE8CL,
        ),
        Theme(
            "retro-82", "Retro 82", dark = true,
            bg = 0xFF05182EL, bar = 0xFF031222L, surface = 0xFF0A2540L, card = 0xFF0A2540L,
            code = 0xFF020C17L, field = 0x55134E5AL, hover = 0x14F6DCACL, active = 0x28F6DCACL,
            stroke = 0x26F6DCACL, tip = 0xFF0A2540L, preview = 0xFF020C17L, accent = 0xFFFAA968L,
            text = 0xFFF6DCACL, dim = 0xFF3F8F8AL, danger = 0xFFF85525L, ok = 0xFF028391L,
        ),
        Theme(
            "ristretto", "Ristretto", dark = true,
            bg = 0xFF2C2525L, bar = 0xFF211B1BL, surface = 0xFF3D2F2AL, card = 0xFF3D2F2AL,
            code = 0xFF181414L, field = 0x55403E41L, hover = 0x14E6D9DBL, active = 0x28E6D9DBL,
            stroke = 0x26E6D9DBL, tip = 0xFF3D2F2AL, preview = 0xFF181414L, accent = 0xFFF38D70L,
            text = 0xFFE6D9DBL, dim = 0xFF72696AL, danger = 0xFFFF8297L, ok = 0xFFADDA78L,
        ),
        Theme(
            "rose-pine", "Rose Pine", dark = false,
            bg = 0xFFFAF4EDL, bar = 0xFFEDE7E1L, surface = 0xFFF8F1E9L, card = 0xFFF8F1E9L,
            code = 0xFFEEE8E1L, field = 0x55DFDAD9L, hover = 0x14575279L, active = 0x28575279L,
            stroke = 0x26575279L, tip = 0xFFF8F1E9L, preview = 0xFFEEE8E1L, accent = 0xFF56949FL,
            text = 0xFF575279L, dim = 0xFF9893A5L, danger = 0xFFB4637AL, ok = 0xFF286983L,
        ),
        Theme(
            "solitude", "Solitude", dark = true,
            bg = 0xFF101315L, bar = 0xFF0C0E10L, surface = 0xFF101315L, card = 0xFF101315L,
            code = 0xFF080A0BL, field = 0x55343D41L, hover = 0x14A5AEB4L, active = 0x28A5AEB4L,
            stroke = 0x26A5AEB4L, tip = 0xFF101315L, preview = 0xFF080A0BL, accent = 0xFF798186L,
            text = 0xFFA5AEB4L, dim = 0xFF4B4E55L, danger = 0xFFDE6145L, ok = 0xFF9FA5A9L,
        ),
        Theme(
            "starship", "Starship", dark = true,
            bg = 0xFF1C1C1EL, bar = 0xFF161618L, surface = 0xFF2C2C2EL, card = 0xFF2C2C2EL,
            code = 0xFF0E0E10L, field = 0x553A3A3CL, hover = 0x14FFFFFFL, active = 0x28FFFFFFL,
            stroke = 0x26FFFFFFL, tip = 0xFF2C2C2EL, preview = 0xFF0E0E10L, accent = 0xFFFF9F0AL,
            text = 0xFFFFFFFFL, dim = 0xFF98989DL, danger = 0xFFFF8373L, ok = 0xFFFF9F0AL,
        ),
        Theme(
            "tokyo-night", "Tokyo Night", dark = true,
            bg = 0xFF1A1B26L, bar = 0xFF13141CL, surface = 0xFF24283BL, card = 0xFF24283BL,
            code = 0xFF0E0E14L, field = 0x55292E42L, hover = 0x14C0CAF5L, active = 0x28C0CAF5L,
            stroke = 0x26C0CAF5L, tip = 0xFF24283BL, preview = 0xFF0E0E14L, accent = 0xFF7AA2F7L,
            text = 0xFFC0CAF5L, dim = 0xFF565F89L, danger = 0xFFFF7A93L, ok = 0xFF9ECE6AL,
        ),
        Theme(
            "vantablack", "Vantablack", dark = true,
            bg = 0xFF000000L, bar = 0xFF090909L, surface = 0xFF1A1A1AL, card = 0xFF1A1A1AL,
            code = 0xFF070707L, field = 0x551A1A1AL, hover = 0x14FFFFFFL, active = 0x28FFFFFFL,
            stroke = 0x26FFFFFFL, tip = 0xFF1A1A1AL, preview = 0xFF070707L, accent = 0xFF8D8D8DL,
            text = 0xFFFFFFFFL, dim = 0xFF505050L, danger = 0xFFA4A4A4L, ok = 0xFFB6B6B6L,
        ),
        Theme(
            "white", "White", dark = false,
            bg = 0xFFFFFFFFL, bar = 0xFFF5F5F5L, surface = 0xFFECECECL, card = 0xFFECECECL,
            code = 0xFFF4F4F4L, field = 0x55C0C0C0L, hover = 0x14000000L, active = 0x28000000L,
            stroke = 0x26000000L, tip = 0xFFECECECL, preview = 0xFFF4F4F4L, accent = 0xFF6E6E6EL,
            text = 0xFF000000L, dim = 0xFFC0C0C0L, danger = 0xFF2A2A2AL, ok = 0xFF3A3A3AL,
        ),
    )

    fun byId(id: String, ctx: Context): Theme =
        if (id == DYNAMIC) dynamic(ctx) else all.firstOrNull { it.id == id } ?: dynamic(ctx)

    /**
     * Android's own palette: the Material You tonal palettes from the framework, in the system's
     * current light or dark mode. Falls back to the default theme on a phone without them.
     *
     * Note: Android's `system_*_N` resources use inverted shade numbering (`N = (100 - tone) * 10`,
     * where `_0` is pure white / tone 100 and `_1000` is pure black / tone 0).
     */
    fun dynamic(ctx: Context): Theme {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        fun c(id: Int): Int = try { ctx.resources.getColor(id, ctx.theme) } catch (_: Exception) { 0xFF1A1B26.toInt() }
        val n1: (Int) -> Int = { t -> when (t) {
            0 -> c(android.R.color.system_neutral1_1000)
            10 -> c(android.R.color.system_neutral1_900)
            20 -> c(android.R.color.system_neutral1_800)
            30 -> c(android.R.color.system_neutral1_700)
            50 -> c(android.R.color.system_neutral1_500)
            90 -> c(android.R.color.system_neutral1_100)
            95 -> c(android.R.color.system_neutral1_50)
            99 -> c(android.R.color.system_neutral1_10)
            else -> c(android.R.color.system_neutral1_0)
        } }
        val n2: (Int) -> Int = { t -> when (t) {
            30 -> c(android.R.color.system_neutral2_700)
            90 -> c(android.R.color.system_neutral2_100)
            95 -> c(android.R.color.system_neutral2_50)
            else -> c(android.R.color.system_neutral2_500)
        } }
        val a1: (Int) -> Int = { t -> when (t) {
            40 -> c(android.R.color.system_accent1_600)
            80 -> c(android.R.color.system_accent1_200)
            else -> c(android.R.color.system_accent1_500)
        } }
        return buildDynamic(night, n1, n2, a1)
    }

    internal fun buildDynamic(
        night: Boolean,
        n1: (Int) -> Int,
        n2: (Int) -> Int,
        a1: (Int) -> Int,
    ): Theme {
        fun u(col: Int): Long = col.toLong() and 0xFFFFFFFFL
        fun a(alpha: Int, col: Int): Long = (((alpha and 0xFF).toLong() shl 24) or (col.toLong() and 0xFFFFFFL))
        val textInt = if (night) n1(90) else n1(10)
        return Theme(
            DYNAMIC, "Dynamic", dark = night,
            bg = u(if (night) n1(10) else n1(99)),
            bar = u(if (night) n1(10) else n1(95)),
            surface = u(if (night) n1(20) else n1(95)),
            card = u(if (night) n1(20) else n1(95)),
            code = u(if (night) n1(0) else n2(95)),
            field = u(if (night) n2(30) else n2(90)),
            hover = a(0x14, textInt), active = a(0x28, textInt), stroke = a(0x26, textInt),
            tip = u(if (night) n1(20) else n1(95)),
            preview = u(if (night) n1(20) else n2(90)),
            accent = u(a1(if (night) 80 else 40)),
            text = u(textInt),
            dim = u(n1(50)),
            danger = (if (night) 0xFFFF7A7AL else 0xFFB3261EL),
            ok = (if (night) 0xFF4ADE80L else 0xFF16A34AL),
        )
    }

    /** A short list for pickers: every theme, then Dynamic. */
    fun pickerList(ctx: Context): List<Theme> = all + dynamic(ctx)
}
