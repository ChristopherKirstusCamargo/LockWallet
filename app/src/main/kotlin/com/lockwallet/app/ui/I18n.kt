package com.lockwallet.app.ui

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.LayoutDirection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 *Exact 10 supported application languages (§15.3).
 * Automatic mode resolves strictly from Android's preferred LocaleList — never GPS, IP, or SIM country.
 * BIP-39 recovery phrases remain strictly on the canonical 2,048-word English wordlist across all languages.
 */
enum class AppLanguage(
    val tag: String,
    val nativeName: String,
    val locale: Locale,
    val numberLocale: Locale,
    val usesCommaDecimal: Boolean,
    val isRtl: Boolean = false,
) {
    EN("en", "English", Locale.forLanguageTag("en"), Locale.forLanguageTag("en-US"), usesCommaDecimal = false),
    ZH_HANS("zh-Hans", "简体中文", Locale.forLanguageTag("zh-Hans"), Locale.forLanguageTag("zh-CN"), usesCommaDecimal = false),
    HI_IN("hi-IN", "हिन्दी", Locale.forLanguageTag("hi-IN"), Locale.forLanguageTag("en-IN"), usesCommaDecimal = false),
    ES("es", "Español", Locale.forLanguageTag("es"), Locale.forLanguageTag("es-ES"), usesCommaDecimal = true),
    AR("ar", "العربية", Locale.forLanguageTag("ar"), Locale.forLanguageTag("ar-u-nu-latn"), usesCommaDecimal = false, isRtl = true),
    FR("fr", "Français", Locale.forLanguageTag("fr"), Locale.forLanguageTag("fr-FR"), usesCommaDecimal = true),
    BN_BD("bn-BD", "বাংলা", Locale.forLanguageTag("bn-BD"), Locale.forLanguageTag("en-IN"), usesCommaDecimal = false),
    PT_BR("pt-BR", "Português (Brasil)", Locale.forLanguageTag("pt-BR"), Locale.forLanguageTag("pt-BR"), usesCommaDecimal = true),
    ID_ID("id-ID", "Bahasa Indonesia", Locale.forLanguageTag("id-ID"), Locale.forLanguageTag("id-ID"), usesCommaDecimal = true),
    UR_PK("ur-PK", "اردو", Locale.forLanguageTag("ur-PK"), Locale.forLanguageTag("ur-PK-u-nu-latn"), usesCommaDecimal = false, isRtl = true);

    val layoutDirection: LayoutDirection get() = if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

    companion object {
        fun fromTag(rawTag: String?): AppLanguage? {
            if (rawTag.isNullOrBlank()) return null
            val clean = rawTag.trim()
            entries.firstOrNull { it.tag.equals(clean, ignoreCase = true) }?.let { return it }
            return matchSingleLocale(Locale.forLanguageTag(clean))
        }

        internal fun matchSingleLocale(locale: Locale): AppLanguage? {
            val lang = locale.language.lowercase(Locale.ROOT).let { if (it == "in") "id" else it }
            val script = locale.script.lowercase(Locale.ROOT)
            val country = locale.country.uppercase(Locale.ROOT)
            return when (lang) {
                "en" -> EN
                "zh" -> if (script == "hant" || country in setOf("TW", "HK", "MO")) null else ZH_HANS
                "hi" -> HI_IN
                "es" -> ES
                "ar" -> AR
                "fr" -> FR
                "bn" -> BN_BD
                "pt" -> PT_BR
                "id" -> ID_ID
                "ur" -> UR_PK
                else -> null
            }
        }
    }
}

object I18n {
    private fun defaultLocales(): List<Locale> {
        val prop = System.getProperty("lockwallet.testLocale")?.takeIf { it.isNotBlank() }
        return if (prop != null) listOf(Locale.forLanguageTag(prop)) else listOf(Locale.getDefault())
    }

    /** User override (`null` = Automatic from device LocaleList). */
    var manualTag by mutableStateOf<String?>(null)
        private set

