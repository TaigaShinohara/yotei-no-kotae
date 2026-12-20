# R8 / ProGuard rules for 予定のこたえ (yotei-no-kotae)

# Keep enum values/valueOf used by JSON, SharedPreferences, and ICS codecs.
-keepclassmembers enum com.taigashinohara.yoteinokotae.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
