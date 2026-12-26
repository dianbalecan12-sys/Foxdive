package com.stardive.android

import android.content.Context
import java.util.Locale

/** The app's words in each language. The order of each list matches the constants below. */
object L {
    const val TAG = 0; const val KEY = 1; const val SAVE = 2; const val SAVED = 3; const val MIC = 4
    const val ACCESS = 5; const val LISTEN = 6; const val STOPPED = 7; const val ERROR = 8; const val CANCEL = 9
    const val SETUP = 10; const val BADKEY = 11
    val names = linkedMapOf("ar" to "العربية", "en" to "English", "fr" to "Français", "es" to "Español", "tr" to "Türkçe")
    private val words = mapOf(
        "ar" to "قل طلبك، وخله ينفذه|مفتاح OpenRouter|حفظ المفتاح|تم الحفظ|السماح بالميكروفون|تفعيل إمكانية الوصول|أستمع…|توقف|خطأ|اضغط للإلغاء|الإعداد|المفتاح غير صحيح",
        "en" to "Say it, and watch it happen|OpenRouter key|Save key|Saved|Allow microphone|Turn on accessibility|Listening…|Stopped|Error|Tap to cancel|Setup|Invalid key",
        "fr" to "Dites-le, c’est fait|Clé OpenRouter|Enregistrer|Enregistré|Autoriser le micro|Activer l’accessibilité|J’écoute…|Arrêté|Erreur|Touchez pour annuler|Configuration|Clé invalide",
        "es" to "Dilo y se hace|Clave de OpenRouter|Guardar clave|Guardada|Permitir micrófono|Activar accesibilidad|Escuchando…|Detenido|Error|Toca para cancelar|Configuración|Clave no válida",
        "tr" to "Söyle, yapsın|OpenRouter anahtarı|Kaydet|Kaydedildi|Mikrofona izin ver|Erişilebilirliği aç|Dinliyorum…|Durduruldu|Hata|İptal için dokun|Kurulum|Geçersiz anahtar")
    fun lang(c: Context): String = c.getSharedPreferences("stardive", 0).getString("lang", null)
        ?: Locale.getDefault().language.takeIf { it in names } ?: "en"
    fun speech(c: Context): String = Locale.getDefault().takeIf { it.language == lang(c) }?.toLanguageTag()
        ?: mapOf("ar" to "ar-SA", "en" to "en-US", "fr" to "fr-FR", "es" to "es-ES", "tr" to "tr-TR").getValue(lang(c))
    fun t(c: Context, id: Int) = words.getValue(lang(c)).split("|")[id]
}
