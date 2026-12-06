# 플레이어 WebView 가 부르는 자바스크립트 다리
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
