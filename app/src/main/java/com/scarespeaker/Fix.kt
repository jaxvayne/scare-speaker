package com.scarespeaker

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** 안내 메시지에서 바로 갈 수 있는 설정 화면 */
enum class Fix(val button: String) {
    NONE(""),
    BT("블루투스 설정 열기"),
    WIFI_DEV("Wi-Fi 기기 설정 열기"),
    WIFI_SYS("Wi-Fi 설정 열기"),
    LOCATION("위치 설정 열기"),
    APP_PERMS("앱 권한 설정 열기"),
    LINES("대사 설정 열기"),
    VOICE("음성 인식 설정 열기"),
    TTS("Google 음성 받기");

    fun open(ctx: Context) {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        try {
            when (this) {
                NONE -> {}
                BT -> ctx.startActivity(SettingsActivity.intent(ctx, "out", Output.BT).addFlags(flags))
                WIFI_DEV -> ctx.startActivity(SettingsActivity.intent(ctx, "out", Output.WIFI).addFlags(flags))
                LINES -> ctx.startActivity(SettingsActivity.intent(ctx, "lines", null).addFlags(flags))
                VOICE -> ctx.startActivity(SettingsActivity.intent(ctx, "voice", null).addFlags(flags))
                WIFI_SYS -> ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(flags))
                LOCATION -> ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(flags))
                APP_PERMS -> ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${ctx.packageName}")).addFlags(flags))
                TTS -> openGoogleTts(ctx)
            }
        } catch (_: Exception) {
            try { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(flags)) } catch (_: Exception) {}
        }
    }

    companion object {
        fun openGoogleTts(ctx: Context) {
            val flags = Intent.FLAG_ACTIVITY_NEW_TASK
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GOOGLE_TTS")).addFlags(flags))
            } catch (_: Exception) {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$GOOGLE_TTS")).addFlags(flags))
            }
        }

        /** 집 Wi-Fi 확인 실패 이유에 맞는 설정 화면 */
        fun forHome(ctx: Context, reason: String): Fix = when {
            reason.startsWith("Wi-Fi에 연결") -> WIFI_SYS
            reason.startsWith("위치가 꺼져") -> if (!HomeNet.hasLocationPermission(ctx)) APP_PERMS else LOCATION
            else -> WIFI_DEV
        }
    }
}
