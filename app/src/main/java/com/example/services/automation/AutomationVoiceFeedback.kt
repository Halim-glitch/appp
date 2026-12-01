package com.example.services.automation

import com.example.core.preferences.LocalStudioSettings
import com.example.data.model.UserPreferences

/**
 * Concise, natural voice feedback helper synchronized with the user's selected language
 * (English, Hindi, or Hinglish). Avoids excessive chattering during small steps while
 * providing crisp progress updates and clear verified completion / blocker reports.
 */
object AutomationVoiceFeedback {

    fun pick(
        languageCode: String?,
        english: String,
        hindi: String,
        hinglish: String
    ): String {
        return when (LocalStudioSettings.normalizePreferredLanguage(languageCode)) {
            UserPreferences.LANG_HINDI -> hindi
            UserPreferences.LANG_HINGLISH -> hinglish
            else -> english
        }
    }

    fun progressForPlan(plan: AutomationPlan, languageCode: String?): String = pick(
        languageCode = languageCode,
        english = plan.progressHintEn,
        hindi = plan.progressHintHi,
        hinglish = plan.progressHintHinglish
    )

    fun accessibilityRequired(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Please enable Accessibility permission in Tools → Permissions for screen automation.",
        hindi = "स्क्रीन ऑटोमेशन के लिए टूल्स → परमिशन में एक्सेसिबिलिटी परमिशन ऑन करनी होगी।",
        hinglish = "Screen automation ke liye Accessibility permission enable karni hogi."
    )

    fun openingApp(appName: String, languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Opening $appName.",
        hindi = "$appName खोल रहा हूँ।",
        hinglish = "$appName khol raha hoon."
    )

    fun followedProfile(target: String, languageCode: String?): String {
        val label = target.ifBlank { "this profile" }
        return pick(
            languageCode = languageCode,
            english = "Followed $label.",
            hindi = "$label का प्रोफ़ाइल फॉलो कर दिया है।",
            hinglish = "$label ka profile follow kar diya."
        )
    }

    fun followRequested(target: String, languageCode: String?): String {
        val label = target.ifBlank { "this profile" }
        return pick(
            languageCode = languageCode,
            english = "Sent follow request to $label.",
            hindi = "$label को फॉलो रिक्वेस्ट भेज दी है।",
            hinglish = "$label ko follow request bhej di hai."
        )
    }

    fun alreadyFollowing(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "You are already following this profile.",
        hindi = "यह प्रोफ़ाइल पहले से फॉलोड है।",
        hinglish = "Ye profile pehle se followed hai."
    )

    fun unfollowedProfile(target: String, languageCode: String?): String {
        val label = target.ifBlank { "this account" }
        return pick(
            languageCode = languageCode,
            english = "Unfollowed $label.",
            hindi = "$label को अनफॉलो कर दिया है।",
            hinglish = "$label ko unfollow kar diya."
        )
    }

    fun profileNotFound(query: String, languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Profile not found. No matching account appeared for '$query' in search results.",
        hindi = "प्रोफ़ाइल नहीं मिला। सर्च रिज़ल्ट्स में '$query' का कोई मैचिंग अकाउंट नहीं है।",
        hinglish = "Profile nahi mila. Search results mein '$query' ka matching account nahi hai."
    )

    fun alreadyLiked(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "This content is already liked.",
        hindi = "यह पहले से ही लाइक किया हुआ है।",
        hinglish = "Ye pehle se liked hai."
    )

    fun likedContent(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Liked it.",
        hindi = "लाइक कर दिया है।",
        hinglish = "Like kar diya."
    )

    fun alreadySubscribed(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "You are already subscribed to this channel.",
        hindi = "आप इस चैनल को पहले से सब्सक्राइब कर चुके हैं।",
        hinglish = "Ye channel pehle se subscribed hai."
    )

    fun subscribedChannel(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Subscribed to the channel.",
        hindi = "चैनल को सब्सक्राइब कर दिया है।",
        hinglish = "Channel ko subscribe kar diya."
    )

    fun playingVideo(titleOrQuery: String, languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Playing $titleOrQuery on YouTube.",
        hindi = "यूट्यूब पर $titleOrQuery चला रहा हूँ।",
        hinglish = "YouTube par $titleOrQuery chala diya."
    )

    fun protectedScreenBlocked(languageCode: String?): String = pick(
        languageCode = languageCode,
        english = "Automation is paused on this protected banking or security screen for your safety.",
        hindi = "आपकी सुरक्षा के लिए इस बैंकिंग या सिक्योरिटी स्क्रीन पर ऑटोमेशन रोका गया है।",
        hinglish = "Aapki safety ke liye is banking ya security screen par automation pause hai."
    )
}