    /** Resolved device preferred language for Automatic mode. */
    var systemLanguage by mutableStateOf(resolveSystemLanguage(defaultLocales()))
        private set

    /** Active language driving all UI copy, formatting, and RTL/LTR layout direction. */
    val lang: AppLanguage
        get() = AppLanguage.fromTag(manualTag) ?: systemLanguage

    val isAutomatic: Boolean get() = manualTag == null

    /**
     * Pure resolution over Android's ordered preferred [locales]: returns the first supported
     * language in user preference order, or [AppLanguage.EN] if none match (§15.1).
     */
    fun resolveSystemLanguage(locales: List<Locale>): AppLanguage {
        for (locale in locales) {
            AppLanguage.matchSingleLocale(locale)?.let { return it }
        }
        return AppLanguage.EN
    }

    fun syncFromContext(context: Context, savedManualTag: String?) {
        val prop = System.getProperty("lockwallet.testLocale")?.takeIf { it.isNotBlank() }
        if (prop != null) {
            systemLanguage = resolveSystemLanguage(listOf(Locale.forLanguageTag(prop)))
        } else {
            val cfgLocales = context.resources.configuration.locales
            val list = ArrayList<Locale>(cfgLocales.size())
            for (i in 0 until cfgLocales.size()) {
                list += cfgLocales[i]
            }
            if (list.isEmpty()) list += Locale.getDefault()
            systemLanguage = resolveSystemLanguage(list)
        }
        manualTag = AppLanguage.fromTag(savedManualTag)?.tag
    }

    fun applyLanguage(tag: String?, context: Context? = null) {
        val normalized = AppLanguage.fromTag(tag)?.tag
        manualTag = normalized
        val prop = System.getProperty("lockwallet.testLocale")?.takeIf { it.isNotBlank() }
        if (prop != null) {
            systemLanguage = resolveSystemLanguage(listOf(Locale.forLanguageTag(prop)))
        } else if (context == null) {
            systemLanguage = resolveSystemLanguage(listOf(Locale.getDefault()))
        } else {
            if (Build.VERSION.SDK_INT >= 33 && Build.FINGERPRINT != "robolectric") {
                runCatching {
                    context.getSystemService(LocaleManager::class.java)?.applicationLocales =
                        if (normalized == null) LocaleList.getEmptyLocaleList()
                        else LocaleList.forLanguageTags(normalized)
                }
            }
            val sysLocales = LocaleList.getDefault()
            val list = ArrayList<Locale>(sysLocales.size())
            for (i in 0 until sysLocales.size()) list += sysLocales[i]
            if (list.isEmpty()) list += Locale.getDefault()
            systemLanguage = resolveSystemLanguage(list)
        }
    }

    /** For unit tests resetting JVM/Compose locale state deterministically. */
    fun resetForTests(system: List<Locale> = listOf(Locale.getDefault()), manual: String? = null) {
        systemLanguage = resolveSystemLanguage(system)
        manualTag = AppLanguage.fromTag(manual)?.tag
    }

    /** Regional date-time display (presentation only; never used in protocol payloads). */
    fun formatDateTime(epochMs: Long): String = runCatching {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(lang.locale)
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(epochMs))
    }.getOrElse { epochMs.toString() }
}

/**
 * Compile-time exhaustive 10-language selector: all 10 parameters are mandatory so no string
 * can ever omit a supported language or fall back silently to untranslated copy (§15.3, §15.5).
 */
fun tr(
    en: String,
    zh: String,
    hi: String,
    es: String,
    ar: String,
    fr: String,
    bn: String,
    pt: String,
    id: String,
    ur: String,
): String = when (I18n.lang) {
    AppLanguage.EN -> en
    AppLanguage.ZH_HANS -> zh
    AppLanguage.HI_IN -> hi
    AppLanguage.ES -> es
    AppLanguage.AR -> ar
    AppLanguage.FR -> fr
    AppLanguage.BN_BD -> bn
    AppLanguage.PT_BR -> pt
    AppLanguage.ID_ID -> id
    AppLanguage.UR_PK -> ur
}
