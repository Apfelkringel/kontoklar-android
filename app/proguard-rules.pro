# The source is public. Readable names keep crash reports useful.
-dontobfuscate

# PDFBox looks up its decoders and BouncyCastle its algorithms by name.
-keep class com.tom_roush.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
