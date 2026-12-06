# 플레이어 WebView 가 부르는 자바스크립트 다리
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Anthropic SDK 가 끌어오는 OpenTelemetry 가 컴파일 때만 쓰는 주석 (실행에는 필요 없음)
-dontwarn com.google.auto.value.AutoValue
-dontwarn com.google.auto.value.AutoValue$CopyAnnotations

# Claude API(Anthropic SDK)는 Jackson·Kotlin 리플렉션으로 요청/응답을 다룬다. 기기에서 직접 시험해 보지 못했으므로
# 줄이기(R8)가 필요한 것을 지우지 않도록 통째로 남긴다 (앱 크기가 조금 커지는 대신 안전).
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class kotlin.reflect.jvm.internal.** { *; }
-keep class kotlin.Metadata { *; }
-dontwarn com.fasterxml.jackson.**
# 클래스로 스키마를 만드는 기능(앱은 쓰지 않음)이 Android 에 없는 자바 리플렉션 형식을 가리킨다
-dontwarn java.lang.reflect.Annotated*
-dontwarn com.github.victools.**
